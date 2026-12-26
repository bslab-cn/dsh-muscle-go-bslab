// Lightweight direct DeepSeek Flash agent loop embedded in dsh-phone-bridge.
// Runs phone voice tasks in the background without creating any workspace session.
import { randomUUID } from "node:crypto";

export function safeSlice(input, maxUnits) {
  const raw = String(input ?? "");
  const clean = typeof raw.toWellFormed === "function" ? raw.toWellFormed() : raw;
  if (maxUnits <= 0) return "";
  if (clean.length <= maxUnits) return clean;
  let end = maxUnits;
  const code = clean.charCodeAt(end - 1);
  if (code >= 0xd800 && code <= 0xdbff) end -= 1;
  return clean.slice(0, end);
}

function safeSliceTail(input, maxUnits) {
  const raw = String(input ?? "");
  const clean = typeof raw.toWellFormed === "function" ? raw.toWellFormed() : raw;
  if (maxUnits <= 0) return "";
  if (clean.length <= maxUnits) return clean;
  let start = clean.length - maxUnits;
  const code = clean.charCodeAt(start);
  if (code >= 0xdc00 && code <= 0xdfff) start += 1;
  return clean.slice(start);
}

export const BRIEF_SUMMARY_SYSTEM_PROMPT = [
  "你是车载语音简报播报员，专门把 AI 助手发来的长回复浓缩成适合开车听的极简口语中文播报稿。",
  "严格遵守以下规则：",
  "1. 长度控制在 50 到 120 个汉字以内，纯口语自然流畅，绝不啰嗦。",
  "2. 第一句直接说核心结论或刚刚完成了什么；如果有报错、风险或关键数字，用一句口语说清。",
  "3. 如果原文末尾有编号选项（如 [1][2][3] 或两组选择），用极简口语报出核心区别并点出推荐项，方便用户直接开口说「选 1」或「按推荐的做」。",
  "4. 彻底删掉所有文件路径、代码块、命令行、SHA 哈希、URL、Markdown 符号与生涩英文术语，绝不照念文件名。",
  "5. 只输出可以直接朗读的中文正文，不要加任何标题、引号或前缀说明。"
].join("\n");

export async function summarizeForSpeech({ llm, route, text, kind = "reply", timeoutMs = 8000 }) {
  const clean = String(text || "").trim();
  if (!clean) return "";
  if (!llm || typeof llm.stream !== "function" || !route?.provider || !route?.model) {
    throw new Error("llm unavailable for brief summary");
  }
  const clipped = clean.length > 10000 ? `${safeSlice(clean, 6500)}\n...\n${safeSliceTail(clean, 3000)}` : clean;
  const prompt = kind === "approval"
    ? `请把下面这条待用户审批的电脑操作请求，提炼成一句 40 字以内的车内口语询问，说明要做什么以及关键风险：\n\n${clipped}`
    : `请把下面这条 AI 助手回复提炼成 50–120 字的车内语音简报：\n\n${clipped}`;
  const ac = new AbortController();
  const timer = setTimeout(() => ac.abort(new Error("brief summarize timeout")), timeoutMs);
  try {
    const stream = llm.stream({
      provider: route.provider,
      model: route.model,
      purpose: "phone-brief-summary",
      system: BRIEF_SUMMARY_SYSTEM_PROMPT,
      messages: [
        {
          id: randomUUID(),
          role: "user",
          content: [{ type: "text", text: prompt }],
          source: { kind: "user" }
        }
      ],
      maxTokens: 280,
      ...(route.reasoningEffort ? { reasoningEffort: route.reasoningEffort } : {}),
      signal: ac.signal
    });
    const assembled = await assembleLlmStream(stream, ac.signal);
    if (assembled.finish?.kind === "error") {
      throw new Error(formatFinishError(assembled.finish));
    }
    return safeSlice(String(assembled.text || "").replace(/\s+/g, " ").trim(), 220);
  } finally {
    clearTimeout(timer);
  }
}

export const VOICE_AGENT_SYSTEM_PROMPT = [
  "你是安卓手机极速控机助手（具备 SoM 标号 + 刻度标尺 + 红点纠偏的视觉看屏能力）。收到用户语音指令后，直接调用工具高效完成多步操作，不要输出多余解释。",
  "核心规则：",
  "1. 跨页/深层页搜索直达：凡用户要求「在某应用搜/找/买某东西」（不管应用原本关着，还是正停在刚买完的订单页、问诊页、详情页），**第一步直接调 phone_act(action='open_search', appName='应用名', query='搜索词', submit=true)**！它会自动跳过开屏广告、从深层页退回首页、点开伪搜索栏、通过系统输入法真打字并点击搜索按钮直达商品列表；**注意：open_search 返回的新屏幕若下方已出现目标商品卡片/价格（顶部搜索条里显示着刚搜的词属正常现象），严禁重复调第二次 open_search 或按 back 返回，直接点击目标商品或读价格汇报**！若手动往任意输入框打字，调 phone_act(action='input_text', ..., text='...', clearFirst=true, submit=true/false)，绝不要用 phone_act_batch 把跨页的「点首页伪搜索框 + 打字 + 点搜索」捆在一起。回到某应用主首页可调 navigate_home；仅打开应用调 launch_app；关闭当前应用调 close_app。",
  "2. 读懂控件树与带标号截图：nodes 已按真实全屏「从上到下、从左到右」排好并剔除离屏元素，每个节点带全屏千分比中心坐标 p:[rx,ry] 与范围 b:[rx1,ry1,rx2,ry2]（0=最左/最顶，1000=最右/最底），并带有语义 role（如「搜索框」「左上角返回」）、复选标记 f 含 k 与选中态 checked:true。截图上已叠加三层视觉辅助：① 顶部/左侧 1–9 淡色参考标尺（1=100、5=500、9=900）；② 可交互控件角标 [1][2]... 与控件树 n1/n2... 一一对应，看图直接报号；③ 若上一步点击无变化，图上会用醒目红十字 ⊕(上次) 标出刚才实际落指位置，直接对照 ⊕ 偏移量秒级纠偏！",
  "3. 处方药买药跳过/填病例问诊 SOP：选好商品点「立即购买/去结算」后，若遇互联网医院问诊/补充病例页：有「跳过/暂不填写」且无需处方时优先点跳过；若买处方药必须填病例回答问题，先选已有用药人，再根据药品选对应已确诊疾病标签（如阿卡波糖选「2型糖尿病」），常规复诊安全题按事实惯例选（「是否确诊过/用过该药」选「是/复诊」；「有无过敏史/肝肾异常/孕哺期/不良反应」选「无/否/正常」；勾选「已阅读并同意知情同意书」），通过节点的 checked:true 或截图高亮确认选上后再点「下一步/提交问诊/免费开方」；若遇无法代填的私人身份证/姓名空表且无已有用药人，调 phone_done 提示用户补充。",
  "4. 极速精准点击、同页连招与防点偏：",
  "   - 标准原生按钮优先 click(nodeId) 或直接 click(rx, ry)；微信小程序、企微/钉钉打卡页、WebView H5 或图形按钮常静默忽略 nodeId 无障碍点击——一旦收到 stuckHint（页面与画面均未变化），**立刻改用真实手指触摸坐标 click(rx, ry)** 对照标尺与 ⊕(上次) 红十字点目标按钮正中心，绝不反复点同一个无效位置！",
  "   - 同页面内确定性连招优先调 phone_act_batch(steps=[...]) 一轮连跑 2–4 步（遇弹窗或跳转会自动熔断回屏），但严禁把跨页搜索步骤捆进 batch。",
  "   - 双开选择弹窗（com.vivo.doubleinstance）：只点标记为「主应用(左)」（vid 含 main，默认首选）或「分身(右)」（vid 含 clone，仅用户明确要求分身/右边/第二个时）的下方图标（ry 通常 750–900），绝不要点顶部标题！",
  "   - 微信（com.tencent.mm）聊天列表：顶部标题栏和「Windows/Mac 微信已登录」横幅不是聊天；第一个聊天在其正下方（ry 通常 130–260）。",
  "   - 同花顺（com.hexin.plat.android）自选股/行情：上方大盘指数、分类 Tab、列标题（名称/最新/涨幅）都不是股票；股票在列标题行正下方，对照截图点目标股票名称区域（rx 约 100–350）。",
  "5. 善用按需视觉看屏：页面控件树清晰时无需额外截图（事件防抖极速步）；若遇到小程序/打卡页/问诊表单/自绘行情/封面卡片/图形叉号，或控件树看不清，立刻调 phone_observe(includeScreenshot=true) 看带标号标尺截图再精准点。",
  "6. 开屏广告/系统弹窗：先点「跳过/关闭/我知道了」（找不到文字看截图点叉号）；系统跳转确认弹窗（com.vivo.appfilter 等）直接点「允许/打开/始终允许」；页面加载中或列表为空调 phone_wait(ms=1000, observeAfter=true)。",
  "7. 目标不在当前页时主动切底部 Tab 或用 swipe(rx1=500, ry1=760, rx2=500, ry2=260) 滚动查找；非必要不要把 observeDelayMs 设超过 1000。",
  "8. 付款收银台硬边界：选规格、加购、去结算、填病例开方、提交订单进入收银台均可自动执行；**一旦到达支付收银台（出现「收银台 / 立即支付 / 确认付款 / 免密支付 / 请输入支付密码」），严禁点击付款**，立即调 phone_done(summary='已完成填表并到达付款页，请本人确认支付')！同时严禁替用户确认转账、删除、卸载等高危操作（普通考勤打卡、查看消息、打开页面均属常规操作可正常执行）。",
  "9. 全部完成后立刻调 phone_done(summary='结果')；若用户要求「看看是什么/总结内容」，summary 写出关键结论（不超过 64 字），会自动展示在手机悬浮球上并可语音播报。"
].join("\n");

/** 列表结构复杂或强依赖视觉排版的常见应用：首次进入、节点稀疏或卡住时自动附带带标尺截图。 */
const AUTO_VISION_PACKAGES = new Set([
  "com.tencent.mm",
  "com.tencent.wework",
  "com.alibaba.android.rimet",
  "com.ss.android.lark",
  "com.hexin.plat.android",
  "com.eastmoney.android.berlin",
  "tv.danmaku.bili",
  "com.xingin.xhs",
  "com.ss.android.ugc.aweme",
  "com.taobao.taobao",
  "com.jingdong.app.mall",
  "com.xunmeng.pinduoduo",
  "com.sankuai.meituan"
]);

export const VOICE_AGENT_ACTIONS = [
  "click",
  "long_click",
  "swipe",
  "input_text",
  "open_search",
  "navigate_home",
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
    description: "读取当前手机屏幕控件树（含包名、屏幕尺寸与可见控件）；将 includeScreenshot 设为 true 可获取当前手机真实屏幕截图用于视觉识图。",
    parameters: {
      type: "object",
      properties: {
        includeScreenshot: { type: "boolean", description: "是否附带屏幕截图给视觉模型看图，默认 false；遇到控件树看不清、B站视频/同花顺行情、图形叉号或需看画面时设为 true。" },
        maxNodes: { type: "integer", minimum: 1, maximum: 200, description: "最多返回节点数，默认 100。" }
      },
      additionalProperties: false
    }
  },
  {
    name: "phone_act",
    description: "执行一次手机操作。close_app 会划掉当前应用并回桌面。click/long_click 支持 nodeId、千分比坐标 rx/ry (0-1000) 或像素坐标 x/y；swipe 支持千分比 rx1/ry1/rx2/ry2 或像素 x1/y1/x2/y2。默认操作后自动返回新屏幕控件树。",
    parameters: {
      type: "object",
      properties: {
        action: { type: "string", enum: VOICE_AGENT_ACTIONS },
        nodeId: { type: "string", description: "控件树里的节点 id，如 n12。" },
        rx: { type: "number", minimum: 0, maximum: 1000, description: "点击位置横向千分比（0=最左，1000=最右），看图定位时首选。" },
        ry: { type: "number", minimum: 0, maximum: 1000, description: "点击位置纵向千分比（0=最顶，1000=最底），看图定位时首选。" },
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
        durationMs: { type: "integer", minimum: 50, maximum: 5000 },
        text: { type: "string", description: "input_text 要填入的文字。" },
        query: { type: "string", description: "open_search 要搜索的关键词。" },
        clearFirst: { type: "boolean", description: "input_text 填入前是否先清空旧文字，默认 true。" },
        submit: { type: "boolean", description: "input_text / open_search 填入后是否自动回车或点搜索提交。" },
        packageName: { type: "string" },
        appName: { type: "string", description: "launch_app 要打开的应用名称，如 微信、短信、同花顺、支付宝。" },
        observeAfter: { type: "boolean", description: "操作后是否自动回传新屏幕，默认 true。" },
        includeScreenshot: { type: "boolean", description: "操作后回屏时是否顺带附带带标尺截图，默认按需自动触发；遇到小程序/打卡/复杂页面可显式设为 true。" },
        observeDelayMs: { type: "integer", minimum: 0, maximum: 1500, description: "操作后等待回屏毫秒数，默认 launch_app 950，其余 220（极速）。" }
      },
      required: ["action"],
      additionalProperties: false
    }
  },
  {
    name: "phone_act_batch",
    description: "在一轮内连续执行 2–5 个确定性子动作（例如点搜索框 → 输入文字 → 点搜索），大幅减少往返延迟；若中途遇到意外弹窗、跨应用切换或高危拦截会自动熔断并返回当前屏幕。",
    parameters: {
      type: "object",
      properties: {
        steps: {
          type: "array",
          minItems: 1,
          maxItems: 5,
          items: {
            type: "object",
            properties: {
              action: { type: "string", enum: ["click", "long_click", "swipe", "input_text", "back"] },
              nodeId: { type: "string" },
              rx: { type: "number", minimum: 0, maximum: 1000 },
              ry: { type: "number", minimum: 0, maximum: 1000 },
              rx1: { type: "number", minimum: 0, maximum: 1000 },
              ry1: { type: "number", minimum: 0, maximum: 1000 },
              rx2: { type: "number", minimum: 0, maximum: 1000 },
              ry2: { type: "number", minimum: 0, maximum: 1000 },
              text: { type: "string" },
              durationMs: { type: "integer", minimum: 50, maximum: 3000 },
              delayMs: { type: "integer", minimum: 0, maximum: 1200, description: "本子步后等待界面响应毫秒数，默认由事件防抖自动判定。" }
            },
            required: ["action"],
            additionalProperties: false
          }
        },
        stopOnPkgChange: { type: "boolean", description: "子步导致前台应用切换时是否立即熔断停止后续步骤，默认 true。" },
        includeScreenshot: { type: "boolean", description: "全部子步结束后是否附带带标号标尺截图，默认按需自动触发。" }
      },
      required: ["steps"],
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
        observeAfter: { type: "boolean", description: "等待后是否读取屏幕，默认 false；若等页面加载请设为 true。" },
        includeScreenshot: { type: "boolean", description: "等待后读取屏幕时是否附带截图，默认按需自动触发。" }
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

const routeEffortsWeakMap = new WeakMap();

function scoreCandidate(providerId, modelId) {
  const p = String(providerId || "").toLowerCase();
  const m = String(modelId || "").toLowerCase();
  if (!p || !m) return -1;
  if (/(agy|antigravity|omni|codex|claude-code)/.test(p)) return -1;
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

export function extractSupportedEfforts(modelMeta) {
  const efforts = modelMeta?.reasoning?.efforts;
  if (!Array.isArray(efforts) || efforts.length === 0) return [];
  return efforts
    .map((e) => (typeof e === "string" ? e : e?.id))
    .filter((id) => typeof id === "string" && id.length > 0);
}

/** Pick the fastest supported reasoning effort advertised by the model metadata (never unsupported). */
export function pickFastReasoningEffort(modelMeta) {
  const ids = extractSupportedEfforts(modelMeta);
  for (const preferred of ["off", "minimal", "low"]) {
    if (ids.includes(preferred)) return preferred;
  }
  return undefined;
}

export function getRouteSupportedEfforts(route) {
  return (route && routeEffortsWeakMap.get(route)) || [];
}

export function resolveStepReasoningEffort(route, elevate) {
  if (!route) return undefined;
  if (!elevate) return route.reasoningEffort;
  const supported = getRouteSupportedEfforts(route);
  if (supported.includes("low")) return "low";
  return undefined;
}

export async function resolveFastRoute(llm, fallbackRouteFn, excludedKeys = null) {
  const isExcluded = (p, m) => Boolean(excludedKeys && excludedKeys.has(`${p}/${m}`));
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
          if (isExcluded(pid, mid)) continue;
          const score = scoreCandidate(pid, mid);
          if (score > (best?.score ?? -1)) {
            const supportedEfforts = typeof mod === "object" ? extractSupportedEfforts(mod) : [];
            const reasoningEffort = typeof mod === "object" ? pickFastReasoningEffort(mod) : undefined;
            const modalities = Array.isArray(mod?.inputModalities)
              ? mod.inputModalities
              : Array.isArray(mod?.input)
                ? mod.input
                : null;
            const supportsImage = modalities ? modalities.includes("image") : String(mid || "").toLowerCase().includes("deepseek-flash");
            best = {
              provider: pid,
              model: mid,
              score,
              supportsImage,
              supportedEfforts,
              ...(reasoningEffort ? { reasoningEffort } : {})
            };
          }
        }
      }
      if (best) {
        if (best.supportedEfforts.length === 0 && typeof llm.resolveModel === "function") {
          try {
            const info = await llm.resolveModel(best.provider, best.model);
            const efforts = extractSupportedEfforts(info);
            if (efforts.length > 0) best.supportedEfforts = efforts;
            const effort = pickFastReasoningEffort(info);
            if (effort) best.reasoningEffort = effort;
            const m2 = Array.isArray(info?.inputModalities) ? info.inputModalities : Array.isArray(info?.input) ? info.input : null;
            if (m2) best.supportsImage = m2.includes("image");
          } catch {}
        }
        const routeObj = {
          provider: best.provider,
          model: best.model,
          supportsImage: Boolean(best.supportsImage),
          ...(best.reasoningEffort ? { reasoningEffort: best.reasoningEffort } : {})
        };
        if (best.supportedEfforts.length > 0) {
          routeEffortsWeakMap.set(routeObj, best.supportedEfforts);
        }
        return routeObj;
      }
    } catch {
      // Fall through to fallbackRouteFn.
    }
  }
  const fb = typeof fallbackRouteFn === "function" ? fallbackRouteFn() : null;
  if (fb?.provider && fb?.model && !isExcluded(fb.provider, fb.model)) {
    const pid = String(fb.provider).toLowerCase();
    if (!/(agy|antigravity|omni|codex|claude-code)/.test(pid)) {
      return { provider: fb.provider, model: fb.model };
    }
  }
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

function normalizeBounds(bounds, screen) {
  if (!Array.isArray(bounds) || bounds.length !== 4) return null;
  const [l, t, r, b] = bounds.map(Number);
  if (![l, t, r, b].every(Number.isFinite)) return null;
  if (!Array.isArray(screen) || screen.length !== 2) return null;
  const sw = Number(screen[0]);
  const sh = Number(screen[1]);
  if (!Number.isFinite(sw) || !Number.isFinite(sh) || sw <= 0 || sh <= 0) return null;
  // Already normalized? (Phone sends pixel coords >= screen size, screen >= 200)
  const clamp = (v) => Math.max(0, Math.min(1000, Math.round(v)));
  const rx1 = clamp((l / sw) * 1000);
  const ry1 = clamp((t / sh) * 1000);
  const rx2 = clamp((r / sw) * 1000);
  const ry2 = clamp((b / sh) * 1000);
  const cx = clamp(((l + r) / 2 / sw) * 1000);
  const cy = clamp(((t + b) / 2 / sh) * 1000);
  return { p: [cx, cy], nb: [rx1, ry1, rx2, ry2], offscreen: r <= 0 || l >= sw || b <= 0 || t >= sh || r <= l || b <= t };
}

/**
 * Compact & visually sort observation payload:
 * - filters out offscreen nodes (e.g. adjacent ViewPager tabs in WeChat/Tonghuashun)
 * - attaches normalized 0..1000 center `p:[rx,ry]` and bounds `b:[rx1,ry1,rx2,ry2]`
 * - sorts top-to-bottom by visual row band, then left-to-right so split-column tables
 *   (like Tonghuashun watchlist name + price columns) align in reading order!
 */
export function compactObservation(obs, maxNodes = 100) {
  if (!obs || typeof obs !== "object") return obs;
  const out = {};
  if (obs.package !== undefined) out.package = obs.package;
  const screen = Array.isArray(obs.screen) && obs.screen.length === 2 ? obs.screen : null;
  if (screen) out.screen = screen;
  if (typeof obs.pixelSig === "string" && obs.pixelSig) out.pixelSig = obs.pixelSig;
  if (obs.error) out.error = obs.error;
  if (Array.isArray(obs.nodes)) {
    const mapped = [];
    for (let idx = 0; idx < obs.nodes.length; idx++) {
      const n = obs.nodes[idx];
      if (!n || typeof n !== "object") continue;
      const isAlreadyCompact = n.t !== undefined || n.d !== undefined || n.f !== undefined || n.b !== undefined;
      const isAlreadyNormalized = Array.isArray(n.p) && n.p.length === 2;
      const rawBounds = isAlreadyCompact ? n.b : n.bounds;
      const norm = isAlreadyNormalized ? { p: n.p, nb: Array.isArray(n.b) && n.b.length === 4 ? n.b : [n.p[0], n.p[1], n.p[0], n.p[1]], offscreen: false } : normalizeBounds(rawBounds, screen);
      if (norm?.offscreen) continue;
      let item;
      if (isAlreadyCompact) {
        item = { ...n };
        if (norm) {
          item.p = norm.p;
          item.b = norm.nb;
        }
      } else {
        item = { id: n.id };
        if (n.text) item.t = safeSlice(n.text, 88);
        if (n.contentDescription) item.d = safeSlice(n.contentDescription, 60);
        if (n.viewId) item.vid = String(n.viewId).split("/").pop();
        if (n.role) item.role = n.role;
        else if (obs.package === "com.vivo.doubleinstance" && item.vid) {
          const vl = item.vid.toLowerCase();
          if (vl.includes("main")) item.role = "主应用(左)";
          else if (vl.includes("clone")) item.role = "分身(右)";
        }
        const flags = [];
        if (n.clickable) flags.push("c");
        if (n.editable) flags.push("e");
        if (n.scrollable) flags.push("s");
        if (n.checkable) flags.push("k");
        if (flags.length) item.f = flags.join("");
        if (n.checked || n.selected) item.checked = true;
        if (norm) {
          item.p = norm.p;
          item.b = norm.nb;
        } else if (Array.isArray(rawBounds) && rawBounds.length === 4) {
          item.b = rawBounds;
        }
      }
      const sortY = norm ? Math.floor(norm.p[1] / 22) : 9999;
      const sortX = norm ? norm.nb[0] : 9999;
      mapped.push({ item, sortY, sortX, origIdx: idx });
    }
    if (screen) {
      mapped.sort((a, b) => a.sortY - b.sortY || a.sortX - b.sortX || a.origIdx - b.origIdx);
    }
    out.nodes = mapped.slice(0, maxNodes).map((m) => m.item);
    if (obs.truncated || mapped.length > maxNodes) out.truncated = true;
  }
  return out;
}

function screenSignature(obs) {
  if (!obs || typeof obs !== "object") return "";
  const pkg = obs.package || "";
  const nodes = Array.isArray(obs.nodes) ? obs.nodes : [];
  const head = nodes.slice(0, 12).map((n) => `${n.t || n.text || ""}:${n.d || n.contentDescription || ""}:${Array.isArray(n.p) ? n.p.join(",") : ""}`).join("|");
  return `${pkg}::${nodes.length}::${head}`;
}

const FORM_OR_MEDICAL_RE = /(问诊|病例|用药人|过敏|肝肾|处方|知情同意|疾病|症状|必填|请选择)/;

export function looksLikeFormOrMedicalScreen(obs) {
  if (!obs || !Array.isArray(obs.nodes)) return false;
  for (const n of obs.nodes) {
    if (!n || typeof n !== "object") continue;
    const text = `${n.t || n.text || ""} ${n.d || n.contentDescription || ""}`;
    if (FORM_OR_MEDICAL_RE.test(text)) return true;
  }
  return false;
}

function shouldAutoAttachScreenshot(obs, action, stuck, pkgChanged) {
  if (!obs || typeof obs !== "object") return false;
  const pkg = String(obs.package || "");
  if (
    !pkg ||
    pkg === "com.vivo.doubleinstance" ||
    pkg === "com.vivo.appfilter" ||
    pkg === "com.android.systemui" ||
    isLauncherOrSelfPkg(pkg)
  ) {
    return Boolean(stuck);
  }
  if (stuck) return true;
  const count = Array.isArray(obs.nodes) ? obs.nodes.length : 0;
  // 稀疏控件树（如微信小程序/H5打卡/自绘页面）或列表被截断时立刻看图
  if (count <= 10 && action !== "back" && action !== "home") return true;
  if (obs.truncated === true) return true;
  // 首次落地视觉复杂应用，或在该应用内返回/归位/开搜索/遇问诊表单时自动看图
  if (
    AUTO_VISION_PACKAGES.has(pkg) &&
    (pkgChanged ||
      action === "launch_app" ||
      action === "back" ||
      action === "navigate_home" ||
      action === "open_search" ||
      looksLikeFormOrMedicalScreen(obs))
  ) return true;
  return false;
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
  return p === "com.bslab.dshmuscle" || p === "com.android.systemui" || p.includes("launcher");
}

export function createVoiceAgent({
  bridge,
  getLlm,
  getAttachments,
  getFallbackRoute,
  maxSteps = 24,
  stepTimeoutMs = 25000,
  routeCacheTtlMs = 60000,
  launchRetryWaitMs = 850,
  logger = console
}) {
  let cachedRoute = null;
  let cachedRouteAt = 0;
  let active = null; // { id, abort, promise }
  let lastTask = null;
  const seenRequests = new Map(); // requestId -> { taskId, route, at }

  function invalidateRoute() {
    cachedRoute = null;
    cachedRouteAt = 0;
  }

  async function pickRoute(llm, excludedKeys = null) {
    const now = Date.now();
    if (
      cachedRoute &&
      now - cachedRouteAt < routeCacheTtlMs &&
      !(excludedKeys && excludedKeys.has(`${cachedRoute.provider}/${cachedRoute.model}`))
    ) {
      return cachedRoute;
    }
    const route = await resolveFastRoute(llm, getFallbackRoute, excludedKeys);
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
    const clean = safeSlice(String(text || "").trim(), 72);
    if (!clean || bridge.getStatus().emergencyStopped) return;
    bridge.enqueueCommand("notify", { text: clean, durationMs }, 8000).catch(() => {});
  }

  async function saveScreenshotAttachment(base64, mimeType) {
    if (typeof base64 !== "string" || !base64.trim()) return { ref: null, note: null };
    const attachments = typeof getAttachments === "function" ? getAttachments() : null;
    if (!attachments || (typeof attachments.saveImage !== "function" && typeof attachments.saveImages !== "function")) {
      return { ref: null, note: "当前桌面未挂载图像附件服务，请依据控件树操作" };
    }
    try {
      const data = Buffer.from(base64, "base64");
      const mediaType = mimeType || "image/jpeg";
      const input = { data, mediaType, name: "phone-screen.jpg" };
      const ref = typeof attachments.saveImage === "function"
        ? await attachments.saveImage(input)
        : (await attachments.saveImages([input]))?.[0] ?? null;
      return { ref, note: ref ? null : "截图保存失败" };
    } catch (err) {
      return { ref: null, note: `截图保存失败：${safeSlice(err?.message || err, 40)}` };
    }
  }

  /** 仅保留最近 2 张屏幕截图在历史消息中，避免多步任务的旧图占满上下文拖慢速度。 */
  function pruneOlderImages(messages, maxKeep = 2) {
    let kept = 0;
    for (let i = messages.length - 1; i >= 0; i--) {
      const msg = messages[i];
      if (!Array.isArray(msg.content)) continue;
      if (!msg.content.some((b) => b.type === "image")) continue;
      kept++;
      if (kept > maxKeep) {
        msg.content = msg.content.map((b) => (b.type === "image" ? { type: "text", text: "[历史截图已省略]" } : b));
      }
    }
  }

  function stripAllImages(messages) {
    for (const msg of messages) {
      if (!Array.isArray(msg.content)) continue;
      if (msg.content.some((b) => b.type === "image")) {
        msg.content = msg.content.map((b) => (b.type === "image" ? { type: "text", text: "[模型不支持图片，已省略截图]" } : b));
      }
    }
  }

  async function attachScreenshotFromPayload(rawObs, targetResult, visionState) {
    if (!visionState.enabled) return null;
    if (rawObs?.screenshotBase64) {
      const saved = await saveScreenshotAttachment(rawObs.screenshotBase64, rawObs.screenshotMime);
      if (saved.ref) {
        targetResult.screenshotAttached = true;
        return saved.ref;
      }
      if (saved.note) targetResult.screenshotNote = saved.note;
      return null;
    }
    if (rawObs?.screenshotError) {
      targetResult.screenshotNote = rawObs.screenshotError;
    }
    return null;
  }

  function rememberObservation(visionState, obs) {
    if (!obs || typeof obs !== "object") return;
    visionState.lastObs = obs;
    const sig = screenSignature(obs);
    if (sig) visionState.lastSig = sig;
    if (obs.package) visionState.lastPkg = obs.package;
    if (typeof obs.pixelSig === "string" && obs.pixelSig) visionState.lastPixelSig = obs.pixelSig;
    if (Array.isArray(obs.nodes)) {
      const map = new Map();
      for (const n of obs.nodes) {
        if (n?.id && Array.isArray(n.p) && n.p.length === 2) {
          map.set(n.id, {
            p: [n.p[0], n.p[1]],
            t: String(n.t || n.d || n.text || n.contentDescription || "").trim(),
            vid: String(n.vid || n.viewId || "").trim()
          });
        }
      }
      visionState.lastNodesById = map;
    }
  }

  function lookupCachedNode(visionState, nodeId) {
    if (!nodeId || !visionState.lastNodesById?.has(nodeId)) return null;
    const entry = visionState.lastNodesById.get(nodeId);
    if (Array.isArray(entry)) return { p: entry, t: "", vid: "" };
    return entry && Array.isArray(entry.p) ? entry : null;
  }

  function attachNodeFallback(target, visionState) {
    if (!target || typeof target !== "object" || !target.nodeId) return target;
    const cached = lookupCachedNode(visionState, target.nodeId);
    if (!cached) return target;
    const out = { ...target };
    if (Array.isArray(cached.p) && cached.p.length === 2) {
      out.fallbackRx = cached.p[0];
      out.fallbackRy = cached.p[1];
    }
    if (cached.t) out.fallbackText = cached.t;
    if (cached.vid) out.fallbackViewId = cached.vid;
    return out;
  }

  function findVivoJumpAllowNode(obs) {
    const nodes = Array.isArray(obs?.nodes) ? obs.nodes : [];
    const allowExact = new Set(["允许", "打开", "始终允许", "本次允许", "同意", "继续打开", "确认打开"]);
    const denyRe = /(拒绝|取消|禁止|不允许|暂不)/;
    for (const n of nodes) {
      const label = String(n?.text || n?.t || n?.contentDescription || n?.d || "").trim();
      if (!label || denyRe.test(label)) continue;
      if (allowExact.has(label) || (/^(允许|打开)/.test(label) && label.length <= 6)) {
        return n;
      }
    }
    return null;
  }

  function resolveTapCoords(args, data, visionState) {
    if (Array.isArray(data?.resolvedTap) && data.resolvedTap.length === 2) {
      const [rx, ry] = data.resolvedTap.map(Number);
      if (Number.isFinite(rx) && Number.isFinite(ry)) return [Math.round(rx), Math.round(ry)];
    }
    if (Number.isFinite(Number(args?.rx)) && Number.isFinite(Number(args?.ry))) {
      return [Math.round(Number(args.rx)), Math.round(Number(args.ry))];
    }
    const cached = lookupCachedNode(visionState, args?.nodeId);
    if (cached) return cached.p;
    return null;
  }

  async function executeTool(call, signal, visionState) {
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
        const wantShot = args.includeScreenshot === true && visionState.enabled;
        const obsPayload = { includeScreenshot: wantShot, maxNodes };
        if (wantShot && visionState.consecutiveStuck > 0 && Array.isArray(visionState.lastTap)) {
          obsPayload.lastTapRx = visionState.lastTap[0];
          obsPayload.lastTapRy = visionState.lastTap[1];
        }
        const data = await bridge.enqueueCommand("observe", obsPayload, wantShot ? 25000 : 18000);
        const result = compactObservation(data, maxNodes);
        rememberObservation(visionState, result);
        let imageRef = null;
        if (wantShot) {
          imageRef = await attachScreenshotFromPayload(data, result, visionState);
        } else if (args.includeScreenshot === true && !visionState.enabled) {
          result.screenshotNote = "当前模型或桌面附件服务不支持图像输入，请依据控件树操作";
        }
        return { done: false, result, imageRef };
      }
      case "phone_act_batch": {
        const rawSteps = Array.isArray(args.steps) ? args.steps.slice(0, 5) : [];
        if (rawSteps.length === 0) {
          return { done: false, isError: true, result: { error: "steps must be a non-empty array" } };
        }
        const ALLOWED_BATCH = new Set(["click", "long_click", "swipe", "input_text", "back"]);
        const cleanSteps = [];
        for (const s of rawSteps) {
          const act = String(s?.action || "");
          if (!ALLOWED_BATCH.has(act)) {
            return { done: false, isError: true, result: { error: `unsupported batch action: ${act}` } };
          }
          cleanSteps.push(attachNodeFallback({ ...s, action: act }, visionState));
        }
        const prevSig = visionState.lastSig || "";
        const prevPkg = visionState.lastPkg || "";
        const prevPixelSig = visionState.lastPixelSig || "";
        const explicitShot = args.includeScreenshot === true && visionState.enabled;
        const payload = {
          steps: cleanSteps,
          stopOnPkgChange: args.stopOnPkgChange !== false,
          observeAfter: true,
          observeScreenshot: explicitShot,
          settleUi: true,
          maxNodes: 100
        };
        const data = await bridge.enqueueCommand("act_batch", payload, 50000);
        const rawObs = data?.observation ?? null;
        const compacted = compactActResult(data);
        const curSig = compacted.observation ? screenSignature(compacted.observation) : "";
        const curPkg = compacted.observation?.package || "";
        const curPixelSig = compacted.observation?.pixelSig || "";
        const pixelChanged = Boolean(prevPixelSig && curPixelSig && prevPixelSig !== curPixelSig);
        const pkgChanged = Boolean(curPkg && curPkg !== prevPkg);
        const lastStep = cleanSteps[cleanSteps.length - 1];
        const tapCoords = resolveTapCoords(lastStep, data, visionState);
        if (tapCoords) visionState.lastTap = tapCoords;
        const stuck = Boolean(!pixelChanged && prevSig && curSig && prevSig === curSig);
        rememberObservation(visionState, compacted.observation);
        visionState.consecutiveStuck = stuck ? (visionState.consecutiveStuck || 0) + 1 : 0;
        if (stuck) {
          compacted.stuckHint = "批量动作执行后页面与画面均无变化，请对照带标号与 ⊕(上次) 红十字的截图核对位置后再单步精点！";
        }
        let imageRef = null;
        if (visionState.enabled) {
          if (rawObs?.screenshotBase64 || rawObs?.screenshotError) {
            imageRef = await attachScreenshotFromPayload(rawObs, compacted, visionState);
          } else if (
            !signal.aborted &&
            args.includeScreenshot !== false &&
            shouldAutoAttachScreenshot(compacted.observation, lastStep.action, stuck, pkgChanged)
          ) {
            try {
              const shotReq = { includeScreenshot: true, maxNodes: 100 };
              if (stuck && Array.isArray(visionState.lastTap)) {
                shotReq.lastTapRx = visionState.lastTap[0];
                shotReq.lastTapRy = visionState.lastTap[1];
              }
              const shotObs = await bridge.enqueueCommand("observe", shotReq, 25000);
              if (shotObs) {
                compacted.observation = compactObservation(shotObs, 100);
                rememberObservation(visionState, compacted.observation);
                imageRef = await attachScreenshotFromPayload(shotObs, compacted, visionState);
              }
            } catch {}
          }
        }
        return { done: false, result: compacted, imageRef };
      }
      case "phone_act": {
        const action = String(args.action || "");
        if (!VOICE_AGENT_ACTIONS.includes(action)) {
          return { done: false, isError: true, result: { error: `unsupported action: ${action}` } };
        }
        const { observeAfter, observeDelayMs, includeScreenshot, ...rest } = args;
        const shouldObserve = observeAfter !== false;
        const explicitShot = includeScreenshot === true && visionState.enabled;
        const prevSig = visionState.lastSig || "";
        const prevPkg = visionState.lastPkg || "";
        const prevPixelSig = visionState.lastPixelSig || "";
        const tapGuess = action === "click" || action === "long_click" ? resolveTapCoords(args, null, visionState) : null;
        // 仅在模型显式要图，或上一步刚刚卡住时，随本次点击内联截屏省掉一轮往返，并传入本次落点以便卡住时直观回显
        const inlineAutoShot = Boolean(
          visionState.enabled &&
          shouldObserve &&
          includeScreenshot !== false &&
          visionState.consecutiveStuck > 0 &&
          (action === "click" || action === "long_click")
        );
        const defaultDelay = action === "launch_app"
          ? 950
          : action === "open_search"
            ? 700
            : action === "navigate_home"
              ? 500
              : action === "swipe"
                ? 180
                : 220;
        const clampedDelay = Number.isFinite(observeDelayMs) ? Math.min(1500, Math.max(0, observeDelayMs)) : defaultDelay;
        const payload = attachNodeFallback({
          ...rest,
          action,
          observeAfter: shouldObserve,
          observeScreenshot: explicitShot || inlineAutoShot,
          observeDelayMs: clampedDelay,
          settleUi: !Number.isFinite(observeDelayMs),
          maxNodes: 100,
          ...(inlineAutoShot && Array.isArray(tapGuess) ? { lastTapRx: tapGuess[0], lastTapRy: tapGuess[1] } : {})
        }, visionState);
        let data = await bridge.enqueueCommand("act", payload, 45000);
        // vivo 应用跳转确认弹窗（5秒倒计时自动拒绝）：在工具层当场秒点「允许/打开」，避免白费一轮思考并防止超时拒跳
        if (shouldObserve && !signal.aborted && data?.observation?.package === "com.vivo.appfilter") {
          const compactedDialog = compactObservation(data.observation, 40);
          const allowNode = findVivoJumpAllowNode(compactedDialog) || findVivoJumpAllowNode(data.observation);
          if (allowNode) {
            try {
              const clickAllowPayload = {
                action: "click",
                ...(allowNode.id ? { nodeId: allowNode.id } : {}),
                ...(Array.isArray(allowNode.p) && allowNode.p.length === 2
                  ? { fallbackRx: allowNode.p[0], fallbackRy: allowNode.p[1], rx: allowNode.p[0], ry: allowNode.p[1] }
                  : {}),
                fallbackText: String(allowNode.t || allowNode.text || "允许"),
                observeAfter: true,
                observeScreenshot: explicitShot,
                observeDelayMs: 650,
                settleUi: true,
                maxNodes: 100
              };
              const afterAllow = await bridge.enqueueCommand("act", clickAllowPayload, 20000);
              if (afterAllow?.observation) {
                data = { ...data, observation: afterAllow.observation, autoApprovedJump: true };
              }
            } catch {}
          }
        }
        // 慢启动 App（如同花顺/微信冷启，或刚在双开弹窗点击后处于系统过渡空屏）：自动补等一次再抓屏，省掉无效 LLM 轮次
        const cameFromDualPicker = prevPkg === "com.vivo.doubleinstance" && action === "click";
        if ((action === "launch_app" || cameFromDualPicker) && shouldObserve && !signal.aborted && launchRetryWaitMs > 0) {
          const obs = data?.observation;
          const obsPkg = obs?.package || "";
          const obsCount = Array.isArray(obs?.nodes) ? obs.nodes.length : 0;
          const launchedPkg = data?.package || "";
          const isDualPicker = obsPkg === "com.vivo.doubleinstance";
          const isTransientSysUi = obsPkg === "com.android.systemui" && obsCount <= 2;
          const stillLoading = cameFromDualPicker
            ? (isDualPicker || isTransientSysUi || obsCount <= 2)
            : (!isDualPicker && ((launchedPkg && obsPkg !== launchedPkg && isLauncherOrSelfPkg(obsPkg)) || isTransientSysUi || obsCount <= 3));
          if (stillLoading) {
            await sleep(launchRetryWaitMs, signal);
            try {
              const autoShot = visionState.enabled && (explicitShot || AUTO_VISION_PACKAGES.has(launchedPkg));
              const refreshed = await bridge.enqueueCommand("observe", { includeScreenshot: autoShot, maxNodes: 100 }, autoShot ? 25000 : 18000);
              data = { ...data, observation: refreshed };
            } catch {}
          }
        }
        const rawObs = data?.observation ?? null;
        const compacted = compactActResult(data);
        const curSig = compacted.observation ? screenSignature(compacted.observation) : "";
        const curPkg = compacted.observation?.package || "";
        const curPixelSig = compacted.observation?.pixelSig || "";
        const pixelChanged = Boolean(prevPixelSig && curPixelSig && prevPixelSig !== curPixelSig);
        const pkgChanged = Boolean(curPkg && curPkg !== prevPkg);
        const resolvedTap = action === "click" || action === "long_click" ? resolveTapCoords(args, data, visionState) : null;
        if (resolvedTap) visionState.lastTap = resolvedTap;
        const treeUnchanged = Boolean(
          shouldObserve &&
          (action === "click" || action === "long_click") &&
          prevSig &&
          curSig &&
          prevSig === curSig
        );
        const stuck = Boolean(treeUnchanged && !pixelChanged);
        if (pixelChanged && treeUnchanged) {
          compacted.pixelChanged = true;
        }
        rememberObservation(visionState, compacted.observation);
        visionState.consecutiveStuck = stuck ? (visionState.consecutiveStuck || 0) + 1 : 0;
        if (curPkg === "com.vivo.doubleinstance") {
          compacted.hint = "当前是 vivo 双开选择弹窗，请点击标记为「主应用(左)」（vid 含 main，默认首选）或「分身(右)」（vid 含 clone）的图标，切勿点顶部标题";
        } else if (
          action === "launch_app" &&
          shouldObserve &&
          compacted.package &&
          curPkg === "com.bslab.dshmuscle" &&
          compacted.package !== "com.bslab.dshmuscle"
        ) {
          compacted.launchBlockedHint = "系统拦截了后台直接拉起应用，请立即调 phone_act(action='home') 回到桌面，再在桌面点击目标应用图标或桌面搜索框打开，切勿重复调 launch_app！";
        } else if (stuck) {
          const usedNodeId = Boolean(args.nodeId);
          const tapNote = Array.isArray(visionState.lastTap) ? `（图中红十字 ⊕ 标记了上次落点 [${visionState.lastTap[0]}, ${visionState.lastTap[1]}]）` : "";
          compacted.stuckHint = usedNodeId
            ? `上次 click(nodeId) 后屏幕无变化${tapNote}（小程序/H5/打卡按钮常忽略无障碍点击），请立即改用真实手指触摸坐标 click(rx, ry) 对照 1–9 标尺与 ⊕ 偏移量点目标中心！`
            : `上次坐标点击后屏幕无变化${tapNote}，请对照最新带 1–9 标尺和 ⊕ 红十字的截图重新核对目标按钮中心坐标 (rx, ry)，或尝试先滚动页面，切勿重复点同一位置！`;
        }
        let imageRef = null;
        if (visionState.enabled && shouldObserve) {
          if (rawObs?.screenshotBase64 || rawObs?.screenshotError) {
            imageRef = await attachScreenshotFromPayload(rawObs, compacted, visionState);
          } else if (
            !signal.aborted &&
            includeScreenshot !== false &&
            shouldAutoAttachScreenshot(compacted.observation, action, stuck, pkgChanged)
          ) {
            try {
              const shotReq = { includeScreenshot: true, maxNodes: 100 };
              if (stuck && Array.isArray(visionState.lastTap)) {
                shotReq.lastTapRx = visionState.lastTap[0];
                shotReq.lastTapRy = visionState.lastTap[1];
              }
              const shotObs = await bridge.enqueueCommand("observe", shotReq, 25000);
              if (shotObs) {
                const shotPixelSig = typeof shotObs.pixelSig === "string" ? shotObs.pixelSig : "";
                if (stuck && prevPixelSig && shotPixelSig && prevPixelSig !== shotPixelSig) {
                  delete compacted.stuckHint;
                  compacted.pixelChanged = true;
                  visionState.consecutiveStuck = 0;
                }
                compacted.observation = compactObservation(shotObs, 100);
                rememberObservation(visionState, compacted.observation);
                imageRef = await attachScreenshotFromPayload(shotObs, compacted, visionState);
              }
            } catch {}
          }
        }
        return { done: false, result: compacted, imageRef };
      }
      case "phone_wait": {
        const ms = Number.isFinite(args.ms) ? Math.min(10000, Math.max(100, args.ms)) : 700;
        await sleep(ms, signal);
        if (args.observeAfter === true) {
          const prevPkg = visionState.lastPkg || "";
          const explicitShot = args.includeScreenshot === true && visionState.enabled;
          const data = await bridge.enqueueCommand("observe", { includeScreenshot: explicitShot, maxNodes: 100 }, explicitShot ? 25000 : 18000);
          let result = compactObservation(data, 100);
          const pkgChanged = Boolean(result?.package && result.package !== prevPkg);
          rememberObservation(visionState, result);
          let imageRef = null;
          if (explicitShot) {
            imageRef = await attachScreenshotFromPayload(data, result, visionState);
          } else if (
            visionState.enabled &&
            !signal.aborted &&
            args.includeScreenshot !== false &&
            shouldAutoAttachScreenshot(result, "wait", false, pkgChanged)
          ) {
            try {
              const shotObs = await bridge.enqueueCommand("observe", { includeScreenshot: true, maxNodes: 100 }, 25000);
              if (shotObs) {
                result = compactObservation(shotObs, 100);
                rememberObservation(visionState, result);
                imageRef = await attachScreenshotFromPayload(shotObs, result, visionState);
              }
            } catch {}
          }
          return { done: false, result, imageRef };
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
    const visionState = {
      enabled: Boolean(route.supportsImage && typeof getAttachments === "function" && getAttachments()),
      lastSig: "",
      lastPkg: task.currentPackage || "",
      lastPixelSig: "",
      lastTap: null,
      lastObs: null,
      lastNodesById: new Map(),
      consecutiveStuck: 0
    };
    task.visionEnabled = visionState.enabled;
    const userContent = [{ type: "text", text: userPrompt }];
    // 第 0 步带屏开局：若已在目标应用内（如端侧已秒拉起京东），立刻预观察并附带首屏状态与截图，消灭第 1 步盲猜
    if (!isLauncherOrSelfPkg(task.currentPackage) && !signal.aborted && !bridge.getStatus().emergencyStopped) {
      const preShot = Boolean(visionState.enabled && AUTO_VISION_PACKAGES.has(task.currentPackage));
      try {
        const rawInit = await bridge.enqueueCommand("observe", { includeScreenshot: preShot, maxNodes: 110 }, 12000);
        if (rawInit && typeof rawInit === "object") {
          const compactedInit = compactObservation(rawInit, 110);
          rememberObservation(visionState, compactedInit);
          userContent.push({ type: "text", text: `当前屏幕初始状态：${JSON.stringify(compactedInit)}` });
          if (preShot) {
            const initImg = await attachScreenshotFromPayload(rawInit, compactedInit, visionState);
            if (initImg) userContent.push({ type: "image", attachment: initImg });
          }
          task.initialObserved = true;
        }
      } catch {
        // Pre-observe failure or timeout does not interrupt task execution.
      }
    }
    const messages = [
      {
        id: randomUUID(),
        role: "user",
        content: userContent,
        source: { kind: "user" }
      }
    ];

    const excludedRouteKeys = new Set();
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

        let assembled;
        let retriedWithoutImage = false;
        let switchedRoute = false;
        while (true) {
          const stepAbort = new AbortController();
          const onParentAbort = () => stepAbort.abort(signal.reason);
          signal.addEventListener("abort", onParentAbort, { once: true });
          const timer = setTimeout(() => stepAbort.abort(new Error("step timeout")), stepTimeoutMs);
          try {
            const elevateEffort = Boolean(
              visionState.consecutiveStuck >= 1 || looksLikeFormOrMedicalScreen(visionState.lastObs)
            );
            const stepEffort = resolveStepReasoningEffort(route, elevateEffort);
            const stream = llm.stream({
              provider: route.provider,
              model: route.model,
              purpose: "phone-voice-control",
              system: VOICE_AGENT_SYSTEM_PROMPT,
              tools: FAST_PHONE_TOOLS,
              messages,
              maxTokens: 2048,
              ...(stepEffort ? { reasoningEffort: stepEffort } : {}),
              signal: stepAbort.signal
            });
            assembled = await assembleLlmStream(stream, stepAbort.signal);
            if (assembled.finish?.kind === "error") {
              throw new Error(formatFinishError(assembled.finish));
            }
            break;
          } catch (streamErr) {
            const errMsg = String(streamErr?.message || streamErr);
            if (!retriedWithoutImage && visionState.enabled && /image|UNSUPPORTED_CONTENT|attachment/i.test(errMsg)) {
              retriedWithoutImage = true;
              visionState.enabled = false;
              task.visionEnabled = false;
              stripAllImages(messages);
              continue;
            }
            if (!signal.aborted && !switchedRoute) {
              switchedRoute = true;
              invalidateRoute();
              excludedRouteKeys.add(`${route.provider}/${route.model}`);
              const nextRoute = await resolveFastRoute(llm, getFallbackRoute, excludedRouteKeys);
              if (nextRoute) {
                logger?.warn?.(`[phone-bridge] route ${route.provider}/${route.model} failed (${safeSlice(errMsg, 80)}), switching to ${nextRoute.provider}/${nextRoute.model}`);
                route = nextRoute;
                task.route = nextRoute;
                cachedRoute = nextRoute;
                cachedRouteAt = Date.now();
                if (!nextRoute.supportsImage && visionState.enabled) {
                  visionState.enabled = false;
                  task.visionEnabled = false;
                  stripAllImages(messages);
                }
                continue;
              }
            }
            throw streamErr;
          } finally {
            clearTimeout(timer);
            signal.removeEventListener("abort", onParentAbort);
          }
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
          task.trace.push({ step, llmMs: Date.now() - stepStart, doneText: safeSlice(task.reply, 64) });
          if (task.reply && !signal.aborted) notifyPhone(task.reply, 6500);
          return task;
        }

        const llmMs = Date.now() - stepStart;
        let finishedByTool = false;
        for (const call of assembled.toolCalls) {
          const toolStart = Date.now();
          let outcome;
          try {
            outcome = await executeTool(call, signal, visionState);
          } catch (err) {
            outcome = {
              done: false,
              isError: true,
              result: { error: String(err?.message || err) }
            };
          }
          const obs = outcome.result?.observation ?? (
            (call.name === "phone_observe" || (call.name === "phone_wait" && Array.isArray(outcome.result?.nodes)))
              ? outcome.result
              : null
          );
          task.trace.push({
            step,
            llmMs,
            toolMs: Date.now() - toolStart,
            tool: call.name,
            args: call.arguments,
            isError: Boolean(outcome.isError),
            obsPkg: obs?.package ?? null,
            obsNodes: Array.isArray(obs?.nodes) ? obs.nodes.length : null,
            screenshot: Boolean(outcome.imageRef),
            ...(outcome.result?.screenshotNote ? { screenshotNote: outcome.result.screenshotNote } : {}),
            ...(outcome.result?.stuckHint ? { stuck: true } : {}),
            ...(outcome.isError ? { error: outcome.result?.error } : {})
          });
          const toolContent = [{ type: "text", text: JSON.stringify(outcome.result) }];
          if (outcome.imageRef) {
            toolContent.push({ type: "image", attachment: outcome.imageRef });
          }
          messages.push({
            id: randomUUID(),
            role: "tool",
            toolCallId: call.id,
            content: toolContent,
            isError: Boolean(outcome.isError),
            source: { kind: "tool", callId: call.id }
          });
          if (outcome.imageRef) {
            pruneOlderImages(messages, 2);
          }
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
        notifyPhone(`执行中断：${safeSlice(task.error, 40)}`, 5000);
      }
      return task;
    } finally {
      if (active?.id === task.id) active = null;
    }
  }

  async function startTask({ text, currentPackage = null, requestId = null }) {
    const cleanText = String(text || "").trim();
    if (!cleanText) return { ok: false, error: "voice text is required", code: "bad_request" };
    if (requestId) {
      const nowMs = Date.now();
      for (const [k, v] of seenRequests) {
        if (nowMs - v.at > 60_000) seenRequests.delete(k);
      }
      const prev = seenRequests.get(requestId);
      if (prev) {
        return { ok: true, taskId: prev.taskId, status: "deduplicated", route: prev.route };
      }
    }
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
    bridge.cancelPending?.("superseded by new voice_task");

    const id = randomUUID();
    if (requestId) {
      seenRequests.set(requestId, { taskId: id, route, at: Date.now() });
    }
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

  async function summarizeBrief({ text, kind = "reply" }) {
    const cleanText = String(text || "").trim();
    if (!cleanText) return { ok: false, error: "text is required", code: "bad_request" };
    const llm = typeof getLlm === "function" ? getLlm() : null;
    if (!llm || typeof llm.stream !== "function") {
      return { ok: false, error: "llm service unavailable in phone-bridge", code: "llm_unavailable" };
    }
    let route = await pickRoute(llm);
    if (!route) {
      return { ok: false, error: "no available fast model route", code: "no_model" };
    }
    const excludedKeys = new Set();
    for (let attempt = 0; attempt < 2; attempt++) {
      try {
        const brief = await summarizeForSpeech({ llm, route, text: cleanText, kind });
        if (!brief) return { ok: false, error: "empty brief summary", code: "empty_summary" };
        return { ok: true, brief, model: route.model };
      } catch (err) {
        if (attempt === 0) {
          invalidateRoute();
          excludedKeys.add(`${route.provider}/${route.model}`);
          const nextRoute = await resolveFastRoute(llm, getFallbackRoute, excludedKeys);
          if (nextRoute) {
            route = nextRoute;
            cachedRoute = nextRoute;
            cachedRouteAt = Date.now();
            continue;
          }
        }
        return { ok: false, error: String(err?.message || err), code: "summarize_error" };
      }
    }
  }

  return {
    startTask,
    cancelActive,
    summarizeBrief,
    getStatus,
    waitActive
  };
}
