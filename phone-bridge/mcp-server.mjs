#!/usr/bin/env node
// Minimal MCP stdio server (JSON-RPC 2.0, newline-delimited) for the phone bridge.
import http from "node:http";
import os from "node:os";
import path from "node:path";
import readline from "node:readline";

const SOCK = process.env.DSH_PHONE_BRIDGE_SOCK || path.join(os.homedir(), ".dsh", "phone-bridge.sock");
const PROTOCOL_VERSION = "2024-11-05";

function bridgeRequest(method, route, body, timeoutMs = 60000) {
  return new Promise((resolve, reject) => {
    const data = body === undefined ? null : Buffer.from(JSON.stringify(body));
    const req = http.request(
      {
        socketPath: SOCK,
        path: route,
        method,
        headers: data ? { "content-type": "application/json", "content-length": data.length } : {},
        timeout: timeoutMs
      },
      (res) => {
        const chunks = [];
        res.on("data", (c) => chunks.push(c));
        res.on("end", () => {
          try {
            resolve(JSON.parse(Buffer.concat(chunks).toString("utf8")));
          } catch {
            reject(new Error("invalid response from DSH phone-bridge"));
          }
        });
      }
    );
    req.on("timeout", () => req.destroy(new Error("request to DSH phone-bridge timed out")));
    req.on("error", (err) => {
      if (err.code === "ENOENT" || err.code === "ECONNREFUSED") {
        reject(new Error("DSH phone-bridge plugin is not running (socket unavailable)"));
      } else reject(err);
    });
    if (data) req.write(data);
    req.end();
  });
}

const ACTIONS = ["click", "long_click", "swipe", "input_text", "back", "home", "recents", "launch_app", "close_app"];

const TOOLS = [
  {
    name: "phone_status",
    description: "Query the paired Android phone: online state, accessibility readiness, foreground package, emergency-stop state.",
    inputSchema: { type: "object", properties: {}, additionalProperties: false }
  },
  {
    name: "phone_observe",
    description: "Read the phone's current UI as a control-tree JSON; optionally include a JPEG screenshot.",
    inputSchema: {
      type: "object",
      properties: {
        includeScreenshot: { type: "boolean", description: "Also return a JPEG screenshot." },
        maxNodes: { type: "integer", minimum: 1, description: "Maximum number of nodes in the tree." }
      },
      additionalProperties: false
    }
  },
  {
    name: "phone_act",
    description: "Perform one action on the phone. High-risk actions may require on-device confirmation and can be rejected or time out.",
    inputSchema: {
      type: "object",
      properties: {
        action: { type: "string", enum: ACTIONS },
        nodeId: { type: "string" },
        rx: { type: "number", minimum: 0, maximum: 1000, description: "Relative horizontal coordinate 0..1000." },
        ry: { type: "number", minimum: 0, maximum: 1000, description: "Relative vertical coordinate 0..1000." },
        x: { type: "number" },
        y: { type: "number" },
        rx1: { type: "number", minimum: 0, maximum: 1000 },
        ry1: { type: "number", minimum: 0, maximum: 1000 },
        rx2: { type: "number", minimum: 0, maximum: 1000 },
        ry2: { type: "number", minimum: 0, maximum: 1000 },
        x1: { type: "number" },
        y1: { type: "number" },
        x2: { type: "number" },
        y2: { type: "number" },
        durationMs: { type: "integer", minimum: 1 },
        text: { type: "string" },
        packageName: { type: "string" },
        appName: { type: "string" },
        observeAfter: { type: "boolean", description: "Automatically return fresh UI control tree after the action (default true) to avoid a separate phone_observe round-trip." },
        observeDelayMs: { type: "integer", minimum: 0, maximum: 2000, description: "Milliseconds to wait before capturing post-action UI tree (default 350)." },
        maxNodes: { type: "integer", minimum: 1, description: "Max nodes for post-action observation (default 120)." }
      },
      required: ["action"],
      additionalProperties: false
    }
  },
  {
    name: "phone_emergency_stop",
    description: "Immediately stop phone control: abort every queued and in-flight action and refuse new ones.",
    inputSchema: { type: "object", properties: { reason: { type: "string" } }, additionalProperties: false }
  }
];

const text = (s, isError = false) => ({ content: [{ type: "text", text: s }], ...(isError ? { isError: true } : {}) });
const json = (v, isError = false) => text(JSON.stringify(v, null, 2), isError);

async function callTool(name, args = {}) {
  switch (name) {
    case "phone_status": {
      const st = await bridgeRequest("GET", "/status");
      return json(st);
    }
    case "phone_observe": {
      const payload = { includeScreenshot: args.includeScreenshot === true };
      if (Number.isFinite(args.maxNodes)) payload.maxNodes = args.maxNodes;
      const r = await bridgeRequest("POST", "/command", { type: "observe", payload, timeoutMs: 20000 });
      if (!r.ok) return text(`phone_observe failed: ${r.error}`, true);
      const data = r.data && typeof r.data === "object" ? { ...r.data } : { tree: r.data };
      const shot = data.screenshotBase64 ?? data.screenshot;
      delete data.screenshotBase64;
      delete data.screenshot;
      const content = [{ type: "text", text: JSON.stringify(data, null, 2) }];
      if (payload.includeScreenshot && typeof shot === "string" && shot) {
        content.push({ type: "image", data: shot.replace(/^data:image\/\w+;base64,/, ""), mimeType: "image/jpeg" });
      }
      return { content };
    }
    case "phone_act": {
      if (!ACTIONS.includes(args.action)) return text(`unsupported action: ${String(args.action)}`, true);
      const { action, observeAfter, ...rest } = args;
      const payload = { action, ...rest, observeAfter: observeAfter !== false };
      const r = await bridgeRequest("POST", "/command", { type: "act", payload, timeoutMs: 60000 }, 70000);
      if (!r.ok) return text(`phone_act failed: ${r.error}`, true);
      return json({ ok: true, result: r.data ?? null });
    }
    case "phone_emergency_stop": {
      const r = await bridgeRequest("POST", "/emergency-stop", { reason: args.reason || "emergency stop requested via MCP" });
      return r.ok ? text("Emergency stop triggered: all pending phone actions were aborted.") : text(`failed: ${r.error}`, true);
    }
    default:
      return null;
  }
}

async function handle(msg) {
  const { id, method, params } = msg;
  const isNotification = id === undefined || id === null;
  const ok = (result) => ({ jsonrpc: "2.0", id, result });
  const fail = (code, message) => ({ jsonrpc: "2.0", id, error: { code, message } });
  switch (method) {
    case "initialize":
      return ok({
        protocolVersion: params?.protocolVersion || PROTOCOL_VERSION,
        capabilities: { tools: { listChanged: false } },
        serverInfo: { name: "dsh-phone-bridge", version: "0.1.0" }
      });
    case "notifications/initialized":
    case "notifications/cancelled":
      return null;
    case "ping":
      return ok({});
    case "tools/list":
      return ok({ tools: TOOLS });
    case "tools/call": {
      try {
        const out = await callTool(params?.name, params?.arguments ?? {});
        if (!out) return fail(-32602, `unknown tool: ${params?.name}`);
        return ok(out);
      } catch (err) {
        return ok(text(String(err?.message || err), true));
      }
    }
    default:
      return isNotification ? null : fail(-32601, `method not found: ${method}`);
  }
}

const rl = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
let inflight = 0;
let ended = false;
const maybeExit = () => {
  if (ended && inflight === 0) process.exit(0);
};
rl.on("line", async (line) => {
  const trimmed = line.trim();
  if (!trimmed) return;
  let msg;
  try {
    msg = JSON.parse(trimmed);
  } catch {
    process.stdout.write(JSON.stringify({ jsonrpc: "2.0", id: null, error: { code: -32700, message: "parse error" } }) + "\n");
    return;
  }
  inflight++;
  try {
    const res = await handle(msg);
    if (res) process.stdout.write(JSON.stringify(res) + "\n");
  } finally {
    inflight--;
    maybeExit();
  }
});
rl.on("close", () => {
  ended = true;
  maybeExit();
});
