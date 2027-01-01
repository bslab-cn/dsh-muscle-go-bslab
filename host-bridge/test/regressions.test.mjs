import assert from "node:assert/strict";
import { EventEmitter } from "node:events";
import fs from "node:fs/promises";
import net from "node:net";
import os from "node:os";
import path from "node:path";
import { test } from "node:test";

import { createAttentionTracker } from "../attention-tracker.mjs";
import { createGatewayAdapter, hydrateRpcValue, listHostDirectory } from "../gateway-adapter.mjs";
import { buildHostdArgs, createHostdLauncher, probeIpcAlive } from "../hostd-launcher.mjs";
import {
  apply as applyMuscleLink,
  checkDshConnectionRejection,
  createMuscleLinkRuntime,
  guardDshRouteHandler,
  isAllowedOrigin,
  mountMuscleLinkRoutes
} from "../index.js";
import { createIpcClient, normalizePairingUri, sanitizeJsonValue } from "../ipc-client.mjs";

function makeTcpEndpointServer(handler) {
  return new Promise((resolve, reject) => {
    const server = net.createServer(handler);
    server.once("error", reject);
    server.listen(0, "127.0.0.1", () => resolve(server));
  });
}

test("H1: terminal/environment does not inject maxBufferedBytes into request args and fills default on response", async () => {
  let receivedArgs = null;
  const adapter = createGatewayAdapter({
    get(name) {
      if (name !== "typertGateway") return null;
      return {
        async dispatchRpc(endpoint, req) {
          if (endpoint === "terminal/environment") {
            receivedArgs = { ...req.args };
            // Simulate DSH 0.4.0 assertExactArguments rejecting unexpected keys
            if ("maxBufferedBytes" in req.args) {
              return {
                ok: false,
                error: { code: "gateway/arguments-invalid", message: 'unexpected "maxBufferedBytes"' }
              };
            }
            return { ok: true, value: { shell: "powershell.exe" } };
          }
          return { ok: false, error: { code: "gateway/invocation-unavailable", message: "no active Remote method" } };
        }
      };
    }
  });

  const env = await adapter.call("terminal/environment", { agentId: "a1" });
  assert.deepEqual(receivedArgs, { agentId: "a1" });
  assert.equal("maxBufferedBytes" in receivedArgs, false);
  assert.equal(env.shell, "powershell.exe");
  assert.equal(env.maxBufferedBytes, 256 * 1024);
  adapter.dispose();
});

test("H2: background attention watcher opens $events with interactions:'none' observer peer so approvals never deadlock", async () => {
  const peerConfigs = [];
  const streamPeers = [];
  const gw = {
    async openWireStream(endpoint, _req, _uplink, peer, _signal, _linkControl) {
      streamPeers.push({ endpoint, peer });
      return (async function* () {})();
    }
  };
  const ctx = {
    get(name) {
      if (name === "typertGateway") return gw;
      if (name === "connection") {
        return {
          createPeer(cfg) {
            peerConfigs.push(cfg);
            const ac = new AbortController();
            return { id: `peer-${peerConfigs.length}`, ...cfg, signal: ac.signal, dispose: () => ac.abort() };
          }
        };
      }
      return null;
    }
  };

  const tracker = createAttentionTracker();
  const adapter = createGatewayAdapter(ctx, { attentionTracker: tracker });
  tracker.startWatching(adapter, { baseBackoffMs: 50, maxBackoffMs: 100 });
  await new Promise((r) => setTimeout(r, 80));
  tracker.stopWatching();

  assert.ok(streamPeers.length >= 1);
  assert.equal(streamPeers[0].endpoint, "$events");
  assert.equal(streamPeers[0].peer.interactions, "none");

  // Client-initiated $events still uses owner peer with interactions: "answer"
  const clientStream = await adapter.openStream("$events", {}, new AbortController().signal);
  for await (const _f of clientStream) {}
  assert.equal(streamPeers[streamPeers.length - 1].peer.interactions, "answer");

  tracker.dispose();
  adapter.dispose();
});

test("H3: AttentionTracker parses DSH 0.4.0 waterfall/emit/cancel $events and session/follow turn frames", () => {
  const tracker = createAttentionTracker();

  // DSH 0.4.0 waterfall approval & cancel
  tracker.observeStreamFrame("$events", {
    type: "waterfall",
    event: "approval/request",
    eventId: "ev-1",
    agentId: "sess-1",
    request: { toolName: "run_command", summary: "Run ls" }
  });
  let snap = tracker.getSnapshot();
  assert.equal(snap.digest.pendingApprovals, 1);
  assert.equal(snap.items[0].sessionId, "sess-1");

  tracker.observeStreamFrame("$events", { type: "cancel", eventId: "ev-1" });
  snap = tracker.getSnapshot();
  assert.equal(snap.digest.pendingApprovals, 0);

  // DSH 0.4.0 emit api-session/status & error
  tracker.observeStreamFrame("$events", {
    type: "emit",
    event: "api-session/status",
    args: ["sess-2", "running"]
  });
  assert.equal(tracker.getSnapshot().digest.runningSessions, 1);

  tracker.observeStreamFrame("$events", {
    type: "emit",
    event: "api-session/status",
    args: ["sess-2", "idle"]
  });
  snap = tracker.getSnapshot();
  assert.equal(snap.digest.runningSessions, 0);
  assert.equal(snap.digest.completedUnread, 1);

  // DSH 0.4.0 session/follow turn/start -> turn/end using contextSessionId
  tracker.observeStreamFrame("session/follow", { type: "event", event: { type: "turn/start" } }, "sess-3");
  assert.equal(tracker.getSnapshot().digest.runningSessions, 1);
  tracker.observeStreamFrame("session/follow", { type: "event", event: { type: "turn/end", data: { reason: "error", message: "boom" } } }, "sess-3");
  snap = tracker.getSnapshot();
  assert.equal(snap.digest.runningSessions, 0);
  assert.equal(snap.digest.urgentKind, "turn_failed");
  tracker.dispose();
});

test("H4 + M9 + M10: ipc-client rejects sendRpc before bridge.welcome, enforces handshake timeout, and aborts in-flight calls on disconnect", async () => {
  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "mlnk-ipc-reg-"));
  const epPath = path.join(tmpDir, "ipc-endpoint.json");
  let connCount = 0;
  let firstMsgType = null;
  let callAborted = false;

  const server = await makeTcpEndpointServer((sock) => {
    connCount += 1;
    const idx = connCount;
    let buf = "";
    sock.on("data", (chunk) => {
      buf += chunk.toString("utf8");
      let nl;
      while ((nl = buf.indexOf("\n")) !== -1) {
        const line = buf.slice(0, nl).trim();
        buf = buf.slice(nl + 1);
        if (!line) continue;
        const msg = JSON.parse(line);
        if (idx === 1 && !firstMsgType) {
          firstMsgType = msg.type;
          // Hold connection without sending bridge.welcome to trigger handshake timeout
          return;
        }
        if (idx === 2 && msg.type === "bridge.hello") {
          sock.write(`${JSON.stringify({ type: "bridge.welcome", deviceId: "h-2", connectedSessions: 3 })}\n`);
          sock.write(`${JSON.stringify({ type: "gateway.call", id: "slow-1", method: "slow/op", params: {} })}\n`);
          setTimeout(() => sock.destroy(), 80);
        }
      }
    });
  });

  const addr = server.address();
  await fs.writeFile(epPath, JSON.stringify({ host: "127.0.0.1", port: addr.port, token: "tok-123" }));

  const client = createIpcClient({
    socketPath: epPath,
    handshakeTimeoutMs: 120,
    baseReconnectMs: 40,
    maxReconnectMs: 80,
    gatewayAdapter: {
      call(_method, _params, signal) {
        return new Promise((_resolve, reject) => {
          signal?.addEventListener("abort", () => {
            callAborted = true;
            reject(new Error("aborted"));
          });
        });
      }
    }
  });

  try {
    // Immediate RPC before welcome must reject with DSH_BRIDGE_OFFLINE instead of racing bridge.hello
    await assert.rejects(() => client.listPeers(500), (err) => err?.code === "DSH_BRIDGE_OFFLINE");

    // Wait for conn 1 handshake timeout -> reconnect as conn 2 -> welcome -> slow RPC aborted on disconnect
    for (let i = 0; i < 40 && !callAborted; i++) {
      await new Promise((r) => setTimeout(r, 40));
    }
    assert.equal(firstMsgType, "bridge.hello");
    assert.ok(connCount >= 2);
    assert.equal(callAborted, true);
    // After disconnect, hostInfo.connectedSessions must also reset to 0
    assert.equal(client.getHostInfo()?.connectedSessions ?? 0, 0);
  } finally {
    client.close();
    server.closeAllConnections?.();
    await new Promise((r) => server.close(r));
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});

test("M5 + M12 + M13 + L15: hydrateRpcValue top-level bytes, precise method-not-found, Windows path check, and __proto__ preservation", async () => {
  // M5: top-level Uint8Array attachment when value is null
  const hydrated = hydrateRpcValue(null, [{ path: [], bytes: new Uint8Array([0xde, 0xad, 0xbe, 0xef]) }]);
  assert.equal(hydrated, Buffer.from([0xde, 0xad, 0xbe, 0xef]).toString("base64"));

  // M12: session/not-found must NOT fall back to session/page; gateway/invocation-unavailable MUST fall back
  const calls = [];
  const adapter = createGatewayAdapter({
    get(name) {
      if (name !== "typertGateway") return null;
      return {
        async dispatchRpc(endpoint) {
          calls.push(endpoint);
          if (endpoint === "session/events") {
            return { ok: false, error: { code: "session/not-found", message: "session not found" } };
          }
          if (endpoint === "session/page") {
            return { ok: false, error: { code: "gateway/invocation-unavailable", message: "no active Remote method exports this endpoint" } };
          }
          return { ok: true, value: { ok: true } };
        }
      };
    }
  });
  await assert.rejects(() => adapter.call("session/events", { sessionId: "missing" }), (e) => e?.code === "session/not-found");
  assert.deepEqual(calls, ["session/events"]);

  calls.length = 0;
  await assert.rejects(() => adapter.call("session/page", { sessionId: "missing" }), (e) => e?.code === "session/not-found");
  assert.deepEqual(calls, ["session/page", "session/events"]);
  adapter.dispose();

  // M13: on Windows, drive-less /foo must be rejected
  if (process.platform === "win32") {
    await assert.rejects(() => listHostDirectory("/foo"), (e) => e?.code === "directory-picker/unreadable");
  }

  // L15: sanitizeJsonValue preserves own "__proto__" key without mutating prototype
  const objWithProto = JSON.parse('{"__proto__":{"a":1},"ok":true}');
  const sanitized = sanitizeJsonValue(objWithProto);
  assert.equal(Object.prototype.hasOwnProperty.call(sanitized, "__proto__"), true);
  assert.deepEqual(sanitized["__proto__"], { a: 1 });
});

test("M6 + M7 + M8: HTTP route owner check, same-host Origin, admit throw safety, and webServer re-mount", async () => {
  // M6: reject non-owner peer & catch admit exceptions
  assert.equal(
    checkDshConnectionRejection({ admit: () => ({ peer: { principal: { kind: "guest" } } }) }, {}),
    403
  );
  assert.equal(
    checkDshConnectionRejection({ admit: () => { throw new Error("boom"); } }, {}),
    503
  );

  // M7: allow same-host Origin (LAN / trustedHosts) while blocking evil cross-origin
  assert.equal(
    isAllowedOrigin({ headers: { host: "192.168.100.2:8787", origin: "http://192.168.100.2:8787" } }),
    true
  );
  assert.equal(
    isAllowedOrigin({ headers: { host: "192.168.100.2:8787", origin: "https://evil.example.com" } }),
    false
  );

  // guardDshRouteHandler rejects pre-admitted non-owner peer with 403
  let statusCode = 0;
  const res = {
    headersSent: false,
    writeHead(code) { statusCode = code; this.headersSent = true; },
    end() {}
  };
  const guarded = guardDshRouteHandler({}, () => {});
  guarded({ headers: {} }, res, { principal: { kind: "viewer" }, signal: new AbortController().signal });
  assert.equal(statusCode, 403);

  // M8: apply mounts routes on a replacement webServer after first webServer restarts
  const injectCallbacks = [];
  const ctx = {
    get() { return null; },
    inject(deps, cb) { injectCallbacks.push({ deps, cb }); },
    effect() {}
  };
  applyMuscleLink(ctx, {
    hostdSocketPath: path.join(os.tmpdir(), "nonexistent-mlnk.json"),
    enablePhoneServer: false,
    enableAttentionWatcher: false
  });
  const wsCb = injectCallbacks.find((x) => x.deps.join(",") === "webServer,connection")?.cb;
  assert.ok(wsCb);

  const routes1 = [];
  const routes2 = [];
  const conn = { requestRejection: () => undefined };
  wsCb({ get: (n) => (n === "webServer" ? { register: (r) => { routes1.push(r.path); return () => {}; } } : conn) });
  wsCb({ get: (n) => (n === "webServer" ? { register: (r) => { routes2.push(r.path); return () => {}; } } : conn) });
  assert.equal(routes1.length, 6);
  assert.equal(routes2.length, 6);
});

test("hostd-launcher: builds args, reuses external daemon without spawning, and manages lifecycle on start/stop", async () => {
  const args = buildHostdArgs(
    {
      hostdDataDir: "/data/mlnk",
      hostdRelayUrl: "https://relay.example.com/mlnk",
      hostdDirectScope: "lan-only",
      hostdAllowRoots: ["/home/u"],
      hostdDeviceName: "MY-PC",
      hostdRescueTerminalEnabled: true
    },
    { homedir: "/home/u", hostname: "FALLBACK" }
  );
  assert.deepEqual(args, [
    "--data-dir", "/data/mlnk",
    "--relay-url", "https://relay.example.com/mlnk",
    "--direct-scope", "lan-only",
    "--allow-root", "/home/u",
    "--device-name", "MY-PC",
    "--rescue-terminal-enabled"
  ]);

  // Case 1: external daemon already alive -> must NOT spawn and stop() must NOT kill external
  let spawned = 0;
  const externalLauncher = createHostdLauncher({
    socketPath: "external.json",
    binaryPath: "/fake/dsh-hostd",
    probeAlive: async () => true,
    spawnImpl: () => {
      spawned += 1;
      throw new Error("should not spawn");
    }
  });
  await externalLauncher.start();
  assert.equal(spawned, 0);
  assert.equal(externalLauncher.getState().mode, "external");
  await externalLauncher.stop();

  // Case 2: managed daemon spawns, triggers onReady, kills on stop(), and cleans stale endpoint file
  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "mlnk-launch-"));
  const epPath = path.join(tmpDir, "ipc-endpoint.json");
  let readyCalls = 0;
  let killedSignals = [];
  let fakeAlive = false;

  const managedLauncher = createHostdLauncher({
    socketPath: epPath,
    binaryPath: "/fake/dsh-hostd",
    args: ["--direct-scope", "lan-only"],
    readyTimeoutMs: 1000,
    stopTimeoutMs: 500,
    probeAlive: async () => fakeAlive,
    onReady: () => { readyCalls += 1; },
    spawnImpl: (_bin, _args) => {
      const proc = new EventEmitter();
      proc.pid = 42424;
      proc.exitCode = null;
      proc.killed = false;
      proc.stderr = new EventEmitter();
      proc.kill = (sig) => {
        killedSignals.push(sig);
        proc.killed = true;
        proc.exitCode = 0;
        queueMicrotask(() => proc.emit("exit", 0, sig));
      };
      setTimeout(async () => {
        await fs.writeFile(epPath, JSON.stringify({ host: "127.0.0.1", port: 9999, token: "t", pid: 42424 }));
        fakeAlive = true;
      }, 40);
      return proc;
    }
  });

  try {
    const started = await managedLauncher.start();
    assert.equal(started, true);
    assert.equal(managedLauncher.getState().mode, "managed");
    assert.equal(managedLauncher.getState().pid, 42424);
    assert.equal(readyCalls, 1);

    await managedLauncher.stop();
    assert.deepEqual(killedSignals, ["SIGTERM"]);
    // Endpoint file owned by pid 42424 should be cleaned up
    await assert.rejects(() => fs.access(epPath));
  } finally {
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});

test("probeIpcAlive accurately detects live vs dead TCP JSON endpoint", async () => {
  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "mlnk-probe-"));
  const epPath = path.join(tmpDir, "ipc-endpoint.json");
  const server = await makeTcpEndpointServer((sock) => sock.end());
  const { port } = server.address();
  await fs.writeFile(epPath, JSON.stringify({ host: "127.0.0.1", port, token: "x" }));
  try {
    assert.equal(await probeIpcAlive(epPath, 500), true);
    await new Promise((r) => server.close(r));
    assert.equal(await probeIpcAlive(epPath, 300), false);
  } finally {
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});

test("client.js regressions: offline label consistency, lockdown disables pairing, oversized QR fallback, and enroll command", async () => {
  const vm = await import("node:vm");
  const clientCode = await fs.readFile(new URL("../client.js", import.meta.url), "utf8");
  let loadedModule = null;
  const registeredSlots = [];
  const fakeDoc = {
    visibilityState: "visible",
    head: { appendChild() {} },
    getElementById() { return null; },
    createElement(tag) { return { tagName: tag.toUpperCase(), id: "", textContent: "", remove() {} }; },
    addEventListener() {},
    removeEventListener() {}
  };
  const sandbox = {
    window: {
      __ModuleLoader__: { load(spec) { loadedModule = spec; } },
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

  // M6: enrollCommand present for all OSes
  for (const osKey of ["windows", "macos", "linux"]) {
    assert.ok(exportsObj.onboardingCommandForOs(osKey).enrollCommand.includes("enroll --relay-url"));
  }

  exportsObj.apply({
    slots: {
      inject: (_n, fn) => fn(),
      register: (meta, component) => {
        registeredSlots.push({ meta, component });
        return () => {};
      }
    },
    effect: (fn) => fn()
  });

  const renderWithStates = (stateOverrides) => {
    let idx = 0;
    const saved = fakeReact.useState;
    fakeReact.useState = (init) => {
      const i = idx++;
      const val = i in stateOverrides ? stateOverrides[i] : typeof init === "function" ? init() : init;
      return [val, () => {}];
    };
    try {
      return registeredSlots[0].component({ wide: true });
    } finally {
      fakeReact.useState = saved;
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

  const findNodes = (node, pred, acc = []) => {
    if (!node || typeof node !== "object") return acc;
    if (pred(node)) acc.push(node);
    if (Array.isArray(node.children)) {
      for (const ch of node.children) findNodes(ch, pred, acc);
    }
    return acc;
  };

  // M1: offline with stale lockdown=true & connectedSessions=2 must NOT show lockdown/count badge
  const offlineBtn = renderWithStates({
    0: false,
    1: { ok: false, ipcConnected: false, lockdown: true, connectedSessions: 2 }
  });
  const btnText = treeText(offlineBtn);
  assert.equal(btnText.includes("已熔断"), false);
  assert.equal(btnText.includes("2"), false);
  assert.equal(btnText.includes("!"), false);
  assert.ok(offlineBtn.props.title.includes("守护进程离线"));

  // Compact icon button shows micro badge and route tooltip when connected
  const connectedBtn = renderWithStates({
    0: false,
    1: {
      ok: true,
      ipcConnected: true,
      lockdown: false,
      connectedSessions: 2,
      activeSessions: [{ route: "direct_quic_lan" }]
    }
  });
  assert.equal(treeText(connectedBtn).trim(), "2");
  assert.ok(connectedBtn.props.title.includes("已连接 2 台"));
  assert.ok(connectedBtn.props.title.includes("QUIC 局域网"));

  // findAccountTriggerRow locates .triggerRow next to [data-slot="settings.launcher"]
  const fakeTriggerRow = { hidden: false, hasAttribute: () => false };
  const fakeLauncher = { parentElement: fakeTriggerRow };
  const fakeSettingsSlot = {
    querySelector: (sel) => (sel === '[data-slot="settings.launcher"]' ? fakeLauncher : null)
  };
  const fakeFootArea = {
    querySelector: (sel) => (sel === '[data-slot="sidebar.settings"]' ? fakeSettingsSlot : null)
  };
  const fakeAnchor = {
    parentElement: fakeFootArea,
    ownerDocument: {
      querySelector: () => fakeSettingsSlot,
      defaultView: { getComputedStyle: () => ({ display: "flex", height: "44px" }) }
    }
  };
  assert.strictEqual(exportsObj.findAccountTriggerRow(fakeAnchor, fakeAnchor.ownerDocument), fakeTriggerRow);

  // M4: lockdown=true must disable "生成配对码" button
  const lockedTree = renderWithStates({
    0: true,
    1: { ok: true, ipcConnected: true, lockdown: true, connectedSessions: 0, host: { fingerprint: "FP" } }
  });
  const pairButtons = findNodes(lockedTree, (n) => n.type === "button" && treeText(n).includes("生成配对码"));
  assert.equal(pairButtons.length, 1);
  assert.equal(pairButtons[0].props.disabled, true);

  // M5: oversized URI (>458 bytes) must NOT render blank .dml-qr-card and must show fallback guidance
  const hugeUri = "dshmuscle://pair?data=" + "A".repeat(500);
  const bigQrTree = renderWithStates({
    0: true,
    1: { ok: true, ipcConnected: true, lockdown: false, connectedSessions: 0, host: { fingerprint: "FP" } },
    4: { uri: hugeUri } // pairInfo state index (0:open,1:status,2:peers,3:audit,4:pairInfo)
  });
  const qrCards = findNodes(bigQrTree, (n) => n.props?.className === "dml-qr-card");
  assert.equal(qrCards.length, 0);
  assert.ok(treeText(bigQrTree).includes("超出二维码容量"));
});

test("legacy /phone-bridge poll honors timeoutMs to prevent tight-loop spam and aborts immediately on dispose", async () => {
  const runtime = createMuscleLinkRuntime(
    { get: () => null },
    {
      hostdSocketPath: path.join(os.tmpdir(), "nonexistent-poll-test.json"),
      enablePhoneServer: false,
      enableAttentionWatcher: false
    }
  );
  try {
    const t0 = Date.now();
    const res = await runtime.handleLegacyPhoneBridgeCommand({
      rawInput: JSON.stringify({ action: "poll", timeoutMs: 120 })
    });
    const elapsed = Date.now() - t0;
    assert.equal(res.kind, "success");
    assert.equal(JSON.parse(res.text).transport, "mlnk-push");
    assert.ok(elapsed >= 90, `expected poll to wait ~120ms, got ${elapsed}ms`);

    // A long poll must wake up immediately when runtime.dispose() is called
    const t1 = Date.now();
    const pending = runtime.handleLegacyPhoneBridgeCommand({
      rawInput: JSON.stringify({ action: "poll", timeoutMs: 10_000 })
    });
    await new Promise((r) => setTimeout(r, 30));
    await runtime.dispose();
    const abortedRes = await pending;
    const abortElapsed = Date.now() - t1;
    assert.equal(abortedRes.kind, "success");
    assert.ok(abortElapsed < 1500, `expected dispose to interrupt poll quickly, got ${abortElapsed}ms`);
  } finally {
    await runtime.dispose();
  }
});

test("normalizePairingUri strips /mlnk subpath from server param for Android PairingUri compatibility", () => {
  const raw =
    "dshmuscle://pair?server=https%3A%2F%2F121.43.120.179%2Fmlnk&host=h1&fp=63BD+85DD+A908&direct=192.168.100.2%3A9443&token=tok1&proto=mlnk1&name=PC";
  const normalized = normalizePairingUri(raw);
  const params = new URLSearchParams(normalized.slice(normalized.indexOf("?") + 1));
  assert.equal(params.get("server"), "https://121.43.120.179");
  assert.equal(params.get("host"), "h1");
  assert.equal(params.get("fp"), "63BD 85DD A908");
  assert.equal(params.get("direct"), "192.168.100.2:9443");
  assert.equal(params.get("token"), "tok1");
  assert.equal(params.get("proto"), "mlnk1");
  assert.equal(params.get("name"), "PC");

  // Non-/mlnk paths or bare origins are preserved untouched
  const bare = "dshmuscle://pair?server=https%3A%2F%2Frelay.example.com&host=h1&token=t";
  assert.equal(normalizePairingUri(bare), bare);
});
