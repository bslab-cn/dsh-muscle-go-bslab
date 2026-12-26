// DSH plugin entry: /phone-bridge slash command + local Unix socket HTTP API for the MCP server.
import fs from "node:fs";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import { createBridge, MAX_POLL_MS } from "./bridge-core.mjs";
import { createVoiceAgent } from "./voice-agent.mjs";

export const name = "phone-bridge";
export const inject = ["commands", "llm"];

export function defaultSocketPath() {
  return process.env.DSH_PHONE_BRIDGE_SOCK || path.join(os.homedir(), ".dsh", "phone-bridge.sock");
}

function readJson(req, limit = 8 * 1024 * 1024) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on("data", (c) => {
      size += c.length;
      if (size > limit) {
        reject(new Error("body too large"));
        req.destroy();
        return;
      }
      chunks.push(c);
    });
    req.on("end", () => {
      const raw = Buffer.concat(chunks).toString("utf8").trim();
      if (!raw) return resolve({});
      try {
        resolve(JSON.parse(raw));
      } catch {
        reject(new Error("invalid json"));
      }
    });
    req.on("error", reject);
  });
}

function send(res, status, body) {
  const text = JSON.stringify(body);
  res.writeHead(status, { "content-type": "application/json; charset=utf-8", "content-length": Buffer.byteLength(text) });
  res.end(text);
}

function errorBody(err) {
  return { ok: false, error: String(err?.message || err), code: err?.code || "error" };
}

function readOptionalService(ctx, serviceName) {
  try {
    if (typeof ctx?.get === "function") {
      const svc = ctx.get(serviceName);
      if (svc) return svc;
    }
  } catch {}
  try {
    return ctx?.[serviceName] ?? null;
  } catch {
    return null;
  }
}

async function readStreamToBuffer(stream) {
  const chunks = [];
  for await (const chunk of stream) {
    chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk));
  }
  return Buffer.concat(chunks);
}

/** 从 /phone-bridge 附带的 file attachment 中读取完整 UTF-8 载荷（绕过 commands/execute 2048 字符上限）。 */
export async function readFirstFileAttachmentText(attachments, attachmentsStore = null) {
  if (!Array.isArray(attachments) || attachments.length === 0) return null;
  const block = attachments.find((b) => b && b.type === "file" && b.attachment) || attachments[0];
  const att = block?.attachment ?? block;
  if (!att) return null;
  if (typeof att.text === "string") return att.text;
  if (Buffer.isBuffer(att.data)) return att.data.toString("utf8");
  if (typeof att.data === "string") return att.data;
  if (Buffer.isBuffer(att.buffer)) return att.buffer.toString("utf8");
  if (attachmentsStore && typeof attachmentsStore.fileHostPath === "function") {
    try {
      const hostPath = attachmentsStore.fileHostPath(att);
      if (hostPath && fs.existsSync(hostPath)) {
        return await fs.promises.readFile(hostPath, "utf8");
      }
    } catch {}
  }
  if (attachmentsStore && typeof attachmentsStore.readFileStream === "function") {
    try {
      const stream = attachmentsStore.readFileStream(att);
      const buf = await readStreamToBuffer(stream);
      return buf.toString("utf8");
    } catch {}
  }
  return null;
}

/** Handles one /phone-bridge JSON payload from the phone. Returns a plain object. */
export async function handlePhoneAction(bridge, payload, voiceAgent = null, extras = {}) {
  const action = payload?.action;
  switch (action) {
    case "poll": {
      const timeoutMs = Number(payload.timeoutMs ?? MAX_POLL_MS);
      const device = payload.device && typeof payload.device === "object" ? payload.device : payload;
      const command = await bridge.handlePoll(device, timeoutMs);
      return { ok: true, command };
    }
    case "result": {
      const matched = bridge.handleResult(payload.id, payload.ok === true, payload.data, payload.error);
      return matched ? { ok: true } : { ok: true, ignored: true };
    }
    case "result_attachment": {
      const rawText = await readFirstFileAttachmentText(extras.attachments, extras.attachmentsStore);
      if (!rawText) {
        return { ok: false, error: "missing or unreadable result attachment" };
      }
      let parsed;
      try {
        parsed = JSON.parse(rawText);
      } catch {
        bridge.handleResult(payload.id, false, undefined, "attached result json invalid");
        return { ok: false, error: "attached result json invalid" };
      }
      const cmdId = payload.id || parsed.id;
      const matched = bridge.handleResult(cmdId, parsed.ok === true, parsed.data, parsed.error);
      return matched ? { ok: true, attached: true } : { ok: true, attached: true, ignored: true };
    }
    case "result_chunk": {
      return bridge.handleResultChunk(payload.id, payload.seq, payload.total, payload.part);
    }
    case "cancel_task":
      voiceAgent?.cancelActive(payload.reason || "user stopped task");
      bridge.cancelPending(payload.reason || "user stopped task");
      return { ok: true, cancelled: true };
    case "emergency_stop":
      voiceAgent?.cancelActive("phone emergency stop");
      bridge.handleEmergencyStop(payload.reason || "phone emergency stop");
      return { ok: true };
    case "voice_task": {
      if (!voiceAgent) return { ok: false, error: "voice agent unavailable", code: "voice_agent_unavailable" };
      if (payload.autoResume === true && bridge.getStatus().emergencyStopped) {
        bridge.resume();
      }
      return voiceAgent.startTask({
        text: payload.text,
        currentPackage: payload.currentPackage ?? payload.device?.currentPackage ?? null,
        requestId: typeof payload.requestId === "string" ? payload.requestId : null
      });
    }
    case "voice_status":
      return { ok: true, ...(voiceAgent ? voiceAgent.getStatus() : { running: false, lastTask: null }) };
    case "brief_summarize": {
      if (!voiceAgent || typeof voiceAgent.summarizeBrief !== "function") {
        return { ok: false, error: "voice agent unavailable", code: "voice_agent_unavailable" };
      }
      let sourceText = typeof payload.text === "string" ? payload.text : "";
      if (!sourceText && Array.isArray(extras.attachments) && extras.attachments.length > 0) {
        const rawAtt = await readFirstFileAttachmentText(extras.attachments, extras.attachmentsStore);
        if (rawAtt) {
          try {
            const parsed = JSON.parse(rawAtt);
            sourceText = typeof parsed?.text === "string" ? parsed.text : rawAtt;
          } catch {
            sourceText = rawAtt;
          }
        }
      }
      return voiceAgent.summarizeBrief({ text: sourceText, kind: payload.kind || "reply" });
    }
    case "status":
      return {
        ok: true,
        ...bridge.getStatus(),
        ...(voiceAgent ? { voiceAgent: voiceAgent.getStatus() } : {})
      };
    default:
      return { ok: false, error: `unknown action: ${String(action)}` };
  }
}

export async function startBridgeServer(bridge, socketPath = defaultSocketPath(), voiceAgent = null, getMeta = null) {
  fs.mkdirSync(path.dirname(socketPath), { recursive: true });
  try {
    fs.unlinkSync(socketPath);
  } catch {}
  const server = http.createServer(async (req, res) => {
    try {
      const url = new URL(req.url, "http://localhost");
      if (req.method === "GET" && url.pathname === "/status") {
        const meta = typeof getMeta === "function" ? getMeta() : {};
        return send(res, 200, {
          ok: true,
          ...bridge.getStatus(),
          ...meta,
          ...(voiceAgent ? { voiceAgent: voiceAgent.getStatus() } : {})
        });
      }
      if (req.method === "POST" && url.pathname === "/voice-task") {
        if (!voiceAgent) return send(res, 503, { ok: false, error: "voice agent unavailable" });
        const body = await readJson(req);
        const out = await voiceAgent.startTask({ text: body.text, currentPackage: body.currentPackage ?? null });
        return send(res, 200, out);
      }
      if (req.method === "GET" && url.pathname === "/voice-status") {
        return send(res, 200, { ok: true, ...(voiceAgent ? voiceAgent.getStatus() : { running: false, lastTask: null }) });
      }
      if (req.method === "POST" && url.pathname === "/brief-summarize") {
        if (!voiceAgent || typeof voiceAgent.summarizeBrief !== "function") {
          return send(res, 503, { ok: false, error: "voice agent unavailable" });
        }
        const body = await readJson(req);
        const out = await voiceAgent.summarizeBrief({ text: body.text, kind: body.kind || "reply" });
        return send(res, 200, out);
      }
      if (req.method === "POST" && url.pathname === "/command") {
        const body = await readJson(req);
        try {
          const data = await bridge.enqueueCommand(body.type, body.payload ?? {}, body.timeoutMs);
          return send(res, 200, { ok: true, data });
        } catch (err) {
          return send(res, 200, errorBody(err));
        }
      }
      if (req.method === "POST" && url.pathname === "/emergency-stop") {
        const body = await readJson(req);
        voiceAgent?.cancelActive("emergency stop from MCP");
        bridge.handleEmergencyStop(body.reason || "emergency stop from MCP");
        return send(res, 200, { ok: true });
      }
      if (req.method === "POST" && url.pathname === "/resume") {
        bridge.resume();
        return send(res, 200, { ok: true });
      }
      send(res, 404, { ok: false, error: "not found" });
    } catch (err) {
      send(res, 400, errorBody(err));
    }
  });
  await new Promise((resolve, reject) => {
    server.once("error", reject);
    server.listen(socketPath, resolve);
  });
  try {
    fs.chmodSync(socketPath, 0o600);
  } catch {}
  let ownedIno = null;
  try {
    ownedIno = fs.statSync(socketPath).ino;
  } catch {}
  let closed = false;
  return {
    server,
    socketPath,
    async close() {
      if (closed) return;
      closed = true;
      server.closeAllConnections?.();
      await new Promise((resolve) => server.close(() => resolve()));
      try {
        if (ownedIno === null || fs.statSync(socketPath).ino === ownedIno) {
          fs.unlinkSync(socketPath);
        }
      } catch {}
    }
  };
}

export function apply(ctx, _entryConfig = {}) {
  const bridge = createBridge();
  const getLlm = () => readOptionalService(ctx, "llm");
  const getAttachments = () => readOptionalService(ctx, "attachments");
  const getFallbackRoute = () => {
    try {
      const holder = readOptionalService(ctx, "agentDefaultModel");
      const sel = typeof holder?.currentSelection === "function" ? holder.currentSelection() : holder?.get?.();
      if (sel?.provider && sel?.model) return { provider: sel.provider, model: sel.model };
    } catch {}
    return null;
  };
  const voiceAgent = createVoiceAgent({ bridge, getLlm, getAttachments, getFallbackRoute });
  const getMeta = () => ({
    attachmentsAvailable: Boolean(getAttachments())
  });
  let handle = null;
  let disposed = false;
  startBridgeServer(bridge, defaultSocketPath(), voiceAgent, getMeta)
    .then((h) => {
      if (disposed) h.close();
      else handle = h;
    })
    .catch((err) => {
      console.error("[phone-bridge] socket server failed:", err?.message || err);
    });

  const commandsSvc = readOptionalService(ctx, "commands");
  const disposers = [];
  if (commandsSvc && typeof commandsSvc.register === "function") {
    const d = commandsSvc.register({
      name: "phone-bridge",
      description: "DSH Go 手机远程操作桥接通道（内部调用）",
      input: { hint: "<json>", attachments: true },
      recordInput: false,
      handler: async (invocation) => {
        const raw = String(invocation?.rawInput ?? invocation?.input ?? "").trim();
        let payload = { action: "status" };
        if (raw) {
          try {
            payload = JSON.parse(raw);
          } catch {
            return { kind: "error", text: JSON.stringify({ ok: false, error: "invalid json payload" }) };
          }
        }
        try {
          const out = await handlePhoneAction(bridge, payload, voiceAgent, {
            attachments: invocation?.attachments ?? [],
            attachmentsStore: getAttachments()
          });
          return { kind: out.ok ? "success" : "error", text: JSON.stringify(out) };
        } catch (err) {
          return { kind: "error", text: JSON.stringify({ ok: false, error: String(err?.message || err) }) };
        }
      }
    });
    if (typeof d === "function") disposers.push(d);
    else if (typeof d?.dispose === "function") disposers.push(() => d.dispose());
  }

  ctx.effect?.(() => () => {
    disposed = true;
    voiceAgent.cancelActive("plugin disposed");
    for (const d of disposers) {
      try {
        d();
      } catch {}
    }
    bridge.dispose();
    if (handle) handle.close();
  });
}

export default { name, inject, apply };
