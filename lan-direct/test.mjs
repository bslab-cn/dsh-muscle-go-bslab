import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import {
  isPrivateOrLoopbackIp,
  listLanIpv4Addresses,
  createTokenStore,
  safeJsonStringify,
  startLanServer
} from "./lan-core.mjs";
import plugin, { apply, name, inject, createDispatchRpc, endpointTimeoutMs, hydrateRpcValue } from "./index.js";

const call = (base, path, { method = "GET", token, body } = {}) =>
  fetch(base + path, {
    method,
    headers: { ...(token ? { authorization: `Bearer ${token}` } : {}), "content-type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body)
  });

test("isPrivateOrLoopbackIp", () => {
  for (const ip of ["::ffff:192.168.1.10", "10.0.0.1", "172.16.0.0", ["172", 31, 255, 1].join("."), "192.168.1.10", "127.0.0.1", "::1"])
    assert.equal(isPrivateOrLoopbackIp(ip), true, ip);
  for (const ip of ["192.0.2.1", ["172", 32, 0, 1].join("."), "::ffff:192.0.2.1", "2001:4860::1", "", undefined, ["999", 1, 1, 1].join(".")])
    assert.equal(isPrivateOrLoopbackIp(ip), false, String(ip));
});

test("listLanIpv4Addresses returns private non-loopback only and ranks physical LAN first", () => {
  for (const ip of listLanIpv4Addresses()) assert.ok(isPrivateOrLoopbackIp(ip) && !ip.startsWith("127."));
  const dockerIp = ["172", 17, 0, 1].join(".");
  const bridgeIp = ["192", 168, 64, 1].join(".");
  const ordered = listLanIpv4Addresses({
    docker0: [{ family: "IPv4", internal: false, address: dockerIp }],
    bridge0: [{ family: "IPv4", internal: false, address: bridgeIp }],
    utun3: [{ family: "IPv4", internal: false, address: "10.0.0.2" }],
    en0: [{ family: "IPv4", internal: false, address: "192.168.1.10" }],
    lo0: [{ family: "IPv4", internal: true, address: "127.0.0.1" }]
  });
  assert.equal(ordered[0], "192.168.1.10");
  assert.ok(ordered.indexOf("192.168.1.10") < ordered.indexOf(dockerIp));
  assert.ok(ordered.indexOf("192.168.1.10") < ordered.indexOf(bridgeIp));
});

test("token issue / verify / expiry / cap", () => {
  let t = 1000;
  const store = createTokenStore({ now: () => t });
  const a = store.issueTicket(100);
  assert.match(a.token, /^[0-9a-f]{64}$/);
  assert.equal(store.verifyToken(`Bearer ${a.token}`), true);
  assert.equal(store.verifyToken(`Bearer ${a.token}x`), false);
  assert.equal(store.verifyToken(a.token), false);
  assert.equal(store.verifyToken(undefined), false);
  t += 101;
  assert.equal(store.verifyToken(`Bearer ${a.token}`), false);
  const toks = Array.from({ length: 10 }, () => store.issueTicket());
  assert.equal(store.verifyToken(`Bearer ${toks[0].token}`), false);
  assert.equal(store.verifyToken(`Bearer ${toks[1].token}`), false);
  assert.equal(store.verifyToken(`Bearer ${toks[2].token}`), true);
  assert.equal(store.verifyToken(`Bearer ${toks[9].token}`), true);
});

test("HTTP /health and /rpc end to end", async () => {
  const tokenStore = createTokenStore();
  const h = await startLanServer({
    port: 0,
    host: "127.0.0.1",
    tokenStore,
    dispatchRpc: async (endpoint, args) => {
      if (endpoint === "boom") throw Object.assign(new Error("bad"), { code: "E_BOOM" });
      return { endpoint, args };
    }
  });
  const base = `http://127.0.0.1:${h.port}`;
  try {
    assert.equal((await call(base, "/health")).status, 401);
    assert.equal((await call(base, "/health", { token: "nope" })).status, 401);
    const { token } = tokenStore.issueTicket();
    const hr = await call(base, "/health", { token });
    assert.equal(hr.status, 200);
    assert.deepEqual(await hr.json(), { ok: true, lan: true, rpcReady: true });

    assert.equal((await call(base, "/rpc", { method: "POST", body: { endpoint: "x" } })).status, 401);
    const ok = await call(base, "/rpc", { method: "POST", token, body: { endpoint: "echo", args: { a: 1 } } });
    assert.deepEqual(await ok.json(), { ok: true, value: { endpoint: "echo", args: { a: 1 } } });
    const noArgs = await call(base, "/rpc", { method: "POST", token, body: { endpoint: "echo" } });
    assert.deepEqual((await noArgs.json()).value.args, {});
    const bad = await call(base, "/rpc", { method: "POST", token, body: { endpoint: "boom" } });
    assert.equal(bad.status, 200);
    assert.deepEqual(await bad.json(), { ok: false, error: { code: "E_BOOM", message: "bad" } });
    assert.equal(h.hitCount, 4);
    assert.ok(h.lastHitAtMs > 0);
  } finally {
    await h.close();
  }
});

test("EADDRINUSE falls back to random port", async () => {
  const a = await startLanServer({ port: 0, host: "127.0.0.1" });
  const b = await startLanServer({ port: a.port, host: "127.0.0.1" });
  try {
    assert.notEqual(a.port, b.port);
  } finally {
    await a.close();
    await b.close();
  }
});

function fakeCtx({ gateway } = {}) {
  const cmds = new Map();
  const effects = [];
  return {
    cmds,
    effects,
    ctx: {
      get: (k) => (k === "typertGateway" ? gateway : undefined),
      commands: { register: (c) => (cmds.set(c.name, c), () => cmds.delete(c.name)) },
      effect: (fn) => effects.push(fn())
    }
  };
}

const until = async (fn) => {
  for (let i = 0; i < 100; i++) {
    if (fn()) return;
    await new Promise((r) => setTimeout(r, 20));
  }
  throw new Error("timeout");
};

test("plugin metadata", () => {
  assert.equal(name, "dsh-lan-direct");
  assert.deepEqual(inject, ["commands"]);
  assert.equal(plugin.apply, apply);
});

test("/lan-direct ticket + status, rpc via gateway, cleanup closes server", async () => {
  const calls = [];
  const gateway = {
    dispatch: async (endpoint, payload, signal) => {
      calls.push({ endpoint, payload, hasSignal: signal instanceof AbortSignal });
      return endpoint === "fail" ? { ok: false, error: { code: "E_X", message: "nope" } } : { ok: true, value: { pong: 1 } };
    }
  };
  const { ctx, cmds, effects } = fakeCtx({ gateway });
  apply(ctx);
  const cmd = cmds.get("lan-direct");
  assert.ok(cmd);
  const parse = async (input) => JSON.parse((await cmd.handler({ rawInput: input })).text);
  let ticket;
  await until(async () => false).catch(() => {});
  for (let i = 0; i < 100; i++) {
    const r = await cmd.handler({ rawInput: "" });
    if (r.kind === "success") { ticket = JSON.parse(r.text); break; }
    await new Promise((r2) => setTimeout(r2, 20));
  }
  assert.ok(ticket?.ok);
  assert.match(ticket.token, /^[0-9a-f]{64}$/);
  assert.ok(ticket.expiresAtMs > Date.now());
  assert.equal(ticket.rpcReady, true);
  assert.ok(Array.isArray(ticket.lanUrls));

  const status = await parse("status");
  assert.equal(status.ok, true);
  assert.ok(status.port > 0);
  assert.equal(status.hitCount, 0);

  const base = `http://127.0.0.1:${status.port}`;
  const r = await call(base, "/rpc", { method: "POST", token: ticket.token, body: { endpoint: "ping", args: { z: 1 } } });
  assert.deepEqual(await r.json(), { ok: true, value: { pong: 1 } });
  assert.deepEqual(calls[0].payload, { args: { z: 1 } });
  assert.equal(calls[0].hasSignal, true);
  const f = await call(base, "/rpc", { method: "POST", token: ticket.token, body: { endpoint: "fail" } });
  assert.deepEqual(await f.json(), { ok: false, error: { code: "E_X", message: "nope" } });
  assert.equal((await parse("status")).hitCount, 2);

  for (const d of effects) d();
  await until(() => !cmds.has("lan-direct"));
  await assert.rejects(fetch(base + "/health"));
});

test("gateway unavailable -> gateway_unavailable for commands/execute", async () => {
  const { ctx, cmds, effects } = fakeCtx();
  apply(ctx);
  const cmd = cmds.get("lan-direct");
  let t;
  for (let i = 0; i < 100; i++) {
    const r = await cmd.handler({ rawInput: "ticket" });
    if (r.kind === "success") { t = JSON.parse(r.text); break; }
    await new Promise((r2) => setTimeout(r2, 20));
  }
  assert.equal(t.rpcReady, false);
  const port = JSON.parse((await cmd.handler({ rawInput: "status" })).text).port;
  const r = await call(`http://127.0.0.1:${port}`, "/rpc", { method: "POST", token: t.token, body: { endpoint: "commands/execute", args: {} } });
  const j = await r.json();
  assert.equal(j.ok, false);
  assert.equal(j.error.code, "gateway_unavailable");
  for (const d of effects) d();
});

test("supports real DSH typertGateway.dispatchRpc and invoke, and rejects gateway without dispatcher", async () => {
  // 1. Real DSH typertGateway exposes dispatchRpc(endpoint, payload, signal, peer) requiring peer.signal
  const rpcCalls = [];
  const gwDispatchRpc = {
    dispatchRpc: async (endpoint, payload, signal, peer) => {
      if (!peer?.signal || peer.signal.aborted) {
        return { ok: false, error: { code: "gateway/internal", message: "Cannot read properties of undefined (reading 'signal')" } };
      }
      rpcCalls.push({ endpoint, payload, hasSignal: signal instanceof AbortSignal, peerPrincipal: peer.principal?.kind });
      return { ok: true, value: { via: "dispatchRpc" } };
    }
  };
  {
    const { ctx, cmds, effects } = fakeCtx({ gateway: gwDispatchRpc });
    apply(ctx);
    const cmd = cmds.get("lan-direct");
    let t;
    for (let i = 0; i < 100; i++) {
      const r = await cmd.handler({ rawInput: "ticket" });
      if (r.kind === "success") { t = JSON.parse(r.text); break; }
      await new Promise((r2) => setTimeout(r2, 20));
    }
    assert.equal(t.rpcReady, true);
    const port = JSON.parse((await cmd.handler({ rawInput: "status" })).text).port;
    const res = await call(`http://127.0.0.1:${port}`, "/rpc", {
      method: "POST",
      token: t.token,
      body: { endpoint: "session/projections", args: { a: 2 } }
    });
    assert.deepEqual(await res.json(), { ok: true, value: { via: "dispatchRpc" } });
    assert.deepEqual(rpcCalls[0].payload, { args: { a: 2 } });
    assert.equal(rpcCalls[0].hasSignal, true);
    for (const d of effects) d();
  }

  // 2. Fallback to gateway.invoke({ namespace, method, args, signal })
  const invokeCalls = [];
  const gwInvoke = {
    invoke: async (req) => {
      invokeCalls.push(req);
      return { via: "invoke" };
    }
  };
  {
    const { ctx, cmds, effects } = fakeCtx({ gateway: gwInvoke });
    apply(ctx);
    const cmd = cmds.get("lan-direct");
    let t;
    for (let i = 0; i < 100; i++) {
      const r = await cmd.handler({ rawInput: "ticket" });
      if (r.kind === "success") { t = JSON.parse(r.text); break; }
      await new Promise((r2) => setTimeout(r2, 20));
    }
    assert.equal(t.rpcReady, true);
    const port = JSON.parse((await cmd.handler({ rawInput: "status" })).text).port;
    const res = await call(`http://127.0.0.1:${port}`, "/rpc", {
      method: "POST",
      token: t.token,
      body: { endpoint: "commands/execute", args: { line: "/quota" } }
    });
    assert.deepEqual(await res.json(), { ok: true, value: { via: "invoke" } });
    assert.equal(invokeCalls[0].namespace, "commands");
    assert.equal(invokeCalls[0].method, "execute");
    assert.deepEqual(invokeCalls[0].args, { line: "/quota" });
    for (const d of effects) d();
  }

  // 3. Gateway object without any dispatcher must report rpcReady: false
  {
    const { ctx, cmds, effects } = fakeCtx({ gateway: {} });
    apply(ctx);
    const cmd = cmds.get("lan-direct");
    let t;
    for (let i = 0; i < 100; i++) {
      const r = await cmd.handler({ rawInput: "ticket" });
      if (r.kind === "success") { t = JSON.parse(r.text); break; }
      await new Promise((r2) => setTimeout(r2, 20));
    }
    assert.equal(t.rpcReady, false);
    for (const d of effects) d();
  }
});

test("directoryPicker/list and createDirectory fall back when desktop gateway serves native picker", async () => {
  const tmpRoot = await fs.mkdtemp(path.join(os.tmpdir(), "dsh-lan-dir-"));
  try {
    await fs.mkdir(path.join(tmpRoot, "AlphaProject"));
    await fs.mkdir(path.join(tmpRoot, ".hidden-dir"));
    await fs.writeFile(path.join(tmpRoot, "readme.txt"), "hi");

    const gwNativeOnly = {
      dispatchRpc: async (endpoint) => {
        if (endpoint === "directoryPicker/list" || endpoint === "directoryPicker/createDirectory") {
          return {
            ok: false,
            error: {
              code: "directory-picker/unavailable",
              message: `directoryPicker needs the browse capability; the composed picker serves "native"`
            }
          };
        }
        return { ok: true, value: {} };
      }
    };
    const { ctx } = fakeCtx({ gateway: gwNativeOnly });
    const dispatchRpc = createDispatchRpc(ctx);

    const listed = await dispatchRpc("directoryPicker/list", { path: tmpRoot });
    assert.equal(listed.path, path.resolve(tmpRoot));
    assert.equal(listed.canCreateDirectory, true);
    assert.equal(listed.truncated, false);
    assert.ok(Array.isArray(listed.crumbs) && listed.crumbs.at(-1).path === path.resolve(tmpRoot));
    const names = listed.entries.map((e) => e.name);
    assert.ok(names.includes("AlphaProject"));
    assert.ok(names.includes(".hidden-dir"));
    assert.ok(!names.includes("readme.txt"));
    assert.equal(listed.entries.find((e) => e.name === ".hidden-dir").hidden, true);
    assert.equal(listed.entries.find((e) => e.name === "AlphaProject").hidden, false);

    // Home listing works when path is omitted
    const homeListed = await dispatchRpc("directoryPicker/list", {});
    assert.equal(homeListed.path, path.resolve(os.homedir()));
    assert.equal(homeListed.canCreateDirectory, true);

    // Create child directory succeeds and returns created absolute path
    const created = await dispatchRpc("directoryPicker/createDirectory", { path: tmpRoot, name: "新项目" });
    assert.equal(created, path.join(await fs.realpath(tmpRoot), "新项目"));
    const stat = await fs.stat(created);
    assert.equal(stat.isDirectory(), true);

    // Duplicate name maps to directory-picker/exists
    await assert.rejects(
      () => dispatchRpc("directoryPicker/createDirectory", { path: tmpRoot, name: "新项目" }),
      (err) => err?.code === "directory-picker/exists"
    );

    // Invalid traversal name rejected
    await assert.rejects(
      () => dispatchRpc("directoryPicker/createDirectory", { path: tmpRoot, name: "../escape" }),
      (err) => err?.code === "INVALID_MESSAGE"
    );
  } finally {
    await fs.rm(tmpRoot, { recursive: true, force: true });
  }
});

test("hydrates binary attachments to base64 and delegates peer-bound endpoints to relay", async () => {
  const bytes = Uint8Array.from([0x25, 0x50, 0x44, 0x46]); // %PDF
  assert.deepEqual(
    hydrateRpcValue({ ok: true, data: null }, [{ path: ["data"], bytes }]),
    { ok: true, data: Buffer.from(bytes).toString("base64") }
  );
  assert.deepEqual(
    hydrateRpcValue({ data: bytes }),
    { data: Buffer.from(bytes).toString("base64") }
  );

  const gw = {
    dispatchRpc: async (endpoint) => {
      if (endpoint === "workspaceFiles/readBytes") {
        return {
          ok: true,
          value: { data: null, offset: 0, bytes: 4, eof: true },
          attachments: [{ path: ["data"], bytes }]
        };
      }
      return { ok: true, value: { endpoint } };
    }
  };
  const { ctx } = fakeCtx({ gateway: gw });
  const dispatchRpc = createDispatchRpc(ctx);

  const chunk = await dispatchRpc("workspaceFiles/readBytes", { workspaceFileScopeId: "s1", path: "a.pdf" });
  assert.equal(chunk.data, Buffer.from(bytes).toString("base64"));
  assert.equal(chunk.eof, true);

  await assert.rejects(
    () => dispatchRpc("$events/result", { clientId: "c1", eventId: "e1", outcome: { kind: "result" } }),
    (err) => err?.code === "gateway_unavailable"
  );
  await assert.rejects(
    () => dispatchRpc("workspaceFiles/readBytes", { path: ".dsh-remote-message-file/sha256:abc/a.png" }),
    (err) => err?.code === "gateway_unavailable"
  );
});

test("safeJsonStringify repairs lone UTF-16 surrogates while preserving valid emojis and literal escapes", () => {
  const out = safeJsonStringify({ ok: "🎄", broken: "14 秒 - \ud83c…", literal: "\\ud83c" });
  assert.equal(out.includes('"broken":"14 秒 - \uFFFD…"'), true);
  assert.equal(out.includes('"literal":"\\\\ud83c"'), true);
  const parsed = JSON.parse(out);
  assert.equal(parsed.ok, "🎄");
  assert.equal(parsed.broken, "14 秒 - \uFFFD…");
  assert.equal(parsed.literal, "\\ud83c");
});

test("endpointTimeoutMs applies tiered timeouts and maps timeouts to code TIMEOUT", async () => {
  assert.equal(endpointTimeoutMs("speech/transcribe"), 180_000);
  assert.equal(endpointTimeoutMs("officeKit/render"), 90_000);
  assert.equal(endpointTimeoutMs("officeToPdf/render"), 90_000);
  assert.equal(endpointTimeoutMs("fileUploads/upload"), 90_000);
  assert.equal(endpointTimeoutMs("session/list"), 65_000);
  assert.equal(endpointTimeoutMs("session/prompt"), 65_000);

  const gwSlow = {
    dispatchRpc: async (_endpoint, _payload, signal) =>
      new Promise((_resolve, reject) => {
        const keepAlive = setTimeout(() => reject(new Error("test timeout")), 1000);
        signal.addEventListener("abort", () => {
          clearTimeout(keepAlive);
          reject(signal.reason);
        }, { once: true });
      })
  };
  const dispatchSlow = createDispatchRpc(fakeCtx({ gateway: gwSlow }).ctx, null, {
    timeoutMsFor: () => 25
  });
  await assert.rejects(
    () => dispatchSlow("speech/transcribe", { request: { audioBase64: "AA==" } }),
    (err) => err?.code === "TIMEOUT"
  );

  const gwInvokeTimeout = {
    invoke: async () => {
      throw Object.assign(new Error("aborted"), { name: "AbortError" });
    }
  };
  const dispatchInvokeTimeout = createDispatchRpc(fakeCtx({ gateway: gwInvokeTimeout }).ctx);
  await assert.rejects(
    () => dispatchInvokeTimeout("session/prompt", {}),
    (err) => err?.code === "TIMEOUT"
  );
});

test("workspacePins/state and workspacePins/act read and atomically update pinned-workspaces.json", async () => {
  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "dsh-lan-pins-"));
  const pinFile = path.join(tmpDir, "storages", "pinned-workspaces.json");
  try {
    // Missing file returns empty arrays even without gateway
    const dispatchNoGw = createDispatchRpc(fakeCtx().ctx, null, { pinnedWorkspacesFile: pinFile });
    assert.deepEqual(await dispatchNoGw("workspacePins/state", {}), { ok: true, pinnedIds: [], archivedIds: [] });

    // Invalid action or missing workspaceId rejected
    await assert.rejects(
      () => dispatchNoGw("workspacePins/act", { action: "unknown", workspaceId: "ws-a" }),
      (err) => err?.code === "INVALID_MESSAGE"
    );
    await assert.rejects(
      () => dispatchNoGw("workspacePins/act", { request: { action: "pin", workspaceId: "" } }),
      (err) => err?.code === "INVALID_MESSAGE"
    );

    // Pin, pin second (newest first), move-top, deduplicate & mutual exclusion
    const r1 = await dispatchNoGw("workspacePins/act", { action: "pin", workspaceId: "ws-a" });
    assert.deepEqual(r1, { ok: true, pinnedIds: ["ws-a"], archivedIds: [], pinned: true, archived: false, appliedOnHost: false });

    const r2 = await dispatchNoGw("workspacePins/act", { request: { action: "pin", workspaceId: "ws-b" } });
    assert.deepEqual(r2, { ok: true, pinnedIds: ["ws-b", "ws-a"], archivedIds: [], pinned: true, archived: false, appliedOnHost: false });

    const r3 = await dispatchNoGw("workspacePins/act", { action: "move-top", workspaceId: "ws-a" });
    assert.deepEqual(r3, { ok: true, pinnedIds: ["ws-a", "ws-b"], archivedIds: [], pinned: true, archived: false, appliedOnHost: false });

    // Archive / move-bottom moves out of pinnedIds into archivedIds
    const r4 = await dispatchNoGw("workspacePins/act", { action: "archive", workspaceId: "ws-a" });
    assert.deepEqual(r4, { ok: true, pinnedIds: ["ws-b"], archivedIds: ["ws-a"], pinned: false, archived: true, appliedOnHost: false });

    const r5 = await dispatchNoGw("workspacePins/act", { action: "archive", workspaceId: "ws-c" });
    assert.deepEqual(r5, { ok: true, pinnedIds: ["ws-b"], archivedIds: ["ws-a", "ws-c"], pinned: false, archived: true, appliedOnHost: false });

    const r6 = await dispatchNoGw("workspacePins/act", { action: "move-bottom", workspaceId: "ws-a" });
    assert.deepEqual(r6, { ok: true, pinnedIds: ["ws-b"], archivedIds: ["ws-c", "ws-a"], pinned: false, archived: true, appliedOnHost: false });

    // Unpin and unarchive
    const r7 = await dispatchNoGw("workspacePins/act", { action: "unpin", workspaceId: "ws-b" });
    assert.deepEqual(r7, { ok: true, pinnedIds: [], archivedIds: ["ws-c", "ws-a"], pinned: false, archived: false, appliedOnHost: false });

    const r8 = await dispatchNoGw("workspacePins/act", { action: "unarchive", workspaceId: "ws-c" });
    assert.deepEqual(r8, { ok: true, pinnedIds: [], archivedIds: ["ws-a"], pinned: false, archived: false, appliedOnHost: false });

    // Toggle and toggle-archive
    const r9 = await dispatchNoGw("workspacePins/act", { action: "toggle", workspaceId: "ws-b" });
    assert.deepEqual(r9, { ok: true, pinnedIds: ["ws-b"], archivedIds: ["ws-a"], pinned: true, archived: false, appliedOnHost: false });

    const r10 = await dispatchNoGw("workspacePins/act", { action: "toggle-archive", workspaceId: "ws-a" });
    assert.deepEqual(r10, { ok: true, pinnedIds: ["ws-b"], archivedIds: [], pinned: false, archived: false, appliedOnHost: false });

    // Verify persisted file schema
    const saved = JSON.parse(await fs.readFile(pinFile, "utf8"));
    assert.equal(saved.version, 2);
    assert.deepEqual(saved.pinnedIds, ["ws-b"]);
    assert.deepEqual(saved.archivedIds, []);
    assert.equal(typeof saved.updatedAt, "string");

    // Seed file with duplicates & overlap; state endpoint deduplicates and filters via workspace/list when available
    await fs.writeFile(
      pinFile,
      JSON.stringify({
        pinnedIds: ["ws-a", "ws-a", "ws-gone"],
        archivedIds: ["ws-a", "ws-b", "ws-b", "ws-gone-2"]
      }),
      "utf8"
    );
    const gwList = {
      dispatchRpc: async (endpoint) => {
        if (endpoint === "workspace/list") {
          return { ok: true, value: { items: [{ workspaceId: "ws-a" }, { workspaceId: "ws-b" }] } };
        }
        return { ok: false, error: { code: "not_found", message: "unexpected" } };
      }
    };
    const dispatchWithList = createDispatchRpc(fakeCtx({ gateway: gwList }).ctx, null, { pinnedWorkspacesFile: pinFile });
    assert.deepEqual(await dispatchWithList("workspacePins/state", {}), {
      ok: true,
      pinnedIds: ["ws-a"],
      archivedIds: ["ws-b"]
    });

    // If workspace/list throws, state still succeeds with deduplicated file contents
    const gwFail = {
      dispatchRpc: async () => ({ ok: false, error: { code: "unavailable", message: "down" } })
    };
    const dispatchWithFail = createDispatchRpc(fakeCtx({ gateway: gwFail }).ctx, null, { pinnedWorkspacesFile: pinFile });
    assert.deepEqual(await dispatchWithFail("workspacePins/state", {}), {
      ok: true,
      pinnedIds: ["ws-a", "ws-gone"],
      archivedIds: ["ws-b", "ws-gone-2"]
    });
  } finally {
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});
