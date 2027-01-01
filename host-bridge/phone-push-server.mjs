// Zero-polling phone visual control HTTP Unix socket server compatible with phone-bridge/mcp-server.mjs.
import fs from "node:fs";
import http from "node:http";
import net from "node:net";
import os from "node:os";
import path from "node:path";

export function defaultPhoneSocketPath() {
  if (process.env.DSH_PHONE_BRIDGE_SOCK) return process.env.DSH_PHONE_BRIDGE_SOCK;
  if (process.platform === "win32") return "\\\\.\\pipe\\dsh-phone-bridge";
  return path.join(os.homedir(), ".dsh", "phone-bridge.sock");
}

function isWindowsNamedPipe(sockPath) {
  return typeof sockPath === "string" && /^(?:\\\\|\\\/|\/\/)[.?][\\/]pipe[\\/]/i.test(sockPath);
}

function readJson(req, limit = 8 * 1024 * 1024) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    let tooLarge = false;
    req.on("data", (chunk) => {
      if (tooLarge) return;
      size += chunk.length;
      if (size > limit) {
        tooLarge = true;
        chunks.length = 0;
        const err = new Error("body too large");
        err.status = 413;
        err.code = "PAYLOAD_TOO_LARGE";
        reject(err);
        req.resume();
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => {
      if (tooLarge) return;
      const raw = Buffer.concat(chunks).toString("utf8").trim();
      if (!raw) return resolve({});
      try {
        resolve(JSON.parse(raw));
      } catch {
        const err = new Error("invalid json");
        err.status = 400;
        err.code = "bad_request";
        reject(err);
      }
    });
    req.on("error", (err) => {
      if (!tooLarge) reject(err);
    });
  });
}

function sendJson(res, status, body) {
  const text = JSON.stringify(body);
  res.writeHead(status, {
    "content-type": "application/json; charset=utf-8",
    "content-length": Buffer.byteLength(text)
  });
  res.end(text);
}

function isSocketActive(sockPath, timeoutMs = 1000) {
  return new Promise((resolve) => {
    let settled = false;
    const probe = net.createConnection(sockPath);
    const timer = setTimeout(() => done(false), timeoutMs);
    timer.unref?.();
    const done = (active) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      probe.removeAllListeners();
      probe.destroy();
      resolve(active);
    };
    probe.once("connect", () => done(true));
    probe.once("error", () => done(false));
  });
}

export async function startPhonePushServer({
  ipcClient,
  socketPath = defaultPhoneSocketPath(),
  getMeta = null
} = {}) {
  const isNamedPipe = isWindowsNamedPipe(socketPath);
  if (!isNamedPipe) {
    const dir = path.dirname(socketPath);
    if (!fs.existsSync(dir)) {
      fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
    }
    if (fs.existsSync(socketPath)) {
      if (await isSocketActive(socketPath)) {
        throw new Error(`phone-bridge socket already in use: ${socketPath}`);
      }
      try {
        fs.unlinkSync(socketPath);
      } catch {}
    }
  }

  let emergencyStopped = false;
  let emergencyReason = "";
  let lastCommandAt = null;
  let cmdSeq = 0;
  const inFlightCommands = new Map(); // id -> abortFn(err)

  function triggerEmergencyStop(reason = "emergency stop from MCP") {
    emergencyStopped = true;
    emergencyReason = String(reason || "emergency stop from MCP");
    const stopErr = Object.assign(
      new Error(`emergency stop activated: ${emergencyReason}`),
      { code: "EMERGENCY_STOP" }
    );
    for (const [id, abortFn] of inFlightCommands) {
      inFlightCommands.delete(id);
      abortFn(stopErr);
    }
    // Best-effort push to connected phone without blocking emergency lock.
    void ipcClient?.sendPhoneCommand?.(
      { type: "emergency_stop", payload: { reason: emergencyReason } },
      2000
    )?.catch?.(() => {});
  }

  const getStatus = () => {
    const ipcConnected = Boolean(ipcClient?.isConnected?.());
    const connectedSessions =
      typeof ipcClient?.getConnectedSessions === "function"
        ? Number(ipcClient.getConnectedSessions() || 0)
        : (ipcConnected ? 1 : 0);
    const phoneOnline = ipcConnected && connectedSessions > 0;
    const meta = typeof getMeta === "function" ? getMeta() : {};
    return {
      ok: true,
      online: phoneOnline,
      ipcConnected,
      connectedSessions,
      ready: phoneOnline && !emergencyStopped,
      transport: "mlnk-push",
      emergencyStopped,
      emergencyReason,
      lastCommandAt,
      device: {},
      queued: 0,
      pending: inFlightCommands.size,
      ...meta
    };
  };

  const server = http.createServer(async (req, res) => {
    try {
      const url = new URL(req.url || "/", "http://localhost");
      if (req.method === "GET" && url.pathname === "/status") {
        return sendJson(res, 200, getStatus());
      }
      if (req.method === "POST" && url.pathname === "/command") {
        const body = await readJson(req);
        if (emergencyStopped) {
          return sendJson(res, 200, {
            ok: false,
            error: "emergency stop is active; commands are refused",
            code: "emergency_stopped"
          });
        }
        const type = typeof body.type === "string" ? body.type : "";
        if (!type) {
          return sendJson(res, 200, { ok: false, error: "command type is required", code: "bad_request" });
        }
        const timeoutMs = Number.isFinite(body.timeoutMs) && body.timeoutMs > 0 ? body.timeoutMs : 15_000;
        lastCommandAt = Date.now();
        const cmdId = ++cmdSeq;
        let abortInFlight = null;
        const stopPromise = new Promise((_, reject) => {
          abortInFlight = reject;
        });
        inFlightCommands.set(cmdId, abortInFlight);
        try {
          const data = await Promise.race([
            ipcClient.sendPhoneCommand({ type, payload: body.payload ?? {} }, timeoutMs),
            stopPromise
          ]);
          if (data && typeof data === "object" && data.ok === false) {
            const errObj = data.error && typeof data.error === "object" ? data.error : null;
            const errMsg = errObj?.message ?? (typeof data.error === "string" ? data.error : "phone command failed");
            const errCode = errObj?.code ?? (typeof data.code === "string" ? data.code : "phone_error");
            return sendJson(res, 200, {
              ok: false,
              error: String(errMsg),
              code: String(errCode)
            });
          }
          const unwrapped =
            data && typeof data === "object" && data.ok === true && Object.prototype.hasOwnProperty.call(data, "data")
              ? data.data
              : data;
          return sendJson(res, 200, { ok: true, data: unwrapped ?? null });
        } catch (err) {
          return sendJson(res, 200, {
            ok: false,
            error: String(err?.message || err),
            code: String(err?.code || "phone_error")
          });
        } finally {
          inFlightCommands.delete(cmdId);
        }
      }
      if (req.method === "POST" && url.pathname === "/emergency-stop") {
        const body = await readJson(req);
        triggerEmergencyStop(body.reason || "emergency stop from MCP");
        return sendJson(res, 200, { ok: true });
      }
      if (req.method === "POST" && url.pathname === "/resume") {
        emergencyStopped = false;
        emergencyReason = "";
        return sendJson(res, 200, { ok: true });
      }
      return sendJson(res, 404, { ok: false, error: "not found" });
    } catch (err) {
      const status = Number.isInteger(err?.status) ? err.status : 400;
      const code = String(err?.code || "bad_request");
      return sendJson(res, status, { ok: false, error: String(err?.message || err), code });
    }
  });

  await new Promise((resolve, reject) => {
    server.once("error", reject);
    server.listen(socketPath, resolve);
  });
  server.on("error", (err) => {
    console.error("[dsh-muscle-link-bslab] phone push server error:", err?.message || err);
  });
  let ownedIno = null;
  if (!isNamedPipe) {
    try {
      fs.chmodSync(socketPath, 0o600);
    } catch {}
    try {
      ownedIno = fs.statSync(socketPath).ino;
    } catch {}
  }

  let closed = false;
  return {
    server,
    socketPath,
    getStatus,
    triggerEmergencyStop,
    async close() {
      if (closed) return;
      closed = true;
      server.closeAllConnections?.();
      await new Promise((resolve) => server.close(() => resolve()));
      if (!isNamedPipe) {
        try {
          if (ownedIno === null || fs.statSync(socketPath).ino === ownedIno) {
            fs.unlinkSync(socketPath);
          }
        } catch {}
      }
    }
  };
}
