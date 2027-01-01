import assert from "node:assert/strict";
import fs from "node:fs/promises";
import net from "node:net";
import os from "node:os";
import path from "node:path";
import { test } from "node:test";

import { createGatewayAdapter } from "../gateway-adapter.mjs";
import { createIpcClient } from "../ipc-client.mjs";
import {
  TOOL_CALL_ARGS_MAX_UTF16,
  TOOL_CALL_ARGS_TRUNCATION_SUFFIX,
  TOOL_RESULT_MAX_UTF16,
  TOOL_RESULT_TRUNCATION_SUFFIX,
  compactStreamTimes,
  slimSessionEvent,
  slimSessionFollowFrame,
  slimSessionPage
} from "../session-slimmer.mjs";

function refScanStreamTimes(stream) {
  let first = 0;
  let last = 0;
  if (!Array.isArray(stream)) return [0, 0];
  for (const item of stream) {
    const time0 = Number(item?.time0 ?? 0);
    if (!Number.isFinite(time0) || time0 <= 0) continue;
    if (first === 0 || time0 < first) first = time0;
    let end = time0;
    if (Array.isArray(item?.dt)) {
      for (const dt of item.dt) {
        if (Number.isFinite(dt) && dt > 0) end += dt;
      }
    }
    if (end > last) last = end;
  }
  return [first, last];
}

test("compactStreamTimes matches ChatEngine.scanStreamTimes() and shrinks large arrays >99%", () => {
  const bigStream = [];
  for (let i = 0; i < 400; i++) {
    bigStream.push({
      type: "text-delta",
      time0: 1_700_000_000_000 + i * 25,
      dt: [3, 4, 5, 2],
      chunks: ["hello world", "token", i]
    });
  }
  const compact = compactStreamTimes(bigStream);
  assert.equal(compact.length, 1);
  assert.deepEqual(refScanStreamTimes(compact), refScanStreamTimes(bigStream));

  const beforeBytes = JSON.stringify(bigStream).length;
  const afterBytes = JSON.stringify(compact).length;
  assert.ok(afterBytes < beforeBytes * 0.01, `expected >99% shrink, got ${afterBytes}/${beforeBytes}`);

  // Single timestamp with no dt delta
  const single = compactStreamTimes([{ time0: 5000, dt: [] }]);
  assert.deepEqual(single, [{ time0: 5000, dt: [] }]);
  assert.deepEqual(refScanStreamTimes(single), [5000, 5000]);

  // Empty / invalid stream returns null
  assert.equal(compactStreamTimes([]), null);
  assert.equal(compactStreamTimes([{ time0: 0, dt: [10] }]), null);

  // Assistant event with invalid stream removes stream key completely
  const ev = slimSessionEvent({
    seq: 12,
    type: "assistant/message",
    data: { message: { content: [] }, usage: { outputTokens: 10 }, stream: [{ time0: 0 }] }
  });
  assert.equal(Object.prototype.hasOwnProperty.call(ev.data, "stream"), false);
  assert.deepEqual(ev.data.usage, { outputTokens: 10 });
});

test("slimSessionFollowFrame preserves boundary seqs for dropped internal events while dropping middle ones", () => {
  const snap = slimSessionFollowFrame({
    type: "snapshot",
    hasMore: true,
    records: [
      { type: "event", event: { seq: 100, type: "request/header", data: { giant: "A".repeat(10_000) } } },
      { type: "event", event: { seq: 101, type: "system/message", data: { giant: "B".repeat(10_000) } } },
      { type: "event", event: { seq: 102, type: "user/message", data: { content: [{ type: "text", text: "hi" }] } } },
      { type: "event", event: { seq: 103, type: "compaction/summary", data: { giant: "C".repeat(10_000) } } },
      { type: "event", event: { seq: 104, type: "step/end", data: { giant: "D".repeat(10_000) } } }
    ]
  });

  assert.equal(snap.records.length, 3);
  assert.deepEqual(snap.records[0], { type: "event", event: { seq: 100, type: "request/header" } });
  assert.equal(snap.records[1].event.seq, 102);
  assert.equal(snap.records[1].event.type, "user/message");
  assert.deepEqual(snap.records[2], { type: "event", event: { seq: 104, type: "step/end" } });

  // Single event incremental frame for ignored internal event retains { seq, type } stub without data
  const single = slimSessionFollowFrame({
    type: "event",
    event: { seq: 105, type: "request/header", data: { huge: true } }
  });
  assert.deepEqual(single, { type: "event", event: { seq: 105, type: "request/header" } });

  // Assistant stream frames pass through unchanged
  const streamFrame = { type: "assistant-stream", frame: { type: "chunk", attemptId: "a1" } };
  assert.strictEqual(slimSessionFollowFrame(streamFrame), streamFrame);
});

test("slimSessionEvent strips base64 images and truncates tool/result and tool/call safely on emoji boundaries", () => {
  const userEv = slimSessionEvent({
    seq: 1,
    type: "user/message",
    data: {
      source: { kind: "user" },
      content: [
        { type: "text", text: "look" },
        { type: "image", mediaType: "image/png", name: "a.png", data: "BASE64".repeat(500) }
      ]
    }
  });
  assert.equal(userEv.data.content.length, 2);
  assert.deepEqual(userEv.data.content[1], { type: "image", mediaType: "image/png", name: "a.png" });

  // Put a 2-unit emoji right across the 8000 boundary (index 7999 high surrogate, 8000 low surrogate).
  const textWithEmojiOnCut = "x".repeat(TOOL_RESULT_MAX_UTF16 - 1) + "😀" + "tail";
  const toolResEv = slimSessionEvent({
    seq: 2,
    type: "tool/result",
    data: {
      message: {
        toolCallId: "c1",
        content: [
          { type: "text", text: textWithEmojiOnCut },
          { type: "image", mediaType: "image/jpeg", name: "shot.jpg", data: "IMG".repeat(500) }
        ]
      }
    }
  });
  const slimText = toolResEv.data.message.content[0].text;
  assert.equal(slimText, "x".repeat(TOOL_RESULT_MAX_UTF16 - 1) + TOOL_RESULT_TRUNCATION_SUFFIX);
  // Confirm no lone high surrogate left behind before suffix
  assert.equal(slimText.isWellFormed?.() ?? true, true);
  assert.deepEqual(toolResEv.data.message.content[1], { type: "image", mediaType: "image/jpeg", name: "shot.jpg" });

  const longArgs = "a".repeat(TOOL_CALL_ARGS_MAX_UTF16 + 500);
  const toolCallEv = slimSessionEvent({
    seq: 3,
    type: "tool/call",
    data: { callId: "c1", name: "run", arguments: longArgs }
  });
  assert.equal(
    toolCallEv.data.arguments,
    "a".repeat(TOOL_CALL_ARGS_MAX_UTF16) + TOOL_CALL_ARGS_TRUNCATION_SUFFIX
  );

  // slimSessionPage works identically on page records
  const page = slimSessionPage({
    hasMore: false,
    records: [
      { type: "event", event: { seq: 10, type: "system/message", data: { big: "1" } } },
      { type: "event", event: { seq: 11, type: "step/end", data: { big: "2" } } },
      { type: "event", event: { seq: 12, type: "tool/call", data: { callId: "c2", arguments: longArgs } } }
    ]
  });
  assert.equal(page.records.length, 2);
  assert.deepEqual(page.records[0], { type: "event", event: { seq: 10, type: "system/message" } });
  assert.equal(
    page.records[1].event.data.arguments,
    "a".repeat(TOOL_CALL_ARGS_MAX_UTF16) + TOOL_CALL_ARGS_TRUNCATION_SUFFIX
  );
});

test("gatewayAdapter bidirectionally falls back between session/events and session/page and slims results", async () => {
  const samplePage = {
    hasMore: true,
    records: [
      { type: "event", event: { seq: 5, type: "request/header", data: { secret: "x" } } },
      { type: "event", event: { seq: 6, type: "step/end", data: { drop: true } } },
      {
        type: "event",
        event: {
          seq: 7,
          type: "assistant/message",
          data: {
            message: { content: [] },
            stream: [{ time0: 1000, dt: [10, 20] }, { time0: 1050, dt: [30] }]
          }
        }
      }
    ]
  };

  // Host only has session/page -> calling session/events falls back to session/page
  const callsA = [];
  const adapterA = createGatewayAdapter({
    get(name) {
      if (name !== "typertGateway") return null;
      return {
        async dispatchRpc(endpoint, req) {
          callsA.push(endpoint);
          if (endpoint === "session/events") {
            return { ok: false, error: { code: "method_not_found", message: "unknown method" } };
          }
          if (endpoint === "session/page") {
            assert.equal(req.args.request.beforeSeq, 20);
            return { ok: true, value: samplePage };
          }
          return { ok: false, error: { code: "unexpected", message: endpoint } };
        }
      };
    }
  });
  const resA = await adapterA.call("session/events", { request: { beforeSeq: 20 } });
  assert.deepEqual(callsA, ["session/events", "session/page"]);
  assert.equal(resA.records.length, 2);
  assert.deepEqual(resA.records[0], { type: "event", event: { seq: 5, type: "request/header" } });
  assert.deepEqual(resA.records[1].event.data.stream, [{ time0: 1000, dt: [80] }]);
  adapterA.dispose();

  // Host only has session/events -> calling session/page falls back to session/events
  const callsB = [];
  const adapterB = createGatewayAdapter({
    get(name) {
      if (name !== "typertGateway") return null;
      return {
        async dispatchRpc(endpoint) {
          callsB.push(endpoint);
          if (endpoint === "session/page") {
            return { ok: false, error: { code: "unknown_endpoint", message: "unknown endpoint" } };
          }
          if (endpoint === "session/events") {
            return { ok: true, value: samplePage };
          }
          return { ok: false, error: { code: "unexpected", message: endpoint } };
        }
      };
    }
  });
  const resB = await adapterB.call("session/page", { request: { beforeSeq: 20 } });
  assert.deepEqual(callsB, ["session/page", "session/events"]);
  assert.equal(resB.records.length, 2);
  assert.deepEqual(resB.records[1].event.data.stream, [{ time0: 1000, dt: [80] }]);
  adapterB.dispose();

  // session/follow stream frames are slimmed in-flight
  const adapterStream = createGatewayAdapter({
    get(name) {
      if (name !== "typertGateway") return null;
      return {
        async openWireStream() {
          return (async function* () {
            yield {
              ok: true,
              value: {
                type: "snapshot",
                records: samplePage.records
              }
            };
            yield {
              ok: true,
              value: {
                type: "event",
                event: { seq: 8, type: "request/header", data: { big: "zzz" } }
              }
            };
          })();
        }
      };
    }
  });
  const frames = [];
  for await (const f of await adapterStream.openStream("session/follow", {}, new AbortController().signal)) {
    frames.push(f);
  }
  assert.equal(frames.length, 2);
  assert.equal(frames[0].records.length, 2);
  assert.deepEqual(frames[0].records[1].event.data.stream, [{ time0: 1000, dt: [80] }]);
  assert.deepEqual(frames[1], { type: "event", event: { seq: 8, type: "request/header" } });
  adapterStream.dispose();
});

test("ipc-client closes stream with PAYLOAD_TOO_LARGE instead of silent completed on oversized stream frame", async () => {
  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "mlnk-ipc-ovf-"));
  const sockPath =
    process.platform === "win32"
      ? `\\\\.\\pipe\\mlnk-ipc-ovf-${process.pid}-${Date.now()}`
      : path.join(tmpDir, "hostd.sock");
  const receivedMessages = [];
  let resolveClose = null;
  const closeSeen = new Promise((r) => { resolveClose = r; });

  const server = net.createServer((sock) => {
    let buf = "";
    sock.on("data", (chunk) => {
      buf += chunk.toString("utf8");
      while (true) {
        const nl = buf.indexOf("\n");
        if (nl < 0) break;
        const line = buf.slice(0, nl).trim();
        buf = buf.slice(nl + 1);
        if (!line) continue;
        const msg = JSON.parse(line);
        receivedMessages.push(msg);
        if (msg.type === "bridge.hello") {
          sock.write(`${JSON.stringify({ type: "bridge.welcome", deviceId: "d1", fingerprint: "FP" })}\n`);
          sock.write(`${JSON.stringify({ type: "gateway.stream.open", streamId: "st-big", endpoint: "session/follow", args: {} })}\n`);
        } else if (msg.type === "gateway.stream.close") {
          resolveClose?.(msg);
        }
      }
    });
  });
  await new Promise((resolve) => server.listen(sockPath, resolve));

  const client = createIpcClient({
    socketPath: sockPath,
    maxLineBytes: 512,
    gatewayAdapter: {
      async openStream() {
        return (async function* () {
          yield { type: "snapshot", blob: "X".repeat(2048) };
          yield { type: "event", event: { seq: 2, type: "turn/end" } };
        })();
      }
    }
  });

  try {
    await client.waitUntilConnected(3000);
    const closeMsg = await Promise.race([
      closeSeen,
      new Promise((_, reject) => setTimeout(() => reject(new Error("timed out waiting for close")), 3000))
    ]);
    assert.equal(closeMsg.streamId, "st-big");
    assert.ok(String(closeMsg.reason).includes("PAYLOAD_TOO_LARGE"));
    const closeMsgs = receivedMessages.filter((m) => m.type === "gateway.stream.close" && m.streamId === "st-big");
    assert.equal(closeMsgs.length, 1);
  } finally {
    client.close();
    server.closeAllConnections?.();
    await new Promise((resolve) => server.close(resolve));
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});
