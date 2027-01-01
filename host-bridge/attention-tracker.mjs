// Cross-host attention state machine aligned with AttentionDigestWire and MultiHostAttentionMonitor.
import crypto from "node:crypto";

const STATUS_RANK = {
  waiting_approval: 0,
  waiting_question: 1,
  failed_unread: 2,
  completed_unread: 3
};

function newToken() {
  return crypto.randomBytes(16).toString("hex");
}

function normalizeStatusFromEvent(rawType) {
  const t = String(rawType || "").toLowerCase();
  if (!t) return null;
  if (t.includes("approval") && (t.includes("resolve") || t.includes("answer") || t.includes("done"))) {
    return "approval_resolved";
  }
  if (t.includes("approval")) return "approval_requested";
  if ((t.includes("question") || t.includes("ask_question")) && (t.includes("resolve") || t.includes("answer") || t.includes("done"))) {
    return "question_resolved";
  }
  if (t.includes("question") || t.includes("ask_question")) return "question_requested";
  if (t.includes("fail") || t.includes("error")) return "turn_failed";
  if (t.includes("complete") || t.includes("finish")) return "turn_completed";
  if (t.includes("running") || t.includes("started") || t.includes("turn_start")) return "session_running";
  return null;
}

export function createAttentionTracker({ now = () => Date.now(), onChange = null } = {}) {
  let revision = 0;
  let updatedAt = now();
  let watchController = null;

  const itemsById = new Map(); // id -> item
  const runningSessions = new Set(); // sessionId
  const listeners = new Set();
  if (typeof onChange === "function") listeners.add(onChange);

  function sortedItems() {
    return [...itemsById.values()].sort((a, b) => {
      const ra = STATUS_RANK[a.status] ?? 99;
      const rb = STATUS_RANK[b.status] ?? 99;
      if (ra !== rb) return ra - rb;
      return b.updatedAt - a.updatedAt;
    });
  }

  function buildDigest(items) {
    let pendingApprovals = 0;
    let pendingQuestions = 0;
    let completedUnread = 0;
    let failedUnread = 0;
    for (const item of items) {
      if (item.status === "waiting_approval") pendingApprovals += 1;
      else if (item.status === "waiting_question") pendingQuestions += 1;
      else if (item.status === "failed_unread") failedUnread += 1;
      else if (item.status === "completed_unread") completedUnread += 1;
    }

    const top = items[0] ?? null;
    let urgentKind = null;
    let urgency = "";
    if (pendingApprovals > 0) {
      urgentKind = "approval_needed";
      urgency = "critical";
    } else if (pendingQuestions > 0) {
      urgentKind = "question_needed";
      urgency = "critical";
    } else if (failedUnread > 0) {
      urgentKind = "turn_failed";
      urgency = "critical";
    } else if (completedUnread > 0) {
      urgentKind = "turn_completed";
      urgency = "normal";
    }

    return {
      revision,
      pendingApprovals,
      pendingQuestions,
      runningSessions: runningSessions.size,
      completedUnread,
      urgentKind,
      urgency,
      attentionToken: top ? top.attentionToken : null,
      updatedAt
    };
  }

  function getSnapshot() {
    const items = sortedItems();
    return {
      digest: buildDigest(items),
      items
    };
  }

  function emitChange() {
    revision += 1;
    updatedAt = now();
    const snap = getSnapshot();
    for (const cb of listeners) {
      try {
        cb(snap);
      } catch {}
    }
    return snap;
  }

  function upsertItem({ id, sessionId, workspaceId = null, title = "", status, summary = "" }) {
    const itemId = String(id || `${status}:${sessionId}`);
    const existing = itemsById.get(itemId);
    const ts = now();
    const item = {
      id: itemId,
      itemId,
      attentionToken: existing?.attentionToken ?? newToken(),
      kind: "session",
      sessionId: String(sessionId),
      workspaceId: workspaceId ?? existing?.workspaceId ?? null,
      title: String(title || existing?.title || ""),
      status,
      summary: String(summary || existing?.summary || ""),
      updatedAt: ts
    };
    itemsById.set(itemId, item);
    return item;
  }

  function deleteMatching(status, { requestId, sessionId } = {}) {
    let changed = false;
    if (requestId) {
      const exactId = `${status}:${requestId}`;
      if (itemsById.delete(exactId)) changed = true;
    }
    for (const [id, item] of itemsById) {
      if (item.status !== status) continue;
      if (requestId && (id === String(requestId) || id.endsWith(`:${requestId}`))) {
        itemsById.delete(id);
        changed = true;
      } else if (!requestId && sessionId && item.sessionId === String(sessionId)) {
        itemsById.delete(id);
        changed = true;
      }
    }
    return changed;
  }

  function recordEvent(ev) {
    if (!ev || typeof ev !== "object") return false;
    const type = normalizeStatusFromEvent(ev.type ?? ev.event ?? ev.kind);
    const sessionId = ev.sessionId ? String(ev.sessionId) : "";
    const requestId = ev.requestId ?? ev.interactionId ?? ev.eventId ?? ev.id ?? null;
    if (!type) return false;

    switch (type) {
      case "approval_requested": {
        if (!sessionId && !requestId) return false;
        const id = requestId ? `waiting_approval:${requestId}` : `waiting_approval:${sessionId}`;
        upsertItem({
          id,
          sessionId: sessionId || String(requestId),
          workspaceId: ev.workspaceId ?? null,
          title: ev.title ?? "",
          status: "waiting_approval",
          summary: ev.summary ?? ""
        });
        emitChange();
        return true;
      }
      case "approval_resolved": {
        const changed = deleteMatching("waiting_approval", { requestId, sessionId });
        if (changed) emitChange();
        return changed;
      }
      case "question_requested": {
        if (!sessionId && !requestId) return false;
        const id = requestId ? `waiting_question:${requestId}` : `waiting_question:${sessionId}`;
        upsertItem({
          id,
          sessionId: sessionId || String(requestId),
          workspaceId: ev.workspaceId ?? null,
          title: ev.title ?? "",
          status: "waiting_question",
          summary: ev.summary ?? ""
        });
        emitChange();
        return true;
      }
      case "question_resolved": {
        const changed = deleteMatching("waiting_question", { requestId, sessionId });
        if (changed) emitChange();
        return changed;
      }
      case "session_running": {
        if (!sessionId) return false;
        if (runningSessions.has(sessionId)) return false;
        runningSessions.add(sessionId);
        emitChange();
        return true;
      }
      case "turn_completed": {
        if (!sessionId) return false;
        runningSessions.delete(sessionId);
        upsertItem({
          id: `completed_unread:${sessionId}`,
          sessionId,
          workspaceId: ev.workspaceId ?? null,
          title: ev.title ?? "",
          status: "completed_unread",
          summary: ev.summary ?? ""
        });
        emitChange();
        return true;
      }
      case "turn_failed": {
        if (!sessionId) return false;
        runningSessions.delete(sessionId);
        upsertItem({
          id: `failed_unread:${sessionId}`,
          sessionId,
          workspaceId: ev.workspaceId ?? null,
          title: ev.title ?? "",
          status: "failed_unread",
          summary: ev.summary ?? ""
        });
        emitChange();
        return true;
      }
      default:
        return false;
    }
  }

  function observeCall(endpoint, params = {}) {
    if (!params || typeof params !== "object") return;
    const sessionId = String(params.sessionId ?? params.request?.sessionId ?? "").trim();
    const workspaceId = params.workspaceId ?? params.request?.workspaceId ?? null;
    if ((endpoint === "session/prompt" || endpoint === "session/send") && sessionId) {
      recordEvent({ type: "session_running", sessionId, workspaceId });
    } else if (endpoint === "session/cancel" && sessionId) {
      if (runningSessions.delete(sessionId)) emitChange();
    }
  }

  function observeEventResult(params = {}, _result = null) {
    if (!params || typeof params !== "object") return false;
    const requestId = params.requestId ?? params.eventId ?? params.id ?? null;
    const sessionId = params.sessionId ? String(params.sessionId) : null;
    let changed = false;
    if (deleteMatching("waiting_approval", { requestId, sessionId })) changed = true;
    if (deleteMatching("waiting_question", { requestId, sessionId })) changed = true;
    if (changed) emitChange();
    return changed;
  }

  function observeStreamFrame(endpoint, frame, contextSessionId = null) {
    if (!frame || typeof frame !== "object") return;
    if (endpoint === "$events") {
      // DSH 0.4.0 RemoteEventDownlinkFrame protocol:
      // { type: "waterfall", event: "approval/request"|"user-questions/request", eventId, agentId, request }
      // { type: "cancel", eventId }
      // { type: "emit", event: "api-session/status"|"api-session/error"|"api-session/removed", args: [...] }
      if (frame.type === "ready") return;
      if (frame.type === "cancel") {
        const cancelId = frame.eventId ?? frame.requestId ?? frame.id ?? null;
        if (cancelId) observeEventResult({ requestId: cancelId });
        return;
      }
      if (frame.type === "waterfall") {
        const evName = String(frame.event || "");
        const req = frame.request && typeof frame.request === "object" ? frame.request : {};
        const sid = frame.agentId ?? frame.sessionId ?? req.sessionId ?? req.agentId ?? contextSessionId;
        const rid = frame.eventId ?? frame.requestId ?? frame.id ?? req.requestId ?? req.id ?? null;
        recordEvent({
          type: evName,
          sessionId: sid,
          requestId: rid,
          workspaceId: frame.workspaceId ?? req.workspaceId ?? null,
          title: frame.title ?? req.title ?? req.toolName ?? req.question ?? "",
          summary: frame.summary ?? req.summary ?? req.reason ?? req.command ?? ""
        });
        return;
      }
      if (frame.type === "emit") {
        const evName = String(frame.event || "").toLowerCase();
        const evArgs = Array.isArray(frame.args) ? frame.args : [];
        const firstArg = evArgs[0];
        const secondArg = evArgs[1];
        const sid =
          (typeof firstArg === "string" ? firstArg : firstArg?.sessionId ?? firstArg?.agentId ?? firstArg?.id) ??
          frame.agentId ??
          frame.sessionId ??
          contextSessionId;
        if (evName === "api-session/removed" && sid) {
          let changed = runningSessions.delete(String(sid));
          if (deleteMatching("waiting_approval", { sessionId: sid })) changed = true;
          if (deleteMatching("waiting_question", { sessionId: sid })) changed = true;
          if (changed) emitChange();
          return;
        }
        if (evName === "api-session/error" && sid) {
          const errMsg =
            typeof secondArg === "string"
              ? secondArg
              : secondArg?.message ?? firstArg?.error?.message ?? firstArg?.message ?? "";
          recordEvent({ type: "turn_failed", sessionId: sid, summary: errMsg });
          return;
        }
        if (evName === "api-session/status" && sid) {
          const rawStatus =
            typeof secondArg === "string"
              ? secondArg
              : secondArg?.status ?? secondArg?.state ?? firstArg?.status ?? firstArg?.state ?? "";
          const st = String(rawStatus).toLowerCase();
          if (st === "running" || st === "streaming" || st === "in_progress" || st === "busy") {
            recordEvent({ type: "session_running", sessionId: sid });
          } else if (st === "failed" || st === "error") {
            recordEvent({
              type: "turn_failed",
              sessionId: sid,
              summary: secondArg?.error ?? secondArg?.message ?? ""
            });
          } else if ((st === "idle" || st === "completed" || st === "done") && runningSessions.has(String(sid))) {
            recordEvent({ type: "turn_completed", sessionId: sid });
          }
          return;
        }
        if (evName) {
          recordEvent({
            type: evName,
            sessionId: sid,
            requestId: frame.eventId ?? frame.requestId ?? secondArg?.requestId ?? null,
            workspaceId: frame.workspaceId ?? firstArg?.workspaceId ?? null,
            title: frame.title ?? firstArg?.title ?? "",
            summary: frame.summary ?? firstArg?.summary ?? ""
          });
        }
        return;
      }

      // Legacy flat event frame fallback
      recordEvent({
        type: frame.event ?? frame.type ?? frame.kind,
        sessionId: frame.sessionId ?? frame.agentId ?? frame.data?.sessionId ?? contextSessionId,
        requestId: frame.requestId ?? frame.eventId ?? frame.id ?? frame.data?.requestId,
        workspaceId: frame.workspaceId ?? frame.data?.workspaceId,
        title: frame.title ?? frame.data?.title,
        summary: frame.summary ?? frame.data?.summary
      });
      return;
    }
    if (endpoint === "session/follow") {
      // DSH 0.4.0 SessionFollowFrame: { type: "event", event: { type: "turn/start"|"turn/end", data } }
      if (frame.type === "event" && frame.event && typeof frame.event === "object") {
        const sid =
          frame.sessionId ??
          frame.event.sessionId ??
          frame.event.data?.sessionId ??
          contextSessionId;
        const evType = String(frame.event.type || "").toLowerCase();
        if (!sid || !evType) return;
        if (evType === "turn/start" || evType === "turn_start") {
          recordEvent({ type: "session_running", sessionId: sid, workspaceId: frame.workspaceId, title: frame.title });
          return;
        }
        if (evType === "turn/end" || evType === "turn_end") {
          const endReason = String(frame.event.data?.reason ?? frame.event.data?.status ?? "").toLowerCase();
          if (endReason === "error" || endReason === "failed") {
            recordEvent({
              type: "turn_failed",
              sessionId: sid,
              workspaceId: frame.workspaceId,
              title: frame.title,
              summary: frame.event.data?.error ?? frame.event.data?.message ?? ""
            });
          } else if (runningSessions.has(String(sid))) {
            recordEvent({
              type: "turn_completed",
              sessionId: sid,
              workspaceId: frame.workspaceId,
              title: frame.title,
              summary: frame.event.data?.summary ?? ""
            });
          }
          return;
        }
      }

      const sessionId = frame.sessionId ?? frame.session?.id ?? frame.data?.sessionId ?? contextSessionId;
      const status = String(frame.status ?? frame.turnStatus ?? frame.state ?? "").toLowerCase();
      if (!sessionId || !status) return;
      if (status === "running" || status === "streaming" || status === "in_progress") {
        recordEvent({ type: "session_running", sessionId, workspaceId: frame.workspaceId, title: frame.title });
      } else if (status === "failed" || status === "error") {
        recordEvent({ type: "turn_failed", sessionId, workspaceId: frame.workspaceId, title: frame.title, summary: frame.error ?? frame.summary });
      } else if ((status === "completed" || status === "idle" || status === "done") && runningSessions.has(String(sessionId))) {
        recordEvent({ type: "turn_completed", sessionId, workspaceId: frame.workspaceId, title: frame.title, summary: frame.summary });
      }
    }
  }

  function ackUnread(target = null) {
    let changed = false;
    const isUnread = (item) =>
      item.status === "completed_unread" || item.status === "failed_unread";

    if (target && typeof target === "object" && !Array.isArray(target)) {
      const hasItemIds = Array.isArray(target.itemIds);
      const idSet = hasItemIds ? new Set(target.itemIds.map(String)) : null;
      const targetSid =
        typeof target.sessionId === "string" && target.sessionId.trim()
          ? target.sessionId.trim()
          : "";
      if (!hasItemIds && !targetSid) {
        for (const [id, item] of itemsById) {
          if (isUnread(item)) {
            itemsById.delete(id);
            changed = true;
          }
        }
      } else {
        for (const [id, item] of itemsById) {
          if (!isUnread(item)) continue;
          const matchByIds =
            idSet !== null &&
            (idSet.has(id) || idSet.has(item.itemId) || idSet.has(item.sessionId));
          const matchBySid = targetSid !== "" && item.sessionId === targetSid;
          if (matchByIds || matchBySid) {
            itemsById.delete(id);
            changed = true;
          }
        }
      }
    } else if (Array.isArray(target)) {
      const set = new Set(target.map(String));
      for (const [id, item] of itemsById) {
        if (isUnread(item) && (set.has(id) || set.has(item.itemId) || set.has(item.sessionId))) {
          itemsById.delete(id);
          changed = true;
        }
      }
    } else if (typeof target === "string" && target.trim()) {
      const needle = target.trim();
      for (const [id, item] of itemsById) {
        if (isUnread(item) && (id === needle || item.itemId === needle || item.sessionId === needle)) {
          itemsById.delete(id);
          changed = true;
        }
      }
    } else {
      for (const [id, item] of itemsById) {
        if (isUnread(item)) {
          itemsById.delete(id);
          changed = true;
        }
      }
    }
    if (changed) emitChange();
    return getSnapshot().digest;
  }

  function resolveToken(token) {
    const t = String(token || "").trim();
    const items = sortedItems();
    const digest = buildDigest(items);
    const item = t ? items.find((it) => it.attentionToken === t) ?? null : null;
    if (!item) {
      return { found: false, kind: null, sessionId: null, itemId: null, digest, item: null };
    }
    return {
      found: true,
      kind: item.kind,
      sessionId: item.sessionId,
      itemId: item.itemId,
      workspaceId: item.workspaceId,
      title: item.title,
      status: item.status,
      digest,
      item
    };
  }

  function waitWithAbort(ms, signal) {
    if (signal.aborted) return Promise.resolve();
    return new Promise((resolve) => {
      const timer = setTimeout(() => {
        signal.removeEventListener("abort", onAbort);
        resolve();
      }, ms);
      timer.unref?.();
      const onAbort = () => {
        clearTimeout(timer);
        resolve();
      };
      signal.addEventListener("abort", onAbort, { once: true });
    });
  }

  function startWatching(gatewayAdapter, { baseBackoffMs = 250, maxBackoffMs = 5000 } = {}) {
    stopWatching();
    if (!gatewayAdapter) return false;
    const hasStreamsNow = typeof gatewayAdapter.hasStreams === "function" && gatewayAdapter.hasStreams();
    const controller = new AbortController();
    watchController = controller;
    (async () => {
      let backoffMs = baseBackoffMs;
      while (!controller.signal.aborted) {
        if (typeof gatewayAdapter.hasStreams !== "function" || !gatewayAdapter.hasStreams()) {
          await waitWithAbort(backoffMs, controller.signal);
          backoffMs = Math.min(maxBackoffMs, backoffMs * 2);
          continue;
        }
        try {
          // Use interactions: "none" so background attention watching never claims
          // ownership of approval/user-question waterfalls or blocks settlement.
          const observerPeer =
            typeof gatewayAdapter.getObserverPeer === "function" ? gatewayAdapter.getObserverPeer() : null;
          if (observerPeer && observerPeer.interactions && observerPeer.interactions !== "none") {
            // Connection rejected non-answering peer; do not open an answering $events stream in background.
            return;
          }
          const stream = await gatewayAdapter.openStream("$events", {}, controller.signal, undefined, {
            interactions: "none"
          });
          backoffMs = baseBackoffMs;
          for await (const _frame of stream) {
            if (controller.signal.aborted) break;
            // gatewayAdapter.openStream already calls observeStreamFrame("$events", value).
          }
        } catch {
          // Best-effort background watcher; retry with backoff until disposed.
        }
        if (controller.signal.aborted) break;
        await waitWithAbort(backoffMs, controller.signal);
        backoffMs = Math.min(maxBackoffMs, backoffMs * 2);
      }
    })();
    return hasStreamsNow;
  }

  function stopWatching() {
    if (watchController) {
      const ac = watchController;
      watchController = null;
      ac.abort(new Error("attention watcher stopped"));
    }
  }

  function onChangeSubscribe(cb) {
    if (typeof cb !== "function") return () => {};
    listeners.add(cb);
    return () => listeners.delete(cb);
  }

  return {
    getSnapshot,
    recordEvent,
    observeCall,
    observeEventResult,
    observeStreamFrame,
    ackUnread,
    resolveToken,
    onChange: onChangeSubscribe,
    startWatching,
    stopWatching,
    dispose() {
      stopWatching();
      listeners.clear();
    }
  };
}
