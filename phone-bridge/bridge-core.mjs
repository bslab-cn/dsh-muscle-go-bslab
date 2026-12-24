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
  const queue = []; // commands waiting to be picked up: { id, type, payload }
  const pending = new Map(); // id -> { cmd, resolve, reject, timer }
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

  function takeNext() {
    if (stopNoticePending) {
      stopNoticePending = false;
      return { id: `stop-${randomUUID()}`, type: "emergency_stop", payload: { reason: emergencyReason } };
    }
    const cmd = queue.shift();
    return cmd ?? null;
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
        pending.set(id, { cmd, resolve, reject, timer });
        queue.push(cmd);
        if (waiter) wake(takeNext());
      });
    },

    /** Long poll: resolves with a command, or null after min(timeoutMs, 15000). */
    handlePoll(deviceInfo, timeoutMs = MAX_POLL_MS) {
      updateDevice(deviceInfo);
      const immediate = takeNext();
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

    /** 仅取消当前排队与在途命令，不进入全局急停锁死状态，允许下一条新语音立即执行。 */
    cancelPending(reason = "task cancelled") {
      queue.length = 0;
      rejectAll(new BridgeError(`cancelled: ${reason}`, "cancelled"));
    },

    handleEmergencyStop(reason = "emergency stop") {
      emergencyStopped = true;
      emergencyReason = String(reason || "emergency stop");
      stopNoticePending = true;
      queue.length = 0;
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
      wake(null);
      rejectAll(new BridgeError("bridge disposed", "disposed"));
    }
  };
}
