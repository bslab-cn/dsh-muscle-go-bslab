// Pure-function slimming helpers for session/follow, session/events, and session/page payloads.

export const CONSUMED_EVENT_TYPES = new Set([
  "turn/start",
  "step/start",
  "turn/end",
  "user/message",
  "assistant/message",
  "assistant/attempt",
  "tool/call",
  "tool/result",
  "deliverables/presented",
  "permission/preset",
  "plan/mode",
  "sandbox/mode",
  "command/run",
  "command/done",
  "agent/inbox/spliced"
]);

export const TOOL_RESULT_MAX_UTF16 = 8_000;
export const TOOL_RESULT_TRUNCATION_SUFFIX = "\n…（输出较长，手机端已截断显示）";
export const TOOL_CALL_ARGS_MAX_UTF16 = 16_000;
export const TOOL_CALL_ARGS_TRUNCATION_SUFFIX = "…（参数较长已截断）";

export function truncateUtf16Safe(raw, maxUnits, suffix) {
  if (typeof raw !== "string" || raw.length <= maxUnits) return raw;
  let cut = Math.max(0, maxUnits);
  if (cut > 0) {
    const code = raw.charCodeAt(cut - 1);
    if (code >= 0xd800 && code <= 0xdbff) {
      cut -= 1;
    }
  }
  return raw.slice(0, cut) + suffix;
}

/**
 * Compresses a per-token assistant `stream` array into at most one `[first, last]` time anchor
 * matching Android `ChatEngine.scanStreamTimes()`.
 */
export function compactStreamTimes(stream) {
  if (!Array.isArray(stream) || stream.length === 0) return null;
  let first = 0;
  let last = 0;
  for (let i = 0; i < stream.length; i++) {
    const item = stream[i];
    if (!item || typeof item !== "object") continue;
    const time0 = Number(item.time0);
    if (!Number.isFinite(time0) || time0 <= 0) continue;
    if (first === 0 || time0 < first) first = time0;
    let end = time0;
    if (Array.isArray(item.dt)) {
      for (let j = 0; j < item.dt.length; j++) {
        const dt = Number(item.dt[j]);
        if (Number.isFinite(dt) && dt > 0) end += dt;
      }
    }
    if (end > last) last = end;
  }
  if (first <= 0) return null;
  return [{ time0: first, dt: last > first ? [last - first] : [] }];
}

function slimImageBlock(block) {
  const out = { type: "image" };
  if (block.mediaType !== undefined) out.mediaType = block.mediaType;
  if (block.name !== undefined) out.name = block.name;
  return out;
}

function slimContentArray(content, truncateText) {
  if (!Array.isArray(content)) return content;
  let changed = false;
  const out = content.map((block) => {
    if (!block || typeof block !== "object") return block;
    if (block.type === "image") {
      if (Object.prototype.hasOwnProperty.call(block, "data")) {
        changed = true;
        return slimImageBlock(block);
      }
      return block;
    }
    if (truncateText && block.type === "text" && typeof block.text === "string") {
      const capped = truncateUtf16Safe(block.text, TOOL_RESULT_MAX_UTF16, TOOL_RESULT_TRUNCATION_SUFFIX);
      if (capped !== block.text) {
        changed = true;
        return { ...block, text: capped };
      }
    }
    return block;
  });
  return changed ? out : content;
}

export function slimSessionEvent(ev) {
  if (!ev || typeof ev !== "object" || Array.isArray(ev)) return ev;
  const type = ev.type;
  if (!CONSUMED_EVENT_TYPES.has(type)) {
    const stub = { type };
    if (ev.seq !== undefined) stub.seq = ev.seq;
    return stub;
  }
  const data = ev.data;
  if (!data || typeof data !== "object" || Array.isArray(data)) return ev;

  if (type === "assistant/message") {
    if (!Object.prototype.hasOwnProperty.call(data, "stream")) return ev;
    const compact = compactStreamTimes(data.stream);
    const nextData = { ...data };
    if (compact) nextData.stream = compact;
    else delete nextData.stream;
    return { ...ev, data: nextData };
  }

  if (type === "tool/result") {
    const msg = data.message;
    if (!msg || typeof msg !== "object" || !Array.isArray(msg.content)) return ev;
    const nextContent = slimContentArray(msg.content, true);
    if (nextContent === msg.content) return ev;
    return {
      ...ev,
      data: {
        ...data,
        message: {
          ...msg,
          content: nextContent
        }
      }
    };
  }

  if (type === "user/message") {
    if (!Array.isArray(data.content)) return ev;
    const nextContent = slimContentArray(data.content, false);
    if (nextContent === data.content) return ev;
    return {
      ...ev,
      data: {
        ...data,
        content: nextContent
      }
    };
  }

  if (type === "tool/call") {
    if (typeof data.arguments !== "string") return ev;
    const capped = truncateUtf16Safe(data.arguments, TOOL_CALL_ARGS_MAX_UTF16, TOOL_CALL_ARGS_TRUNCATION_SUFFIX);
    if (capped === data.arguments) return ev;
    return {
      ...ev,
      data: {
        ...data,
        arguments: capped
      }
    };
  }

  return ev;
}

export function slimSessionRecords(records) {
  if (!Array.isArray(records) || records.length === 0) return records;

  let minSeq = Infinity;
  let maxSeq = -Infinity;
  let minSeqIdx = -1;
  let maxSeqIdx = -1;
  for (let i = 0; i < records.length; i++) {
    const seq = records[i]?.event?.seq;
    if (typeof seq === "number" && Number.isFinite(seq)) {
      if (seq < minSeq) {
        minSeq = seq;
        minSeqIdx = i;
      }
      if (seq > maxSeq) {
        maxSeq = seq;
        maxSeqIdx = i;
      }
    }
  }

  const lastIdx = records.length - 1;
  const out = [];
  for (let i = 0; i < records.length; i++) {
    const rec = records[i];
    const ev = rec?.event;
    if (!ev || typeof ev !== "object" || Array.isArray(ev)) {
      out.push(rec);
      continue;
    }
    if (CONSUMED_EVENT_TYPES.has(ev.type)) {
      out.push({ ...rec, event: slimSessionEvent(ev) });
      continue;
    }
    const isBoundary = i === 0 || i === lastIdx || i === minSeqIdx || i === maxSeqIdx;
    if (isBoundary) {
      out.push({
        type: rec.type ?? "event",
        event: slimSessionEvent(ev)
      });
    }
  }
  return out;
}

export function slimSessionPage(value) {
  if (!value || typeof value !== "object" || Array.isArray(value)) return value;
  if (!Array.isArray(value.records)) return value;
  return { ...value, records: slimSessionRecords(value.records) };
}

export function slimSessionFollowFrame(frame) {
  if (!frame || typeof frame !== "object" || Array.isArray(frame)) return frame;
  if (frame.type === "snapshot" && Array.isArray(frame.records)) {
    return { ...frame, records: slimSessionRecords(frame.records) };
  }
  if (frame.type === "event" && frame.event && typeof frame.event === "object") {
    return { ...frame, event: slimSessionEvent(frame.event) };
  }
  return frame;
}
