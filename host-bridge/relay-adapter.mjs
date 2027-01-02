// Thin loopback bridge from Muscle Go host-bridge to local `dsh-relay` (http://127.0.0.1:18791)
// with graceful disk-read fallback and zero-error degradation when dsh-relay is not installed.
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";

export const RELAY_ENDPOINTS = new Set([
  "relay/tasks",
  "relay/add",
  "relay/update",
  "relay/done",
  "relay/postpone",
  "relay/resume",
  "relay/sweep",
  "relay/syncKdocs",
  "relay/kdocsInit",
  "relay/syncHa",
  "relay/setupStatus",
  "relay/setupConfig"
]);

function defaultRelayHome() {
  if (process.env.DSH_RELAY_HOME) return path.resolve(process.env.DSH_RELAY_HOME);
  const dshHome = process.env.DSH_HOME || path.join(os.homedir(), ".dsh");
  return path.join(dshHome, "relay");
}

function emptyNotInstalled(hostName) {
  return {
    ok: true,
    installed: false,
    liveServer: false,
    hostName,
    hosts: [hostName],
    tasks: [],
    counts: { totalActive: 0, totalAll: 0, overdueCount: 0, today: new Date().toISOString().slice(0, 10), byBucket: {} },
    wip: { focusProjectCount: 0, focusProjects: [], limit: 3, overLimit: false },
    kdocsEnabled: false,
    kdocsUrl: "",
    haEnabled: false
  };
}

async function readFallbackDiskSnapshot(relayHome, includeDone) {
  const hostName = os.hostname() || "my-pc";
  const tasksFile = path.join(relayHome, "tasks.json");
  const configFile = path.join(relayHome, "config.json");
  let cfg = {};
  let hasAny = false;
  try {
    cfg = JSON.parse(await fs.readFile(configFile, "utf8"));
    hasAny = true;
  } catch {}
  let allTasks = [];
  try {
    const raw = JSON.parse(await fs.readFile(tasksFile, "utf8"));
    if (Array.isArray(raw?.tasks)) {
      allTasks = raw.tasks;
      hasAny = true;
    }
  } catch {}

  if (!hasAny) return emptyNotInstalled(cfg.hostName || hostName);

  const today = new Date().toISOString().slice(0, 10);
  const active = allTasks.filter((t) => t.bucket !== "✅ 已完成");
  const byBucket = {};
  for (const t of allTasks) byBucket[t.bucket] = (byBucket[t.bucket] || 0) + 1;
  const effHost = String(cfg.hostName || hostName);
  const hosts = [...new Set([effHost, ...allTasks.map((t) => t.sourceHost).filter(Boolean)])];
  const focusProjects = [...new Set(active.filter((t) => t.bucket === "🔥 本周主推").map((t) => t.project || "未分类"))];
  const limit = Number(cfg.wipProjectLimit) > 0 ? Number(cfg.wipProjectLimit) : 3;

  return {
    ok: true,
    installed: true,
    liveServer: false,
    hostName: effHost,
    hosts,
    tasks: includeDone ? allTasks : active,
    counts: {
      totalActive: active.length,
      totalAll: allTasks.length,
      overdueCount: active.filter((t) => t.dueDate && t.dueDate <= today).length,
      today,
      byBucket
    },
    wip: {
      focusProjectCount: focusProjects.length,
      focusProjects,
      limit,
      overLimit: focusProjects.length > limit
    },
    kdocsEnabled: Boolean(cfg.kdocs?.fileId || cfg.kdocs?.url),
    kdocsUrl: String(cfg.kdocs?.url || ""),
    haEnabled: Boolean(
      (cfg.homeAssistant?.enabled && cfg.homeAssistant?.url && cfg.homeAssistant?.token) ||
        (cfg.homeAssistant?.sshTarget && cfg.homeAssistant?.remoteJsonPath)
    )
  };
}

export function createRelayBridgeHandler({
  baseUrl = process.env.DSH_RELAY_URL || "http://127.0.0.1:18791",
  relayHome = defaultRelayHome(),
  fetchImpl = globalThis.fetch
} = {}) {
  async function requestJson(method, apiPath, body, timeoutMs = 15_000, outerSignal = undefined) {
    const tSig = AbortSignal.timeout(timeoutMs);
    const signal = outerSignal ? AbortSignal.any([tSig, outerSignal]) : tSig;
    const res = await fetchImpl(`${baseUrl.replace(/\/+$/, "")}${apiPath}`, {
      method,
      headers: body !== undefined ? { "Content-Type": "application/json" } : undefined,
      body: body !== undefined ? JSON.stringify(body) : undefined,
      signal
    });
    const text = await res.text();
    let parsed = null;
    try {
      parsed = text ? JSON.parse(text) : {};
    } catch {
      parsed = { ok: false, error: text.slice(0, 200) };
    }
    if (!res.ok) {
      return { ok: false, error: parsed?.error || `HTTP ${res.status}`, status: res.status };
    }
    return parsed;
  }

  async function call(endpoint, rawArgs = {}, outerSignal = undefined) {
    const args = rawArgs?.request && typeof rawArgs.request === "object" ? rawArgs.request : (rawArgs || {});
    try {
      if (endpoint === "relay/tasks") {
        const qs = new URLSearchParams();
        if (args.includeDone) qs.set("includeDone", "1");
        if (args.bucket) qs.set("bucket", String(args.bucket));
        if (args.project) qs.set("project", String(args.project));
        if (args.host) qs.set("host", String(args.host));
        if (args.query) qs.set("q", String(args.query));
        const qStr = qs.toString();
        const data = await requestJson("GET", `/api/tasks${qStr ? `?${qStr}` : ""}`, undefined, 8_000, outerSignal);
        return { ...data, installed: true, liveServer: true };
      }
      if (endpoint === "relay/add") {
        return await requestJson("POST", "/api/tasks", args, 20_000, outerSignal);
      }
      if (endpoint === "relay/update") {
        const id = encodeURIComponent(String(args.id || ""));
        if (!id) return { ok: false, error: "missing task id" };
        return await requestJson("PATCH", `/api/tasks/${id}`, args, 20_000, outerSignal);
      }
      if (endpoint === "relay/done") {
        const id = encodeURIComponent(String(args.id || args.idOrQuery || ""));
        if (!id) return { ok: false, error: "missing task id" };
        return await requestJson("POST", `/api/tasks/${id}/done`, {}, 20_000, outerSignal);
      }
      if (endpoint === "relay/postpone") {
        const id = encodeURIComponent(String(args.id || ""));
        if (!id) return { ok: false, error: "missing task id" };
        return await requestJson("POST", `/api/tasks/${id}/postpone`, { days: Number(args.days || 2) }, 12_000, outerSignal);
      }
      if (endpoint === "relay/resume") {
        const q = encodeURIComponent(String(args.idOrProject || args.q || ""));
        return await requestJson("GET", `/api/resume?q=${q}`, undefined, 8_000, outerSignal);
      }
      if (endpoint === "relay/sweep") {
        const days = Number(args.days || 10);
        return await requestJson("GET", `/api/sweep?days=${days}`, undefined, 30_000, outerSignal);
      }
      if (endpoint === "relay/syncKdocs") {
        return await requestJson("POST", "/api/sync/kdocs", { direction: args.direction || "both" }, 35_000, outerSignal);
      }
      if (endpoint === "relay/kdocsInit") {
        return await requestJson("POST", "/api/kdocs/init", { name: args.name || "DSH-Relay 全项目任务指挥台" }, 35_000, outerSignal);
      }
      if (endpoint === "relay/syncHa") {
        return await requestJson("POST", "/api/sync/ha", { pushNotify: Boolean(args.pushNotify) }, 20_000, outerSignal);
      }
      if (endpoint === "relay/setupStatus") {
        const probe = args.probeCli === false ? "0" : "1";
        const data = await requestJson("GET", `/api/setup/status?probeCli=${probe}`, undefined, 12_000, outerSignal);
        return { ...data, installed: true, liveServer: true };
      }
      if (endpoint === "relay/setupConfig") {
        return await requestJson("POST", "/api/setup/config", args, 12_000, outerSignal);
      }
      return { ok: false, error: `unsupported relay endpoint: ${endpoint}` };
    } catch (err) {
      if (endpoint === "relay/tasks") {
        return readFallbackDiskSnapshot(relayHome, Boolean(args.includeDone));
      }
      if (endpoint === "relay/setupStatus") {
        const snap = await readFallbackDiskSnapshot(relayHome, false);
        return {
          ok: true,
          installed: snap.installed,
          liveServer: false,
          hostName: snap.hostName,
          counts: snap.counts,
          wip: snap.wip,
          workspaceRoots: [],
          suggestedRoots: [],
          dbsheetCli: { installed: false, authenticated: false },
          kdocs: { enabled: snap.kdocsEnabled, fileId: "", sheetId: 2, url: snap.kdocsUrl },
          homeAssistant: { enabled: snap.haEnabled, mode: "none" }
        };
      }
      return {
        ok: false,
        installed: false,
        liveServer: false,
        error: `电脑端 dsh-relay 服务未运行 (${err?.message || "connection refused"})`
      };
    }
  }

  return { call };
}
