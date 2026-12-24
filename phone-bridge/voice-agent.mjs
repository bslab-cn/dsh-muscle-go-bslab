// Lightweight direct DeepSeek Flash agent loop embedded in dsh-phone-bridge.
// Runs phone voice tasks in the background without creating any workspace session.
import { randomUUID } from "node:crypto";

export const VOICE_AGENT_SYSTEM_PROMPT = [
  "你是安卓手机极速控机助手。收到用户语音指令后，直接调用工具完成多步操作，不要输出多余解释。",
  "规则：",
  "1. 打开应用直接调 phone_act(action='launch_app', appName='应用名')；关闭当前应用调 phone_act(action='close_app')。",
  "2. phone_act 默认返回操作后的最新屏幕控件树（observeAfter=true），列表项（短信条目、股票行等）已把内部文字聚合成单条可点击节点（带 f:'c' 与 'A | B | C' 文本），点第一条/第一个直接 click 对应 nodeId；若点击 nodeId 无效，可按该节点 bounds 中心坐标 [ (b[0]+b[2])/2, (b[1]+b[3])/2 ] 点击。",
  "3. 若刚 launch_app 后界面仍是桌面、空白、加载中或出现开屏广告：① 看到「跳过/关闭/稍后/我知道了」先点掉；② 页面未加载出列表时调 phone_wait(ms=1500, observeAfter=true) 再看。",
  "4. 若屏幕出现双开选择弹窗（com.vivo.doubleinstance），按用户意图或默认点主应用（vid 含 main 或左边）。",
  "5. 若目标不在当前可视列表（例如同花顺首页需要先点「自选/行情」或向下滑动查找），主动切换底部/顶部 Tab 或用 swipe 上滑屏幕。",
  "6. 严禁替用户确认支付、转账、下单、删除、卸载等高危操作。",
  "7. 全部完成后立刻调用 phone_done(summary='结果')；若用户要求「看看是什么/读一下」，summary 必须写出实际看到的关键正文内容（不超过 60 字），引擎会自动显示在手机悬浮球上。"
].join("\n");

export const VOICE_AGENT_ACTIONS = [
  "click",
  "long_click",
  "swipe",
  "input_text",
  "back",
  "home",
  "recents",
  "launch_app",
  "close_app"
];

export const FAST_PHONE_TOOLS = [
  {
    name: "phone_observe",
    description: "读取当前手机屏幕控件树（含当前包名与可见控件）。",
    parameters: {
      type: "object",
      properties: {
        maxNodes: { type: "integer", minimum: 1, maximum: 200, description: "最多返回节点数，默认 90。" }
      },
      additionalProperties: false
    }
  },
  {
    name: "phone_act",
    description: "执行一次手机操作。close_app 会调出多任务划掉当前应用并回桌面。默认操作后自动返回新屏幕控件树。",
    parameters: {
      type: "object",
      properties: {
        action: { type: "string", enum: VOICE_AGENT_ACTIONS },
        nodeId: { type: "string", description: "控件树里的节点 id，如 n12。" },
        x: { type: "number" },
        y: { type: "number" },
        x1: { type: "number" },
        y1: { type: "number" },
        x2: { type: "number" },
        y2: { type: "number" },
        durationMs: { type: "integer", minimum: 50, maximum: 5000 },
        text: { type: "string", description: "input_text 要填入的文字。" },
        packageName: { type: "string" },
        appName: { type: "string", description: "launch_app 要打开的应用名称，如 微信、支付宝。" },
        observeAfter: { type: "boolean", description: "操作后是否自动回传新屏幕，默认 true。" },
        observeDelayMs: { type: "integer", minimum: 0, maximum: 2000, description: "操作后等待回屏毫秒数，默认 400。" }
      },
      required: ["action"],
      additionalProperties: false
    }
  },
  {
    name: "phone_wait",
    description: "等待指定毫秒，用于等待应用启动或按用户要求停留几秒。",
    parameters: {
      type: "object",
      properties: {
        ms: { type: "integer", minimum: 100, maximum: 10000, description: "等待毫秒数，默认 700。" },
        observeAfter: { type: "boolean", description: "等待后是否读取屏幕，默认 false；若只需停留后执行 close_app/home 请保持 false。" }
      },
      additionalProperties: false
    }
  },
  {
    name: "phone_done",
    description: "任务完成或无法继续时调用，向用户汇报简短中文结果（会自动展示在手机悬浮球上）。",
    parameters: {
      type: "object",
      properties: {
        summary: { type: "string", description: "给用户的简短中文反馈；若用户问「看看是什么」请写出关键正文内容，不超过 64 字。" }
      },
      required: ["summary"],
      additionalProperties: false
    }
  },
  {
    name: "phone_emergency_stop",
    description: "遇到风险或用户要求停止时立即急停。",
    parameters: {
      type: "object",
      properties: {
        reason: { type: "string" }
      },
      additionalProperties: false
    }
  }
];

function scoreCandidate(providerId, modelId) {
  const p = String(providerId || "").toLowerCase();
  const m = String(modelId || "").toLowerCase();
  if (!p || !m) return -1;
  // Never pick image/video/audio-only models for tool-calling control.
  if (/(image|video|audio|tts|asr|whisper|embed|rerank)/.test(m)) return -1;
  if (m === "deepseek-flash") return 1000;
  if (m.includes("deepseek-flash")) return 950;
  if (p.includes("deepseek") && m.includes("flash")) return 920;
  if (p.includes("deepseek") && m.includes("chat")) return 850;
  if (m.includes("flash-lite") || m.includes("flash_lite")) return 800;
  if (m.includes("flash")) return 780;
  if (m.includes("helium")) return 700;
  if (m.includes("haiku")) return 650;
  if (p.includes("deepseek")) return 600;
  return 100;
}

export async function resolveFastRoute(llm, fallbackRouteFn) {
  if (llm && typeof llm.listProviders === "function" && typeof llm.listModels === "function") {
    try {
      const providers = await llm.listProviders();
      let best = null;
      for (const prov of Array.isArray(providers) ? providers : []) {
        const pid = typeof prov === "string" ? prov : prov?.id;
        if (!pid) continue;
        let models = [];
        try {
          models = await llm.listModels(pid);
        } catch {
          continue;
        }
        for (const mod of Array.isArray(models) ? models : []) {
          const mid = typeof mod === "string" ? mod : mod?.id;
          const score = scoreCandidate(pid, mid);
          if (score > (best?.score ?? -1)) {
            best = { provider: pid, model: mid, score };
          }
        }
      }
      if (best) return { provider: best.provider, model: best.model };
    } catch {
      // Fall through to fallbackRouteFn.
    }
  }
  const fb = typeof fallbackRouteFn === "function" ? fallbackRouteFn() : null;
  if (fb?.provider && fb?.model) return { provider: fb.provider, model: fb.model };
  return null;
}

function parseArgs(raw) {
  if (raw && typeof raw === "object") return raw;
  if (typeof raw !== "string" || !raw.trim()) return {};
  try {
    return JSON.parse(raw);
  } catch {
    return {};
  }
}

/** Minimal stream assembler compatible with @deepseek-ai/dsh-llm StreamChunk events. */
export async function assembleLlmStream(stream, signal) {
  const partials = new Map();
  const order = [];
  let finish = null;

  const ensure = (index, blockType) => {
    let p = partials.get(index);
    if (!p) {
      order.push(index);
      p = { blockType, text: "", toolCallId: "", toolCallName: "", toolCallArguments: "", block: null };
      partials.set(index, p);
    }
    return p;
  };

  for await (const chunk of stream) {
    if (signal?.aborted) throw new Error("aborted");
    if (!chunk || typeof chunk !== "object") continue;
    switch (chunk.type) {
      case "block-start":
        ensure(chunk.index, chunk.blockType);
        break;
      case "text-delta": {
        const p = ensure(chunk.index, "text");
        if (!p.block) p.text += String(chunk.text ?? "");
        break;
      }
      case "reasoning-delta": {
        const p = ensure(chunk.index, "reasoning");
        if (!p.block) p.text += String(chunk.text ?? "");
        break;
      }
      case "tool-call-delta": {
        const p = ensure(chunk.index, "tool-call");
        if (!p.block) {
          if (chunk.id) p.toolCallId = chunk.id;
          if (chunk.name) p.toolCallName = chunk.name;
          if (chunk.argumentsDelta) p.toolCallArguments += chunk.argumentsDelta;
        }
        break;
      }
      case "block-end": {
        const p = ensure(chunk.index, chunk.block?.type || "text");
        if (!p.block && chunk.block) p.block = chunk.block;
        break;
      }
      case "finish":
        finish = chunk.reason ?? null;
        break;
      default:
        break;
    }
  }

  const blocks = [];
  const toolCalls = [];
  const texts = [];

  for (const idx of order) {
    const p = partials.get(idx);
    if (!p) continue;
    if (p.block) {
      blocks.push(p.block);
      if (p.block.type === "tool-call") {
        toolCalls.push({
          id: p.block.id,
          name: p.block.name,
          arguments: parseArgs(p.block.arguments)
        });
      } else if (p.block.type === "text" && p.block.text) {
        texts.push(p.block.text);
      }
    } else if (p.blockType === "tool-call" && p.toolCallName) {
      const id = p.toolCallId || `tc-${randomUUID()}`;
      const argsStr = p.toolCallArguments || "{}";
      blocks.push({ type: "tool-call", id, name: p.toolCallName, arguments: argsStr });
      toolCalls.push({ id, name: p.toolCallName, arguments: parseArgs(argsStr) });
    } else if (p.blockType === "text" && p.text) {
      blocks.push({ type: "text", text: p.text });
      texts.push(p.text);
    }
  }

  return { blocks, toolCalls, text: texts.join("").trim(), finish };
}

/** Compact observation payload to minimize tokens and latency for fast models. */
export function compactObservation(obs, maxNodes = 100) {
  if (!obs || typeof obs !== "object") return obs;
  const out = {};
  if (obs.package !== undefined) out.package = obs.package;
  if (obs.error) out.error = obs.error;
  if (Array.isArray(obs.nodes)) {
    const sliced = obs.nodes.slice(0, maxNodes).map((n) => {
      if (n && typeof n === "object" && (n.t !== undefined || n.d !== undefined || n.f !== undefined || n.b !== undefined)) {
        return n;
      }
      const item = { id: n.id };
      if (n.text) item.t = String(n.text).slice(0, 80);
      if (n.contentDescription) item.d = String(n.contentDescription).slice(0, 60);
      if (n.viewId) item.vid = String(n.viewId).split("/").pop();
      const flags = [];
      if (n.clickable) flags.push("c");
      if (n.editable) flags.push("e");
      if (n.scrollable) flags.push("s");
      if (flags.length) item.f = flags.join("");
      if (Array.isArray(n.bounds) && n.bounds.length === 4) item.b = n.bounds;
      return item;
    });
    out.nodes = sliced;
    if (obs.truncated || obs.nodes.length > maxNodes) out.truncated = true;
  }
  return out;
}

function compactActResult(data) {
  if (!data || typeof data !== "object") return data;
  const out = { ...data };
  if (out.observation) out.observation = compactObservation(out.observation);
  delete out.screenshotBase64;
  delete out.screenshot;
  return out;
}

function sleep(ms, signal) {
  return new Promise((resolve, reject) => {
    if (signal?.aborted) return reject(new Error("aborted"));
    const timer = setTimeout(() => {
      signal?.removeEventListener("abort", onAbort);
      resolve();
    }, ms);
    const onAbort = () => {
      clearTimeout(timer);
      reject(new Error("aborted"));
    };
    signal?.addEventListener("abort", onAbort, { once: true });
  });
}

export function createVoiceAgent({
  bridge,
  getLlm,
  getFallbackRoute,
  maxSteps = 12,
  stepTimeoutMs = 20000,
  routeCacheTtlMs = 60000,
  logger = console
}) {
  let cachedRoute = null;
  let cachedRouteAt = 0;
  let active = null; // { id, abort, promise }
  let lastTask = null;

  async function pickRoute(llm) {
    const now = Date.now();
    if (cachedRoute && now - cachedRouteAt < routeCacheTtlMs) return cachedRoute;
    const route = await resolveFastRoute(llm, getFallbackRoute);
    if (route) {
      cachedRoute = route;
      cachedRouteAt = now;
    }
    return route;
  }

  function cancelActive(reason = "cancelled") {
    if (!active) return false;
    try {
      active.abort.abort(new Error(reason));
    } catch {}
    active = null;
    return true;
  }

  async function executeTool(call, signal) {
    const name = call.name;
    const args = call.arguments || {};
    if (signal.aborted) throw new Error("aborted");

    switch (name) {
      case "phone_observe": {
        const maxNodes = Number.isFinite(args.maxNodes) ? Math.min(160, Math.max(1, args.maxNodes)) : 100;
        const data = await bridge.enqueueCommand("observe", { includeScreenshot: false, maxNodes }, 15000);
        return { done: false, result: compactObservation(data, maxNodes) };
      }
      case "phone_act": {
        const action = String(args.action || "");
        if (!VOICE_AGENT_ACTIONS.includes(action)) {
          return { done: false, isError: true, result: { error: `unsupported action: ${action}` } };
        }
        const { observeAfter, observeDelayMs, ...rest } = args;
        const payload = {
          ...rest,
          action,
          observeAfter: observeAfter !== false,
          observeDelayMs: Number.isFinite(observeDelayMs) ? observeDelayMs : action === "launch_app" ? 1500 : 450,
          maxNodes: 100
        };
        const data = await bridge.enqueueCommand("act", payload, 45000);
        return { done: false, result: compactActResult(data) };
      }
      case "phone_wait": {
        const ms = Number.isFinite(args.ms) ? Math.min(10000, Math.max(100, args.ms)) : 700;
        await sleep(ms, signal);
        if (args.observeAfter === true) {
          const data = await bridge.enqueueCommand("observe", { includeScreenshot: false, maxNodes: 100 }, 15000);
          return { done: false, result: compactObservation(data, 100) };
        }
        return { done: false, result: { ok: true, waitedMs: ms } };
      }
      case "phone_done": {
        const summary = String(args.summary || "已完成").trim();
        if (summary && !signal.aborted && !bridge.getStatus().emergencyStopped) {
          // 异步把结果回显到手机悬浮球胶囊，不阻塞结束返回
          bridge.enqueueCommand("notify", { text: summary.slice(0, 72), durationMs: 6500 }, 8000).catch(() => {});
        }
        return { done: true, summary, result: { ok: true, summary } };
      }
      case "phone_emergency_stop": {
        bridge.handleEmergencyStop(args.reason || "voice agent emergency stop");
        return { done: true, summary: "已急停", result: { ok: true, stopped: true } };
      }
      default:
        return { done: false, isError: true, result: { error: `unknown tool: ${name}` } };
    }
  }

  async function runLoop(task, llm, route, signal) {
    const userPrompt = task.currentPackage
      ? `用户语音指令：${task.text}\n当前手机前台应用：${task.currentPackage}`
      : `用户语音指令：${task.text}`;
    const messages = [
      {
        id: randomUUID(),
        role: "user",
        content: [{ type: "text", text: userPrompt }],
        source: { kind: "user" }
      }
    ];

    try {
      for (let step = 1; step <= maxSteps; step++) {
        if (signal.aborted || bridge.getStatus().emergencyStopped) {
          task.status = "cancelled";
          task.finishedAt = Date.now();
          task.durationMs = task.finishedAt - task.startedAt;
          return task;
        }
        task.steps = step;
        const stepAbort = new AbortController();
        const onParentAbort = () => stepAbort.abort(signal.reason);
        signal.addEventListener("abort", onParentAbort, { once: true });
        const timer = setTimeout(() => stepAbort.abort(new Error("step timeout")), stepTimeoutMs);

        let assembled;
        try {
          const stream = llm.stream({
            provider: route.provider,
            model: route.model,
            purpose: "phone-voice-control",
            system: VOICE_AGENT_SYSTEM_PROMPT,
            tools: FAST_PHONE_TOOLS,
            messages,
            maxTokens: 512,
            signal: stepAbort.signal
          });
          assembled = await assembleLlmStream(stream, stepAbort.signal);
        } finally {
          clearTimeout(timer);
          signal.removeEventListener("abort", onParentAbort);
        }

        if (assembled.finish?.kind === "error") {
          throw new Error(assembled.finish.message || "llm stream error");
        }

        if (assembled.blocks.length > 0) {
          messages.push({
            id: randomUUID(),
            role: "assistant",
            content: assembled.blocks,
            source: { kind: "model" }
          });
        }

        if (assembled.toolCalls.length === 0) {
          task.status = "done";
          task.reply = assembled.text || "已完成";
          task.finishedAt = Date.now();
          task.durationMs = task.finishedAt - task.startedAt;
          return task;
        }

        let finishedByTool = false;
        for (const call of assembled.toolCalls) {
          let outcome;
          try {
            outcome = await executeTool(call, signal);
          } catch (err) {
            outcome = {
              done: false,
              isError: true,
              result: { error: String(err?.message || err) }
            };
          }
          messages.push({
            id: randomUUID(),
            role: "user",
            content: [
              {
                type: "tool-result",
                toolCallId: call.id,
                content: [{ type: "text", text: JSON.stringify(outcome.result) }],
                ...(outcome.isError ? { isError: true } : {})
              }
            ],
            source: { kind: "tool", callId: call.id }
          });
          if (outcome.done) {
            finishedByTool = true;
            task.status = "done";
            task.reply = outcome.summary || "已完成";
            break;
          }
        }
        if (finishedByTool) {
          task.finishedAt = Date.now();
          task.durationMs = task.finishedAt - task.startedAt;
          return task;
        }
      }

      task.status = "max_steps";
      task.reply = "已达到最大步数";
      task.finishedAt = Date.now();
      task.durationMs = task.finishedAt - task.startedAt;
      return task;
    } catch (err) {
      task.status = signal.aborted ? "cancelled" : "error";
      task.error = String(err?.message || err);
      task.finishedAt = Date.now();
      task.durationMs = task.finishedAt - task.startedAt;
      logger?.warn?.(`[phone-bridge] voice_task ${task.id} ${task.status}: ${task.error}`);
      return task;
    } finally {
      if (active?.id === task.id) active = null;
    }
  }

  async function startTask({ text, currentPackage = null }) {
    const cleanText = String(text || "").trim();
    if (!cleanText) return { ok: false, error: "voice text is required", code: "bad_request" };
    if (bridge.getStatus().emergencyStopped) {
      return { ok: false, error: "emergency stop is active", code: "emergency_stopped" };
    }
    const llm = typeof getLlm === "function" ? getLlm() : null;
    if (!llm || typeof llm.stream !== "function") {
      return { ok: false, error: "llm service unavailable in phone-bridge", code: "llm_unavailable" };
    }
    const route = await pickRoute(llm);
    if (!route) {
      return { ok: false, error: "no available fast model route", code: "no_model" };
    }

    cancelActive("superseded by new voice_task");

    const id = randomUUID();
    const abort = new AbortController();
    const task = {
      id,
      text: cleanText,
      currentPackage: currentPackage || null,
      route,
      status: "running",
      steps: 0,
      reply: "",
      error: null,
      startedAt: Date.now(),
      finishedAt: null,
      durationMs: null
    };
    lastTask = task;

    const promise = runLoop(task, llm, route, abort.signal);
    active = { id, abort, promise };

    return {
      ok: true,
      taskId: id,
      status: "started",
      route
    };
  }

  function getStatus() {
    return {
      running: Boolean(active),
      activeTaskId: active?.id ?? null,
      cachedRoute,
      lastTask: lastTask ? { ...lastTask } : null
    };
  }

  async function waitActive() {
    if (!active) return lastTask;
    return active.promise;
  }

  return {
    startTask,
    cancelActive,
    getStatus,
    waitActive
  };
}
