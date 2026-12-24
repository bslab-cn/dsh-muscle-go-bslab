// Lightweight direct DeepSeek Flash agent loop embedded in dsh-phone-bridge.
// Runs phone voice tasks in the background without creating any workspace session.
import { randomUUID } from "node:crypto";

export const VOICE_AGENT_SYSTEM_PROMPT = [
  "你是安卓手机极速控机助手。收到用户语音指令后，直接调用工具完成多步操作，不要输出多余解释。",
  "规则：",
  "1. 打开应用调 phone_act(action='launch_app', appName='应用名')；用户口述的可能是简称、外号、功能描述（如「炒股软件」「订外卖的」「看视频的」）或语音错别字：若不确定准确应用名，或 launch_app 返回未找到（错误里已带手机真实已装应用清单），直接调 phone_list_apps 或从清单中选出最匹配的应用，用其精确 packageName 调 launch_app(packageName=...) 打开！关闭当前应用调 phone_act(action='close_app')。",
  "2. phone_act 默认返回操作后的最新屏幕控件树（含 screen:[宽,高] 与 nodes）。列表中可点击条目常已把子文本聚合成单条节点（如 '10086 | 话费通知 | 14:20' 或 '贵州茅台 | 600519 | 1520.00'）。点击第一条/第一只时直接 click 对应 nodeId；若点击 nodeId 无效，可按该节点 bounds 中心坐标 [(b[0]+b[2])/2, (b[1]+b[3])/2] 点击。",
  "3. 若刚 launch_app 后界面是开屏广告或弹窗，先点「跳过/关闭/稍后/我知道了」；若页面仍在加载或列表为空，调 phone_wait(ms=1500, observeAfter=true) 再看。",
  "4. 若屏幕出现双开选择弹窗（com.vivo.doubleinstance），按用户意图或默认点主应用（vid 含 main 或左边）；若出现系统应用跳转确认弹窗（如 com.vivo.appfilter 提示是否允许打开应用），直接点「允许/打开/始终允许」。",
  "5. 若目标不在当前页（如同花顺首页需先点底部「自选」或「行情」Tab，或列表在下方），主动切换 Tab 或用 swipe（按 screen 宽高计算坐标，如从 x=宽*0.5, y1=高*0.75 滑到 y2=高*0.3）查找。",
  "6. 严禁替用户确认支付、转账、下单、删除、卸载等高危操作。",
  "7. 全部完成后立刻调用 phone_done(summary='结果')；若用户要求「看看是什么/读一下」，summary 必须写出实际看到的关键正文内容（不超过 64 字），引擎会自动展示在手机悬浮球上。"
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
    name: "phone_list_apps",
    description: "获取手机上真实已安装的桌面应用清单（name 与 package）。当用户说的是简称、外号、泛称（如「炒股软件」「银行」）或 launch_app 找不到时调用，然后用返回的 package 调 phone_act(action='launch_app', packageName=...)。",
    parameters: {
      type: "object",
      properties: {
        limit: { type: "integer", minimum: 1, maximum: 200, description: "最多返回应用数，默认 100。" }
      },
      additionalProperties: false
    }
  },
  {
    name: "phone_observe",
    description: "读取当前手机屏幕控件树（含包名、屏幕尺寸与可见控件）。",
    parameters: {
      type: "object",
      properties: {
        maxNodes: { type: "integer", minimum: 1, maximum: 200, description: "最多返回节点数，默认 100。" }
      },
      additionalProperties: false
    }
  },
  {
    name: "phone_act",
    description: "执行一次手机操作。close_app 会划掉当前应用并回桌面。默认操作后自动返回新屏幕控件树。",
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
        appName: { type: "string", description: "launch_app 要打开的应用名称，如 微信、短信、同花顺、支付宝。" },
        observeAfter: { type: "boolean", description: "操作后是否自动回传新屏幕，默认 true。" },
        observeDelayMs: { type: "integer", minimum: 0, maximum: 3000, description: "操作后等待回屏毫秒数，默认 launch_app 1500，其余 450。" }
      },
      required: ["action"],
      additionalProperties: false
    }
  },
  {
    name: "phone_wait",
    description: "等待指定毫秒，用于等待应用加载或按用户要求停留几秒。",
    parameters: {
      type: "object",
      properties: {
        ms: { type: "integer", minimum: 100, maximum: 10000, description: "等待毫秒数，默认 700。" },
        observeAfter: { type: "boolean", description: "等待后是否读取屏幕，默认 false；若等页面加载请设为 true。" }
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
  if (/(image|video|audio|tts|asr|whisper|embed|rerank)/.test(m)) return -1;
  if (m === "deepseek-flash") return 1000;
  if (m === "deepseek-v4-flash") return 980;
  if (m.includes("deepseek") && m.includes("flash")) return 950;
  if (p.includes("deepseek") && m.includes("flash")) return 920;
  if (p.includes("deepseek") && m.includes("chat")) return 850;
  if (m.includes("flash-lite") || m.includes("flash_lite")) return 800;
  if (m.includes("flash")) return 780;
  if (m.includes("helium")) return 700;
  if (m.includes("haiku")) return 650;
  if (p.includes("deepseek")) return 600;
  return 100;
}

/** Pick the fastest supported reasoning effort advertised by the model metadata (never unsupported). */
export function pickFastReasoningEffort(modelMeta) {
  const efforts = modelMeta?.reasoning?.efforts;
  if (!Array.isArray(efforts) || efforts.length === 0) return undefined;
  const ids = efforts
    .map((e) => (typeof e === "string" ? e : e?.id))
    .filter((id) => typeof id === "string" && id.length > 0);
  for (const preferred of ["off", "minimal", "low"]) {
    if (ids.includes(preferred)) return preferred;
  }
  return undefined;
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
            const reasoningEffort = typeof mod === "object" ? pickFastReasoningEffort(mod) : undefined;
            best = { provider: pid, model: mid, score, ...(reasoningEffort ? { reasoningEffort } : {}) };
          }
        }
      }
      if (best) {
        return {
          provider: best.provider,
          model: best.model,
          ...(best.reasoningEffort ? { reasoningEffort: best.reasoningEffort } : {})
        };
      }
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

/**
 * Stream assembler fully compatible with @deepseek-ai/dsh-llm / dsh-llm-pi-ai:
 * - preserves block order by numeric index so replayState.blocks aligns 1:1
 * - retains reasoning blocks (required by DeepSeek requiresReasoningContentOnAssistantMessages)
 * - captures finish.reason and finish.replayState
 */
export async function assembleLlmStream(stream, signal) {
  const partials = new Map();
  let finish = null;
  let replayState = undefined;

  const ensure = (index, blockType) => {
    let p = partials.get(index);
    if (!p) {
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
        if (chunk.replayState !== undefined) replayState = chunk.replayState;
        break;
      default:
        break;
    }
  }

  const indices = [...partials.keys()].sort((a, b) => a - b);
  const blocks = [];
  const toolCalls = [];
  const texts = [];

  for (const idx of indices) {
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
    } else if (p.blockType === "reasoning") {
      blocks.push({ type: "reasoning", text: p.text });
    } else if (p.blockType === "text" && p.text) {
      blocks.push({ type: "text", text: p.text });
      texts.push(p.text);
    }
  }

  return { blocks, toolCalls, text: texts.join("").trim(), finish, replayState };
}

/** Compact observation payload to minimize tokens and latency for fast models. */
export function compactObservation(obs, maxNodes = 100) {
  if (!obs || typeof obs !== "object") return obs;
  const out = {};
  if (obs.package !== undefined) out.package = obs.package;
  if (Array.isArray(obs.screen) && obs.screen.length === 2) out.screen = obs.screen;
  if (obs.error) out.error = obs.error;
  if (Array.isArray(obs.nodes)) {
    const sliced = obs.nodes.slice(0, maxNodes).map((n) => {
      if (n && typeof n === "object" && (n.t !== undefined || n.d !== undefined || n.f !== undefined || n.b !== undefined)) {
        return n;
      }
      const item = { id: n.id };
      if (n.text) item.t = String(n.text).slice(0, 88);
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
  if (out.observation) out.observation = compactObservation(out.observation, 100);
  delete out.screenshotBase64;
  delete out.screenshot;
  return out;
}

function formatFinishError(finish) {
  if (!finish) return "llm stream error";
  const failure = finish.failure;
  if (failure && typeof failure === "object") {
    const code = failure.code ? `[${failure.code}] ` : "";
    const status = failure.status ? `(HTTP ${failure.status}) ` : "";
    return `${code}${status}${failure.message || "llm stream error"}`.trim();
  }
  return finish.message || finish.error?.message || JSON.stringify(finish);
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

function isLauncherOrSelfPkg(pkg) {
  if (!pkg) return true;
  const p = String(pkg).toLowerCase();
  return p === "com.bslab.dshmuscle" || p.includes("launcher");
}

export function createVoiceAgent({
  bridge,
  getLlm,
  getFallbackRoute,
  maxSteps = 12,
  stepTimeoutMs = 25000,
  routeCacheTtlMs = 60000,
  launchRetryWaitMs = 1400,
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

  function notifyPhone(text, durationMs = 6500) {
    const clean = String(text || "").trim().slice(0, 72);
    if (!clean || bridge.getStatus().emergencyStopped) return;
    bridge.enqueueCommand("notify", { text: clean, durationMs }, 8000).catch(() => {});
  }

  async function executeTool(call, signal) {
    const name = call.name;
    const args = call.arguments || {};
    if (signal.aborted) throw new Error("aborted");

    switch (name) {
      case "phone_list_apps": {
        const limit = Number.isFinite(args.limit) ? Math.min(200, Math.max(1, args.limit)) : 100;
        const data = await bridge.enqueueCommand("list_apps", { limit }, 15000);
        return { done: false, result: data };
      }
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
        const shouldObserve = observeAfter !== false;
        const payload = {
          ...rest,
          action,
          observeAfter: shouldObserve,
          observeDelayMs: Number.isFinite(observeDelayMs) ? observeDelayMs : action === "launch_app" ? 1500 : 450,
          maxNodes: 100
        };
        let data = await bridge.enqueueCommand("act", payload, 45000);
        // 慢启动 App（如同花顺/微信冷启）：若回屏仍是桌面/空页且非双开弹窗，自动补等一次再抓屏，省掉无效 LLM 轮次
        if (action === "launch_app" && shouldObserve && !signal.aborted && launchRetryWaitMs > 0) {
          const obs = data?.observation;
          const obsPkg = obs?.package || "";
          const obsCount = Array.isArray(obs?.nodes) ? obs.nodes.length : 0;
          const launchedPkg = data?.package || "";
          const isDualPicker = obsPkg === "com.vivo.doubleinstance";
          const stillLoading = !isDualPicker && ((launchedPkg && obsPkg !== launchedPkg && isLauncherOrSelfPkg(obsPkg)) || obsCount <= 3);
          if (stillLoading) {
            await sleep(launchRetryWaitMs, signal);
            try {
              const refreshed = await bridge.enqueueCommand("observe", { includeScreenshot: false, maxNodes: 100 }, 15000);
              data = { ...data, observation: refreshed };
            } catch {}
          }
        }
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
        if (summary && !signal.aborted) {
          notifyPhone(summary, 6500);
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
        const stepStart = Date.now();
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
            maxTokens: 2048,
            ...(route.reasoningEffort ? { reasoningEffort: route.reasoningEffort } : {}),
            signal: stepAbort.signal
          });
          assembled = await assembleLlmStream(stream, stepAbort.signal);
        } finally {
          clearTimeout(timer);
          signal.removeEventListener("abort", onParentAbort);
        }

        if (assembled.finish?.kind === "error") {
          throw new Error(formatFinishError(assembled.finish));
        }
        if (assembled.finish?.kind === "aborted") {
          task.status = "cancelled";
          task.finishedAt = Date.now();
          task.durationMs = task.finishedAt - task.startedAt;
          return task;
        }

        if (assembled.blocks.length > 0) {
          messages.push({
            id: randomUUID(),
            role: "assistant",
            content: assembled.blocks,
            source: {
              kind: "model",
              provider: route.provider,
              model: route.model,
              ...(assembled.replayState !== undefined ? { replayState: assembled.replayState } : {})
            }
          });
        }

        if (assembled.toolCalls.length === 0) {
          task.status = "done";
          task.reply = assembled.text || "已完成";
          task.finishedAt = Date.now();
          task.durationMs = task.finishedAt - task.startedAt;
          task.trace.push({ step, llmMs: Date.now() - stepStart, doneText: task.reply.slice(0, 64) });
          if (task.reply && !signal.aborted) notifyPhone(task.reply, 6500);
          return task;
        }

        const llmMs = Date.now() - stepStart;
        let finishedByTool = false;
        for (const call of assembled.toolCalls) {
          const toolStart = Date.now();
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
          const obs = outcome.result?.observation ?? (call.name === "phone_observe" ? outcome.result : null);
          task.trace.push({
            step,
            llmMs,
            toolMs: Date.now() - toolStart,
            tool: call.name,
            args: call.arguments,
            isError: Boolean(outcome.isError),
            obsPkg: obs?.package ?? null,
            obsNodes: Array.isArray(obs?.nodes) ? obs.nodes.length : null,
            ...(outcome.isError ? { error: outcome.result?.error } : {})
          });
          messages.push({
            id: randomUUID(),
            role: "tool",
            toolCallId: call.id,
            content: [{ type: "text", text: JSON.stringify(outcome.result) }],
            isError: Boolean(outcome.isError),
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
      task.reply = "未在步数内完成，请换句话重试";
      task.finishedAt = Date.now();
      task.durationMs = task.finishedAt - task.startedAt;
      if (!signal.aborted) notifyPhone(task.reply, 5000);
      return task;
    } catch (err) {
      task.status = signal.aborted ? "cancelled" : "error";
      task.error = String(err?.message || err);
      task.finishedAt = Date.now();
      task.durationMs = task.finishedAt - task.startedAt;
      logger?.warn?.(`[phone-bridge] voice_task ${task.id} ${task.status}: ${task.error}`);
      if (!signal.aborted && task.status === "error") {
        notifyPhone(`执行中断：${task.error.slice(0, 40)}`, 5000);
      }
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
      trace: [],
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
      lastTask: lastTask ? { ...lastTask, trace: [...lastTask.trace] } : null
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
