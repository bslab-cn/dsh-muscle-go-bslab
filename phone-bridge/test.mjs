import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import { spawn } from "node:child_process";
import { fileURLToPath } from "node:url";
import { createBridge } from "./bridge-core.mjs";
import { startBridgeServer, handlePhoneAction, apply } from "./index.js";
import { createVoiceAgent, resolveFastRoute, compactObservation, safeSlice, looksLikeFormOrMedicalScreen, resolveStepReasoningEffort, VOICE_AGENT_ACTIONS } from "./voice-agent.mjs";

const here = path.dirname(fileURLToPath(import.meta.url));
const dev = { model: "Pixel", sdk: 34, accessibilityEnabled: true, controlEnabled: true, emergencyStopped: false, currentPackage: "com.demo" };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

test("poll returns queued command immediately", async () => {
  const b = createBridge();
  const p = b.enqueueCommand("act", { action: "home" }, 5000);
  const cmd = await b.handlePoll(dev, 1000);
  assert.equal(cmd.type, "act");
  assert.deepEqual(cmd.payload, { action: "home" });
  b.handleResult(cmd.id, true, { done: 1 });
  assert.deepEqual(await p, { done: 1 });
  b.dispose();
});

test("waiting poll is woken instantly by a new command", async () => {
  const b = createBridge();
  const started = Date.now();
  const polling = b.handlePoll(dev, 15000);
  await sleep(50);
  const p = b.enqueueCommand("observe", {}, 5000);
  const cmd = await polling;
  assert.ok(Date.now() - started < 1000);
  assert.equal(cmd.type, "observe");
  b.handleResult(cmd.id, true, "ok");
  await p;
  b.dispose();
});

test("poll times out with null and records device state", async () => {
  const b = createBridge();
  assert.equal(b.getStatus().online, false);
  const cmd = await b.handlePoll(dev, 80);
  assert.equal(cmd, null);
  const st = b.getStatus();
  assert.equal(st.online, true);
  assert.equal(st.device.model, "Pixel");
  assert.equal(st.device.currentPackage, "com.demo");
  assert.equal(st.ready, true);
});

test("poll wait is capped at 15000ms", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const b = createBridge();
  let done = false;
  const p = b.handlePoll(dev, 60000).then((v) => ((done = true), v));
  t.mock.timers.tick(14999);
  await Promise.resolve();
  assert.equal(done, false);
  t.mock.timers.tick(1);
  assert.equal(await p, null);
});

test("result failure rejects, unknown id is ignored, command timeout rejects", async () => {
  const b = createBridge();
  const p = b.enqueueCommand("act", {}, 5000);
  const cmd = await b.handlePoll(dev, 100);
  assert.equal(b.handleResult("nope", true), false);
  b.handleResult(cmd.id, false, undefined, "user denied");
  await assert.rejects(p, /user denied/);
  await assert.rejects(b.enqueueCommand("act", {}, 30), (e) => e.code === "timeout");
});

test("emergency stop clears queue, rejects waiters and refuses new commands", async () => {
  const b = createBridge();
  const p1 = b.enqueueCommand("act", { n: 1 }, 5000);
  const p2 = b.enqueueCommand("act", { n: 2 }, 5000);
  const first = await b.handlePoll(dev, 100); // p1 in flight, p2 queued
  const r1 = assert.rejects(p1, (e) => e.code === "emergency_stop" || e.code === "emergency_stopped");
  const r2 = assert.rejects(p2, /emergency stop/);
  b.handleEmergencyStop("test");
  await r1;
  await r2;
  assert.equal(b.getStatus().emergencyStopped, true);
  assert.equal(b.getStatus().queued, 0);
  assert.equal(b.getStatus().pending, 0);
  await assert.rejects(b.enqueueCommand("act", {}, 100), (e) => e.code === "emergency_stopped");
  // phone receives a stop notice on next poll, then nothing
  const notice = await b.handlePoll(dev, 50);
  assert.equal(notice.type, "emergency_stop");
  assert.equal(await b.handlePoll(dev, 30), null);
  assert.ok(first);
  b.resume();
  const p3 = b.enqueueCommand("act", {}, 1000);
  const c3 = await b.handlePoll(dev, 50);
  b.handleResult(c3.id, true, 1);
  await p3;
});

test("phone actions via handlePhoneAction", async () => {
  const b = createBridge();
  const p = b.enqueueCommand("act", {}, 2000);
  const polled = await handlePhoneAction(b, { action: "poll", device: dev, timeoutMs: 100 });
  assert.equal(polled.ok, true);
  assert.equal(polled.command.type, "act");
  assert.deepEqual(await handlePhoneAction(b, { action: "result", id: polled.command.id, ok: true, data: 7 }), { ok: true });
  assert.equal(await p, 7);
  const st = await handlePhoneAction(b, { action: "status" });
  assert.equal(st.online, true);
  assert.deepEqual(await handlePhoneAction(b, { action: "emergency_stop", reason: "x" }), { ok: true });
  assert.equal(b.getStatus().emergencyStopped, true);
  assert.equal((await handlePhoneAction(b, { action: "bogus" })).ok, false);
});

function tmpSock() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "pb-"));
  return { dir, sock: path.join(dir, "b.sock") };
}

function httpReq(sock, method, route, body) {
  return new Promise((resolve, reject) => {
    const data = body === undefined ? null : Buffer.from(JSON.stringify(body));
    const req = http.request({ socketPath: sock, path: route, method, headers: data ? { "content-type": "application/json" } : {} }, (res) => {
      const chunks = [];
      res.on("data", (c) => chunks.push(c));
      res.on("end", () => resolve({ status: res.statusCode, body: JSON.parse(Buffer.concat(chunks).toString()) }));
    });
    req.on("error", reject);
    if (data) req.write(data);
    req.end();
  });
}

test("unix socket HTTP end to end", async () => {
  const { dir, sock } = tmpSock();
  const bridge = createBridge();
  const h = await startBridgeServer(bridge, sock);
  try {
    assert.equal(fs.statSync(sock).mode & 0o777, 0o600);
    const s0 = await httpReq(sock, "GET", "/status");
    assert.equal(s0.body.online, false);
    const phone = (async () => {
      const r = await handlePhoneAction(bridge, { action: "poll", device: dev, timeoutMs: 5000 });
      await handlePhoneAction(bridge, { action: "result", id: r.command.id, ok: true, data: { clicked: true } });
    })();
    await sleep(30);
    const r = await httpReq(sock, "POST", "/command", { type: "act", payload: { action: "click", x: 1, y: 2 }, timeoutMs: 3000 });
    assert.deepEqual(r.body, { ok: true, data: { clicked: true } });
    await phone;
    assert.equal((await httpReq(sock, "GET", "/status")).body.device.model, "Pixel");
    assert.equal((await httpReq(sock, "GET", "/nope")).status, 404);
    const pending = httpReq(sock, "POST", "/command", { type: "act", payload: {}, timeoutMs: 5000 });
    await sleep(30);
    assert.equal((await httpReq(sock, "POST", "/emergency-stop", {})).body.ok, true);
    const rej = await pending;
    assert.equal(rej.body.ok, false);
    assert.equal((await httpReq(sock, "GET", "/status")).body.emergencyStopped, true);
  } finally {
    bridge.dispose();
    await h.close();
    assert.equal(fs.existsSync(sock), false);
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test("plugin apply registers /phone-bridge and cleans up socket", async () => {
  const { dir, sock } = tmpSock();
  process.env.DSH_PHONE_BRIDGE_SOCK = sock;
  let def;
  let cleanup;
  let disposed = false;
  apply({
    commands: { register: (d) => ((def = d), () => (disposed = true)) },
    effect: (fn) => (cleanup = fn())
  });
  try {
    assert.equal(def.name, "phone-bridge");
    for (let i = 0; i < 50 && !fs.existsSync(sock); i++) await sleep(20);
    assert.ok(fs.existsSync(sock));
    const out = await def.handler({ rawInput: JSON.stringify({ action: "status" }) });
    assert.equal(out.kind, "success");
    assert.equal(JSON.parse(out.text).online, false);
    const bad = await def.handler({ rawInput: "{oops" });
    assert.equal(bad.kind, "error");
  } finally {
    cleanup();
    await sleep(100);
    assert.equal(disposed, true);
    assert.equal(fs.existsSync(sock), false);
    delete process.env.DSH_PHONE_BRIDGE_SOCK;
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

class McpClient {
  constructor(sock) {
    this.proc = spawn(process.execPath, [path.join(here, "mcp-server.mjs")], {
      env: { ...process.env, DSH_PHONE_BRIDGE_SOCK: sock },
      stdio: ["pipe", "pipe", "inherit"]
    });
    this.buf = "";
    this.waiters = new Map();
    this.nextId = 1;
    this.proc.stdout.on("data", (d) => {
      this.buf += d;
      let i;
      while ((i = this.buf.indexOf("\n")) >= 0) {
        const line = this.buf.slice(0, i);
        this.buf = this.buf.slice(i + 1);
        if (!line.trim()) continue;
        const m = JSON.parse(line);
        this.waiters.get(m.id)?.(m);
        this.waiters.delete(m.id);
      }
    });
  }
  request(method, params) {
    const id = this.nextId++;
    return new Promise((resolve) => {
      this.waiters.set(id, resolve);
      this.proc.stdin.write(JSON.stringify({ jsonrpc: "2.0", id, method, params }) + "\n");
    });
  }
  notify(method) {
    this.proc.stdin.write(JSON.stringify({ jsonrpc: "2.0", method }) + "\n");
  }
  close() {
    this.proc.stdin.end();
    return new Promise((r) => this.proc.once("exit", r));
  }
}

test("MCP server process: initialize, tools/list, tools/call", async () => {
  const { dir, sock } = tmpSock();
  const bridge = createBridge();
  const h = await startBridgeServer(bridge, sock);
  const mcp = new McpClient(sock);
  // Fake phone: answers observe/act until stopped.
  let running = true;
  const seen = [];
  const phone = (async () => {
    while (running) {
      const r = await handlePhoneAction(bridge, { action: "poll", device: dev, timeoutMs: 200 });
      const c = r.command;
      if (!c) continue;
      seen.push(c);
      if (c.type === "observe") {
        await handlePhoneAction(bridge, { action: "result", id: c.id, ok: true, data: { package: "com.demo", nodes: [{ id: "n1", text: "OK" }], screenshotBase64: "/9j/AAAA" } });
      } else if (c.type === "act" && c.payload.action === "launch_app") {
        await handlePhoneAction(bridge, { action: "result", id: c.id, ok: false, error: "user rejected high-risk confirmation" });
      } else if (c.type === "act") {
        await handlePhoneAction(bridge, { action: "result", id: c.id, ok: true, data: { performed: c.payload.action } });
      }
    }
  })();
  try {
    const init = await mcp.request("initialize", { protocolVersion: "2024-11-05", capabilities: {}, clientInfo: { name: "t", version: "1" } });
    assert.equal(init.result.serverInfo.name, "dsh-phone-bridge");
    assert.ok(init.result.capabilities.tools);
    mcp.notify("notifications/initialized");
    assert.deepEqual((await mcp.request("ping")).result, {});

    const list = await mcp.request("tools/list");
    assert.deepEqual(list.result.tools.map((t) => t.name).sort(), ["phone_act", "phone_emergency_stop", "phone_observe", "phone_status"]);

    await sleep(300);
    const st = await mcp.request("tools/call", { name: "phone_status", arguments: {} });
    const stData = JSON.parse(st.result.content[0].text);
    assert.equal(stData.online, true);
    assert.equal(stData.device.currentPackage, "com.demo");

    const obs = await mcp.request("tools/call", { name: "phone_observe", arguments: { includeScreenshot: true, maxNodes: 50 } });
    assert.equal(obs.result.content[0].type, "text");
    assert.equal(JSON.parse(obs.result.content[0].text).nodes[0].id, "n1");
    assert.equal(obs.result.content[1].type, "image");
    assert.equal(obs.result.content[1].mimeType, "image/jpeg");
    assert.equal(obs.result.content[1].data, "/9j/AAAA");
    assert.equal(seen.find((c) => c.type === "observe").payload.maxNodes, 50);

    const noShot = await mcp.request("tools/call", { name: "phone_observe", arguments: {} });
    assert.equal(noShot.result.content.length, 1);

    const act = await mcp.request("tools/call", { name: "phone_act", arguments: { action: "click", x: 10, y: 20 } });
    assert.equal(act.result.isError, undefined);
    assert.equal(JSON.parse(act.result.content[0].text).result.performed, "click");
    const lastClick = seen.filter((c) => c.type === "act" && c.payload.action === "click").at(-1);
    assert.equal(lastClick.payload.observeAfter, true);

    const actNoObs = await mcp.request("tools/call", { name: "phone_act", arguments: { action: "back", observeAfter: false, observeDelayMs: 100, maxNodes: 60 } });
    assert.equal(actNoObs.result.isError, undefined);
    const lastBack = seen.filter((c) => c.type === "act" && c.payload.action === "back").at(-1);
    assert.equal(lastBack.payload.observeAfter, false);
    assert.equal(lastBack.payload.observeDelayMs, 100);
    assert.equal(lastBack.payload.maxNodes, 60);

    const denied = await mcp.request("tools/call", { name: "phone_act", arguments: { action: "launch_app", appName: "Pay" } });
    assert.equal(denied.result.isError, true);
    assert.match(denied.result.content[0].text, /user rejected/);

    const unknown = await mcp.request("tools/call", { name: "nope", arguments: {} });
    assert.ok(unknown.error);

    const stop = await mcp.request("tools/call", { name: "phone_emergency_stop", arguments: {} });
    assert.notEqual(stop.result.isError, true);
    const after = await mcp.request("tools/call", { name: "phone_act", arguments: { action: "home" } });
    assert.equal(after.result.isError, true);
    assert.match(after.result.content[0].text, /emergency stop/);
    const st2 = JSON.parse((await mcp.request("tools/call", { name: "phone_status", arguments: {} })).result.content[0].text);
    assert.equal(st2.emergencyStopped, true);
  } finally {
    running = false;
    await mcp.close();
    await phone;
    bridge.dispose();
    await h.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test("MCP reports a clear error when the plugin socket is missing", async () => {
  const { dir, sock } = tmpSock();
  const mcp = new McpClient(sock);
  try {
    const r = await mcp.request("tools/call", { name: "phone_status", arguments: {} });
    assert.equal(r.result.isError, true);
    assert.match(r.result.content[0].text, /not running/);
  } finally {
    await mcp.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test("resolveFastRoute strictly prefers deepseek-flash and selects lowest supported reasoning effort", async () => {
  const fakeLlm = {
    async listProviders() {
      return [{ id: "agy" }, { id: "deepseek" }];
    },
    async listModels(pid) {
      if (pid === "agy") return [{ id: "gemini-4-neon" }, { id: "gemini-4-helium" }];
      if (pid === "deepseek") {
        return [
          { id: "deepseek-chat" },
          { id: "deepseek-flash", reasoning: { efforts: [{ id: "low" }, { id: "high" }, { id: "max" }] } }
        ];
      }
      return [];
    }
  };
  const route = await resolveFastRoute(fakeLlm);
  assert.deepEqual(route, { provider: "deepseek", model: "deepseek-flash", supportsImage: true, reasoningEffort: "low" });
});

test("voice_task preserves reasoning block, replayState, provider/model source and role=tool across multi-step loop", async () => {
  const bridge = createBridge();
  const executed = [];
  let stepCall = 0;
  const fakeReplay1 = { version: 1, response: { provider: "deepseek", model: "deepseek-flash" }, blocks: [{ type: "reasoning" }, { type: "tool-call" }] };

  const fakeLlm = {
    async listProviders() {
      return [{ id: "deepseek" }];
    },
    async listModels() {
      return [{ id: "deepseek-flash", reasoning: { efforts: [{ id: "low" }, { id: "high" }] } }];
    },
    async *stream(opts) {
      stepCall++;
      assert.equal(opts.provider, "deepseek");
      assert.equal(opts.model, "deepseek-flash");
      assert.equal(opts.reasoningEffort, "low");
      assert.equal(opts.maxTokens, 2048);
      if (stepCall === 1) {
        yield { type: "block-start", index: 0, blockType: "reasoning" };
        yield { type: "reasoning-delta", index: 0, text: "先打开同花顺" };
        yield { type: "block-end", index: 0, block: { type: "reasoning", text: "先打开同花顺" } };
        yield { type: "block-start", index: 1, blockType: "tool-call" };
        yield {
          type: "tool-call-delta",
          index: 1,
          id: "tc-1",
          name: "phone_act",
          argumentsDelta: JSON.stringify({ action: "launch_app", appName: "同花顺" })
        };
        yield { type: "finish", reason: { kind: "tool-calls" }, replayState: fakeReplay1 };
      } else if (stepCall === 2) {
        const assistantMsg = opts.messages[opts.messages.length - 2];
        assert.equal(assistantMsg.role, "assistant");
        assert.equal(assistantMsg.source.provider, "deepseek");
        assert.equal(assistantMsg.source.model, "deepseek-flash");
        assert.deepEqual(assistantMsg.source.replayState, fakeReplay1);
        assert.equal(assistantMsg.content[0].type, "reasoning");
        assert.equal(assistantMsg.content[1].type, "tool-call");

        const lastMsg = opts.messages[opts.messages.length - 1];
        assert.equal(lastMsg.role, "tool");
        assert.equal(lastMsg.toolCallId, "tc-1");
        assert.equal(lastMsg.content[0].type, "text");
        assert.equal(lastMsg.isError, false);
        yield {
          type: "block-end",
          index: 0,
          block: { type: "tool-call", id: "tc-2", name: "phone_act", arguments: JSON.stringify({ action: "click", nodeId: "n1" }) }
        };
        yield { type: "finish", reason: { kind: "tool-calls" } };
      } else {
        yield {
          type: "block-end",
          index: 0,
          block: { type: "tool-call", id: "tc-3", name: "phone_done", arguments: JSON.stringify({ summary: "已打开同花顺第一只股票：贵州茅台" }) }
        };
        yield { type: "finish", reason: { kind: "tool-calls" } };
      }
    }
  };

  const agent = createVoiceAgent({ bridge, getLlm: () => fakeLlm, launchRetryWaitMs: 0 });

  // Fake phone polling loop
  const notified = [];
  let running = true;
  const phone = (async () => {
    while (running) {
      const polled = await handlePhoneAction(bridge, { action: "poll", device: dev, timeoutMs: 100 }, agent);
      const c = polled.command;
      if (!c) continue;
      if (c.type === "notify") {
        notified.push(c.payload);
        await handlePhoneAction(bridge, { action: "result", id: c.id, ok: true, data: { shown: true } }, agent);
        continue;
      }
      executed.push(c.payload);
      if (c.payload.action === "launch_app") {
        await handlePhoneAction(bridge, {
          action: "result",
          id: c.id,
          ok: true,
          data: {
            action: "launch_app",
            package: "com.hexin.plat.android",
            done: true,
            observation: {
              package: "com.hexin.plat.android",
              screen: [1260, 2800],
              nodes: [{ id: "n1", text: "贵州茅台 | 600519 | 1520.00", clickable: true, bounds: [0, 300, 1260, 440] }]
            }
          }
        }, agent);
      } else {
        await handlePhoneAction(bridge, { action: "result", id: c.id, ok: true, data: { action: c.payload.action, done: true } }, agent);
      }
    }
  })();

  try {
    const start = await handlePhoneAction(bridge, { action: "voice_task", text: "打开同花顺点第一只股票", currentPackage: "com.bbk.launcher2" }, agent);
    assert.equal(start.ok, true);
    assert.equal(start.status, "started");
    assert.deepEqual(start.route, { provider: "deepseek", model: "deepseek-flash", supportsImage: true, reasoningEffort: "low" });

    const finished = await agent.waitActive();
    await new Promise((r) => setTimeout(r, 30));
    assert.equal(finished.status, "done");
    assert.equal(finished.reply, "已打开同花顺第一只股票：贵州茅台");
    assert.equal(executed.length, 2);
    assert.equal(executed[0].action, "launch_app");
    assert.equal(executed[0].appName, "同花顺");
    assert.equal(executed[0].observeDelayMs, 950);
    assert.equal(executed[0].maxNodes, 100);
    assert.equal(executed[1].action, "click");
    assert.equal(executed[1].nodeId, "n1");
    assert.equal(notified.length, 1);
    assert.equal(notified[0].text, "已打开同花顺第一只股票：贵州茅台");
    assert.equal(finished.trace.length, 3);
    assert.deepEqual(compactObservation({ package: "p", screen: [1080, 2400], nodes: [{ id: "n1", text: "hi", clickable: true, bounds: [1, 2, 3, 4] }] }).screen, [1080, 2400]);

    // Verify cancel_task does NOT lock emergencyStopped, and voice_task(autoResume=true) recovers after emergency_stop
    const cancelRes = await handlePhoneAction(bridge, { action: "cancel_task", reason: "overlay_stop" }, agent);
    assert.equal(cancelRes.ok, true);
    assert.equal(bridge.getStatus().emergencyStopped, false);

    await handlePhoneAction(bridge, { action: "emergency_stop", reason: "user" }, agent);
    assert.equal(bridge.getStatus().emergencyStopped, true);
    const blocked = await handlePhoneAction(bridge, { action: "voice_task", text: "打开短信", autoResume: false }, agent);
    assert.equal(blocked.ok, false);
    assert.equal(blocked.code, "emergency_stopped");

    stepCall = 2; // next stream yields phone_done
    const resumed = await handlePhoneAction(bridge, { action: "voice_task", text: "打开短信", autoResume: true }, agent);
    assert.equal(resumed.ok, true);
    assert.equal(bridge.getStatus().emergencyStopped, false);
    await agent.waitActive();
  } finally {
    running = false;
    await phone;
    bridge.dispose();
  }
});

test("voice_task attaches screenshot via DSH attachments on phone_observe(includeScreenshot=true) and supports rx/ry click", async () => {
  const bridge = createBridge();
  const savedImages = [];
  const clickedArgs = [];
  let stepCall = 0;

  const fakeAttachments = {
    async saveImage(input) {
      savedImages.push(input);
      return { attachmentId: "att-shot-1", mediaType: input.mediaType, width: 360, height: 800, byteSize: input.data.length };
    }
  };
  const fakeLlm = {
    async listProviders() { return [{ id: "deepseek" }]; },
    async listModels() { return [{ id: "deepseek-flash", inputModalities: ["text", "image"] }]; },
    async resolveModel() { return { id: "deepseek-flash", inputModalities: ["text", "image"], reasoning: { efforts: [{ id: "low" }] } }; },
    async *stream(opts) {
      stepCall++;
      if (stepCall === 1) {
        yield { type: "block-end", index: 0, block: { type: "tool-call", id: "v1", name: "phone_observe", arguments: JSON.stringify({ includeScreenshot: true }) } };
        yield { type: "finish", reason: { kind: "tool-calls" } };
      } else if (stepCall === 2) {
        const toolMsg = opts.messages[opts.messages.length - 1];
        assert.equal(toolMsg.role, "tool");
        assert.equal(toolMsg.content.length, 2);
        assert.equal(toolMsg.content[1].type, "image");
        assert.equal(toolMsg.content[1].attachment.attachmentId, "att-shot-1");
        yield { type: "block-end", index: 0, block: { type: "tool-call", id: "v2", name: "phone_act", arguments: JSON.stringify({ action: "click", rx: 280, ry: 420 }) } };
        yield { type: "finish", reason: { kind: "tool-calls" } };
      } else {
        yield { type: "block-end", index: 0, block: { type: "tool-call", id: "v3", name: "phone_done", arguments: JSON.stringify({ summary: "已看图点开第一个视频" }) } };
        yield { type: "finish", reason: { kind: "tool-calls" } };
      }
    }
  };

  const agent = createVoiceAgent({ bridge, getLlm: () => fakeLlm, getAttachments: () => fakeAttachments, launchRetryWaitMs: 0 });
  let running = true;
  const phone = (async () => {
    while (running) {
      const polled = await handlePhoneAction(bridge, { action: "poll", device: dev, timeoutMs: 100 }, agent);
      const c = polled.command;
      if (!c) continue;
      if (c.type === "notify") {
        await handlePhoneAction(bridge, { action: "result", id: c.id, ok: true, data: { shown: true } }, agent);
      } else if (c.type === "observe") {
        assert.equal(c.payload.includeScreenshot, true);
        await handlePhoneAction(bridge, {
          action: "result",
          id: c.id,
          ok: true,
          data: { package: "tv.danmaku.bili", screen: [1260, 2800], nodes: [], screenshotBase64: Buffer.from("fakejpeg").toString("base64"), screenshotMime: "image/jpeg" }
        }, agent);
      } else {
        clickedArgs.push(c.payload);
        await handlePhoneAction(bridge, { action: "result", id: c.id, ok: true, data: { action: "click", done: true } }, agent);
      }
    }
  })();

  try {
    const start = await handlePhoneAction(bridge, { action: "voice_task", text: "点开第一个视频", currentPackage: "tv.danmaku.bili" }, agent);
    assert.equal(start.ok, true);
    assert.equal(start.route.supportsImage, true);
    assert.equal(start.route.reasoningEffort, "low");
    const fin = await agent.waitActive();
    assert.equal(fin.status, "done");
    // Step 0 pre-observes tv.danmaku.bili with screenshot + Step 1 explicit phone_observe
    assert.equal(savedImages.length, 2);
    assert.equal(clickedArgs[0].rx, 280);
    assert.equal(clickedArgs[0].ry, 420);
    assert.equal(fin.trace[0].screenshot, true);

    // Verify requestId deduplication prevents running the same voice_task twice on network fallback retry
    const dup1 = await handlePhoneAction(bridge, { action: "voice_task", text: "点开第一个视频", requestId: "req-idem-1" }, agent);
    const dup2 = await handlePhoneAction(bridge, { action: "voice_task", text: "点开第一个视频", requestId: "req-idem-1" }, agent);
    assert.equal(dup1.ok, true);
    assert.equal(dup2.ok, true);
    assert.equal(dup2.status, "deduplicated");
    assert.equal(dup2.taskId, dup1.taskId);
    await agent.waitActive();
  } finally {
    running = false;
    await phone;
    bridge.dispose();
  }
});

test("result_chunk reassembles multi-chunk observation + screenshot strictly under 2048-char command limit", async () => {
  const bridge = createBridge();
  try {
    const bigShot = "A".repeat(48_000);
    const cmdPromise = bridge.enqueueCommand("observe", { includeScreenshot: true }, 5000);
    const polled = await handlePhoneAction(bridge, { action: "poll", device: dev, timeoutMs: 100 });
    assert.ok(polled.command);
    const fullPayload = JSON.stringify({
      action: "result",
      id: polled.command.id,
      ok: true,
      data: {
        package: "tv.danmaku.bili",
        nodes: [{ id: "n1", text: "第一个视频" }],
        screenshotBase64: bigShot,
        screenshotMime: "image/jpeg"
      }
    });
    const chunkSize = 1200;
    const parts = [];
    for (let i = 0; i < fullPayload.length; i += chunkSize) parts.push(fullPayload.slice(i, i + chunkSize));
    for (let seq = 0; seq < parts.length; seq++) {
      const cmdLine = "/phone-bridge " + JSON.stringify({ action: "result_chunk", id: polled.command.id, seq, total: parts.length, part: parts[seq] });
      assert.ok(cmdLine.length <= 2048, `chunk ${seq} exceeded 2048 chars: ${cmdLine.length}`);
      const r = await handlePhoneAction(bridge, { action: "result_chunk", id: polled.command.id, seq, total: parts.length, part: parts[seq] });
      assert.equal(r.ok, true);
      assert.equal(r.assembled, seq === parts.length - 1);
    }
    const resolved = await cmdPromise;
    assert.equal(resolved.package, "tv.danmaku.bili");
    assert.equal(resolved.screenshotBase64, bigShot);
  } finally {
    bridge.dispose();
  }
});

test("compactObservation drops offscreen nodes, adds 0..1000 center p:[rx,ry], and sorts split-column watchlist visually", () => {
  const obs = {
    package: "com.hexin.plat.android",
    screen: [1000, 2000],
    nodes: [
      // Offscreen adjacent ViewPager tab (left >= screenW) must be dropped
      { id: "n1", text: "离屏页面股票", clickable: true, bounds: [1000, 400, 1500, 500] },
      // Left column stock 2 (y=600..700)
      { id: "n2", text: "宁德时代 | 300750", clickable: true, bounds: [20, 600, 360, 700] },
      // Left column stock 1 (y=400..500)
      { id: "n3", text: "贵州茅台 | 600519", clickable: true, bounds: [20, 400, 360, 500] },
      // Right column price for stock 1 (y=405..495) emitted much later in DFS
      { id: "n4", text: "1520.00 | +1.25%", clickable: false, bounds: [500, 405, 960, 495] },
      // Right column price for stock 2 (y=605..695)
      { id: "n5", text: "210.50 | -0.80%", clickable: false, bounds: [500, 605, 960, 695] }
    ]
  };
  const compact = compactObservation(obs, 100);
  assert.equal(compact.nodes.length, 4);
  assert.deepEqual(compact.nodes.map((n) => n.id), ["n3", "n4", "n2", "n5"]);
  assert.deepEqual(compact.nodes[0].p, [190, 225]);
  assert.deepEqual(compact.nodes[0].b, [20, 200, 360, 250]);
  assert.deepEqual(compact.nodes[1].p, [730, 225]);
  // Re-compacting already normalized nodes is idempotent
  const twice = compactObservation(compact, 100);
  assert.deepEqual(twice.nodes[0].p, [190, 225]);
});

test("apply resolves optional attachments via ctx.get('attachments') even when direct ctx.attachments throws (Cordis strict mode)", async () => {
  const { dir, sock } = tmpSock();
  process.env.DSH_PHONE_BRIDGE_SOCK = sock;
  let def;
  let cleanup;
  const fakeAttach = { saveImage: async () => ({ attachmentId: "att-cordis-1" }) };
  const cordisLikeCtx = {
    commands: { register: (d) => ((def = d), () => {}) },
    llm: {
      listProviders: async () => [],
      listModels: async () => []
    },
    get(serviceName) {
      if (serviceName === "attachments") return fakeAttach;
      if (serviceName === "commands") return this.commands;
      if (serviceName === "llm") return this.llm;
      return undefined;
    },
    get attachments() {
      throw new Error('cannot get property "attachments" without inject');
    },
    effect: (fn) => (cleanup = fn())
  };
  apply(cordisLikeCtx);
  try {
    await new Promise((r) => setTimeout(r, 80));
    const st = (await httpReq(sock, "GET", "/status")).body;
    assert.equal(st.ok, true);
    assert.equal(st.attachmentsAvailable, true);
    assert.equal(def.name, "phone-bridge");
  } finally {
    if (cleanup) cleanup();
    delete process.env.DSH_PHONE_BRIDGE_SOCK;
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test("voice_task auto-attaches screenshot on WeChat/Tonghuashun and emits stuckHint on no-op click", async () => {
  const bridge = createBridge();
  const savedImages = [];
  let stepCall = 0;
  let sawStuckHint = false;
  let sawAutoShotOnWechat = false;

  const fakeAttachments = {
    async saveImage(input) {
      savedImages.push(input);
      return { attachmentId: `att-auto-${savedImages.length}`, mediaType: input.mediaType };
    }
  };
  const fakeLlm = {
    async listProviders() { return [{ id: "deepseek" }]; },
    async listModels() { return [{ id: "deepseek-flash", inputModalities: ["text", "image"] }]; },
    async *stream(opts) {
      stepCall++;
      if (stepCall === 1) {
        yield { type: "block-end", index: 0, block: { type: "tool-call", id: "w1", name: "phone_act", arguments: JSON.stringify({ action: "launch_app", appName: "微信" }) } };
        yield { type: "finish", reason: { kind: "tool-calls" } };
      } else if (stepCall === 2) {
        const lastTool = opts.messages[opts.messages.length - 1];
        sawAutoShotOnWechat = lastTool.content.some((b) => b.type === "image");
        yield { type: "block-end", index: 0, block: { type: "tool-call", id: "w2", name: "phone_act", arguments: JSON.stringify({ action: "click", nodeId: "n1" }) } };
        yield { type: "finish", reason: { kind: "tool-calls" } };
      } else {
        const lastTool = opts.messages[opts.messages.length - 1];
        const parsed = JSON.parse(lastTool.content[0].text);
        sawStuckHint = typeof parsed.stuckHint === "string" && parsed.stuckHint.length > 0;
        yield { type: "block-end", index: 0, block: { type: "tool-call", id: "w3", name: "phone_done", arguments: JSON.stringify({ summary: "测试完成" }) } };
        yield { type: "finish", reason: { kind: "tool-calls" } };
      }
    }
  };

  const agent = createVoiceAgent({ bridge, getLlm: () => fakeLlm, getAttachments: () => fakeAttachments, launchRetryWaitMs: 0 });
  const wechatTree = {
    package: "com.tencent.mm",
    screen: [1000, 2000],
    nodes: [{ id: "n1", text: "张三 | 16:00 | 你好", clickable: true, bounds: [0, 300, 1000, 450] }]
  };
  let running = true;
  const phone = (async () => {
    while (running) {
      const polled = await handlePhoneAction(bridge, { action: "poll", device: dev, timeoutMs: 100 }, agent);
      const c = polled.command;
      if (!c) continue;
      if (c.type === "notify") {
        await handlePhoneAction(bridge, { action: "result", id: c.id, ok: true, data: { shown: true } }, agent);
      } else if (c.type === "observe") {
        await handlePhoneAction(bridge, {
          action: "result",
          id: c.id,
          ok: true,
          data: {
            ...wechatTree,
            ...(c.payload.includeScreenshot ? { screenshotBase64: Buffer.from("fakejpg").toString("base64"), screenshotMime: "image/jpeg" } : {})
          }
        }, agent);
      } else if (c.type === "act") {
        await handlePhoneAction(bridge, {
          action: "result",
          id: c.id,
          ok: true,
          data: {
            action: c.payload.action,
            done: true,
            package: "com.tencent.mm",
            observation: {
              ...wechatTree,
              ...(c.payload.observeScreenshot ? { screenshotBase64: Buffer.from("fakejpg2").toString("base64"), screenshotMime: "image/jpeg" } : {})
            }
          }
        }, agent);
      }
    }
  })();

  try {
    const start = await handlePhoneAction(bridge, { action: "voice_task", text: "打开微信点第一个聊天" }, agent);
    assert.equal(start.ok, true);
    const fin = await agent.waitActive();
    assert.equal(fin.status, "done");
    assert.equal(fin.visionEnabled, true);
    assert.equal(sawAutoShotOnWechat, true);
    assert.equal(sawStuckHint, true);
    assert.ok(savedImages.length >= 2);
  } finally {
    running = false;
    await phone;
    bridge.dispose();
  }
});

test("v1.3.0: doubleinstance role tags, fast default delays, 24-step budget and nodeId stuckHint", async () => {
  // 1. com.vivo.doubleinstance main/clone role hints
  const dual = compactObservation({
    package: "com.vivo.doubleinstance",
    screen: [1260, 2800],
    nodes: [
      { id: "n1", text: "微信", viewId: "com.vivo.doubleinstance:id/double_instance_main", clickable: true, bounds: [180, 2100, 520, 2480] },
      { id: "n2", text: "微信", viewId: "com.vivo.doubleinstance:id/double_instance_clone", clickable: true, bounds: [740, 2100, 1080, 2480] }
    ]
  });
  assert.equal(dual.nodes[0].role, "主应用(左)");
  assert.equal(dual.nodes[1].role, "分身(右)");

  // 2. Default 24-step budget allows 14-step flows + fast observeDelayMs clamping + nodeId stuckHint
  const bridge = createBridge();
  const actPayloads = [];
  let step = 0;
  let sawRulerSwitchHint = false;
  const fakeLlm = {
    async listProviders() { return [{ id: "deepseek" }]; },
    async listModels() { return [{ id: "deepseek-flash", inputModalities: ["text", "image"] }]; },
    async *stream(opts) {
      step++;
      if (step === 3) {
        const lastTool = opts.messages[opts.messages.length - 1];
        const parsed = JSON.parse(lastTool.content[0].text);
        if (typeof parsed.stuckHint === "string" && parsed.stuckHint.includes("click(rx, ry)") && parsed.stuckHint.includes("1–9")) {
          sawRulerSwitchHint = true;
        }
      }
      if (step === 1) {
        yield { type: "block-end", index: 0, block: { type: "tool-call", id: `s${step}`, name: "phone_act", arguments: JSON.stringify({ action: "launch_app", appName: "企业微信" }) } };
      } else if (step === 2) {
        // Click using nodeId and return identical screen to trigger stuckHint; observeDelayMs=5000 must clamp to 1500
        yield { type: "block-end", index: 0, block: { type: "tool-call", id: `s${step}`, name: "phone_act", arguments: JSON.stringify({ action: "click", nodeId: "n1", observeDelayMs: 5000 }) } };
      } else if (step === 3) {
        // Default click delay should be 220ms
        yield { type: "block-end", index: 0, block: { type: "tool-call", id: `s${step}`, name: "phone_act", arguments: JSON.stringify({ action: "click", rx: 500, ry: 600 }) } };
      } else if (step === 4) {
        // Default swipe delay should be 180ms
        yield { type: "block-end", index: 0, block: { type: "tool-call", id: `s${step}`, name: "phone_act", arguments: JSON.stringify({ action: "swipe", rx1: 500, ry1: 750, rx2: 500, ry2: 250 }) } };
      } else if (step <= 14) {
        yield { type: "block-end", index: 0, block: { type: "tool-call", id: `s${step}`, name: "phone_act", arguments: JSON.stringify({ action: "click", rx: 500, ry: 500 }) } };
      } else {
        yield { type: "block-end", index: 0, block: { type: "tool-call", id: `s${step}`, name: "phone_done", arguments: JSON.stringify({ summary: "已完成14步打卡任务" }) } };
      }
      yield { type: "finish", reason: { kind: "tool-calls" } };
    }
  };

  const agent = createVoiceAgent({ bridge, getLlm: () => fakeLlm, launchRetryWaitMs: 0 });
  let running = true;
  let phoneStep = 0;
  const phone = (async () => {
    while (running) {
      const polled = await handlePhoneAction(bridge, { action: "poll", device: dev, timeoutMs: 100 }, agent);
      const c = polled.command;
      if (!c) continue;
      if (c.type === "notify") {
        await handlePhoneAction(bridge, { action: "result", id: c.id, ok: true, data: { shown: true } }, agent);
      } else if (c.type === "act") {
        phoneStep++;
        actPayloads.push(c.payload);
        // Step 1 (launch_app) & Step 2 (click nodeId) return identical tree to verify stuckHint switches to rx/ry
        const label = phoneStep <= 2 ? "上班打卡" : `页面状态${phoneStep}`;
        await handlePhoneAction(bridge, {
          action: "result",
          id: c.id,
          ok: true,
          data: {
            action: c.payload.action,
            done: true,
            package: "com.tencent.wework",
            observation: {
              package: "com.tencent.wework",
              screen: [1260, 2800],
              nodes: [{ id: "n1", text: label, clickable: true, bounds: [300, 1200, 960, 1400] }]
            }
          }
        }, agent);
      }
    }
  })();

  try {
    const start = await handlePhoneAction(bridge, { action: "voice_task", text: "去企业微信打卡" }, agent);
    assert.equal(start.ok, true);
    const fin = await agent.waitActive();
    assert.equal(fin.status, "done");
    assert.equal(fin.steps, 15);
    assert.equal(fin.reply, "已完成14步打卡任务");
    assert.equal(sawRulerSwitchHint, true);
    assert.equal(actPayloads[0].observeDelayMs, 950);
    assert.equal(actPayloads[1].observeDelayMs, 1500);
    assert.equal(actPayloads[2].observeDelayMs, 220);
    assert.equal(actPayloads[3].observeDelayMs, 180);
  } finally {
    running = false;
    await phone;
    bridge.dispose();
  }
});

test("v1.4.0: result_attachment single-shot bulk upload, phone_act_batch, pixelSig and lastTap crosshair", async () => {
  // 1. result_attachment reads full JSON payload from file attachment (single-shot over cloud relay)
  const bridge = createBridge();
  const pending = bridge.enqueueCommand("observe", { includeScreenshot: true }, 5000);
  const polled = await handlePhoneAction(bridge, { action: "poll", device: dev, timeoutMs: 100 });
  const bigShot = "A".repeat(45_000);
  const tmpFile = path.join(os.tmpdir(), `pb-att-${Date.now()}.json`);
  fs.writeFileSync(
    tmpFile,
    JSON.stringify({
      ok: true,
      data: {
        package: "com.tencent.wework",
        screen: [1260, 2800],
        pixelSig: "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
        nodes: [{ id: "n1", text: "打卡", clickable: true, bounds: [400, 1800, 860, 2000] }],
        screenshotBase64: bigShot,
        screenshotMime: "image/jpeg"
      }
    }),
    "utf8"
  );
  try {
    const res = await handlePhoneAction(
      bridge,
      { action: "result_attachment", id: polled.command.id },
      null,
      {
        attachments: [{ type: "file", attachment: { id: "att-file-1", path: tmpFile } }],
        attachmentsStore: { fileHostPath: (ref) => ref.path }
      }
    );
    assert.equal(res.ok, true);
    assert.equal(res.attached, true);
    const data = await pending;
    assert.equal(data.screenshotBase64, bigShot);
    assert.equal(data.pixelSig.length, 64);
  } finally {
    try { fs.unlinkSync(tmpFile); } catch {}
    bridge.dispose();
  }

  // 2. phone_act_batch + pixelSig prevents false stuckHint + genuine stuck forwards lastTapRx/lastTapRy
  const b2 = createBridge();
  const savedImages = [];
  const fakeAttachments = {
    async saveImage(input) {
      savedImages.push(input);
      return { id: `img-${savedImages.length}`, mediaType: input.mediaType };
    }
  };
  let llmStep = 0;
  let sawBatchResult = false;
  let sawPixelChangedNoStuck = false;
  let observedLastTap = null;
  const fakeLlm = {
    async listProviders() { return [{ id: "deepseek" }]; },
    async listModels() { return [{ id: "deepseek-flash", inputModalities: ["text", "image"] }]; },
    async *stream(opts) {
      llmStep++;
      if (llmStep === 1) {
        yield {
          type: "block-end",
          index: 0,
          block: {
            type: "tool-call",
            id: "b1",
            name: "phone_act_batch",
            arguments: JSON.stringify({
              steps: [
                { action: "click", nodeId: "n1" },
                { action: "input_text", text: "打卡" },
                { action: "click", rx: 880, ry: 120 }
              ]
            })
          }
        };
      } else if (llmStep === 2) {
        const prev = JSON.parse(opts.messages[opts.messages.length - 1].content[0].text);
        if (prev.completedSteps === 3) sawBatchResult = true;
        yield {
          type: "block-end",
          index: 0,
          block: { type: "tool-call", id: "b2", name: "phone_act", arguments: JSON.stringify({ action: "click", rx: 520, ry: 740, includeScreenshot: true }) }
        };
      } else if (llmStep === 3) {
        const prev = JSON.parse(opts.messages[opts.messages.length - 1].content[0].text);
        if (prev.pixelChanged === true && !prev.stuckHint) sawPixelChangedNoStuck = true;
        yield {
          type: "block-end",
          index: 0,
          block: { type: "tool-call", id: "b3", name: "phone_act", arguments: JSON.stringify({ action: "click", rx: 333, ry: 777 }) }
        };
      } else {
        yield {
          type: "block-end",
          index: 0,
          block: { type: "tool-call", id: "b4", name: "phone_done", arguments: JSON.stringify({ summary: "极速连招与红点纠偏验证通过" }) }
        };
      }
      yield { type: "finish", reason: { kind: "tool-calls" } };
    }
  };
  const agent = createVoiceAgent({ bridge: b2, getLlm: () => fakeLlm, getAttachments: () => fakeAttachments, launchRetryWaitMs: 0 });
  let running = true;
  const fakeJpeg = Buffer.from([0xff, 0xd8, 0xff, 0xd9]).toString("base64");
  const sameNode = [{ id: "n1", text: "小程序画布", clickable: true, bounds: [0, 0, 1080, 2400] }];
  let actCount = 0;
  const phone = (async () => {
    while (running) {
      const polledCmd = await handlePhoneAction(b2, { action: "poll", device: dev, timeoutMs: 100 }, agent);
      const c = polledCmd.command;
      if (!c) continue;
      if (c.type === "notify") {
        await handlePhoneAction(b2, { action: "result", id: c.id, ok: true, data: { shown: true } }, agent);
      } else if (c.type === "act_batch") {
        await handlePhoneAction(b2, {
          action: "result",
          id: c.id,
          ok: true,
          data: {
            action: "act_batch",
            done: true,
            completedSteps: c.payload.steps.length,
            totalSteps: c.payload.steps.length,
            observation: {
              package: "com.tencent.mm",
              screen: [1080, 2400],
              pixelSig: "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
              nodes: sameNode,
              screenshotBase64: fakeJpeg,
              screenshotMime: "image/jpeg"
            }
          }
        }, agent);
      } else if (c.type === "act") {
        actCount++;
        const nextSig = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        await handlePhoneAction(b2, {
          action: "result",
          id: c.id,
          ok: true,
          data: {
            action: "click",
            done: true,
            resolvedTap: [c.payload.rx, c.payload.ry],
            observation: {
              package: "com.tencent.mm",
              screen: [1080, 2400],
              pixelSig: nextSig,
              nodes: sameNode,
              ...(c.payload.observeScreenshot ? { screenshotBase64: fakeJpeg, screenshotMime: "image/jpeg" } : {})
            }
          }
        }, agent);
      } else if (c.type === "observe") {
        if (Number.isFinite(c.payload.lastTapRx) && Number.isFinite(c.payload.lastTapRy)) {
          observedLastTap = [c.payload.lastTapRx, c.payload.lastTapRy];
        }
        await handlePhoneAction(b2, {
          action: "result",
          id: c.id,
          ok: true,
          data: {
            package: "com.tencent.mm",
            screen: [1080, 2400],
            pixelSig: "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            nodes: sameNode,
            screenshotBase64: fakeJpeg,
            screenshotMime: "image/jpeg"
          }
        }, agent);
      }
    }
  })();
  try {
    const start = await handlePhoneAction(b2, { action: "voice_task", text: "搜索并打卡" }, agent);
    assert.equal(start.ok, true);
    const fin = await agent.waitActive();
    assert.equal(fin.status, "done");
    assert.equal(sawBatchResult, true);
    assert.equal(sawPixelChangedNoStuck, true);
    assert.deepEqual(observedLastTap, [333, 777]);
  } finally {
    running = false;
    await phone;
    b2.dispose();
  }
});

test("v1.4.0: brief_summarize distills long replies via inline text or file attachment", async () => {
  const bridge = createBridge();
  let capturedPrompt = "";
  const fakeLlm = {
    async listProviders() { return [{ id: "deepseek" }]; },
    async listModels() { return [{ id: "deepseek-flash", reasoning: { efforts: ["off", "low"] } }]; },
    async *stream(opts) {
      capturedPrompt = opts.messages[0].content[0].text;
      yield {
        type: "block-end",
        index: 0,
        block: { type: "text", text: "已经打包验证通过，没有报错。有两个方案：选一是直接发布推荐，选二是本地再测，直接说选几就行。" }
      };
      yield { type: "finish", reason: { kind: "stop" } };
    }
  };
  const agent = createVoiceAgent({ bridge, getLlm: () => fakeLlm });

  // 1. Inline short text
  const r1 = await handlePhoneAction(bridge, { action: "brief_summarize", text: "已完成测试，选1发布，选2不发", kind: "reply" }, agent);
  assert.equal(r1.ok, true);
  assert.equal(r1.model, "deepseek-flash");
  assert.ok(r1.brief.includes("已经打包验证通过"));

  // 2. Large reply carried via file attachment (bypasses 2048-char commands/execute line cap)
  const longText = "这是一份超长工程总结。".repeat(300) + "\n- [1] (推荐) 立即发布\n- [2] 暂缓";
  const tmpFile = path.join(os.tmpdir(), `pb-brief-${Date.now()}.json`);
  fs.writeFileSync(tmpFile, JSON.stringify({ text: longText }), "utf8");
  try {
    const r2 = await handlePhoneAction(
      bridge,
      { action: "brief_summarize", kind: "reply" },
      agent,
      {
        attachments: [{ type: "file", attachment: { id: "brief-att", path: tmpFile } }],
        attachmentsStore: { fileHostPath: (ref) => ref.path }
      }
    );
    assert.equal(r2.ok, true);
    assert.ok(capturedPrompt.includes("这是一份超长工程总结"));
    assert.ok(capturedPrompt.includes("立即发布"));
  } finally {
    try { fs.unlinkSync(tmpFile); } catch {}
    bridge.dispose();
  }
});

test("safeSlice never splits UTF-16 emoji surrogate pairs in phone-bridge text truncation", () => {
  const s = "A".repeat(87) + "🎄B";
  const cut = safeSlice(s, 88);
  assert.equal(cut.isWellFormed(), true);
  assert.equal(cut, "A".repeat(87));
  assert.equal(safeSlice("hi\ud83c", 10).isWellFormed(), true);
});

test("phone_wait(observeAfter: true) updates full visionState and auto-attaches screenshot for sparse/vision apps", async () => {
  const bridge = createBridge();
  const savedImages = [];
  const fakeAttachments = {
    async saveImage(input) {
      savedImages.push(input);
      return { attachmentId: `att-wait-${savedImages.length}`, mediaType: input.mediaType };
    }
  };
  let step = 0;
  let sawWaitAutoShot = false;
  let sawPixelChangedAfterWait = false;
  let observedStuckTap = null;
  const fakeJpeg = Buffer.from([0xff, 0xd8, 0xff, 0xd9]).toString("base64");
  const newPixelSig = "2222222222222222222222222222222222222222222222222222222222222222";
  const waitPixelSig = "1111111111111111111111111111111111111111111111111111111111111111";

  const fakeLlm = {
    async listProviders() { return [{ id: "deepseek" }]; },
    async listModels() { return [{ id: "deepseek-flash", inputModalities: ["text", "image"] }]; },
    async *stream(opts) {
      step++;
      if (step === 1) {
        // First wait on a sparse WeChat mini-program page after package switch -> must auto-attach screenshot
        yield {
          type: "block-end",
          index: 0,
          block: { type: "tool-call", id: "wt1", name: "phone_wait", arguments: JSON.stringify({ ms: 100, observeAfter: true }) }
        };
      } else if (step === 2) {
        const lastTool = opts.messages[opts.messages.length - 1];
        sawWaitAutoShot = lastTool.content.some((b) => b.type === "image");
        // Click nodeId "n_after" whose coords ONLY exist if phone_wait called rememberObservation
        yield {
          type: "block-end",
          index: 0,
          block: { type: "tool-call", id: "wt2", name: "phone_act", arguments: JSON.stringify({ action: "click", nodeId: "n_after" }) }
        };
      } else if (step === 3) {
        // Because phone_wait saved waitPixelSig and click returned newPixelSig, it must NOT falsely report stuckHint
        const parsed = JSON.parse(opts.messages[opts.messages.length - 1].content[0].text);
        sawPixelChangedAfterWait = parsed.pixelChanged === true && !parsed.stuckHint;
        // Now click n_after again with identical tree AND identical pixelSig -> stuck should report lastTap from phone_wait's n_after coords!
        yield {
          type: "block-end",
          index: 0,
          block: { type: "tool-call", id: "wt3", name: "phone_act", arguments: JSON.stringify({ action: "click", nodeId: "n_after" }) }
        };
      } else {
        yield {
          type: "block-end",
          index: 0,
          block: { type: "tool-call", id: "wt4", name: "phone_done", arguments: JSON.stringify({ summary: "等待后记忆与自动截屏正常" }) }
        };
      }
      yield { type: "finish", reason: { kind: "tool-calls" } };
    }
  };

  const agent = createVoiceAgent({ bridge, getLlm: () => fakeLlm, getAttachments: () => fakeAttachments, launchRetryWaitMs: 0 });
  const waitNodes = [{ id: "n_after", text: "加载完成按钮", clickable: true, bounds: [200, 1000, 800, 1200] }]; // center p=[500, 550] on 1000x2000
  let running = true;
  let actCount = 0;
  const observeCalls = [];
  const phone = (async () => {
    while (running) {
      const polled = await handlePhoneAction(bridge, { action: "poll", device: dev, timeoutMs: 100 }, agent);
      const c = polled.command;
      if (!c) continue;
      if (c.type === "notify") {
        await handlePhoneAction(bridge, { action: "result", id: c.id, ok: true, data: { shown: true } }, agent);
      } else if (c.type === "observe") {
        observeCalls.push(c.payload);
        if (Number.isFinite(c.payload.lastTapRx) && Number.isFinite(c.payload.lastTapRy)) {
          observedStuckTap = [c.payload.lastTapRx, c.payload.lastTapRy];
        }
        const sig = actCount === 0 ? waitPixelSig : newPixelSig;
        await handlePhoneAction(bridge, {
          action: "result",
          id: c.id,
          ok: true,
          data: {
            package: "com.tencent.mm",
            screen: [1000, 2000],
            pixelSig: sig,
            nodes: waitNodes,
            ...(c.payload.includeScreenshot ? { screenshotBase64: fakeJpeg, screenshotMime: "image/jpeg" } : {})
          }
        }, agent);
      } else if (c.type === "act") {
        actCount++;
        await handlePhoneAction(bridge, {
          action: "result",
          id: c.id,
          ok: true,
          data: {
            action: "click",
            done: true,
            observation: {
              package: "com.tencent.mm",
              screen: [1000, 2000],
              pixelSig: newPixelSig,
              nodes: waitNodes
            }
          }
        }, agent);
      }
    }
  })();

  try {
    const start = await handlePhoneAction(bridge, { action: "voice_task", text: "等页面加载完点按钮", currentPackage: "com.bbk.launcher2" }, agent);
    assert.equal(start.ok, true);
    const fin = await agent.waitActive();
    assert.equal(fin.status, "done");
    assert.equal(sawWaitAutoShot, true);
    assert.equal(sawPixelChangedAfterWait, true);
    assert.deepEqual(observedStuckTap, [500, 550]);
    assert.equal(observeCalls[0].includeScreenshot, false);
    assert.equal(observeCalls[1].includeScreenshot, true);
    assert.equal(fin.trace[0].screenshot, true);
  } finally {
    running = false;
    await phone;
    bridge.dispose();
  }
});

test("cachedRoute invalidates and seamlessly switches to fallback model on primary error", async () => {
  const bridge = createBridge();
  const calls = [];
  const fakeAttachments = {
    async saveImage(input) {
      return { attachmentId: "att-route-1", mediaType: input.mediaType };
    }
  };
  const fakeLlm = {
    async listProviders() { return [{ id: "deepseek" }, { id: "backup" }]; },
    async listModels(pid) {
      if (pid === "deepseek") return [{ id: "deepseek-flash", inputModalities: ["text", "image"] }];
      if (pid === "backup") return [{ id: "backup-flash", inputModalities: ["text"] }];
      return [];
    },
    async *stream(opts) {
      calls.push({ provider: opts.provider, model: opts.model, purpose: opts.purpose });
      if (opts.provider === "deepseek" && opts.model === "deepseek-flash") {
        // First call returns stream-level error finish; brief call throws directly
        if (opts.purpose === "phone-brief-summary") {
          throw new Error("HTTP 429 rate limited");
        }
        yield { type: "finish", reason: { kind: "error", failure: { status: 402, message: "insufficient balance" } } };
        return;
      }
      if (opts.purpose === "phone-brief-summary") {
        yield { type: "block-end", index: 0, block: { type: "text", text: "已切换到备用模型完成播报。" } };
        yield { type: "finish", reason: { kind: "stop" } };
        return;
      }
      // Verify any lingering image blocks were stripped after switching to text-only backup model
      for (const msg of opts.messages) {
        if (Array.isArray(msg.content)) {
          assert.equal(msg.content.some((b) => b.type === "image"), false);
        }
      }
      yield { type: "block-end", index: 0, block: { type: "tool-call", id: "fb1", name: "phone_done", arguments: JSON.stringify({ summary: "备用模型接管成功" }) } };
      yield { type: "finish", reason: { kind: "tool-calls" } };
    }
  };

  // resolveFastRoute respects excludedKeys and skips excluded fallback too
  const skipped = await resolveFastRoute(
    fakeLlm,
    () => ({ provider: "deepseek", model: "deepseek-flash" }),
    new Set(["deepseek/deepseek-flash"])
  );
  assert.deepEqual(skipped, { provider: "backup", model: "backup-flash", supportsImage: false });
  const exhausted = await resolveFastRoute(
    fakeLlm,
    () => ({ provider: "backup", model: "backup-flash" }),
    new Set(["deepseek/deepseek-flash", "backup/backup-flash"])
  );
  assert.equal(exhausted, null);

  const agent = createVoiceAgent({ bridge, getLlm: () => fakeLlm, getAttachments: () => fakeAttachments, launchRetryWaitMs: 0 });
  let running = true;
  const phone = (async () => {
    while (running) {
      const polled = await handlePhoneAction(bridge, { action: "poll", device: dev, timeoutMs: 100 }, agent);
      if (polled.command?.type === "notify") {
        await handlePhoneAction(bridge, { action: "result", id: polled.command.id, ok: true, data: { shown: true } }, agent);
      }
    }
  })();

  try {
    // 1. Voice task switches from failing deepseek/deepseek-flash to backup/backup-flash and disables vision
    const start = await handlePhoneAction(bridge, { action: "voice_task", text: "测试自动切换模型" }, agent);
    assert.equal(start.ok, true);
    assert.equal(start.route.model, "deepseek-flash");
    const fin = await agent.waitActive();
    assert.equal(fin.status, "done");
    assert.equal(fin.reply, "备用模型接管成功");
    assert.equal(fin.route.provider, "backup");
    assert.equal(fin.route.model, "backup-flash");
    assert.equal(fin.visionEnabled, false);
    assert.equal(agent.getStatus().cachedRoute.model, "backup-flash");

    // 2. Subsequent task uses cached backup route directly without hitting dead primary again
    const nextStart = await handlePhoneAction(bridge, { action: "voice_task", text: "再次执行" }, agent);
    assert.equal(nextStart.route.model, "backup-flash");
    await agent.waitActive();

    // 3. summarizeBrief also invalidates failing route and retries with fallback
    const agent2 = createVoiceAgent({ bridge, getLlm: () => fakeLlm, launchRetryWaitMs: 0 });
    const briefRes = await handlePhoneAction(bridge, { action: "brief_summarize", text: "一段需要播报的长回复" }, agent2);
    assert.equal(briefRes.ok, true);
    assert.equal(briefRes.model, "backup-flash");
    assert.equal(briefRes.brief, "已切换到备用模型完成播报。");
    assert.equal(agent2.getStatus().cachedRoute.model, "backup-flash");
  } finally {
    running = false;
    await phone;
    bridge.dispose();
  }
});

test("stale long-poll waiter on dead socket re-delivers unacked command on next live poll instead of timing out", async () => {
  let fakeNow = 1000;
  const b = createBridge({ now: () => fakeNow, redeliverAfterMs: 1200 });
  // Dead LAN socket opened a long-poll waiter before dying
  const deadPollPromise = b.handlePoll(dev, 12000);
  fakeNow += 200;
  // Command arrives and wakes the dead waiter (phone never actually receives deadPollPromise)
  const cmdPromise = b.enqueueCommand("act", { action: "launch_app", appName: "京东" }, 45000);
  const swallowed = await deadPollPromise;
  assert.equal(swallowed.type, "act");

  // Too-early racing poll (< redeliverAfterMs) does not duplicate prematurely
  fakeNow += 300;
  const earlyPoll = await b.handlePoll(dev, 20);
  assert.equal(earlyPoll, null);

  // Live poll arrives after redeliverAfterMs -> immediately recovers the exact same command id!
  fakeNow += 1100;
  const recovered = await b.handlePoll(dev, 100);
  assert.ok(recovered);
  assert.equal(recovered.id, swallowed.id);
  assert.equal(recovered.payload.appName, "京东");

  b.handleResult(recovered.id, true, { action: "launch_app", package: "com.jingdong.app.mall", done: true });
  const out = await cmdPromise;
  assert.equal(out.package, "com.jingdong.app.mall");
  b.dispose();
});

test("vivo appfilter jump dialog auto-approves, JD auto-attaches vision, and click/batch send fallback coordinates", async () => {
  const bridge = createBridge();
  const fakeJpeg = Buffer.from([0xff, 0xd8, 0xff, 0xd9]).toString("base64");
  const fakeAttachments = {
    async saveImage(input) {
      return { attachmentId: "att-jd-1", mediaType: input.mediaType };
    }
  };
  let turn = 0;
  let sawAutoApprovedJd = false;
  let sawBlockedHint = false;
  const fakeLlm = {
    async listProviders() { return [{ id: "deepseek" }]; },
    async listModels() { return [{ id: "deepseek-flash", inputModalities: ["text", "image"] }]; },
    async *stream(opts) {
      turn++;
      if (turn === 1) {
        yield {
          type: "block-end",
          index: 0,
          block: {
            type: "tool-call",
            id: "jd1",
            name: "phone_act",
            arguments: JSON.stringify({ action: "launch_app", appName: "京东" })
          }
        };
      } else if (turn === 2) {
        const lastTool = opts.messages[opts.messages.length - 1];
        const parsed = JSON.parse(lastTool.content[0].text);
        if (parsed.autoApprovedJump && parsed.observation?.package === "com.jingdong.app.mall") {
          sawAutoApprovedJd = true;
        }
        yield {
          type: "block-end",
          index: 0,
          block: {
            type: "tool-call",
            id: "jd2",
            name: "phone_act_batch",
            arguments: JSON.stringify({
              steps: [
                { action: "click", nodeId: "n1" },
                { action: "input_text", text: "阿卡波糖" },
                { action: "click", nodeId: "n2" }
              ]
            })
          }
        };
      } else if (turn === 3) {
        // Also verify OEM background-launch block hint when launch_app stays in com.bslab.dshmuscle
        yield {
          type: "block-end",
          index: 0,
          block: {
            type: "tool-call",
            id: "jd3",
            name: "phone_act",
            arguments: JSON.stringify({ action: "launch_app", packageName: "com.blocked.demo" })
          }
        };
      } else {
        const lastTool = opts.messages[opts.messages.length - 1];
        const parsed = JSON.parse(lastTool.content[0].text);
        if (typeof parsed.launchBlockedHint === "string" && parsed.launchBlockedHint.includes("home")) {
          sawBlockedHint = true;
        }
        yield {
          type: "block-end",
          index: 0,
          block: {
            type: "tool-call",
            id: "jd4",
            name: "phone_done",
            arguments: JSON.stringify({ summary: "已在京东搜索阿卡波糖" })
          }
        };
      }
      yield { type: "finish", reason: { kind: "tool-calls" } };
    }
  };

  const agent = createVoiceAgent({ bridge, getLlm: () => fakeLlm, getAttachments: () => fakeAttachments, launchRetryWaitMs: 0 });
  let running = true;
  let autoAllowPayload = null;
  let batchPayload = null;
  const jdNodes = [
    { id: "n1", text: "搜索阿卡波糖", viewId: "com.jingdong.app.mall:id/search_box", clickable: true, bounds: [100, 120, 820, 200] },
    { id: "n2", text: "搜索", viewId: "com.jingdong.app.mall:id/search_btn", clickable: true, bounds: [830, 120, 960, 200] }
  ];
  const phone = (async () => {
    while (running) {
      const polled = await handlePhoneAction(bridge, { action: "poll", device: dev, timeoutMs: 80 }, agent);
      const c = polled.command;
      if (!c) continue;
      if (c.type === "notify") {
        await handlePhoneAction(bridge, { action: "result", id: c.id, ok: true, data: { shown: true } }, agent);
      } else if (c.type === "observe") {
        await handlePhoneAction(bridge, {
          action: "result",
          id: c.id,
          ok: true,
          data: {
            package: "com.jingdong.app.mall",
            screen: [1000, 2000],
            nodes: jdNodes,
            ...(c.payload.includeScreenshot ? { screenshotBase64: fakeJpeg, screenshotMime: "image/jpeg" } : {})
          }
        }, agent);
      } else if (c.type === "act") {
        if (c.payload.action === "launch_app" && c.payload.appName === "京东") {
          // Simulate vivo OriginOS intercepting background launch with com.vivo.appfilter
          await handlePhoneAction(bridge, {
            action: "result",
            id: c.id,
            ok: true,
            data: {
              action: "launch_app",
              package: "com.jingdong.app.mall",
              done: true,
              observation: {
                package: "com.vivo.appfilter",
                screen: [1000, 2000],
                nodes: [
                  { id: "n1", text: "取消", clickable: true, bounds: [120, 1420, 460, 1540] },
                  { id: "n2", text: "允许", clickable: true, bounds: [540, 1420, 880, 1540] }
                ]
              }
            }
          }, agent);
        } else if (c.payload.action === "click") {
          autoAllowPayload = c.payload;
          await handlePhoneAction(bridge, {
            action: "result",
            id: c.id,
            ok: true,
            data: {
              action: "click",
              done: true,
              observation: {
                package: "com.jingdong.app.mall",
                screen: [1000, 2000],
                nodes: jdNodes
              }
            }
          }, agent);
        } else if (c.payload.action === "launch_app" && c.payload.packageName === "com.blocked.demo") {
          await handlePhoneAction(bridge, {
            action: "result",
            id: c.id,
            ok: true,
            data: {
              action: "launch_app",
              package: "com.blocked.demo",
              done: true,
              observation: {
                package: "com.bslab.dshmuscle",
                screen: [1000, 2000],
                nodes: [{ id: "n1", text: "DSH Muscle Go", clickable: true, bounds: [40, 80, 400, 150] }]
              }
            }
          }, agent);
        }
      } else if (c.type === "act_batch") {
        batchPayload = c.payload;
        await handlePhoneAction(bridge, {
          action: "result",
          id: c.id,
          ok: true,
          data: {
            completed: 3,
            total: 3,
            observation: {
              package: "com.jingdong.app.mall",
              screen: [1000, 2000],
              nodes: [{ id: "n1", text: "拜唐苹 阿卡波糖片 50mg*30片", clickable: true, bounds: [40, 280, 960, 520] }]
            }
          }
        }, agent);
      }
    }
  })();

  try {
    const start = await handlePhoneAction(bridge, { action: "voice_task", text: "打开京东，搜索阿卡波糖。" }, agent);
    assert.equal(start.ok, true);
    const fin = await agent.waitActive();
    assert.equal(fin.status, "done");
    assert.equal(sawAutoApprovedJd, true);
    assert.equal(sawBlockedHint, true);
    assert.ok(autoAllowPayload);
    assert.equal(autoAllowPayload.nodeId, "n2");
    assert.equal(autoAllowPayload.fallbackText, "允许");
    assert.deepEqual([autoAllowPayload.fallbackRx, autoAllowPayload.fallbackRy], [710, 740]);
    // JD is in AUTO_VISION_PACKAGES -> screenshot automatically attached on Step 1 landing!
    assert.equal(fin.trace[0].screenshot, true);
    // Batch steps carrying nodeId automatically carry fallbackRx/Ry/Text/ViewId
    assert.ok(batchPayload);
    assert.deepEqual([batchPayload.steps[0].fallbackRx, batchPayload.steps[0].fallbackRy], [460, 80]);
    assert.equal(batchPayload.steps[0].fallbackText, "搜索阿卡波糖");
    assert.equal(batchPayload.steps[0].fallbackViewId, "search_box");
    assert.deepEqual([batchPayload.steps[2].fallbackRx, batchPayload.steps[2].fallbackRy], [895, 80]);
    assert.equal(batchPayload.steps[2].fallbackText, "搜索");
  } finally {
    running = false;
    await phone;
    bridge.dispose();
  }
});

test("v2.1.2: blocks slow ACP/CLI providers, pre-observes active app at step 0, auto-screenshots open_search/forms and elevates effort on same channel", async () => {
  // 1. Explicitly blacklist agy/antigravity/omni/codex/claude-code even when no deepseek model exists
  const onlySlow = {
    async listProviders() { return [{ id: "agy" }, { id: "antigravity" }, { id: "omni-pool" }, { id: "codex" }, { id: "claude-code" }]; },
    async listModels() { return [{ id: "deepseek-flash" }]; }
  };
  assert.equal(await resolveFastRoute(onlySlow), null);
  assert.equal(await resolveFastRoute(null, () => ({ provider: "omni-free", model: "gemini-4" })), null);

  // 2. compactObservation retains role, checked, and checkable flag 'k'
  const formCompact = compactObservation({
    package: "com.jingdong.app.mall",
    screen: [1000, 2000],
    nodes: [
      { id: "n1", text: "2型糖尿病", checkable: true, checked: true, clickable: true, role: "表单选项", bounds: [40, 600, 300, 680] },
      { id: "n2", text: "阿卡波糖", clickable: true, role: "搜索框", bounds: [60, 100, 900, 190] }
    ]
  });
  assert.equal(formCompact.nodes[0].role, "搜索框");
  assert.equal(formCompact.nodes[1].role, "表单选项");
  assert.equal(formCompact.nodes[1].checked, true);
  assert.ok(formCompact.nodes[1].f.includes("k"));
  assert.equal(looksLikeFormOrMedicalScreen({ nodes: [{ t: "请选择用药人" }] }), true);
  assert.equal(looksLikeFormOrMedicalScreen({ nodes: [{ t: "商品详情" }] }), false);
  assert.ok(VOICE_AGENT_ACTIONS.includes("open_search"));
  assert.ok(VOICE_AGENT_ACTIONS.includes("navigate_home"));

  // 3. Step 0 pre-observe + open_search auto-screenshot + dynamic same-channel effort elevation (off -> low)
  const bridge = createBridge();
  const savedImages = [];
  const seenEfforts = [];
  const fakeJpeg = Buffer.from("jpeg-v212").toString("base64");
  const fakeAttachments = {
    async saveImage(input) {
      savedImages.push(input);
      return { attachmentId: `att-v212-${savedImages.length}`, mediaType: input.mediaType };
    }
  };
  let turn = 0;
  let sawStep0Image = false;
  let sawStep0Json = false;
  let sawOpenSearchShot = false;
  const fakeLlm = {
    async listProviders() { return [{ id: "agy" }, { id: "deepseek" }]; },
    async listModels(pid) {
      if (pid === "agy") return [{ id: "deepseek-flash" }];
      return [{
        id: "deepseek-flash",
        inputModalities: ["text", "image"],
        reasoning: { efforts: [{ id: "off" }, { id: "low" }, { id: "high" }] }
      }];
    },
    async *stream(opts) {
      turn++;
      seenEfforts.push(opts.reasoningEffort);
      assert.equal(opts.provider, "deepseek");
      assert.equal(opts.model, "deepseek-flash");
      if (turn === 1) {
        const firstUser = opts.messages[0];
        sawStep0Json = firstUser.content.some((b) => b.type === "text" && b.text.includes("当前屏幕初始状态"));
        sawStep0Image = firstUser.content.some((b) => b.type === "image");
        yield {
          type: "block-end",
          index: 0,
          block: {
            type: "tool-call",
            id: "s1",
            name: "phone_act",
            arguments: JSON.stringify({ action: "open_search", appName: "京东", query: "阿卡波糖", submit: true })
          }
        };
      } else if (turn === 2) {
        const toolMsg = opts.messages[opts.messages.length - 1];
        sawOpenSearchShot = toolMsg.content.some((b) => b.type === "image");
        yield {
          type: "block-end",
          index: 0,
          block: { type: "tool-call", id: "s2", name: "phone_done", arguments: JSON.stringify({ summary: "已完成搜索" }) }
        };
      }
      yield { type: "finish", reason: { kind: "tool-calls" } };
    }
  };

  // Verify resolveStepReasoningEffort directly too
  const probedRoute = await resolveFastRoute(fakeLlm);
  assert.equal(probedRoute.reasoningEffort, "off");
  assert.equal(resolveStepReasoningEffort(probedRoute, false), "off");
  assert.equal(resolveStepReasoningEffort(probedRoute, true), "low");

  const agent = createVoiceAgent({ bridge, getLlm: () => fakeLlm, getAttachments: () => fakeAttachments, launchRetryWaitMs: 0 });
  let running = true;
  const normalJdNodes = [
    { id: "n1", text: "商品列表", clickable: true, bounds: [20, 200, 980, 400] },
    ...Array.from({ length: 12 }, (_, idx) => ({
      id: `n${idx + 2}`,
      text: `商品${idx + 1}`,
      clickable: true,
      bounds: [20, 420 + idx * 90, 980, 500 + idx * 90]
    }))
  ];
  const formJdNodes = [
    { id: "f1", text: "补充问诊信息", bounds: [40, 120, 500, 200] },
    { id: "f2", text: "2型糖尿病", checkable: true, checked: false, clickable: true, bounds: [40, 300, 320, 380] },
    ...Array.from({ length: 12 }, (_, idx) => ({
      id: `f${idx + 3}`,
      text: `选项${idx + 1}`,
      clickable: true,
      bounds: [40, 420 + idx * 80, 400, 490 + idx * 80]
    }))
  ];
  const phone = (async () => {
    while (running) {
      const polled = await handlePhoneAction(bridge, { action: "poll", device: dev, timeoutMs: 80 }, agent);
      const c = polled.command;
      if (!c) continue;
      if (c.type === "notify") {
        await handlePhoneAction(bridge, { action: "result", id: c.id, ok: true, data: { shown: true } }, agent);
      } else if (c.type === "observe") {
        const useForm = turn >= 1;
        await handlePhoneAction(bridge, {
          action: "result",
          id: c.id,
          ok: true,
          data: {
            package: "com.jingdong.app.mall",
            screen: [1000, 2000],
            nodes: useForm ? formJdNodes : normalJdNodes,
            ...(c.payload.includeScreenshot ? { screenshotBase64: fakeJpeg, screenshotMime: "image/jpeg" } : {})
          }
        }, agent);
      } else if (c.type === "act") {
        assert.equal(c.payload.action, "open_search");
        assert.equal(c.payload.query, "阿卡波糖");
        assert.equal(c.payload.submit, true);
        await handlePhoneAction(bridge, {
          action: "result",
          id: c.id,
          ok: true,
          data: {
            action: "open_search",
            done: true,
            submitted: true,
            observation: {
              package: "com.jingdong.app.mall",
              screen: [1000, 2000],
              nodes: formJdNodes
            }
          }
        }, agent);
      }
    }
  })();

  try {
    const start = await handlePhoneAction(bridge, { action: "voice_task", text: "再搜阿卡波糖", currentPackage: "com.jingdong.app.mall" }, agent);
    assert.equal(start.ok, true);
    const fin = await agent.waitActive();
    assert.equal(fin.status, "done");
    assert.equal(fin.initialObserved, true);
    assert.equal(sawStep0Json, true);
    assert.equal(sawStep0Image, true);
    assert.equal(sawOpenSearchShot, true);
    // Step 1 normal JD page uses "off"; Step 2 medical form auto-elevates to "low" on same deepseek-flash channel
    assert.deepEqual(seenEfforts, ["off", "low"]);

    // Transient com.android.systemui during pre-launch window switch must skip step-0 pre-observe
    const startSysUi = await handlePhoneAction(bridge, { action: "voice_task", text: "再搜阿卡波糖", currentPackage: "com.android.systemui" }, agent);
    assert.equal(startSysUi.ok, true);
    const finSysUi = await agent.waitActive();
    assert.equal(Boolean(finSysUi.initialObserved), false);
  } finally {
    running = false;
    await phone;
    bridge.dispose();
  }
});
