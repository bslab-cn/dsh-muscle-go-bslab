// Command queue and state machine for the phone bridge. No I/O, no globals.
import { randomUUID } from "node:crypto";

export const MAX_POLL_MS = 15000;
export const DEFAULT_COMMAND_TIMEOUT_MS = 30000;
export const ONLINE_WINDOW_MS = 30000;

export class BridgeError extends Error {
  constructor(message, code = "bridge_error") {
    super(message);
    this.name = "BridgeError";
    this.code = code;
  }
}

function pickDevice(device) {
  const d = device && typeof device === "object" ? device : {};
  const out = {};
  if (typeof d.model === "string") out.model = d.model;
  if (d.sdk !== undefined && d.sdk !== null) out.sdk = d.sdk;
  if (typeof d.accessibilityEnabled === "boolean") out.accessibilityEnabled = d.accessibilityEnabled;
  if (typeof d.controlEnabled === "boolean") out.controlEnabled = d.controlEnabled;
  if (typeof d.emergencyStopped === "boolean") out.emergencyStopped = d.emergencyStopped;
  if (typeof d.currentPackage === "string") out.currentPackage = d.currentPackage;
  return out;
}

export function createBridge(options = {}) {
  const now = options.now ?? (() => Date.now());
  const onlineWindowMs = options.onlineWindowMs ?? ONLINE_WINDOW_MS;
  const redeliverAfterMs = options.redeliverAfterMs ?? 2800;
  const maxDeliveries = options.maxDeliveries ?? 4;
  const queue = []; // commands waiting to be picked up: { id, type, payload }
  const pending = new Map(); // id -> { cmd, resolve, reject, timer, dispatchedAt, deliveries }
  let waiter = null; // single active long-poll: { resolve, timer }
  let lastPollAt = 0;
  let device = {};
  let emergencyStopped = false;
  let emergencyReason = "";
  let stopNoticePending = false;
  let deviceReportedStop = false;

  function wake(value) {
    if (!waiter) return;
    const w = waiter;
    waiter = null;
    clearTimeout(w.timer);
    w.resolve(value);
  }

  function markDispatched(cmd) {
    if (!cmd || !cmd.id) return cmd;
    const p = pending.get(cmd.id);
    if (p) {
      p.dispatchedAt = now();
      p.deliveries = (p.deliveries || 0) + 1;
    }
    return cmd;
  }

  function takeRedeliverable() {
    const t = now();
    for (const p of pending.values()) {
      if (
        p.dispatchedAt > 0 &&
        !chunkBuffers.has(p.cmd.id) &&
        t - p.dispatchedAt >= redeliverAfterMs &&
        (p.deliveries || 0) < maxDeliveries
      ) {
        p.dispatchedAt = t;
        p.deliveries = (p.deliveries || 0) + 1;
        return p.cmd;
      }
    }
    return null;
  }

  function takeNext(allowRedeliver = false) {
    if (stopNoticePending) {
      stopNoticePending = false;
      return { id: `stop-${randomUUID()}`, type: "emergency_stop", payload: { reason: emergencyReason } };
    }
    if (allowRedeliver) {
      const redelivered = takeRedeliverable();
      if (redelivered) return redelivered;
    }
    const cmd = queue.shift();
    return cmd ? markDispatched(cmd) : null;
  }

  function updateDevice(info) {
    lastPollAt = now();
    const picked = pickDevice(info);
    device = { ...device, ...picked };
    // Phone-side stop that gets cleared by the user lifts the host-side stop too.
    if (picked.emergencyStopped === true) deviceReportedStop = true;
    if (picked.emergencyStopped === false && deviceReportedStop && emergencyStopped) {
      emergencyStopped = false;
      emergencyReason = "";
    }
    if (picked.emergencyStopped === false && deviceReportedStop) deviceReportedStop = false;
  }

  function rejectAll(err) {
    for (const [id, p] of pending) {
      clearTimeout(p.timer);
      pending.delete(id);
      p.reject(err);
    }
  }

  const chunkBuffers = new Map(); // id -> { total, parts: Map<seq, string>, updatedAt }
  const CHUNK_TTL_MS = 30_000;

  function pruneExpiredChunks() {
    const cutoff = now() - CHUNK_TTL_MS;
    for (const [id, buf] of chunkBuffers) {
      if (buf.updatedAt < cutoff) chunkBuffers.delete(id);
    }
  }

  return {
    enqueueCommand(type, payload = {}, timeoutMs = DEFAULT_COMMAND_TIMEOUT_MS) {
      if (typeof type !== "string" || !type) {
        return Promise.reject(new BridgeError("command type is required", "bad_request"));
      }
      if (emergencyStopped) {
        return Promise.reject(new BridgeError("emergency stop is active; commands are refused", "emergency_stopped"));
      }
      const ms = Number.isFinite(timeoutMs) && timeoutMs > 0 ? timeoutMs : DEFAULT_COMMAND_TIMEOUT_MS;
      const id = randomUUID();
      const cmd = { id, type, payload: payload ?? {} };
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
          pending.delete(id);
          const qi = queue.findIndex((c) => c.id === id);
          if (qi >= 0) queue.splice(qi, 1);
          reject(new BridgeError(`command ${type} timed out after ${ms}ms`, "timeout"));
        }, ms);
        pending.set(id, { cmd, resolve, reject, timer, dispatchedAt: 0, deliveries: 0 });
        queue.push(cmd);
        if (waiter) wake(takeNext(false));
      });
    },

    /** Long poll: resolves with a command, or null after min(timeoutMs, 15000). */
    handlePoll(deviceInfo, timeoutMs = MAX_POLL_MS) {
      updateDevice(deviceInfo);
      const immediate = takeNext(true);
      if (immediate) return Promise.resolve(immediate);
      const ms = Math.max(0, Math.min(Number.isFinite(timeoutMs) ? timeoutMs : MAX_POLL_MS, MAX_POLL_MS));
      wake(null); // a newer poll supersedes an older one
      return new Promise((resolve) => {
        const timer = setTimeout(() => {
          if (waiter && waiter.resolve === resolve) waiter = null;
          lastPollAt = now();
          resolve(null);
        }, ms);
        waiter = { resolve, timer };
      });
    },

    handleResult(id, ok, data, error) {
      chunkBuffers.delete(id);
      const p = pending.get(id);
      if (!p) return false;
      clearTimeout(p.timer);
      pending.delete(id);
      if (ok) p.resolve(data ?? null);
      else {
        const e = new BridgeError(String(error || "phone reported failure"), "phone_error");
        if (data !== undefined) e.data = data;
        p.reject(e);
      }
      return true;
    },

    /** 接收分片回执（绕过 commands/execute 2048 字符上限）；收齐后自动重组并完成原命令。 */
    handleResultChunk(id, seq, total, part) {
      pruneExpiredChunks();
      if (typeof id !== "string" || !id || !Number.isInteger(seq) || !Number.isInteger(total) || total < 1 || total > 512 || seq < 0 || seq >= total || typeof part !== "string") {
        return { ok: false, error: "invalid result_chunk parameters" };
      }
      if (!pending.has(id)) {
        chunkBuffers.delete(id);
        return { ok: true, ignored: true };
      }
      let buf = chunkBuffers.get(id);
      if (!buf || buf.total !== total) {
        buf = { total, parts: new Map(), updatedAt: now() };
        chunkBuffers.set(id, buf);
      }
      buf.parts.set(seq, part);
      buf.updatedAt = now();
      if (buf.parts.size < total) {
        return { ok: true, assembled: false, received: buf.parts.size, total };
      }
      chunkBuffers.delete(id);
      let joined = "";
      for (let i = 0; i < total; i++) {
        const piece = buf.parts.get(i);
        if (typeof piece !== "string") return { ok: false, error: `missing chunk ${i}` };
        joined += piece;
      }
      let parsed;
      try {
        parsed = JSON.parse(joined);
      } catch {
        this.handleResult(id, false, undefined, "reassembled result json invalid");
        return { ok: false, error: "reassembled result json invalid" };
      }
      const matched = this.handleResult(id, parsed.ok === true, parsed.data, parsed.error);
      return { ok: true, assembled: true, matched };
    },

    /** 仅取消当前排队与在途命令，不进入全局急停锁死状态，允许下一条新语音立即执行。 */
    cancelPending(reason = "task cancelled") {
      queue.length = 0;
      chunkBuffers.clear();
      rejectAll(new BridgeError(`cancelled: ${reason}`, "cancelled"));
    },

    handleEmergencyStop(reason = "emergency stop") {
      emergencyStopped = true;
      emergencyReason = String(reason || "emergency stop");
      stopNoticePending = true;
      queue.length = 0;
      chunkBuffers.clear();
      rejectAll(new BridgeError(`aborted by emergency stop: ${emergencyReason}`, "emergency_stopped"));
      // Hand the stop notice to a phone that is currently waiting.
      if (waiter) wake(takeNext());
    },

    resume() {
      emergencyStopped = false;
      emergencyReason = "";
      stopNoticePending = false;
    },

    getStatus() {
      const t = now();
      const online = lastPollAt > 0 && t - lastPollAt <= onlineWindowMs;
      return {
        online,
        lastPollAt: lastPollAt || null,
        lastPollAgoMs: lastPollAt ? t - lastPollAt : null,
        device: { ...device },
        emergencyStopped: emergencyStopped || device.emergencyStopped === true,
        emergencyReason,
        queued: queue.length,
        pending: pending.size,
        ready: online && !emergencyStopped && device.accessibilityEnabled === true && device.controlEnabled !== false && device.emergencyStopped !== true
      };
    },

    dispose() {
      queue.length = 0;
      chunkBuffers.clear();
      wake(null);
      rejectAll(new BridgeError("bridge disposed", "disposed"));
    }
  };
}
