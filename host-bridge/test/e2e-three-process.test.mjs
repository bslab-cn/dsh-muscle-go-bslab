import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import fs from "node:fs/promises";
import http from "node:http";
import net from "node:net";
import os from "node:os";
import path from "node:path";
import readline from "node:readline";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

import { createMuscleLinkRuntime } from "../index.js";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(HERE, "..", "..");
const TARGET_DEBUG = path.join(REPO_ROOT, "target", "debug");
const RELAYD_BIN = path.join(TARGET_DEBUG, "dsh-relayd");
const HOSTD_BIN = path.join(TARGET_DEBUG, "dsh-hostd");
const CLIENT_BIN = path.join(TARGET_DEBUG, "examples", "mlnk_test_client");
const MCP_SERVER = path.join(REPO_ROOT, "phone-bridge", "mcp-server.mjs");

function getFreePort() {
  return new Promise((resolve, reject) => {
    const s = net.createServer();
    s.unref();
    s.on("error", reject);
    s.listen(0, "127.0.0.1", () => {
      const addr = s.address();
      s.close(() => resolve(addr.port));
    });
  });
}

async function waitForOutput(child, pattern, timeoutMs = 10_000) {
  return new Promise((resolve, reject) => {
    let acc = "";
    const timer = setTimeout(() => {
      reject(new Error(`Timed out waiting for ${pattern}; output so far:\n${acc}`));
    }, timeoutMs);
    const onData = (chunk) => {
      acc += chunk.toString("utf8");
      if (acc.includes(pattern)) {
        clearTimeout(timer);
        child.stdout.off("data", onData);
        child.stderr.off("data", onData);
        resolve(acc);
      }
    };
    child.stdout.on("data", onData);
    child.stderr.on("data", onData);
    child.once("exit", (code) => {
      clearTimeout(timer);
      reject(new Error(`Process exited early with code ${code}; output:\n${acc}`));
    });
  });
}

function unixHttp(socketPath, method, route, body) {
  return new Promise((resolve, reject) => {
    const data = body === undefined ? null : Buffer.from(JSON.stringify(body));
    const req = http.request(
      {
        socketPath,
        path: route,
        method,
        headers: data ? { "content-type": "application/json", "content-length": data.length } : {},
        timeout: 10_000
      },
      (res) => {
        const chunks = [];
        res.on("data", (c) => chunks.push(c));
        res.on("end", () => resolve(JSON.parse(Buffer.concat(chunks).toString("utf8"))));
      }
    );
    req.on("error", reject);
    if (data) req.write(data);
    req.end();
  });
}

async function waitForHostOnline(relayOrigin, accessToken, hostId, timeoutMs = 10_000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const resp = await fetch(`${relayOrigin}/api/v1/hosts/${hostId}`, {
        headers: { Authorization: `Bearer ${accessToken}` }
      });
      if (resp.ok) {
        const json = await resp.json();
        if (json?.device?.online === true) return json.device;
      }
    } catch {}
    await new Promise((r) => setTimeout(r, 100));
  }
  throw new Error(`host ${hostId} did not come online on relay`);
}

async function waitForHostAttention(relayOrigin, accessToken, hostId, predicate, timeoutMs = 8_000) {
  const deadline = Date.now() + timeoutMs;
  let last = null;
  while (Date.now() < deadline) {
    const resp = await fetch(`${relayOrigin}/api/v1/hosts`, {
      headers: { Authorization: `Bearer ${accessToken}` }
    });
    if (resp.ok) {
      const json = await resp.json();
      const host = (json.hosts || json.devices || []).find((h) => h.deviceId === hostId);
      last = host?.attentionDigest ?? null;
      if (host && predicate(last)) return last;
    }
    await new Promise((r) => setTimeout(r, 100));
  }
  throw new Error(`timed out waiting for attention digest; last=${JSON.stringify(last)}`);
}

function createRustClientDriver(child) {
  const rl = readline.createInterface({ input: child.stdout });
  const pendingRpc = new Map();
  const listeners = new Set();
  const pushEvents = [];
  let reqSeq = 0;

  rl.on("line", (line) => {
    let msg;
    try {
      msg = JSON.parse(line);
    } catch {
      return;
    }
    if (msg.event === "rpc.result") {
      const w = pendingRpc.get(msg.id);
      if (w) {
        pendingRpc.delete(msg.id);
        clearTimeout(w.timer);
        w.resolve(msg);
      }
    } else if (msg.event === "phone.push") {
      pushEvents.push(msg.payload);
    }
    for (const fn of listeners) fn(msg);
  });

  const waitForEvent = (pred, timeoutMs = 10_000) =>
    new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        listeners.delete(onMsg);
        reject(new Error(`timed out waiting for rust client event`));
      }, timeoutMs);
      const onMsg = (msg) => {
        if (pred(msg)) {
          clearTimeout(timer);
          listeners.delete(onMsg);
          resolve(msg);
        }
      };
      listeners.add(onMsg);
    });

  const send = (obj) => child.stdin.write(`${JSON.stringify(obj)}\n`);

  return {
    pushEvents,
    waitForEvent,
    send,
    rpc(method, params = {}, timeoutMs = 10_000) {
      const id = `r_${++reqSeq}`;
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
          pendingRpc.delete(id);
          reject(new Error(`rpc ${method} timed out`));
        }, timeoutMs);
        pendingRpc.set(id, { resolve, reject, timer });
        send({ cmd: "rpc", id, method, params });
      });
    },
    close() {
      rl.close();
      try {
        send({ cmd: "quit" });
      } catch {}
    }
  };
}

async function stopChild(proc, name, timeoutMs = 3000) {
  if (!proc || proc.exitCode !== null || proc.signalCode !== null) {
    return { forced: false, code: proc?.exitCode ?? null, signal: proc?.signalCode ?? null };
  }
  return await new Promise((resolve) => {
    let done = false;
    let forced = false;
    const finish = (code, signal) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      proc.removeListener("exit", onExit);
      resolve({ forced, code, signal });
    };
    const onExit = (code, signal) => finish(code, signal);
    proc.once("exit", onExit);
    const timer = setTimeout(() => {
      forced = true;
      try {
        proc.kill("SIGKILL");
      } catch {}
    }, timeoutMs);
    timer.unref?.();
    try {
      proc.kill("SIGTERM");
    } catch {
      finish(proc.exitCode, proc.signalCode);
    }
  });
}

test("3-process E2E: dsh-relayd + dsh-hostd + host-bridge + Rust MuxSession client", { timeout: 60_000 }, async () => {
  // Ensure binaries exist before starting.
  await fs.access(RELAYD_BIN);
  await fs.access(HOSTD_BIN);
  await fs.access(CLIENT_BIN);

  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "mlnk-e2e-"));
  const relayPort = await getFreePort();
  const hostV4Port = await getFreePort();
  const relayOrigin = `http://127.0.0.1:${relayPort}`;
  const hostdSock = path.join(tmpDir, "hostd.sock");
  const phoneSock = path.join(tmpDir, "phone-bridge.sock");
  const pinFile = path.join(tmpDir, "pinned-workspaces.json");
  const dirSample = path.join(tmpDir, "browse-root");
  await fs.mkdir(path.join(dirSample, "alpha"), { recursive: true });
  await fs.mkdir(path.join(dirSample, "beta"), { recursive: true });

  const email = "owner@example.com";
  const password = "test-password-123";
  let relayProc = null;
  let hostProc = null;
  let clientProc = null;
  let clientDriver = null;
  let runtime = null;

  try {
    // 1. Start real dsh-relayd
    relayProc = spawn(
      RELAYD_BIN,
      [
        "--bind", `127.0.0.1:${relayPort}`,
        "--data-dir", path.join(tmpDir, "relay-data"),
        "--admin-email", email,
        "--admin-password", password,
        "--pbkdf2-iterations", "1000"
      ],
      { stdio: ["ignore", "pipe", "pipe"] }
    );
    await waitForOutput(relayProc, "dsh-relayd listening on");

    // 2. Start real dsh-hostd
    hostProc = spawn(
      HOSTD_BIN,
      [
        "--data-dir", path.join(tmpDir, "host-data"),
        "--device-name", "E2E Mac",
        "--ipc-socket", hostdSock,
        "--direct-ipv4", `127.0.0.1:${hostV4Port}`,
        "--direct-ipv6", "[::1]:0",
        "--relay-url", relayOrigin,
        "--relay-email", email,
        "--relay-password", password
      ],
      { stdio: ["ignore", "pipe", "pipe"] }
    );
    const hostOut = await waitForOutput(hostProc, "relays:");
    const hostIdMatch = hostOut.match(/deviceId:\s+(\S+)/);
    assert.ok(hostIdMatch, `missing deviceId in hostd output:\n${hostOut}`);
    const hostDeviceId = hostIdMatch[1];

    // 3. Build realistic mock DSH typertGateway with shared ownerPeer tracking
    let eventsPeer = null;
    let resultPeer = null;
    let followAborted = false;
    let streamPushControl = null;

    const ownerPeer = {
      id: "e2e-owner-peer",
      principal: { kind: "owner" },
      interactions: "answer",
      signal: new AbortController().signal,
      dispose() {}
    };

    const mockGateway = {
      async dispatchRpc(endpoint, req, _signal, peer) {
        if (endpoint === "session/list") {
          return { ok: true, value: { sessions: [{ id: "s1", title: "Alpha" }] } };
        }
        if (endpoint === "workspace/list") {
          return { ok: true, value: { items: [{ id: "w1" }, { id: "w2" }] } };
        }
        if (endpoint === "models/catalog") {
          return { ok: false, error: { code: "method_not_found", message: "unknown method models/catalog" } };
        }
        if (endpoint === "session/modelCatalog") {
          return { ok: true, value: { models: [{ id: "claude-x" }, { id: "gemini-y" }] } };
        }
        if (endpoint === "directoryPicker/list") {
          return { ok: false, error: { code: "directory-picker/unavailable", message: "no browser capability" } };
        }
        if (endpoint === "$events/result") {
          resultPeer = peer;
          return { ok: true, value: { ok: true, decision: req.args?.decision } };
        }
        return { ok: false, error: { code: "not_found", message: `unknown endpoint ${endpoint}` } };
      },
      async openWireStream(endpoint, _req, _uplink, peer, signal, _linkControl) {
        if (endpoint === "$events") {
          eventsPeer = peer;
          return (async function* () {
            await new Promise((resolve) => signal.addEventListener("abort", resolve, { once: true }));
          })();
        }
        if (endpoint === "session/follow") {
          followAborted = false;
          signal.addEventListener("abort", () => {
            followAborted = true;
          }, { once: true });
          const queue = [];
          let notify = null;
          streamPushControl = {
            push(frame) {
              queue.push(frame);
              if (notify) {
                const fn = notify;
                notify = null;
                fn();
              }
            }
          };
          return (async function* () {
            while (!signal.aborted) {
              if (queue.length === 0) {
                await new Promise((resolve) => {
                  const onAbort = () => resolve();
                  notify = () => {
                    signal.removeEventListener("abort", onAbort);
                    resolve();
                  };
                  signal.addEventListener("abort", onAbort, { once: true });
                });
              }
              while (queue.length > 0 && !signal.aborted) {
                yield { ok: true, value: queue.shift() };
              }
            }
          })();
        }
        return (async function* () {})();
      }
    };

    const makeCtx = () => ({
      get(name) {
        if (name === "connection") return { createPeer: () => ownerPeer };
        if (name === "typertGateway") return mockGateway;
        return null;
      }
    });

    const createRuntime = async () => {
      const rt = createMuscleLinkRuntime(makeCtx(), {
        hostdSocketPath: hostdSock,
        phoneSocketPath: phoneSock,
        pinnedWorkspacesFile: pinFile
      });
      await rt.ipcClient.waitUntilConnected(5000);
      await rt.waitPhoneServer();
      return rt;
    };

    runtime = await createRuntime();

    // 4. Pair using /muscle-link pair command!
    const pairCmd = await runtime.handleMuscleLinkCommand({ rawInput: "pair" });
    assert.equal(pairCmd.kind, "success");
    const pairPayload = JSON.parse(pairCmd.text);
    assert.ok(pairPayload.uri.startsWith("dshmuscle://pair?"));

    // Obtain an access token via login to verify relay /api/v1/hosts
    const loginResp = await fetch(`${relayOrigin}/api/v1/auth/password/login`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ email, password })
    });
    const { sessionToken } = await loginResp.json();
    const probeReg = await fetch(`${relayOrigin}/api/v1/devices/register`, {
      method: "POST",
      headers: { "content-type": "application/json", Authorization: `Bearer ${sessionToken}` },
      body: JSON.stringify({
        deviceId: "probe-observer",
        role: "client",
        name: "Probe",
        platform: "linux",
        identityKey: Buffer.alloc(32, 7).toString("base64"),
        clientVersion: "0.1.0"
      })
    });
    const probeAccessToken = (await probeReg.json()).tokens.accessToken;
    await waitForHostOnline(relayOrigin, probeAccessToken, hostDeviceId);

    // 5. Launch real Rust MuxSession client using pairing URI!
    clientProc = spawn(
      CLIENT_BIN,
      [
        "--uri", pairPayload.uri,
        "--relay-origin", relayOrigin,
        "--email", email,
        "--password", password
      ],
      { stdio: ["pipe", "pipe", "pipe"] }
    );
    clientDriver = createRustClientDriver(clientProc);
    const readyEv = await clientDriver.waitForEvent((m) => m.event === "ready", 15_000);
    assert.equal(readyEv.hostDeviceId, hostDeviceId);
    const initialConnectionId = readyEv.connectionId;
    assert.ok(initialConnectionId);

    // 6. Verify unary RPCs through full chain
    const sList = await clientDriver.rpc("session/list");
    assert.equal(sList.ok, true);
    assert.equal(sList.result.sessions[0].id, "s1");

    const catalog = await clientDriver.rpc("models/catalog");
    assert.equal(catalog.ok, true);
    assert.equal(catalog.result.models.length, 2);

    const pinAct = await clientDriver.rpc("workspacePins/act", { workspaceId: "w1", action: "pin" });
    assert.equal(pinAct.ok, true);
    assert.deepEqual(pinAct.result.pinnedIds, ["w1"]);
    const pinState = await clientDriver.rpc("workspacePins/state");
    assert.equal(pinState.ok, true);
    assert.deepEqual(pinState.result.pinnedIds, ["w1"]);

    const dirList = await clientDriver.rpc("directoryPicker/list", { path: dirSample });
    assert.equal(dirList.ok, true);
    assert.equal(dirList.result.canCreateDirectory, true);
    assert.deepEqual(dirList.result.entries.map((e) => e.name), ["alpha", "beta"]);

    // Verify shared ownerPeer between $events and $events/result
    const evRes = await clientDriver.rpc("$events/result", { requestId: "req-shared", decision: "allow" });
    assert.equal(evRes.ok, true);
    assert.strictEqual(eventsPeer, ownerPeer);
    assert.strictEqual(resultPeer, ownerPeer);

    // 7. Live stream: 5 frames including emoji 🐋 and lone UTF-16 surrogate \uD800
    const openedPromise = clientDriver.waitForEvent((m) => m.event === "stream.opened" && m.id === "st1");
    clientDriver.send({ cmd: "stream.open", id: "st1", endpoint: "session/follow", args: { sessionId: "s1" } });
    await openedPromise;

    for (let i = 0; i < 40 && !streamPushControl; i++) {
      await new Promise((r) => setTimeout(r, 25));
    }
    assert.ok(streamPushControl, "session/follow stream did not start on JS side");

    const receivedFrames = [];
    const fiveFramesPromise = clientDriver.waitForEvent((m) => {
      if (m.event === "stream.frame" && m.id === "st1") {
        receivedFrames.push(m.payload);
        return receivedFrames.length === 5;
      }
      return false;
    }, 10_000);

    streamPushControl.push({ seq: 1, text: "hello" });
    streamPushControl.push({ seq: 2, text: "whale 🐋" });
    streamPushControl.push({ seq: 3, text: "bad:\uD800:ok" });
    streamPushControl.push({ seq: 4, sessionId: "s1", status: "running" });
    streamPushControl.push({ seq: 5, text: "end 🐋 \uDC00" });

    await fiveFramesPromise;
    assert.equal(receivedFrames.length, 5);
    assert.equal(receivedFrames[1].text, "whale 🐋");
    assert.equal(receivedFrames[2].text, "bad:\uFFFD:ok");
    assert.equal(receivedFrames[4].text, "end 🐋 \uFFFD");

    // Closing stream from Rust aborts JS AbortSignal
    clientDriver.send({ cmd: "stream.close", id: "st1", reason: "done" });
    for (let i = 0; i < 40 && !followAborted; i++) {
      await new Promise((r) => setTimeout(r, 25));
    }
    assert.equal(followAborted, true);

    // 8. AttentionTracker -> dsh-relayd /api/v1/hosts -> Rust attention.* RPCs
    runtime.attentionTracker.recordEvent({
      type: "approval.requested",
      sessionId: "s1",
      requestId: "ap-1",
      title: "Approve build",
      summary: "needs confirmation"
    });
    const digestOnRelay = await waitForHostAttention(
      relayOrigin,
      readyEv.accessToken,
      hostDeviceId,
      (d) => d && d.pendingApprovals === 1 && d.urgentKind === "approval_needed"
    );
    assert.ok(digestOnRelay.attentionToken);

    const resolved = await clientDriver.rpc("attention.resolveToken", { token: digestOnRelay.attentionToken });
    assert.equal(resolved.ok, true);
    assert.equal(resolved.result.found, true);
    assert.equal(resolved.result.kind, "session");
    assert.equal(resolved.result.sessionId, "s1");
    assert.equal(resolved.result.itemId, "waiting_approval:ap-1");

    const listed = await clientDriver.rpc("attention.list");
    assert.equal(listed.ok, true);
    assert.equal(listed.result.items.length, 1);

    runtime.attentionTracker.observeEventResult({ requestId: "ap-1", sessionId: "s1" });
    runtime.attentionTracker.recordEvent({ type: "turn_completed", sessionId: "s1", summary: "finished" });
    await waitForHostAttention(
      relayOrigin,
      readyEv.accessToken,
      hostDeviceId,
      (d) => d && d.completedUnread === 1
    );
    const acked = await clientDriver.rpc("attention.ackUnread", { itemIds: ["completed_unread:s1"] });
    assert.equal(acked.ok, true);
    assert.equal(acked.result.digest.completedUnread, 0);
    assert.equal(acked.result.digest.urgentKind, null);

    const listedAfterAck = await clientDriver.rpc("attention.list");
    assert.equal(listedAfterAck.ok, true);
    assert.equal(listedAfterAck.result.items.length, 0);
    assert.equal(runtime.attentionTracker.getSnapshot().items.length, 0);

    // 9. Zero-polling PhonePush (0x0C) / PhoneAck (0x0D) < 100ms + real MCP stdio server compatibility
    const t0 = performance.now();
    const directPushResp = await unixHttp(phoneSock, "POST", "/command", {
      type: "act",
      payload: { action: "click", rx: 500, ry: 500 },
      timeoutMs: 5000
    });
    const elapsedMs = performance.now() - t0;
    assert.equal(directPushResp.ok, true);
    assert.equal(directPushResp.data.acked, true);
    assert.equal(directPushResp.data.received.type, "act");
    assert.equal(directPushResp.data.received.payload.action, "click");
    assert.ok(elapsedMs < 100, `Expected PhonePush RTT < 100ms, got ${elapsedMs.toFixed(1)}ms`);

    // Verify existing phone-bridge/mcp-server.mjs works unchanged against phone-bridge.sock!
    const mcpProc = spawn(process.execPath, [MCP_SERVER], {
      env: { ...process.env, DSH_PHONE_BRIDGE_SOCK: phoneSock },
      stdio: ["pipe", "pipe", "pipe"]
    });
    try {
      const mcpOut = readline.createInterface({ input: mcpProc.stdout });
      const replies = [];
      mcpOut.on("line", (l) => replies.push(JSON.parse(l)));
      mcpProc.stdin.write(`${JSON.stringify({ jsonrpc: "2.0", id: 1, method: "initialize", params: {} })}\n`);
      mcpProc.stdin.write(`${JSON.stringify({ jsonrpc: "2.0", id: 2, method: "tools/call", params: { name: "phone_status", arguments: {} } })}\n`);
      mcpProc.stdin.write(`${JSON.stringify({ jsonrpc: "2.0", id: 3, method: "tools/call", params: { name: "phone_act", arguments: { action: "home", observeAfter: false } } })}\n`);
      mcpProc.stdin.write(`${JSON.stringify({ jsonrpc: "2.0", id: 4, method: "tools/call", params: { name: "phone_observe", arguments: { includeScreenshot: true } } })}\n`);
      for (let i = 0; i < 60 && replies.length < 4; i++) {
        await new Promise((r) => setTimeout(r, 25));
      }
      assert.equal(replies.length, 4);
      const byId = new Map(replies.map((r) => [r.id, r]));
      const statusText = JSON.parse(byId.get(2).result.content[0].text);
      assert.equal(statusText.ok, true);
      assert.equal(statusText.transport, "mlnk-push");
      assert.equal(statusText.online, true);
      assert.equal(statusText.connectedSessions, 1);
      const actText = JSON.parse(byId.get(3).result.content[0].text);
      assert.equal(actText.ok, true);
      assert.equal(actText.result.acked, true);
      const observeReply = byId.get(4);
      const observeContent = observeReply.result.content;
      assert.equal(observeReply.result.isError, undefined);
      const observeMeta = JSON.parse(observeContent[0].text);
      assert.equal(observeMeta.package, "com.example.mock");
      assert.equal(observeMeta.screenshotBase64, undefined);
      const observeImg = observeContent.find((c) => c.type === "image");
      assert.ok(observeImg, `expected image content in phone_observe result: ${JSON.stringify(observeContent)}`);
      assert.equal(observeImg.mimeType, "image/jpeg");
      assert.equal(observeImg.data, "/9j/4AAQSkZJRgABAQAAAQABAAD/");
      mcpOut.close();
    } finally {
      await stopChild(mcpProc, "mcp-server");
    }

    // 10. Hot-Reload Resilience: dispose host-bridge while keeping hostd, relayd, and Rust session alive!
    await runtime.dispose();
    runtime = null;
    await new Promise((r) => setTimeout(r, 100));

    const offlineRes = await clientDriver.rpc("session/list");
    assert.equal(offlineRes.ok, false);
    assert.match(offlineRes.error, /DSH_BRIDGE_OFFLINE/);

    // Re-attach fresh host-bridge runtime and verify same unbroken Rust session succeeds again!
    runtime = await createRuntime();
    const onlineAgain = await clientDriver.rpc("session/list");
    assert.equal(onlineAgain.ok, true);
    assert.equal(onlineAgain.result.sessions[0].id, "s1");
    assert.equal(readyEv.connectionId, initialConnectionId);
  } finally {
    clientDriver?.close();
    const stopClient = await stopChild(clientProc, "mlnk_test_client");
    if (runtime) await runtime.dispose();
    const stopHost = await stopChild(hostProc, "dsh-hostd");
    const stopRelay = await stopChild(relayProc, "dsh-relayd");
    await fs.rm(tmpDir, { recursive: true, force: true });
    assert.equal(stopClient.forced, false, `mlnk_test_client did not exit cleanly on SIGTERM: ${JSON.stringify(stopClient)}`);
    assert.equal(stopHost.forced, false, `dsh-hostd did not exit cleanly on SIGTERM: ${JSON.stringify(stopHost)}`);
    assert.equal(stopRelay.forced, false, `dsh-relayd did not exit cleanly on SIGTERM: ${JSON.stringify(stopRelay)}`);
  }
});
