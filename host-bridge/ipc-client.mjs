// Resilient NDJSON Unix socket / Windows TCP loopback client for communicating with dsh-hostd.
import fs from "node:fs";
import net from "node:net";
import os from "node:os";
import path from "node:path";

export const MAX_IPC_LINE_BYTES = 16 * 1024 * 1024;
const BASE_RECONNECT_MS = 150;
const MAX_RECONNECT_MS = 3000;
const LONE_SURROGATE_RE = /[\uD800-\uDBFF][\uDC00-\uDFFF]|[\uD800-\uDFFF]/g;

export function defaultHostdSocketPath() {
  if (process.env.DSH_MUSCLE_LINK_SOCK) return process.env.DSH_MUSCLE_LINK_SOCK;
  if (process.platform === "win32") {
    return path.join(os.homedir(), ".dsh", "muscle-link", "ipc-endpoint.json");
  }
  return path.join(os.homedir(), ".dsh", "muscle-link", "hostd.sock");
}

function resolveIpcEndpoint(socketPath) {
  if (process.platform === "win32" || socketPath.endsWith(".json")) {
    const raw = fs.readFileSync(socketPath, "utf8");
    const ep = JSON.parse(raw);
    const host = typeof ep.host === "string" && ep.host ? ep.host : "127.0.0.1";
    const port = Number(ep.port);
    if (!Number.isInteger(port) || port <= 0 || port > 65535) {
      throw new Error(`invalid TCP IPC port in ${socketPath}`);
    }
    const token = typeof ep.token === "string" ? ep.token : "";
    return { mode: "tcp", host, port, token };
  }
  return { mode: "unix", socketPath, token: null };
}

export function sanitizeUtf16String(str) {
  return str.replace(LONE_SURROGATE_RE, (m) => (m.length === 2 ? m : "\uFFFD"));
}

/** Recursively replaces lone UTF-16 surrogates so Rust serde_json never rejects JS strings. */
export function sanitizeJsonValue(value, active = new WeakSet()) {
  if (typeof value === "string") return sanitizeUtf16String(value);
  if (value === null || typeof value !== "object") return value;
  if (value instanceof Uint8Array) return Buffer.from(value).toString("base64");
  if (value instanceof Date) return value.toISOString();
  if (active.has(value)) return "[Circular]";
  active.add(value);
  try {
    if (Array.isArray(value)) {
      return value.map((item) => sanitizeJsonValue(item, active));
    }
    const out = {};
    for (const [k, v] of Object.entries(value)) {
      if (v === undefined || typeof v === "function" || typeof v === "symbol") continue;
      out[sanitizeUtf16String(k)] = sanitizeJsonValue(v, active);
    }
    return out;
  } finally {
    active.delete(value);
  }
}

export function safeJsonStringify(value) {
  return JSON.stringify(sanitizeJsonValue(value));
}

function makeOfflineError(message = "dsh-hostd IPC socket is offline") {
  return Object.assign(new Error(message), { code: "DSH_BRIDGE_OFFLINE", retryable: true });
}

export function createAsyncQueue(signal, maxBuffer = 512) {
  const buffer = [];
  const waiters = [];
  let done = false;

  const finish = () => {
    if (done) return;
    done = true;
    while (waiters.length > 0) {
      waiters.shift()({ value: undefined, done: true });
    }
  };

  if (signal) {
    if (signal.aborted) finish();
    else signal.addEventListener("abort", finish, { once: true });
  }

  return {
    push(value) {
      if (done) return false;
      if (waiters.length > 0) {
        waiters.shift()({ value, done: false });
        return true;
      }
      if (buffer.length >= maxBuffer) return false;
      buffer.push(value);
      return true;
    },
    close: finish,
    [Symbol.asyncIterator]() {
      return {
        next() {
          if (buffer.length > 0) {
            return Promise.resolve({ value: buffer.shift(), done: false });
          }
          if (done) {
            return Promise.resolve({ value: undefined, done: true });
          }
          return new Promise((resolve) => waiters.push(resolve));
        },
        return() {
          finish();
          return Promise.resolve({ value: undefined, done: true });
        }
      };
    }
  };
}

export function createBoundedLineSplitter(maxLineBytes, onLine, onOverflow) {
  let chunks = [];
  let bufferedBytes = 0;

  return {
    push(chunk) {
      let offset = 0;
      while (offset < chunk.length) {
        const nl = chunk.indexOf(0x0a, offset);
        if (nl === -1) {
          const slice = offset === 0 ? chunk : chunk.subarray(offset);
          bufferedBytes += slice.length;
          if (bufferedBytes > maxLineBytes) {
            chunks = [];
            bufferedBytes = 0;
            onOverflow(new Error(`IPC line exceeded ${maxLineBytes} bytes`));
            return;
          }
          chunks.push(slice);
          return;
        }
        const segment = chunk.subarray(offset, nl);
        const lineLen = bufferedBytes + segment.length;
        if (lineLen > maxLineBytes) {
          chunks = [];
          bufferedBytes = 0;
          onOverflow(new Error(`IPC line exceeded ${maxLineBytes} bytes`));
          return;
        }
        const raw = chunks.length > 0 ? Buffer.concat([...chunks, segment], lineLen) : segment;
        chunks = [];
        bufferedBytes = 0;
        offset = nl + 1;
        const text = raw.toString("utf8").trim();
        if (text) onLine(text);
      }
    },
    reset() {
      chunks = [];
      bufferedBytes = 0;
    }
  };
}

export function createIpcClient({
  socketPath = defaultHostdSocketPath(),
  gatewayAdapter = null,
  getAttentionSnapshot = null,
  maxLineBytes = MAX_IPC_LINE_BYTES,
  baseReconnectMs = BASE_RECONNECT_MS,
  maxReconnectMs = MAX_RECONNECT_MS,
  onStatusChange = null
} = {}) {
  let socket = null;
  let closed = false;
  let connected = false;
  let connectedSessions = 0;
  let hostInfo = null;
  let attempt = 0;
  let reqSeq = 0;
  let reconnectTimer = null;

  const pendingCalls = new Map(); // id -> { expectedType, resolve, reject, timer }
  const activeStreams = new Map(); // streamId -> { controller, uplink, closedByHost }
  const readyWaiters = new Set();

  function notifyStatus() {
    try {
      onStatusChange?.({ connected, host: hostInfo });
    } catch {}
  }

  function resolveReadyWaiters() {
    for (const w of readyWaiters) {
      clearTimeout(w.timer);
      readyWaiters.delete(w);
      w.resolve(hostInfo);
    }
  }

  function rejectReadyWaiters(err) {
    for (const w of readyWaiters) {
      clearTimeout(w.timer);
      readyWaiters.delete(w);
      w.reject(err);
    }
  }

  function sendRaw(msg) {
    if (!socket || socket.destroyed || !socket.writable) return false;
    try {
      const serialized = safeJsonStringify(msg);
      if (Buffer.byteLength(serialized, "utf8") >= maxLineBytes) {
        if (msg?.type === "gateway.result" && msg.id) {
          const fallback = safeJsonStringify({
            type: "gateway.result",
            id: msg.id,
            ok: false,
            error: {
              code: "PAYLOAD_TOO_LARGE",
              message: `gateway result exceeded max IPC line size (${maxLineBytes} bytes)`,
              retryable: false
            }
          });
          socket.write(`${fallback}\n`);
        }
        return false;
      }
      socket.write(`${serialized}\n`);
      return true;
    } catch {
      return false;
    }
  }

  function abortAllStreams(reason = "ipc disconnected") {
    for (const [streamId, entry] of activeStreams) {
      activeStreams.delete(streamId);
      entry.closedByHost = true;
      entry.uplink.close();
      if (!entry.controller.signal.aborted) {
        entry.controller.abort(new Error(reason));
      }
    }
  }

  function rejectAllPending(err) {
    for (const [id, p] of pendingCalls) {
      clearTimeout(p.timer);
      pendingCalls.delete(id);
      p.reject(err);
    }
  }

  function sendRpc(type, expectedType, extra = {}, timeoutMs = 10_000) {
    if (closed || !socket || socket.destroyed) {
      return Promise.reject(makeOfflineError());
    }
    const id = `ipc_${++reqSeq}`;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        pendingCalls.delete(id);
        reject(Object.assign(new Error(`IPC request ${type} timed out after ${timeoutMs}ms`), { code: "IPC_TIMEOUT", retryable: true }));
      }, timeoutMs);
      pendingCalls.set(id, { expectedType, resolve, reject, timer });
      if (!sendRaw({ type, id, ...extra })) {
        clearTimeout(timer);
        pendingCalls.delete(id);
        reject(makeOfflineError());
      }
    });
  }

  function syncAttention(digest, items = []) {
    if (!connected || !digest) return false;
    return sendRaw({ type: "attention.sync", digest, items });
  }

  function pushCurrentAttention() {
    if (typeof getAttentionSnapshot !== "function") return;
    try {
      const snap = getAttentionSnapshot();
      if (snap?.digest) syncAttention(snap.digest, snap.items ?? []);
    } catch {}
  }

  async function handleGatewayCall(msg) {
    const id = String(msg.id || "");
    if (!id) return;
    if (!gatewayAdapter || typeof gatewayAdapter.call !== "function") {
      sendRaw({
        type: "gateway.result",
        id,
        ok: false,
        error: { code: "GATEWAY_UNAVAILABLE", message: "gateway adapter not configured", retryable: true }
      });
      return;
    }
    try {
      const result = await gatewayAdapter.call(String(msg.method || ""), msg.params ?? {});
      sendRaw({ type: "gateway.result", id, ok: true, result: result ?? null });
    } catch (err) {
      sendRaw({
        type: "gateway.result",
        id,
        ok: false,
        error: {
          code: String(err?.code || "GATEWAY_ERROR"),
          message: String(err?.message || err),
          retryable: err?.retryable === true
        }
      });
    }
  }

  function handleStreamOpen(msg) {
    const streamId = String(msg.streamId || "");
    if (!streamId) return;
    if (activeStreams.has(streamId)) {
      const prev = activeStreams.get(streamId);
      activeStreams.delete(streamId);
      prev.closedByHost = true;
      prev.uplink.close();
      prev.controller.abort(new Error("stream replaced"));
    }
    if (!gatewayAdapter || typeof gatewayAdapter.openStream !== "function") {
      sendRaw({ type: "gateway.stream.close", streamId, reason: "gateway stream adapter unavailable" });
      return;
    }
    const controller = new AbortController();
    const uplink = createAsyncQueue(controller.signal);
    const entry = { controller, uplink, closedByHost: false };
    activeStreams.set(streamId, entry);

    (async () => {
      try {
        const iterable = await gatewayAdapter.openStream(
          String(msg.endpoint || ""),
          msg.args ?? {},
          controller.signal,
          uplink
        );
        if (controller.signal.aborted || entry.closedByHost) {
          await iterable?.[Symbol.asyncIterator]?.().return?.();
          return;
        }
        for await (const frame of iterable) {
          if (controller.signal.aborted || entry.closedByHost) break;
          if (!sendRaw({ type: "gateway.stream.frame", streamId, payload: frame ?? null })) {
            if (!entry.closedByHost && !controller.signal.aborted) {
              entry.closedByHost = true;
              sendRaw({
                type: "gateway.stream.close",
                streamId,
                reason: "PAYLOAD_TOO_LARGE: stream frame exceeded max IPC line size"
              });
              controller.abort(new Error("stream frame exceeded max IPC line size"));
            }
            break;
          }
        }
        if (!entry.closedByHost && !controller.signal.aborted) {
          sendRaw({ type: "gateway.stream.close", streamId, reason: "completed" });
        }
      } catch (err) {
        if (!entry.closedByHost && !controller.signal.aborted) {
          sendRaw({
            type: "gateway.stream.close",
            streamId,
            reason: String(err?.message || err || "stream error")
          });
        }
      } finally {
        uplink.close();
        if (activeStreams.get(streamId) === entry) {
          activeStreams.delete(streamId);
        }
      }
    })();
  }

  function handleMessage(msg) {
    const type = typeof msg?.type === "string" ? msg.type : "";
    switch (type) {
      case "bridge.welcome": {
        attempt = 0;
        connected = true;
        connectedSessions = Number.isFinite(msg.connectedSessions) ? Number(msg.connectedSessions) : 0;
        hostInfo = {
          deviceId: msg.deviceId ?? null,
          fingerprint: msg.fingerprint ?? null,
          protocol: msg.protocol ?? "mlnk-v1",
          connectedSessions,
          relays: Array.isArray(msg.relays) ? msg.relays : [],
          directIpv4: msg.directIpv4 ?? null,
          directIpv6: msg.directIpv6 ?? null,
          lockdown: msg.lockdown === true,
          directScope: msg.directScope ?? "lan-only",
          quicPunchEnabled: msg.quicPunchEnabled !== false
        };
        pushCurrentAttention();
        resolveReadyWaiters();
        notifyStatus();
        return;
      }
      case "hostd.sessions": {
        connectedSessions = Number.isFinite(msg.connectedSessions) ? Number(msg.connectedSessions) : 0;
        if (hostInfo) hostInfo.connectedSessions = connectedSessions;
        notifyStatus();
        return;
      }
      case "gateway.call":
        void handleGatewayCall(msg);
        return;
      case "gateway.stream.open":
        handleStreamOpen(msg);
        return;
      case "gateway.stream.input": {
        const entry = activeStreams.get(String(msg.streamId || ""));
        if (entry) entry.uplink.push(msg.payload);
        return;
      }
      case "gateway.stream.close": {
        const sid = String(msg.streamId || "");
        const entry = activeStreams.get(sid);
        if (entry) {
          activeStreams.delete(sid);
          entry.closedByHost = true;
          entry.uplink.close();
          if (!entry.controller.signal.aborted) {
            entry.controller.abort(new Error(String(msg.reason || "closed by host")));
          }
        }
        return;
      }
      default: {
        const id = typeof msg?.id === "string" ? msg.id : "";
        if (!id) return;
        const p = pendingCalls.get(id);
        if (!p || p.expectedType !== type) return;
        clearTimeout(p.timer);
        pendingCalls.delete(id);
        p.resolve(msg);
      }
    }
  }

  function scheduleReconnect() {
    if (closed || reconnectTimer) return;
    const exp = Math.min(maxReconnectMs, Math.round(baseReconnectMs * 2 ** Math.min(attempt, 10)));
    const jitter = Math.floor(Math.random() * 80);
    attempt += 1;
    reconnectTimer = setTimeout(() => {
      reconnectTimer = null;
      connect();
    }, exp + jitter);
    reconnectTimer.unref?.();
  }

  function connect() {
    if (closed || socket) return;
    let endpoint;
    try {
      endpoint = resolveIpcEndpoint(socketPath);
    } catch {
      scheduleReconnect();
      return;
    }
    const sock =
      endpoint.mode === "tcp"
        ? net.createConnection({ host: endpoint.host, port: endpoint.port })
        : net.createConnection(endpoint.socketPath);
    socket = sock;

    const splitter = createBoundedLineSplitter(
      maxLineBytes,
      (line) => {
        let msg;
        try {
          msg = JSON.parse(line);
        } catch {
          return;
        }
        handleMessage(msg);
      },
      (err) => {
        sock.destroy(err);
      }
    );

    const handleDisconnect = () => {
      if (socket !== sock) return;
      socket = null;
      splitter.reset();
      const wasConnected = connected;
      connected = false;
      connectedSessions = 0;
      abortAllStreams("dsh-hostd socket disconnected");
      rejectAllPending(makeOfflineError());
      if (wasConnected) notifyStatus();
      scheduleReconnect();
    };

    sock.on("connect", () => {
      if (socket !== sock || closed) {
        sock.destroy();
        return;
      }
      const hello = endpoint.token
        ? { type: "bridge.hello", ipcToken: endpoint.token }
        : { type: "bridge.hello" };
      sendRaw(hello);
    });
    sock.on("data", (chunk) => splitter.push(chunk));
    sock.on("error", () => {
      // Close event handles cleanup & reconnect.
    });
    sock.on("close", handleDisconnect);
  }

  connect();

  return {
    socketPath,
    isConnected: () => connected,
    getConnectedSessions: () => connectedSessions,
    getHostInfo: () => (hostInfo ? { ...hostInfo } : null),
    getActiveStreamCount: () => activeStreams.size,
    async getHostdStatus(timeoutMs = 5_000) {
      const resp = await sendRpc("hostd.status", "hostd.status.result", {}, timeoutMs);
      if (Number.isFinite(resp.connectedSessions)) {
        connectedSessions = Number(resp.connectedSessions);
        if (hostInfo) hostInfo.connectedSessions = connectedSessions;
      }
      if (hostInfo) {
        if (typeof resp.lockdown === "boolean") hostInfo.lockdown = resp.lockdown;
        if (typeof resp.directScope === "string") hostInfo.directScope = resp.directScope;
        if (typeof resp.quicPunchEnabled === "boolean") hostInfo.quicPunchEnabled = resp.quicPunchEnabled;
      }
      return resp;
    },
    async getAuditRecent(limit = 30, timeoutMs = 5_000) {
      const clamped = Math.max(1, Math.min(100, Number.isFinite(Number(limit)) ? Math.round(Number(limit)) : 30));
      const resp = await sendRpc("audit.recent", "audit.recent.result", { limit: clamped }, timeoutMs);
      return Array.isArray(resp.entries) ? resp.entries : [];
    },
    async setLockdown(enabled, reason = "", timeoutMs = 5_000) {
      const resp = await sendRpc(
        "lockdown.set",
        "lockdown.result",
        { enabled: Boolean(enabled), reason: String(reason || "") },
        timeoutMs
      );
      const locked = resp.lockdown === true;
      if (hostInfo) hostInfo.lockdown = locked;
      notifyStatus();
      return { ok: resp.ok === true, lockdown: locked, reason: resp.reason ?? null };
    },
    waitUntilConnected(timeoutMs = 5000) {
      if (connected) return Promise.resolve(hostInfo ? { ...hostInfo } : null);
      if (closed) return Promise.reject(makeOfflineError("ipc client closed"));
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
          readyWaiters.delete(waiter);
          reject(makeOfflineError(`timed out waiting for dsh-hostd at ${socketPath}`));
        }, timeoutMs);
        const waiter = { resolve, reject, timer };
        readyWaiters.add(waiter);
      });
    },
    async createPairing(timeoutMs = 10_000) {
      const resp = await sendRpc("pairing.create", "pairing.created", {}, timeoutMs);
      return { ticket: resp.ticket ?? null, uri: String(resp.uri || "") };
    },
    async listPeers(timeoutMs = 10_000) {
      const resp = await sendRpc("peers.list", "peers.result", {}, timeoutMs);
      return Array.isArray(resp.peers) ? resp.peers : [];
    },
    async revokePeer(deviceId, timeoutMs = 10_000) {
      const resp = await sendRpc("peers.revoke", "peers.revoked", { deviceId: String(deviceId || "") }, timeoutMs);
      return resp.ok === true;
    },
    async sendPhoneCommand(payload, timeoutMs = 15_000) {
      const clamped = Math.max(500, Math.min(120_000, Number.isFinite(timeoutMs) ? Math.round(timeoutMs) : 15_000));
      const resp = await sendRpc("phone.command", "phone.result", { payload, timeoutMs: clamped }, clamped + 2000);
      if (resp.ok === true) return resp.result ?? null;
      const errMsg = resp.error?.message || "phone push command failed";
      const errCode = resp.error?.code || "PHONE_PUSH_FAILED";
      throw Object.assign(new Error(String(errMsg)), { code: String(errCode) });
    },
    syncAttention,
    close() {
      if (closed) return;
      closed = true;
      connected = false;
      connectedSessions = 0;
      if (reconnectTimer) {
        clearTimeout(reconnectTimer);
        reconnectTimer = null;
      }
      abortAllStreams("bridge disposed");
      rejectAllPending(makeOfflineError("bridge disposed"));
      rejectReadyWaiters(makeOfflineError("bridge disposed"));
      if (socket) {
        const s = socket;
        socket = null;
        s.destroy();
      }
      notifyStatus();
    }
  };
}
