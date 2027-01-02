import assert from "node:assert/strict";
import fs from "node:fs/promises";
import http from "node:http";
import net from "node:net";
import os from "node:os";
import path from "node:path";
import { test } from "node:test";

import { createAttentionTracker } from "../attention-tracker.mjs";
import { createGatewayAdapter, hydrateRpcValue } from "../gateway-adapter.mjs";
import { apply as applyMuscleLink, mountMuscleLinkRoutes, name as pluginName } from "../index.js";
import {
  createAsyncQueue,
  createBoundedLineSplitter,
  createIpcClient,
  sanitizeJsonValue,
  sanitizeUtf16String
} from "../ipc-client.mjs";
import { startPhonePushServer } from "../phone-push-server.mjs";

test("UTF-16 lone surrogate sanitization preserves valid emoji pairs", () => {
  assert.equal(sanitizeUtf16String("hello 🐋 world"), "hello 🐋 world");
  assert.equal(sanitizeUtf16String("bad:\uD800:end"), "bad:\uFFFD:end");
  assert.equal(sanitizeUtf16String("low:\uDC00:end"), "low:\uFFFD:end");
  assert.equal(sanitizeUtf16String("mix:\uD800🐋\uDCFF"), "mix:\uFFFD🐋\uFFFD");

  const sanitized = sanitizeJsonValue({
    emoji: "🐋",
    lone: "a\uD800b",
    nested: [{ bad: "\uDFFF", ok: "🚀" }],
    "k\uD800": "v",
    bytes: new Uint8Array([1, 2, 3])
  });
  assert.equal(sanitized.emoji, "🐋");
  assert.equal(sanitized.lone, "a\uFFFDb");
  assert.equal(sanitized.nested[0].bad, "\uFFFD");
  assert.equal(sanitized.nested[0].ok, "🚀");
  assert.equal(sanitized["k\uFFFD"], "v");
  assert.equal(sanitized.bytes, Buffer.from([1, 2, 3]).toString("base64"));

  const circular = { name: "root" };
  circular.self = circular;
  assert.equal(sanitizeJsonValue(circular).self, "[Circular]");
});

test("workspacePins/state and workspacePins/act persist atomically with dedup and ordering", async () => {
  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "mlnk-pins-"));
  try {
    const pinFile = path.join(tmpDir, "pinned-workspaces.json");
    const adapter = createGatewayAdapter(
      {
        get(name) {
          if (name === "typertGateway") {
            return {
              async dispatchRpc(endpoint) {
                if (endpoint === "workspace/list") {
                  return { ok: true, value: { items: [{ id: "w1" }, { id: "w2" }, { id: "w3" }] } };
                }
                return { ok: false, error: { code: "method_not_found", message: "missing" } };
              }
            };
          }
          return null;
        }
      },
      { pinnedWorkspacesFile: pinFile }
    );

    await adapter.call("workspacePins/act", { workspaceId: "w1", action: "pin" });
    await adapter.call("workspacePins/act", { workspaceId: "w2", action: "pin" });
    await adapter.call("workspacePins/act", { workspaceId: "w1", action: "move-top" });
    await adapter.call("workspacePins/act", { workspaceId: "w3", action: "archive" });
    await adapter.call("workspacePins/act", { workspaceId: "w_ghost", action: "pin" });

    const state = await adapter.call("workspacePins/state", {});
    assert.equal(state.ok, true);
    assert.deepEqual(state.pinnedIds, ["w1", "w2"]);
    assert.deepEqual(state.archivedIds, ["w3"]);

    // Verify no leftover .tmp files exist.
    const files = await fs.readdir(tmpDir);
    assert.deepEqual(files, ["pinned-workspaces.json"]);

    // Verify unpin/toggle updates cleanly (state filters ghost ids while act returns raw file order).
    const toggled = await adapter.call("workspacePins/act", { workspaceId: "w1", action: "toggle" });
    assert.equal(toggled.pinned, false);
    assert.deepEqual(toggled.pinnedIds, ["w_ghost", "w2"]);
    const stateAfterToggle = await adapter.call("workspacePins/state", {});
    assert.deepEqual(stateAfterToggle.pinnedIds, ["w2"]);

    adapter.dispose();
  } finally {
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});

test("AttentionTracker handles full lifecycle, monotonic revisions, and token resolution", () => {
  let clock = 1000;
  const seen = [];
  const tracker = createAttentionTracker({
    now: () => ++clock,
    onChange: (snap) => seen.push(snap.digest.revision)
  });

  // Initial state
  let snap = tracker.getSnapshot();
  assert.equal(snap.digest.revision, 0);
  assert.equal(snap.digest.urgentKind, null);
  assert.equal(snap.digest.urgency, "");
  assert.equal(snap.items.length, 0);

  // Running session
  tracker.observeCall("session/send", { sessionId: "s1", workspaceId: "w1" });
  snap = tracker.getSnapshot();
  assert.equal(snap.digest.revision, 1);
  assert.equal(snap.digest.runningSessions, 1);

  // Approval requested
  tracker.recordEvent({
    type: "approval.requested",
    sessionId: "s1",
    requestId: "req_1",
    title: "Run shell",
    summary: "Approve command"
  });
  snap = tracker.getSnapshot();
  assert.equal(snap.digest.revision, 2);
  assert.equal(snap.digest.pendingApprovals, 1);
  assert.equal(snap.digest.urgentKind, "approval_needed");
  assert.equal(snap.digest.urgency, "critical");
  assert.ok(snap.digest.attentionToken);

  const resolved = tracker.resolveToken(snap.digest.attentionToken);
  assert.equal(resolved.found, true);
  assert.equal(resolved.kind, "session");
  assert.equal(resolved.sessionId, "s1");
  assert.equal(resolved.itemId, "waiting_approval:req_1");

  // Approval resolved via $events/result
  tracker.observeEventResult({ requestId: "req_1", sessionId: "s1" });
  snap = tracker.getSnapshot();
  assert.equal(snap.digest.revision, 3);
  assert.equal(snap.digest.pendingApprovals, 0);
  assert.equal(snap.digest.urgentKind, null);

  // Turn completed unread via session/follow transition
  tracker.observeStreamFrame("session/follow", { sessionId: "s1", status: "completed", summary: "All done" });
  snap = tracker.getSnapshot();
  assert.equal(snap.digest.revision, 4);
  assert.equal(snap.digest.runningSessions, 0);
  assert.equal(snap.digest.completedUnread, 1);
  assert.equal(snap.digest.urgentKind, "turn_completed");
  assert.equal(snap.digest.urgency, "normal");

  // Ack unread
  const afterAck = tracker.ackUnread("s1");
  assert.equal(afterAck.revision, 5);
  assert.equal(afterAck.completedUnread, 0);
  assert.equal(afterAck.urgentKind, null);
  assert.equal(afterAck.attentionToken, null);
  assert.deepEqual(seen, [1, 2, 3, 4, 5]);

  tracker.dispose();
});

test("gatewayAdapter shares ownerPeer across $events and $events/result, handles openWireStream arities and stream fallback", async () => {
  const createdPeer = {
    id: "peer-shared-1",
    principal: { kind: "owner" },
    interactions: "answer",
    signal: new AbortController().signal,
    dispose() {}
  };
  let rpcPeer = null;
  let streamPeer = null;
  let streamCallArity = null;

  const gwRc4 = {
    async dispatchRpc(endpoint, req, _signal, peer) {
      if (endpoint === "$events/result") {
        rpcPeer = peer;
        return { ok: true, value: { accepted: true } };
      }
      if (endpoint === "models/catalog") {
        return { ok: false, error: { code: "method_not_found", message: "unknown method" } };
      }
      if (endpoint === "session/modelCatalog") {
        return { ok: true, value: { models: ["m1"] } };
      }
      if (endpoint === "terminal/environment") {
        return { ok: true, value: req.args };
      }
      return { ok: false, error: { code: "unknown", message: "unexpected" } };
    },
    async openWireStream(_endpoint, _req, _uplink, peer, _signal, _linkControl) {
      streamCallArity = 6;
      streamPeer = peer;
      return (async function* () {
        yield { ok: true, value: { type: "ping", n: 1 } };
        yield { ok: true, value: { bin: new Uint8Array([9, 8, 7]) }, attachments: [{ path: ["bin"], bytes: new Uint8Array([9, 8, 7]) }] };
      })();
    }
  };

  const ctx = {
    get(name) {
      if (name === "connection") return { createPeer: () => createdPeer };
      if (name === "typertGateway") return gwRc4;
      return null;
    }
  };
  const adapter = createGatewayAdapter(ctx);
  const frames = [];
  const stream = await adapter.openStream("$events", {}, new AbortController().signal);
  for await (const f of stream) frames.push(f);
  assert.equal(streamCallArity, 6);
  assert.equal(frames.length, 2);
  assert.deepEqual(frames[0], { type: "ping", n: 1 });
  assert.equal(frames[1].bin, Buffer.from([9, 8, 7]).toString("base64"));

  const res = await adapter.call("$events/result", { requestId: "r1", decision: "allow" });
  assert.deepEqual(res, { accepted: true });
  assert.strictEqual(streamPeer, createdPeer);
  assert.strictEqual(rpcPeer, createdPeer);

  // Unary compat: models/catalog fallback & terminal/environment maxBufferedBytes
  const catalog = await adapter.call("models/catalog", {});
  assert.deepEqual(catalog, { models: ["m1"] });
  const env = await adapter.call("terminal/environment", {});
  assert.equal(env.maxBufferedBytes, 256 * 1024);

  // Legacy 3-arg openWireStream
  const gwLegacy = {
    async openWireStream(_endpoint, _req, _signal) {
      return (async function* () {
        yield { legacy: true };
      })();
    }
  };
  const legacyAdapter = createGatewayAdapter({ get: (n) => (n === "typertGateway" ? gwLegacy : null) });
  const legacyFrames = [];
  for await (const f of await legacyAdapter.openStream("workspace/follow", {}, new AbortController().signal)) {
    legacyFrames.push(f);
  }
  assert.deepEqual(legacyFrames, [{ legacy: true }]);

  // .stream() fallback
  const gwStreamFallback = {
    async stream({ namespace, method }) {
      return (async function* () {
        yield { ns: namespace, m: method };
      })();
    }
  };
  const fbAdapter = createGatewayAdapter({ get: (n) => (n === "typertGateway" ? gwStreamFallback : null) });
  const fbFrames = [];
  for await (const f of await fbAdapter.openStream("job/list", {}, new AbortController().signal)) {
    fbFrames.push(f);
  }
  assert.deepEqual(fbFrames, [{ ns: "job", m: "list" }]);

  adapter.dispose();
  legacyAdapter.dispose();
  fbAdapter.dispose();
});

test("hydrateRpcValue blocks prototype pollution paths", () => {
  const polluted = hydrateRpcValue(
    { ok: true, safe: "x" },
    [
      { path: ["__proto__", "injected"], bytes: new Uint8Array([1, 2, 3]) },
      { path: ["constructor", "prototype", "bad"], bytes: new Uint8Array([4, 5]) },
      { path: ["safe"], bytes: new Uint8Array([6, 7]) }
    ]
  );
  assert.equal({}.injected, undefined);
  assert.equal({}.bad, undefined);
  assert.equal(polluted.safe, Buffer.from([6, 7]).toString("base64"));
});

test("ipc-client drops oversized NDJSON line without OOM and reconnects cleanly", async () => {
  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "mlnk-ipc-"));
  const sockPath = path.join(tmpDir, "hostd.sock");
  let connections = 0;

  const server = net.createServer((sock) => {
    connections += 1;
    const connIdx = connections;
    let buf = "";
    sock.on("data", (chunk) => {
      buf += chunk.toString("utf8");
      if (buf.includes("\n")) {
        buf = "";
        sock.write(`${JSON.stringify({ type: "bridge.welcome", deviceId: `d-${connIdx}`, fingerprint: "FP" })}\n`);
        if (connIdx === 1) {
          // Send oversized line (> maxLineBytes = 1024)
          sock.write(`${"x".repeat(2048)}\n`);
        }
      }
    });
  });
  await new Promise((resolve) => server.listen(sockPath, resolve));

  const client = createIpcClient({
    socketPath: sockPath,
    maxLineBytes: 1024,
    baseReconnectMs: 50,
    maxReconnectMs: 200
  });

  try {
    await client.waitUntilConnected(3000);
    assert.equal(client.getHostInfo().deviceId, "d-1");
    // Wait for reconnect after overflow disconnect.
    let reconnected = false;
    for (let i = 0; i < 40; i++) {
      await new Promise((r) => setTimeout(r, 50));
      if (client.getHostInfo()?.deviceId === "d-2" && client.isConnected()) {
        reconnected = true;
        break;
      }
    }
    assert.equal(reconnected, true);
  } finally {
    client.close();
    server.closeAllConnections?.();
    await new Promise((resolve) => server.close(resolve));
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});

test("createBoundedLineSplitter preserves multi-byte UTF-8 CJK and emoji split mid-character", () => {
  const lines = [];
  const overflows = [];
  const splitter = createBoundedLineSplitter(
    4096,
    (line) => lines.push(line),
    (err) => overflows.push(err)
  );

  const payload = JSON.stringify({ title: "女儿视频", mascot: "🐋" }) + "\n";
  const fullBuf = Buffer.from(payload, "utf8");
  const cjkStart = fullBuf.indexOf(Buffer.from("女", "utf8"));
  const emojiStart = fullBuf.indexOf(Buffer.from("🐋", "utf8"));

  // Split right inside 3-byte CJK character "女" and inside 4-byte emoji "🐋".
  splitter.push(fullBuf.subarray(0, cjkStart + 1));
  splitter.push(fullBuf.subarray(cjkStart + 1, emojiStart + 2));
  splitter.push(fullBuf.subarray(emojiStart + 2));

  assert.equal(overflows.length, 0);
  assert.equal(lines.length, 1);
  assert.deepEqual(JSON.parse(lines[0]), { title: "女儿视频", mascot: "🐋" });
});

test("gatewayAdapter treats openWireStream proxy (.length === 0) as 6-arg with real AbortController and tears down idle stream cleanly", async () => {
  let receivedArgsLen = 0;
  let receivedLinkControl = null;
  let onCloseCalls = 0;
  let iteratorReturnCalls = 0;

  const proxyFn = (...args) => {
    receivedArgsLen = args.length;
    receivedLinkControl = args[5];
    receivedLinkControl.signal.addEventListener("abort", () => {
      onCloseCalls += 1;
    }, { once: true });
    const iter = {
      [Symbol.asyncIterator]() {
        return iter;
      },
      next() {
        // Simulate an idle stream that never yields on its own.
        return new Promise(() => {});
      },
      async return() {
        iteratorReturnCalls += 1;
        return { value: undefined, done: true };
      }
    };
    return Promise.resolve(iter);
  };
  assert.equal(proxyFn.length, 0);

  const adapter = createGatewayAdapter({
    get(name) {
      if (name === "typertGateway") return { openWireStream: proxyFn };
      return null;
    }
  });

  // Case 1: abort while waiting on next()
  const ac1 = new AbortController();
  const s1 = await adapter.openStream("$events", {}, ac1.signal);
  assert.equal(receivedArgsLen, 6);
  assert.equal(receivedLinkControl instanceof AbortController, true);
  assert.equal(receivedLinkControl.signal.aborted, false);
  const nextPromise = s1.next();
  ac1.abort(new Error("stop"));
  const step = await nextPromise;
  assert.equal(step.done, true);
  assert.equal(iteratorReturnCalls, 1);
  assert.equal(receivedLinkControl.signal.aborted, true);
  assert.equal(onCloseCalls, 1);

  // Calling abort() again must be idempotent.
  receivedLinkControl.abort();
  assert.equal(onCloseCalls, 1);

  // Case 2: return() called immediately without ever calling next()
  const ac2 = new AbortController();
  const s2 = await adapter.openStream("$events", {}, ac2.signal);
  const secondControl = receivedLinkControl;
  assert.equal(secondControl instanceof AbortController, true);
  assert.equal(secondControl.signal.aborted, false);
  await s2.return();
  assert.equal(iteratorReturnCalls, 2);
  assert.equal(secondControl.signal.aborted, true);
  assert.equal(onCloseCalls, 2);

  // Desktop capability helpers return true
  assert.equal(await adapter.call("session/canOpenWorkspacePath", { path: "/tmp" }), true);
  assert.equal(await adapter.call("desktopFiles/canOpen", { path: "/tmp" }), true);

  adapter.dispose();
});

test("webServer HTTP endpoints expose status, peers, and pair with connection guard and WeakMap dedup", async () => {
  const routes = new Map();
  let registerCount = 0;
  const webServer = {
    register(route) {
      registerCount += 1;
      routes.set(route.path, route.handler);
      return () => routes.delete(route.path);
    }
  };
  let rejectCode = undefined;
  const connection = {
    requestRejection() {
      return rejectCode;
    }
  };
  const runtime = {
    async getStatusPayload() {
      return {
        ok: true,
        ipcConnected: true,
        host: { deviceId: "h1", fingerprint: "1A2B 3C4D 5E6F", protocol: "mlnk-v1" },
        relays: ["https://relay.example.com/mlnk"],
        directIpv4: "0.0.0.0:9443",
        directIpv6: "[::]:9443",
        connectedSessions: 1,
        activeSessions: [
          {
            clientDeviceId: "p1",
            clientName: "Phone",
            route: "direct_ipv6",
            remoteAddr: "[::1]:54321",
            connectedAt: 1700000000000,
            deflateEnabled: true,
            txWireBytes: 1200,
            rxWireBytes: 340
          }
        ],
        activeStreams: 2,
        attention: { revision: 0 },
        phoneBridge: null
      };
    },
    ipcClient: {
      async listPeers() {
        return [{ deviceId: "p1", name: "Phone", fingerprint: "AAAA BBBB CCCC" }];
      },
      async createPairing() {
        return { ticket: { token: "tok1" }, uri: "mlnk://pair?token=tok1" };
      },
      async revokePeer(deviceId) {
        if (deviceId === "offline-dev") {
          const err = new Error("hostd offline");
          err.code = "DSH_BRIDGE_OFFLINE";
          throw err;
        }
        return deviceId === "p1";
      },
      async getAuditRecent(limit) {
        if (limit === 99) {
          const err = new Error("hostd offline");
          err.code = "DSH_BRIDGE_OFFLINE";
          throw err;
        }
        return [
          {
            tsMs: 1700000001000,
            event: "quic.punch.connected",
            clientDeviceId: "p1",
            clientName: "Phone",
            detail: `limit=${limit}`
          }
        ];
      },
      async setLockdown(enabled, reason) {
        if (reason === "offline-test") {
          const err = new Error("hostd offline");
          err.code = "DSH_BRIDGE_OFFLINE";
          throw err;
        }
        return { ok: true, lockdown: Boolean(enabled), reason: enabled ? reason : null };
      }
    }
  };

  const invoke = async (routePath, { method = "GET", headers = {}, peer = undefined, rawBody = undefined } = {}) => {
    const { EventEmitter } = await import("node:events");
    return new Promise((resolve) => {
      let status = 200;
      let body = "";
      const res = {
        headersSent: false,
        writeHead(code) {
          status = code;
          this.headersSent = true;
        },
        end(chunk) {
          body += chunk ? String(chunk) : "";
          resolve({ status, json: JSON.parse(body || "null") });
        }
      };
      const req = new EventEmitter();
      req.method = method;
      req.headers = headers;
      req.url = routePath;
      const pathname = routePath.split("?")[0];
      routes.get(pathname)(req, res, peer);
      if (rawBody !== undefined) {
        queueMicrotask(() => {
          req.emit("data", Buffer.from(rawBody, "utf8"));
          req.emit("end");
        });
      }
    });
  };

  const cleanups = [];
  const scope = { effect: (fn) => cleanups.push(fn()) };
  assert.equal(mountMuscleLinkRoutes(scope, webServer, connection, runtime), true);
  assert.equal(registerCount, 6);
  // Second mount on the same webServer deduplicates registrations
  assert.equal(mountMuscleLinkRoutes(scope, webServer, connection, runtime), true);
  assert.equal(registerCount, 6);

  const st = await invoke("/plugins/muscle-link/status");
  assert.equal(st.status, 200);
  assert.equal(st.json.ok, true);
  assert.equal(st.json.host.fingerprint, "1A2B 3C4D 5E6F");
  assert.deepEqual(st.json.relays, ["https://relay.example.com/mlnk"]);
  assert.equal(st.json.activeSessions.length, 1);
  assert.equal(st.json.activeSessions[0].route, "direct_ipv6");
  assert.equal(st.json.activeSessions[0].deflateEnabled, true);

  const peers = await invoke("/plugins/muscle-link/peers");
  assert.equal(peers.status, 200);
  assert.equal(peers.json.peers.length, 1);

  const badPairMethod = await invoke("/plugins/muscle-link/pair", { method: "GET" });
  assert.equal(badPairMethod.status, 405);

  const pair = await invoke("/plugins/muscle-link/pair", { method: "POST" });
  assert.equal(pair.status, 200);
  assert.equal(pair.json.uri, "mlnk://pair?token=tok1");

  // Revoke route validations & execution
  const badRevokeMethod = await invoke("/plugins/muscle-link/revoke", { method: "GET" });
  assert.equal(badRevokeMethod.status, 405);

  const badRevokeJson = await invoke("/plugins/muscle-link/revoke", { method: "POST", rawBody: "{oops" });
  assert.equal(badRevokeJson.status, 400);

  const emptyDeviceId = await invoke("/plugins/muscle-link/revoke", {
    method: "POST",
    rawBody: JSON.stringify({ deviceId: "   " })
  });
  assert.equal(emptyDeviceId.status, 400);

  const tooBigRevoke = await invoke("/plugins/muscle-link/revoke", {
    method: "POST",
    rawBody: JSON.stringify({ deviceId: "x".repeat(9000) })
  });
  assert.equal(tooBigRevoke.status, 413);

  const revokedOk = await invoke("/plugins/muscle-link/revoke", {
    method: "POST",
    rawBody: JSON.stringify({ deviceId: "p1" })
  });
  assert.equal(revokedOk.status, 200);
  assert.equal(revokedOk.json.ok, true);
  assert.equal(revokedOk.json.revoked, true);
  assert.equal(revokedOk.json.deviceId, "p1");

  const revokedOffline = await invoke("/plugins/muscle-link/revoke", {
    method: "POST",
    rawBody: JSON.stringify({ deviceId: "offline-dev" })
  });
  assert.equal(revokedOffline.status, 503);

  // Audit route validations & clamping
  const badAuditMethod = await invoke("/plugins/muscle-link/audit", { method: "POST" });
  assert.equal(badAuditMethod.status, 405);

  const auditDefault = await invoke("/plugins/muscle-link/audit");
  assert.equal(auditDefault.status, 200);
  assert.equal(auditDefault.json.ok, true);
  assert.equal(auditDefault.json.entries.length, 1);
  assert.equal(auditDefault.json.entries[0].detail, "limit=20");

  const auditClampedHigh = await invoke("/plugins/muscle-link/audit?limit=999");
  assert.equal(auditClampedHigh.status, 200);
  assert.equal(auditClampedHigh.json.entries[0].detail, "limit=100");

  const auditClampedLow = await invoke("/plugins/muscle-link/audit?limit=0");
  assert.equal(auditClampedLow.status, 200);
  assert.equal(auditClampedLow.json.entries[0].detail, "limit=1");

  const auditOffline = await invoke("/plugins/muscle-link/audit?limit=99");
  assert.equal(auditOffline.status, 503);

  // Lockdown route validations & execution
  const badLockMethod = await invoke("/plugins/muscle-link/lockdown", { method: "GET" });
  assert.equal(badLockMethod.status, 405);

  const badLockJson = await invoke("/plugins/muscle-link/lockdown", { method: "POST", rawBody: "{bad" });
  assert.equal(badLockJson.status, 400);

  const badLockType = await invoke("/plugins/muscle-link/lockdown", {
    method: "POST",
    rawBody: JSON.stringify({ enabled: "true" })
  });
  assert.equal(badLockType.status, 400);

  const tooBigLock = await invoke("/plugins/muscle-link/lockdown", {
    method: "POST",
    rawBody: JSON.stringify({ enabled: true, reason: "x".repeat(5000) })
  });
  assert.equal(tooBigLock.status, 413);

  const lockOk = await invoke("/plugins/muscle-link/lockdown", {
    method: "POST",
    rawBody: JSON.stringify({ enabled: true, reason: "panic" })
  });
  assert.equal(lockOk.status, 200);
  assert.equal(lockOk.json.ok, true);
  assert.equal(lockOk.json.lockdown, true);
  assert.equal(lockOk.json.reason, "panic");

  const unlockOk = await invoke("/plugins/muscle-link/lockdown", {
    method: "POST",
    rawBody: JSON.stringify({ enabled: false })
  });
  assert.equal(unlockOk.status, 200);
  assert.equal(unlockOk.json.lockdown, false);
  assert.equal(unlockOk.json.reason, null);

  const lockOffline = await invoke("/plugins/muscle-link/lockdown", {
    method: "POST",
    rawBody: JSON.stringify({ enabled: true, reason: "offline-test" })
  });
  assert.equal(lockOffline.status, 503);

  const crossOrigin = await invoke("/plugins/muscle-link/status", {
    headers: { origin: "https://evil.example.com" }
  });
  assert.equal(crossOrigin.status, 403);

  rejectCode = 401;
  const unauth = await invoke("/plugins/muscle-link/status");
  assert.equal(unauth.status, 401);

  // Clean up both owners removes routes
  cleanups.forEach((fn) => fn?.());
  assert.equal(routes.size, 0);
});

test("gatewayAdapter setServices binds late-injected typertGateway and index apply handles ctx.inject", async () => {
  const injectCallbacks = new Map();
  const cleanups = [];
  const ctx = {
    get(name) {
      if (name === "commands") return { register: () => () => {} };
      return null;
    },
    inject(deps, cb) {
      injectCallbacks.set(deps.join(","), cb);
    },
    effect(fn) {
      cleanups.push(fn());
    }
  };

  applyMuscleLink(ctx, {
    hostdSocketPath: "/tmp/nonexistent-mlnk-test.sock",
    enablePhoneServer: false,
    enableAttentionWatcher: false
  });
  assert.equal(injectCallbacks.has("typertGateway"), true);
  assert.equal(injectCallbacks.has("connection"), true);

  let calledWith = null;
  const fakeGw = {
    async dispatchRpc(endpoint, req) {
      calledWith = { endpoint, req };
      return { ok: true, value: { ok: true } };
    }
  };
  injectCallbacks.get("typertGateway")({ get: (n) => (n === "typertGateway" ? fakeGw : null) });

  // Direct test on setServices
  const adapter = createGatewayAdapter({ get: () => null });
  assert.equal(adapter.hasRpc(), false);
  adapter.setServices({ typertGateway: fakeGw });
  assert.equal(adapter.hasRpc(), true);
  const res = await adapter.call("workspace/list", {});
  assert.deepEqual(res, { ok: true });
  assert.equal(calledWith.endpoint, "workspace/list");
  adapter.dispose();
  cleanups.forEach((fn) => fn?.());
});

test("client.js loads under mocked __ModuleLoader__ and registers sidebar.footer.action cleanly", async () => {
  const vm = await import("node:vm");
  const clientCode = await fs.readFile(new URL("../client.js", import.meta.url), "utf8");
  let loadedModule = null;
  const registeredSlots = [];
  let slotDisposed = false;
  const appendedStyles = new Map();

  const fakeDoc = {
    visibilityState: "visible",
    head: {
      appendChild(el) {
        appendedStyles.set(el.id, el);
      }
    },
    getElementById(id) {
      return appendedStyles.get(id) ?? null;
    },
    createElement(tag) {
      return {
        tagName: tag.toUpperCase(),
        id: "",
        textContent: "",
        remove() {
          appendedStyles.delete(this.id);
        }
      };
    },
    addEventListener() {},
    removeEventListener() {}
  };

  const sandbox = {
    window: {
      __ModuleLoader__: {
        load(spec) {
          loadedModule = spec;
        }
      },
      addEventListener() {},
      removeEventListener() {}
    },
    document: fakeDoc,
    fetch: async () => ({ ok: true, json: async () => ({ ok: true, ipcConnected: false }) }),
    setInterval: () => 1,
    clearInterval: () => {},
    setTimeout,
    clearTimeout,
    console
  };
  vm.runInNewContext(clientCode, sandbox, { filename: "client.js" });

  assert.ok(loadedModule);
  assert.equal(loadedModule.id, "dsh-muscle-link-bslab");

  const fakeReact = {
    Fragment: Symbol("Fragment"),
    createElement: (type, props, ...children) => ({ type, props, children }),
    useState: (init) => [typeof init === "function" ? init() : init, () => {}],
    useRef: (init) => ({ current: init }),
    useEffect: () => {},
    useCallback: (fn) => fn
  };
  const exportsObj = loadedModule.factory((id) => {
    if (id === "react") return fakeReact;
    throw new Error(`unexpected require: ${id}`);
  });
  assert.equal(exportsObj.name, "dsh-muscle-link-bslab");
  assert.deepEqual(Array.from(exportsObj.inject), ["slots"]);
  assert.equal(exportsObj.dotStateFromStatus({ ipcConnected: false }), "offline");
  assert.equal(exportsObj.dotStateFromStatus({ ipcConnected: true, lockdown: true, connectedSessions: 2 }), "lockdown");
  assert.equal(exportsObj.dotStateFromStatus({ ipcConnected: true, lockdown: false, connectedSessions: 0 }), "ready");
  assert.equal(exportsObj.dotStateFromStatus({ ipcConnected: true, lockdown: false, connectedSessions: 2 }), "connected");
  assert.equal(exportsObj.routeMeta("direct_quic_ipv6").label, "QUIC IPv6 穿墙");
  assert.equal(exportsObj.routeMeta("direct_quic_lan").label, "QUIC 局域网");
  assert.equal(exportsObj.routeMeta("direct_ipv6").label, "IPv6 直连");
  assert.equal(exportsObj.routeMeta("direct_lan").label, "局域网直连");
  assert.equal(exportsObj.routeMeta("relay_mlnk").label, "纯二进制中转");
  assert.equal(exportsObj.auditEventLabel("quic.punch.connected"), "QUIC 穿墙成功");
  assert.equal(exportsObj.auditEventLabel("blob.denied_sensitive"), "拦截敏感目录");
  assert.equal(exportsObj.auditEventLabel("lockdown.enabled"), "开启熔断");
  assert.equal(exportsObj.auditEventLabel("lockdown.disabled"), "解除熔断");
  assert.equal(
    exportsObj.RELEASE_DOWNLOAD_URL,
    "https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest"
  );
  assert.equal(exportsObj.detectHostOs({ platform: "MacIntel" }), "macos");
  assert.equal(exportsObj.detectHostOs({ platform: "Win32" }), "windows");
  assert.equal(exportsObj.detectHostOs({ userAgent: "Mozilla/5.0 (X11; Linux x86_64)" }), "linux");
  assert.equal(exportsObj.detectHostOs({ userAgent: "Mozilla/5.0 (Linux; Android 14)" }), "macos");
  assert.equal(exportsObj.onboardingCommandForOs("macos").lanCommand, "./dsh-hostd --direct-scope lan-only");
  assert.equal(exportsObj.onboardingCommandForOs("linux").lanCommand, "./dsh-hostd --direct-scope lan-only");
  assert.equal(
    exportsObj.onboardingCommandForOs("windows").lanCommand,
    ".\\dsh-hostd.exe --direct-scope lan-only"
  );
  assert.ok(
    exportsObj.onboardingCommandForOs("macos").relayCommand.includes("--relay-url https://relay.example.com/mlnk")
  );
  assert.equal(typeof exportsObj.encodeQrMatrix, "function");
  assert.equal(typeof exportsObj.renderQrSvg, "function");

  // Verify QR encoder matrix & SVG output for short, medium (~220), and long (~380) URIs
  const shortUri = "dshmuscle://pair?host=h1";
  const mediumUri =
    "dshmuscle://pair?v=2&hostId=7d3e9f10-1234-5678-9abc-def012345678&fp=1A2B%203C4D%205E6F&token=eyJhbGciOiJFZDI1NTE5In0.abcdef0123456789&relay=https%3A%2F%2Frelay.example.com%2Fmlnk&direct=192.0.2.25%3A9443&name=MacBook";
  const longUri =
    mediumUri +
    "&direct6=%5B240e%3A3b2%3A1234%3A5678%3A%3A1%5D%3A9443&backup=https%3A%2F%2Fbackup-relay.example.com%2Fmlnk&pubkey=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA%3D&extra=0123456789abcdefghijklmnopqrstuvwxyz";
  assert.ok(mediumUri.length >= 200 && mediumUri.length <= 250, `medium len=${mediumUri.length}`);
  assert.ok(longUri.length >= 350 && longUri.length <= 420, `long len=${longUri.length}`);

  for (const uri of [shortUri, mediumUri, longUri]) {
    const m = exportsObj.encodeQrMatrix(uri);
    assert.ok(Array.isArray(m) && m.length >= 21 && m.length <= 73);
    assert.equal(m.length % 4, 1);
    for (const row of m) assert.equal(row.length, m.length);
    // Finder pattern top-left dark border sanity
    assert.equal(m[0][0], true);
    assert.equal(m[0][6], true);
    assert.equal(m[1][1], false);
    assert.equal(m[3][3], true);
    assert.equal(m[7][0], false); // separator
    const svg = exportsObj.renderQrSvg(uri, 188);
    assert.ok(svg.startsWith('<svg xmlns="http://www.w3.org/2000/svg" width="188" height="188"'));
    assert.ok(svg.includes('shape-rendering="crispEdges"'));
    assert.ok(svg.includes(`viewBox="0 0 ${m.length + 8} ${m.length + 8}"`));
  }

  let disposeFn = null;
  const ctx = {
    slots: {
      inject(slotName, fn) {
        assert.equal(slotName, "sidebar.footer.action");
        return fn();
      },
      register(meta, component) {
        registeredSlots.push({ meta, component });
        return () => {
          slotDisposed = true;
        };
      }
    },
    effect(fn) {
      disposeFn = fn();
    }
  };
  exportsObj.apply(ctx);
  assert.equal(registeredSlots.length, 1);
  assert.equal(registeredSlots[0].meta.name, "sidebar.footer.action");
  assert.equal(registeredSlots[0].meta.id, "dsh-muscle-link-status");
  assert.equal(registeredSlots[0].meta.order, 0);
  assert.equal(appendedStyles.has("dsh-muscle-link-ui-style"), true);

  // Render smoke test (closed)
  const rendered = registeredSlots[0].component({ wide: true });
  assert.equal(rendered.type, "button");
  const compactRendered = registeredSlots[0].component({ wide: false });
  assert.equal(compactRendered.props["data-compact"], "1");

  // Helper to collect text and nodes from mocked React trees
  const walkTree = (node, visit) => {
    if (!node || typeof node !== "object") return;
    visit(node);
    if (Array.isArray(node.children)) {
      for (const ch of node.children) walkTree(ch, visit);
    }
  };
  const treeText = (node) => {
    const parts = [];
    const rec = (n) => {
      if (typeof n === "string" || typeof n === "number") parts.push(String(n));
      else if (n && typeof n === "object" && Array.isArray(n.children)) {
        for (const ch of n.children) rec(ch);
      }
    };
    rec(node);
    return parts.join(" ");
  };

  // Render offline modal -> shows onboarding card with OS tabs, download link, LAN cmd, recheck btn
  const renderWithStates = (stateOverrides) => {
    let idx = 0;
    const savedUseState = fakeReact.useState;
    fakeReact.useState = (init) => {
      const i = idx++;
      const val = i in stateOverrides ? stateOverrides[i] : typeof init === "function" ? init() : init;
      return [val, () => {}];
    };
    try {
      return registeredSlots[0].component({ wide: true });
    } finally {
      fakeReact.useState = savedUseState;
    }
  };

  const offlineTree = renderWithStates({
    0: true, // open
    1: { ok: true, ipcConnected: false } // status
  });
  let foundOnboard = false;
  let foundDownloadLink = null;
  walkTree(offlineTree, (n) => {
    if (n.props?.["data-testid"] === "dml-onboarding-card") foundOnboard = true;
    if (n.type === "a" && n.props?.href === exportsObj.RELEASE_DOWNLOAD_URL) foundDownloadLink = n;
  });
  assert.equal(foundOnboard, true);
  assert.ok(foundDownloadLink);
  assert.equal(foundDownloadLink.props.target, "_blank");
  assert.equal(foundDownloadLink.props.rel, "noopener noreferrer");
  const offlineText = treeText(offlineTree);
  assert.ok(offlineText.includes("macOS"));
  assert.ok(offlineText.includes("Windows"));
  assert.ok(offlineText.includes("Linux"));
  assert.ok(offlineText.includes("--direct-scope lan-only"));
  assert.ok(offlineText.includes("--relay-url https://relay.example.com/mlnk"));
  assert.ok(offlineText.includes("重新检测连接"));

  // Render online modal -> preserves QR/sessions/peers/lockdown/audit UI
  const onlineTree = renderWithStates({
    0: true,
    1: {
      ok: true,
      ipcConnected: true,
      lockdown: false,
      directScope: "lan-only",
      quicPunchEnabled: true,
      connectedSessions: 1,
      activeStreams: 2,
      host: { fingerprint: "1A2B 3C4D 5E6F" },
      relays: ["https://relay.example.com/mlnk"],
      activeSessions: [{ clientDeviceId: "p1", clientName: "Pixel", route: "direct_quic_ipv6", deflateEnabled: true }]
    },
    2: [{ deviceId: "p1", name: "Pixel", fingerprint: "AAAA BBBB" }],
    3: [{ tsMs: 1700000000000, event: "handshake.ok", clientName: "Pixel" }]
  });
  let foundOnboardOnline = false;
  walkTree(onlineTree, (n) => {
    if (n.props?.["data-testid"] === "dml-onboarding-card") foundOnboardOnline = true;
  });
  assert.equal(foundOnboardOnline, false);
  const onlineText = treeText(onlineTree);
  assert.ok(onlineText.includes("1A2B 3C4D 5E6F"));
  assert.ok(onlineText.includes("QUIC IPv6 穿墙"));
  assert.ok(onlineText.includes("DEFLATE"));
  assert.ok(onlineText.includes("一键全员熔断"));
  assert.ok(onlineText.includes("最近安全审计"));
  assert.ok(onlineText.includes("生成配对码"));

  // Package & cordis identifier alignment check
  const pkg = JSON.parse(await fs.readFile(new URL("../package.json", import.meta.url), "utf8"));
  const cordisYml = await fs.readFile(new URL("../cordis.patch.yml", import.meta.url), "utf8");
  assert.equal(pkg.name, "dsh-muscle-link-bslab");
  assert.equal(pkg.version, "2.6.2");
  assert.ok(pkg.files.includes("session-slimmer.mjs"));
  assert.equal(pkg.icon, "./assets/icon.svg");
  assert.equal(pkg.dsh?.icon, "./assets/icon.svg");
  assert.equal(pkg.license, "AGPL-3.0-only");
  assert.equal(pluginName, "dsh-muscle-link-bslab");
  assert.ok(cordisYml.includes('name: "dsh-muscle-link-bslab"'));
  await fs.access(new URL("../assets/icon.svg", import.meta.url));
  await fs.access(new URL("../LICENSE", import.meta.url));
  await fs.access(new URL("../README.en.md", import.meta.url));

  // Clean disposal
  disposeFn();
  assert.equal(slotDisposed, true);
  assert.equal(appendedStyles.has("dsh-muscle-link-ui-style"), false);
});

test("AttentionTracker tracks session/prompt and session/cancel with nested params.request.sessionId", () => {
  const tracker = createAttentionTracker();
  tracker.observeCall("session/prompt", { request: { sessionId: "sess-nested-1", workspaceId: "ws-1" } });
  let snap = tracker.getSnapshot();
  assert.equal(snap.digest.runningSessions, 1);

  tracker.observeCall("session/cancel", { request: { sessionId: "sess-nested-1" } });
  snap = tracker.getSnapshot();
  assert.equal(snap.digest.runningSessions, 0);

  // Empty token must resolve to found: false
  const emptyRes = tracker.resolveToken("");
  assert.equal(emptyRes.found, false);
  assert.equal(emptyRes.sessionId, null);

  // ackUnread with { itemIds } object removes matching itemId and clears digest
  tracker.recordEvent({ type: "turn_completed", sessionId: "s-ack", title: "Done" });
  const before = tracker.getSnapshot();
  assert.equal(before.items.length, 1);
  const afterEmpty = tracker.ackUnread({ itemIds: [] });
  assert.equal(afterEmpty.completedUnread, 1);
  const afterMatch = tracker.ackUnread({ itemIds: ["completed_unread:s-ack"] });
  assert.equal(afterMatch.completedUnread, 0);
  assert.equal(afterMatch.urgentKind, null);
  assert.equal(tracker.getSnapshot().items.length, 0);
  tracker.dispose();
});

test("ipc-client bounds uplink async queue and guards oversized gateway.result with PAYLOAD_TOO_LARGE", async () => {
  const q = createAsyncQueue(null, 512);
  for (let i = 0; i < 512; i++) assert.equal(q.push(i), true);
  assert.equal(q.push(512), false);
  q.close();

  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "mlnk-ipc-big-"));
  const sockPath = path.join(tmpDir, "hostd.sock");
  let capturedReply = null;
  let resolveReply;
  const replyPromise = new Promise((r) => {
    resolveReply = r;
  });

  const server = net.createServer((sock) => {
    let buf = "";
    sock.on("data", (chunk) => {
      buf += chunk.toString("utf8");
      while (buf.includes("\n")) {
        const idx = buf.indexOf("\n");
        const line = buf.slice(0, idx).trim();
        buf = buf.slice(idx + 1);
        if (!line) continue;
        const msg = JSON.parse(line);
        if (msg.type === "bridge.hello") {
          sock.write(`${JSON.stringify({ type: "bridge.welcome", deviceId: "d1", connectedSessions: 2 })}\n`);
          sock.write(`${JSON.stringify({ type: "gateway.call", id: "big-1", method: "huge/get", params: {} })}\n`);
        } else if (msg.type === "gateway.result") {
          capturedReply = msg;
          resolveReply(msg);
        }
      }
    });
  });
  await new Promise((resolve) => server.listen(sockPath, resolve));

  const client = createIpcClient({
    socketPath: sockPath,
    maxLineBytes: 512,
    gatewayAdapter: {
      async call() {
        return { blob: "A".repeat(2048) };
      }
    }
  });
  try {
    await client.waitUntilConnected(3000);
    assert.equal(client.getConnectedSessions(), 2);
    const reply = await replyPromise;
    assert.equal(reply.id, "big-1");
    assert.equal(reply.ok, false);
    assert.equal(reply.error.code, "PAYLOAD_TOO_LARGE");
    assert.equal(client.isConnected(), true);
  } finally {
    client.close();
    server.closeAllConnections?.();
    await new Promise((resolve) => server.close(resolve));
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});

test("phone-push-server tracks connectedSessions, unwraps PhoneAck errors, rejects in-flight on emergency-stop, and returns 413", async () => {
  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "mlnk-phone-"));
  const sockPath = path.join(tmpDir, "phone-bridge.sock");
  let sessions = 0;
  let mode = "hang";

  const mockIpc = {
    isConnected: () => true,
    getConnectedSessions: () => sessions,
    async sendPhoneCommand(payload) {
      if (payload.type === "emergency_stop") return { ok: true };
      if (mode === "ack_err") return { ok: false, error: { code: "DENIED", message: "blocked on phone" } };
      if (mode === "ack_ok_wrapped") {
        return { ok: true, data: { package: "com.example.demo", screenshotBase64: "/9j/4AAQSkZJRg==" } };
      }
      if (mode === "ack_ok_plain") {
        return { acked: true, note: "legacy" };
      }
      return new Promise(() => {});
    }
  };

  const reqUnix = (method, route, body) =>
    new Promise((resolve, reject) => {
      const data = body === undefined ? null : Buffer.from(typeof body === "string" ? body : JSON.stringify(body));
      const req = http.request(
        {
          socketPath: sockPath,
          path: route,
          method,
          headers: data ? { "content-type": "application/json", "content-length": data.length } : {}
        },
        (res) => {
          const chunks = [];
          res.on("data", (c) => chunks.push(c));
          res.on("end", () => resolve({ status: res.statusCode, body: JSON.parse(Buffer.concat(chunks).toString("utf8")) }));
        }
      );
      req.on("error", reject);
      if (data) req.write(data);
      req.end();
    });

  const srv = await startPhonePushServer({ ipcClient: mockIpc, socketPath: sockPath });
  try {
    // 0 sessions -> online: false
    const st0 = await reqUnix("GET", "/status");
    assert.equal(st0.body.online, false);
    assert.equal(st0.body.ready, false);
    assert.equal(st0.body.connectedSessions, 0);

    // 1 session -> online: true
    sessions = 1;
    const st1 = await reqUnix("GET", "/status");
    assert.equal(st1.body.online, true);
    assert.equal(st1.body.ready, true);

    // In-flight command aborted immediately by emergency-stop
    const cmdPromise = reqUnix("POST", "/command", { type: "act", payload: { action: "tap" } });
    await new Promise((r) => setTimeout(r, 30));
    const stPending = await reqUnix("GET", "/status");
    assert.equal(stPending.body.pending, 1);

    const stopRes = await reqUnix("POST", "/emergency-stop", { reason: "halt" });
    assert.equal(stopRes.body.ok, true);
    const cmdRes = await cmdPromise;
    assert.equal(cmdRes.body.ok, false);
    assert.equal(cmdRes.body.code, "EMERGENCY_STOP");

    // Resume and verify PhoneAck { ok: false, error } unwrapping
    await reqUnix("POST", "/resume");
    mode = "ack_err";
    const errAck = await reqUnix("POST", "/command", { type: "act", payload: {} });
    assert.equal(errAck.body.ok, false);
    assert.equal(errAck.body.code, "DENIED");
    assert.equal(errAck.body.error, "blocked on phone");

    // Verify { ok: true, data } unwraps symmetrically without double-wrapping
    mode = "ack_ok_wrapped";
    const okWrapped = await reqUnix("POST", "/command", { type: "observe", payload: { includeScreenshot: true } });
    assert.equal(okWrapped.body.ok, true);
    assert.equal(okWrapped.body.data.package, "com.example.demo");
    assert.equal(okWrapped.body.data.screenshotBase64, "/9j/4AAQSkZJRg==");
    assert.equal(okWrapped.body.data.ok, undefined);

    // Verify plain objects without { ok: true, data } still pass through intact
    mode = "ack_ok_plain";
    const okPlain = await reqUnix("POST", "/command", { type: "act", payload: {} });
    assert.equal(okPlain.body.ok, true);
    assert.deepEqual(okPlain.body.data, { acked: true, note: "legacy" });

    // Oversized body returns 413 JSON cleanly
    const huge = "x".repeat(8 * 1024 * 1024 + 64);
    const tooBig = await reqUnix("POST", "/command", huge);
    assert.equal(tooBig.status, 413);
    assert.equal(tooBig.body.code, "PAYLOAD_TOO_LARGE");
  } finally {
    await srv.close();
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});

test("createIpcClient supports Windows TCP loopback endpoint JSON with ipcToken auth", async () => {
  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "mlnk-tcp-ipc-"));
  const expectedToken = "a".repeat(64);
  const seenHellos = [];
  const statusChanges = [];
  const server = net.createServer((sock) => {
    let buf = "";
    sock.on("data", (chunk) => {
      buf += chunk.toString("utf8");
      let nl;
      while ((nl = buf.indexOf("\n")) !== -1) {
        const line = buf.slice(0, nl).trim();
        buf = buf.slice(nl + 1);
        if (!line) continue;
        const msg = JSON.parse(line);
        if (msg.type === "bridge.hello") {
          seenHellos.push(msg);
          if (msg.ipcToken !== expectedToken) {
            sock.destroy();
            return;
          }
          sock.write(
            `${JSON.stringify({
              type: "bridge.welcome",
              deviceId: "win-host-1",
              fingerprint: "ABCD 1234 5678",
              protocol: "mlnk-v1",
              connectedSessions: 0,
              relays: [],
              lockdown: false,
              directScope: "lan-only",
              quicPunchEnabled: true
            })}\n`
          );
        } else if (msg.type === "hostd.status") {
          sock.write(
            `${JSON.stringify({
              type: "hostd.status.result",
              id: msg.id,
              ok: true,
              connectedSessions: 1,
              lockdown: false,
              directScope: "all",
              quicPunchEnabled: false
            })}\n`
          );
        } else if (msg.type === "audit.recent") {
          sock.write(
            `${JSON.stringify({
              type: "audit.recent.result",
              id: msg.id,
              ok: true,
              entries: [{ tsMs: 1700000000000, event: "handshake.ok", clientName: "Phone" }]
            })}\n`
          );
        } else if (msg.type === "lockdown.set") {
          sock.write(
            `${JSON.stringify({
              type: "lockdown.result",
              id: msg.id,
              ok: true,
              lockdown: Boolean(msg.enabled),
              reason: msg.enabled ? msg.reason : null
            })}\n`
          );
        }
      }
    });
  });

  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const addr = server.address();
  const endpointFile = path.join(tmpDir, "ipc-endpoint.json");
  await fs.writeFile(
    endpointFile,
    JSON.stringify({ transport: "tcp", host: "127.0.0.1", port: addr.port, token: expectedToken, pid: process.pid })
  );

  const client = createIpcClient({
    socketPath: endpointFile,
    onStatusChange: (s) => statusChanges.push(s)
  });
  try {
    const info = await client.waitUntilConnected(3000);
    assert.equal(info.deviceId, "win-host-1");
    assert.equal(info.lockdown, false);
    assert.equal(info.directScope, "lan-only");
    assert.equal(info.quicPunchEnabled, true);
    assert.equal(seenHellos.length, 1);
    assert.equal(seenHellos[0].ipcToken, expectedToken);

    await client.getHostdStatus(3000);
    assert.equal(client.getHostInfo().directScope, "all");
    assert.equal(client.getHostInfo().quicPunchEnabled, false);

    const entries = await client.getAuditRecent(15, 3000);
    assert.equal(entries.length, 1);
    assert.equal(entries[0].event, "handshake.ok");

    const lockRes = await client.setLockdown(true, "drill", 3000);
    assert.deepEqual(lockRes, { ok: true, lockdown: true, reason: "drill" });
    assert.equal(client.getHostInfo().lockdown, true);
    assert.ok(statusChanges.some((s) => s.host?.lockdown === true));
  } finally {
    client.close();
    await new Promise((resolve) => server.close(resolve));
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});

test("gatewayAdapter converts legacy workspaceFiles flat path to location and resolves relative paths", async () => {
  const seen = [];
  const gw = {
    async dispatchRpc(endpoint, envelope) {
      seen.push({ endpoint, args: envelope.args });
      if (endpoint === "workspace/list") {
        return {
          ok: true,
          value: [{ id: "ws-1", path: "/Users/demo/project", sessionIds: ["sess-1"] }]
        };
      }
      if (endpoint === "workspaceFiles/readBytes") {
        assert.ok(envelope.args.location && !("path" in envelope.args));
        return { ok: true, value: { data: new Uint8Array([1, 2, 3]), eof: true, bytes: 3, offset: 0 } };
      }
      if (endpoint === "workspaceFiles/list") {
        assert.ok(envelope.args.location && !("path" in envelope.args));
        return { ok: true, value: { path: "", entries: [], truncated: false } };
      }
      return { ok: true, value: {} };
    }
  };
  const adapter = createGatewayAdapter({ typertGateway: gw });

  // 1) Absolute path from legacy client (e.g. v2.6.8 clicking APK link)
  const chunk = await adapter.call("workspaceFiles/readBytes", {
    workspaceFileScopeId: "sess-1",
    path: "/Users/demo/v2.6.9.apk",
    options: { range: { offset: 0, length: 65536 } }
  });
  assert.equal(chunk.data, Buffer.from([1, 2, 3]).toString("base64"));
  assert.deepEqual(seen[0].args.location, { path: "/Users/demo/v2.6.9.apk" });

  // 2) Relative "." from legacy client resolves against workspace root
  await adapter.call("workspaceFiles/list", { workspaceFileScopeId: "sess-1", path: "." });
  const listCall = seen.find((c) => c.endpoint === "workspaceFiles/list");
  assert.deepEqual(listCall.args.location, { path: "/Users/demo/project" });

  // 3) Relative child path resolves against cached workspace root (no second workspace/list)
  const beforeWsCalls = seen.filter((c) => c.endpoint === "workspace/list").length;
  await adapter.call("workspaceFiles/read", {
    workspaceFileScopeId: "sess-1",
    path: "docs/readme.md",
    range: { offset: 1, limit: 100 }
  });
  const readCall = seen.find((c) => c.endpoint === "workspaceFiles/read");
  assert.deepEqual(readCall.args.location, { path: "/Users/demo/project/docs/readme.md" });
  assert.equal(seen.filter((c) => c.endpoint === "workspace/list").length, beforeWsCalls);

  // 4) Relative path with options.baseFile stays relative
  await adapter.call("workspaceFiles/readBytes", {
    workspaceFileScopeId: "sess-1",
    path: "img.png",
    options: { baseFile: "/Users/demo/project/README.md" }
  });
  const baseCall = seen[seen.length - 1];
  assert.deepEqual(baseCall.args.location, { path: "img.png" });
});

test("gatewayAdapter falls back to legacy workspaceFiles flat path when older DSH rejects location", async () => {
  const seen = [];
  const gw = {
    async dispatchRpc(endpoint, envelope) {
      seen.push({ endpoint, args: envelope.args });
      if ("location" in envelope.args) {
        return {
          ok: false,
          error: {
            code: "INVALID_ARGS",
            message: 'typert gateway: workspaceFiles/readBytes: args fields do not match the descriptor: missing "path"; unexpected "location"'
          }
        };
      }
      return { ok: true, value: { data: new Uint8Array([9, 8]), eof: true, bytes: 2, offset: 0 } };
    }
  };
  const adapter = createGatewayAdapter({ typertGateway: gw });
  const r1 = await adapter.call("workspaceFiles/readBytes", {
    workspaceFileScopeId: "sess-old",
    location: { path: "/tmp/a.bin" },
    options: { range: { offset: 0, length: 64 } }
  });
  assert.equal(r1.data, Buffer.from([9, 8]).toString("base64"));
  assert.equal(seen.length, 2);
  assert.equal(seen[1].args.path, "/tmp/a.bin");
  assert.equal("location" in seen[1].args, false);

  // Subsequent call uses cached legacy dialect directly (1 call, not 2)
  await adapter.call("workspaceFiles/readBytes", {
    workspaceFileScopeId: "sess-old",
    location: { path: "/tmp/b.bin" }
  });
  assert.equal(seen.length, 3);
  assert.equal(seen[2].args.path, "/tmp/b.bin");
});
