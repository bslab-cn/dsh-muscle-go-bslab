// Thin adapter over DSH typertGateway with shared owner peer, stream unwrapping, and safe local fallbacks.
import crypto from "node:crypto";
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";

import { slimSessionFollowFrame, slimSessionPage } from "./session-slimmer.mjs";
import { RELAY_ENDPOINTS, createRelayBridgeHandler } from "./relay-adapter.mjs";

const MAX_DIR_ENTRIES = 500;
const DEFAULT_TERMINAL_BUFFER_BYTES = 256 * 1024;
const WORKSPACE_LOCATION_ENDPOINTS = new Set([
  "workspaceFiles/list",
  "workspaceFiles/read",
  "workspaceFiles/readBytes",
  "workspaceFiles/stat"
]);
const MAX_SESSION_ROOT_CACHE = 200;
const UNSAFE_KEYS = new Set(["__proto__", "constructor", "prototype"]);
const VIDEO_EXTS = new Set([".mp4", ".mov", ".m4v", ".webm", ".mkv"]);
const IGNORED_VIDEO_SCAN_DIRS = new Set([
  "node_modules",
  ".git",
  ".venv",
  "venv",
  "__pycache__",
  ".trash",
  "dist",
  "cache",
  ".cache",
  "tmp",
  "build"
]);
const SENSITIVE_PATH_SEGMENTS = new Set([".ssh", ".aws", ".gnupg", ".kube", ".config"]);
const MIN_VIDEO_SIZE_BYTES = 1024;
const MAX_WORKSPACE_VIDEOS = 40;
const MAX_WORKSPACE_SCAN_DEPTH = 4;

function isSensitiveVideoPath(rawPath) {
  if (typeof rawPath !== "string" || !rawPath || rawPath.includes("\0")) return true;
  const segments = rawPath.split(/[/\\]+/).filter(Boolean);
  for (const seg of segments) {
    if (SENSITIVE_PATH_SEGMENTS.has(seg.toLowerCase())) return true;
  }
  const base = path.basename(rawPath).toLowerCase();
  if (base.startsWith(".env")) return true;
  return false;
}

async function scanWorkspaceVideos(
  workspacePath,
  { maxDepth = MAX_WORKSPACE_SCAN_DEPTH, limit = MAX_WORKSPACE_VIDEOS } = {}
) {
  if (
    typeof workspacePath !== "string" ||
    !workspacePath.trim() ||
    workspacePath.includes("\0") ||
    !path.isAbsolute(workspacePath) ||
    isSensitiveVideoPath(workspacePath)
  ) {
    return [];
  }
  const resolvedRoot = path.resolve(workspacePath);
  if (isSensitiveVideoPath(resolvedRoot)) return [];
  let rootStat;
  try {
    rootStat = await fs.stat(resolvedRoot);
  } catch {
    return [];
  }
  if (!rootStat.isDirectory()) return [];

  const projectName = path.basename(resolvedRoot);
  const videos = [];

  const walk = async (dir, depth) => {
    if (videos.length >= limit || depth > maxDepth) return;
    let entries;
    try {
      entries = await fs.readdir(dir, { withFileTypes: true });
    } catch {
      return;
    }
    for (const ent of entries) {
      if (videos.length >= limit) return;
      const entryName = ent.name;
      if (entryName.startsWith(".") || entryName.startsWith("._")) continue;
      const fullPath = path.join(dir, entryName);
      if (isSensitiveVideoPath(fullPath)) continue;
      if (ent.isDirectory()) {
        if (IGNORED_VIDEO_SCAN_DIRS.has(entryName.toLowerCase())) continue;
        await walk(fullPath, depth + 1);
      } else if (ent.isFile()) {
        const ext = path.extname(entryName).toLowerCase();
        if (!VIDEO_EXTS.has(ext)) continue;
        try {
          const st = await fs.stat(fullPath);
          if (!st.isFile() || st.size < MIN_VIDEO_SIZE_BYTES) continue;
          videos.push({
            path: fullPath,
            fileName: entryName,
            relPath: path.relative(resolvedRoot, fullPath),
            trackId: "workspace",
            trackName: "当前工作区",
            projectName,
            source: "workspace",
            sizeBytes: st.size,
            mtimeMs: st.mtimeMs,
            modifiedAt: new Date(st.mtimeMs).toISOString()
          });
        } catch {}
      }
    }
  };

  await walk(resolvedRoot, 0);
  return videos;
}
const VALID_PIN_ACTIONS = new Set([
  "pin",
  "move-top",
  "unpin",
  "archive",
  "move-bottom",
  "unarchive",
  "toggle",
  "toggle-archive"
]);

export const MLNK_CAPABILITIES = [
  "mlnk.v1",
  "blob.binary.v1",
  "phone.push.v1",
  "rescue.pty.v1",
  "attention.signal.v1",
  "relay.v1"
];

function rpcError(code, message, retryable = false) {
  return Object.assign(new Error(message), { code, retryable });
}

function splitEndpoint(endpoint) {
  const parts = String(endpoint || "").split("/");
  if (parts.length !== 2 || !parts[0] || !parts[1]) return null;
  return { namespace: parts[0], method: parts[1] };
}

function isMethodNotFoundError(err) {
  const code = String(err?.code || "").toLowerCase();
  const msg = String(err?.message || "").toLowerCase();
  return (
    code === "method_not_found" ||
    code === "not_found" ||
    code === "unknown_method" ||
    code === "unknown_endpoint" ||
    code === "unsupported_method" ||
    msg.includes("method not found") ||
    msg.includes("unknown method") ||
    msg.includes("unknown endpoint") ||
    msg.includes("not found")
  );
}

function isMissingLocationArgsError(err) {
  const msg = String(err?.message || "");
  return /missing\s+["']?location["']?/i.test(msg) || /unexpected\s+["']?path["']?/i.test(msg);
}

function isMissingPathArgsError(err) {
  const msg = String(err?.message || "");
  return /missing\s+["']?path["']?/i.test(msg) || /unexpected\s+["']?location["']?/i.test(msg);
}

function isAbsoluteWorkspacePath(rawPath) {
  if (typeof rawPath !== "string" || !rawPath) return false;
  return rawPath.startsWith("/") || /^[a-zA-Z]:[\\/]/.test(rawPath) || rawPath.startsWith("\\\\");
}

function joinWorkspacePath(rootDir, rawPath) {
  const trimmed = typeof rawPath === "string" ? rawPath.trim() : "";
  if (!trimmed || trimmed === ".") return rootDir;
  if (isAbsoluteWorkspacePath(trimmed)) return trimmed;
  if (rootDir.startsWith("/")) {
    return path.posix.resolve(rootDir, trimmed.replace(/\\/g, "/"));
  }
  return path.win32.resolve(rootDir, trimmed);
}

function extractWorkspaceRootForSession(workspaceListValue, sessionId) {
  if (!sessionId) return null;
  const list = Array.isArray(workspaceListValue)
    ? workspaceListValue
    : Array.isArray(workspaceListValue?.items)
      ? workspaceListValue.items
      : Array.isArray(workspaceListValue?.workspaces)
        ? workspaceListValue.workspaces
        : [];
  for (const ws of list) {
    if (!ws || typeof ws !== "object") continue;
    const root =
      (typeof ws.path === "string" && ws.path) ||
      (typeof ws.rootDir === "string" && ws.rootDir) ||
      (typeof ws.cwd === "string" && ws.cwd) ||
      (typeof ws.directory === "string" && ws.directory) ||
      "";
    if (!root) continue;
    if (Array.isArray(ws.sessionIds) && ws.sessionIds.includes(sessionId)) return root;
    if (
      Array.isArray(ws.sessions) &&
      ws.sessions.some((s) => s === sessionId || (s && typeof s === "object" && (s.id === sessionId || s.sessionId === sessionId)))
    ) {
      return root;
    }
  }
  return null;
}

function needsDirectoryFallback(code, message) {
  const c = String(code || "").toLowerCase();
  const m = String(message || "").toLowerCase();
  return (
    c === "gateway_unavailable" ||
    c.includes("capability") ||
    c === "directory-picker/unavailable" ||
    c === "directory-picker-unavailable" ||
    m.includes("browse capability") ||
    m.includes("browser capability") ||
    m.includes("brower capability") ||
    m.includes("directory-picker/unavailable") ||
    m.includes("directory-picker-unavailable")
  );
}

export function endpointTimeoutMs(endpoint) {
  if (endpoint === "speech/transcribe") return 180_000;
  if (
    endpoint === "officeKit/render" ||
    endpoint === "officeToPdf/render" ||
    endpoint === "fileUploads/upload"
  ) {
    return 90_000;
  }
  return 65_000;
}

export function hydrateRpcValue(value, attachments) {
  if (value instanceof Uint8Array) {
    return Buffer.from(value).toString("base64");
  }
  let root = value;
  if (Array.isArray(attachments) && attachments.length > 0 && root !== null && typeof root === "object") {
    root = structuredClone(root);
    for (const att of attachments) {
      if (!att || !Array.isArray(att.path) || !(att.bytes instanceof Uint8Array)) continue;
      if (att.path.length === 0) {
        root = Buffer.from(att.bytes).toString("base64");
        continue;
      }
      if (att.path.some((seg) => typeof seg === "string" && UNSAFE_KEYS.has(seg))) continue;
      let cursor = root;
      for (let i = 0; i < att.path.length - 1; i++) {
        const seg = att.path[i];
        if (cursor === null || typeof cursor !== "object" || !Object.prototype.hasOwnProperty.call(cursor, seg)) {
          cursor = null;
          break;
        }
        cursor = cursor[seg];
      }
      const leaf = att.path[att.path.length - 1];
      if (cursor !== null && typeof cursor === "object" && !UNSAFE_KEYS.has(String(leaf))) {
        cursor[leaf] = Buffer.from(att.bytes).toString("base64");
      }
    }
    return root;
  }
  if (root !== null && typeof root === "object" && !Array.isArray(root) && root.data instanceof Uint8Array) {
    return { ...root, data: Buffer.from(root.data).toString("base64") };
  }
  return root;
}

function normalizePinLists(rawPinned, rawArchived, validIds = null) {
  const pinnedIds = [];
  const pinnedSet = new Set();
  if (Array.isArray(rawPinned)) {
    for (const item of rawPinned) {
      if (typeof item !== "string" || !item.trim()) continue;
      if (validIds && !validIds.has(item)) continue;
      if (!pinnedSet.has(item)) {
        pinnedSet.add(item);
        pinnedIds.push(item);
      }
    }
  }
  const archivedIds = [];
  const archivedSet = new Set();
  if (Array.isArray(rawArchived)) {
    for (const item of rawArchived) {
      if (typeof item !== "string" || !item.trim()) continue;
      if (pinnedSet.has(item)) continue;
      if (validIds && !validIds.has(item)) continue;
      if (!archivedSet.has(item)) {
        archivedSet.add(item);
        archivedIds.push(item);
      }
    }
  }
  return { pinnedIds, archivedIds };
}

function extractWorkspaceIds(value) {
  let list = null;
  if (Array.isArray(value)) list = value;
  else if (value && typeof value === "object") {
    if (Array.isArray(value.items)) list = value.items;
    else if (Array.isArray(value.workspaces)) list = value.workspaces;
    else if (Array.isArray(value.workspaceIds)) {
      return new Set(value.workspaceIds.filter((id) => typeof id === "string" && id.trim()));
    }
  }
  if (!list) return null;
  const ids = new Set();
  for (const item of list) {
    if (typeof item === "string" && item.trim()) ids.add(item);
    else if (item && typeof item === "object") {
      const id = item.workspaceId ?? item.id;
      if (typeof id === "string" && id.trim()) ids.add(id);
    }
  }
  return ids;
}

function computeNextPinLists(pinnedIds, archivedIds, targetId, action) {
  const effective =
    action === "toggle"
      ? pinnedIds.includes(targetId)
        ? "unpin"
        : "pin"
      : action === "toggle-archive"
        ? archivedIds.includes(targetId)
          ? "unarchive"
          : "archive"
        : action;
  if (effective === "pin" || effective === "move-top") {
    return {
      pinnedIds: [targetId, ...pinnedIds.filter((id) => id !== targetId)],
      archivedIds: archivedIds.filter((id) => id !== targetId)
    };
  }
  if (effective === "archive" || effective === "move-bottom") {
    return {
      pinnedIds: pinnedIds.filter((id) => id !== targetId),
      archivedIds: [...archivedIds.filter((id) => id !== targetId), targetId]
    };
  }
  return {
    pinnedIds: pinnedIds.filter((id) => id !== targetId),
    archivedIds: archivedIds.filter((id) => id !== targetId)
  };
}

async function readPinnedWorkspacesFile(filePath) {
  try {
    const parsed = JSON.parse(await fs.readFile(filePath, "utf8"));
    return normalizePinLists(parsed?.pinnedIds, parsed?.archivedIds);
  } catch {
    return { pinnedIds: [], archivedIds: [] };
  }
}

async function writePinnedWorkspacesFile(filePath, pinnedIds, archivedIds) {
  const dir = path.dirname(filePath);
  await fs.mkdir(dir, { recursive: true });
  const tmpPath = path.join(dir, `.${path.basename(filePath)}.${process.pid}.${crypto.randomBytes(6).toString("hex")}.tmp`);
  const payload = JSON.stringify({ version: 2, pinnedIds, archivedIds, updatedAt: new Date().toISOString() }, null, 2);
  try {
    await fs.writeFile(tmpPath, payload, "utf8");
    await fs.rename(tmpPath, filePath);
  } catch (err) {
    await fs.unlink(tmpPath).catch(() => {});
    throw err;
  }
}

function buildCrumbs(dirPath) {
  const root = path.parse(dirPath).root;
  const result = [{ name: root, path: root, hidden: false }];
  const segments = [];
  let current = dirPath;
  while (current !== root) {
    segments.unshift(path.basename(current));
    current = path.dirname(current);
  }
  for (const segment of segments) {
    current = path.resolve(current, segment);
    result.push({ name: segment, path: current, hidden: false });
  }
  return result;
}

export async function listHostDirectory(rawPath, signal) {
  signal?.throwIfAborted?.();
  if (rawPath !== undefined && rawPath !== null && typeof rawPath !== "string") {
    throw rpcError("INVALID_MESSAGE", "Invalid directory listing request.");
  }
  const home = path.resolve(os.homedir());
  let target = home;
  if (rawPath !== undefined && rawPath !== null && rawPath.trim() !== "") {
    if (rawPath.includes("\0") || !path.isAbsolute(rawPath)) {
      throw rpcError("directory-picker/unreadable", "The directory path must be absolute.");
    }
    target = path.resolve(rawPath);
  }
  let rows;
  try {
    rows = await fs.readdir(target, { withFileTypes: true });
  } catch (err) {
    throw rpcError("directory-picker/unreadable", err?.message || "Could not read the folder.");
  }
  const directories = [];
  for (const row of rows) {
    signal?.throwIfAborted?.();
    const child = path.resolve(target, row.name);
    let isDir = row.isDirectory();
    if (!isDir && row.isSymbolicLink()) {
      isDir = await fs.stat(child).then((s) => s.isDirectory()).catch(() => false);
    }
    if (!isDir) continue;
    directories.push({
      name: row.name,
      path: child,
      hidden: process.platform !== "win32" && row.name.startsWith(".")
    });
  }
  directories.sort((a, b) => a.name.localeCompare(b.name, undefined, { sensitivity: "base" }));
  return {
    path: target,
    home,
    crumbs: buildCrumbs(target),
    entries: directories.slice(0, MAX_DIR_ENTRIES),
    truncated: directories.length > MAX_DIR_ENTRIES,
    canCreateDirectory: true
  };
}

export async function createHostChildDirectory(parent, folderName) {
  if (
    typeof parent !== "string" ||
    !path.isAbsolute(parent) ||
    parent.includes("\0") ||
    typeof folderName !== "string" ||
    !folderName.trim() ||
    folderName === "." ||
    folderName === ".." ||
    /[/\\\0]/u.test(folderName)
  ) {
    throw rpcError("INVALID_MESSAGE", "Invalid parent path or folder name.");
  }
  try {
    const resolvedParent = await fs.realpath(parent);
    const target = path.join(resolvedParent, folderName);
    await fs.mkdir(target);
    return target;
  } catch (err) {
    if (err?.code === "EEXIST") throw rpcError("directory-picker/exists", "The name is already in use.");
    throw rpcError("directory-picker/create-failed", err?.message || "Could not create the folder.");
  }
}

export function createOwnerPeer(ctx, connectionOverride = null) {
  try {
    const conn = connectionOverride ?? ctx?.get?.("connection") ?? ctx?.connection ?? null;
    if (conn && typeof conn.createPeer === "function") {
      const peer = conn.createPeer({ principal: { kind: "owner" }, interactions: "answer" });
      if (peer && peer.signal && peer.signal.aborted === false) return peer;
    }
  } catch {}
  const id = crypto.randomUUID();
  const ac = new AbortController();
  return {
    id,
    principal: { kind: "owner" },
    interactions: "answer",
    signal: ac.signal,
    dispose() {
      if (!ac.signal.aborted) ac.abort(new Error(`Peer ${id} was disposed`));
    }
  };
}

export function createGatewayAdapter(
  ctx,
  {
    attentionTracker = null,
    timeoutMsFor = endpointTimeoutMs,
    pinnedWorkspacesFile = path.join(os.homedir(), ".dsh", "storages", "pinned-workspaces.json"),
    tokenLedgerRuntime = undefined,
    videoReviewRuntime = undefined
  } = {}
) {
  let injectedGateway = null;
  let injectedConnection = null;
  let ownerPeer = createOwnerPeer(ctx, injectedConnection);
  let pinQueue = Promise.resolve();
  let workspaceFilesDialect = null; // "location" | "path" | null
  const sessionRootCache = new Map(); // sessionId -> rootDir

  const cacheSessionRoot = (sessionId, rootDir) => {
    if (!sessionId || !rootDir) return;
    if (sessionRootCache.size >= MAX_SESSION_ROOT_CACHE) {
      const oldest = sessionRootCache.keys().next().value;
      if (oldest !== undefined) sessionRootCache.delete(oldest);
    }
    sessionRootCache.set(sessionId, rootDir);
  };

  async function resolveSessionRootDir(gw, sessionId, signal) {
    if (typeof sessionId !== "string" || !sessionId.trim()) return null;
    const cached = sessionRootCache.get(sessionId);
    if (cached) return cached;

    try {
      const wfSvc = ctx?.get?.("workspaceFiles") ?? ctx?.workspaceFiles ?? null;
      if (wfSvc && typeof wfSvc.scopeOf === "function") {
        const scope = await wfSvc.scopeOf(sessionId, signal);
        const rootDir = scope?.roots?.find((r) => typeof r?.rootDir === "string" && r.rootDir)?.rootDir;
        if (rootDir) {
          cacheSessionRoot(sessionId, rootDir);
          return rootDir;
        }
      }
    } catch {}

    if (hasRpcDispatcher(gw)) {
      try {
        const wsList = await invokeGateway(gw, "workspace/list", {}, signal);
        const rootDir = extractWorkspaceRootForSession(wsList, sessionId);
        if (rootDir) {
          cacheSessionRoot(sessionId, rootDir);
          return rootDir;
        }
      } catch {}
    }

    return null;
  }

  async function buildWorkspaceLocationArgs(gw, endpoint, args, rawPath, signal) {
    const keepRelativeForBaseFile =
      endpoint === "workspaceFiles/readBytes" &&
      typeof args?.options?.baseFile === "string" &&
      args.options.baseFile.trim().length > 0;
    let resolvedPath = rawPath;
    if (!keepRelativeForBaseFile && !isAbsoluteWorkspacePath(resolvedPath)) {
      const rootDir = await resolveSessionRootDir(gw, args.workspaceFileScopeId, signal);
      if (rootDir) {
        resolvedPath = joinWorkspacePath(rootDir, resolvedPath);
      }
    }
    const next = { ...args };
    delete next.path;
    const existingLoc = args.location && typeof args.location === "object" && !Array.isArray(args.location) ? args.location : {};
    next.location = { ...existingLoc, path: resolvedPath };
    return next;
  }

  function buildWorkspaceLegacyPathArgs(args, rawPath) {
    const next = { ...args };
    delete next.location;
    next.path = rawPath || ".";
    return next;
  }

  const withPinLock = (fn) => {
    const run = pinQueue.then(fn, fn);
    pinQueue = run.catch(() => {});
    return run;
  };

  const getGateway = () => {
    if (injectedGateway) return injectedGateway;
    try {
      return ctx?.get?.("typertGateway") ?? ctx?.typertGateway ?? null;
    } catch {
      return null;
    }
  };

  const getConnection = () => {
    if (injectedConnection) return injectedConnection;
    try {
      return ctx?.get?.("connection") ?? ctx?.connection ?? null;
    } catch {
      return null;
    }
  };

  const setServices = ({ typertGateway, connection } = {}) => {
    if (typertGateway !== undefined && typertGateway !== null) {
      injectedGateway = typertGateway;
    }
    if (connection !== undefined && connection !== null && connection !== injectedConnection) {
      injectedConnection = connection;
      try {
        ownerPeer?.dispose?.();
      } catch {}
      ownerPeer = createOwnerPeer(ctx, injectedConnection);
    }
  };

  const ensureOwnerPeer = () => {
    if (!ownerPeer || ownerPeer.signal?.aborted) {
      ownerPeer = createOwnerPeer(ctx, getConnection());
    }
    return ownerPeer;
  };

  const hasRpcDispatcher = (gw) =>
    Boolean(gw && (typeof gw.dispatchRpc === "function" || typeof gw.dispatch === "function" || typeof gw.invoke === "function"));

  const hasStreamDispatcher = (gw) =>
    Boolean(gw && (typeof gw.openWireStream === "function" || typeof gw.wireStream?.open === "function" || typeof gw.stream === "function"));

  async function invokeGateway(gw, endpoint, args, signal) {
    if (gw && typeof gw.dispatchRpc === "function") {
      const res = await gw.dispatchRpc(endpoint, { args }, signal, ensureOwnerPeer());
      if (res && res.ok === true) return hydrateRpcValue(res.value, res.attachments);
      throw rpcError(res?.error?.code || "rpc_error", res?.error?.message || "gateway dispatchRpc failed");
    }
    if (gw && typeof gw.dispatch === "function") {
      const res = await gw.dispatch(endpoint, { args }, signal);
      if (res && res.ok === true) return hydrateRpcValue(res.value, res.attachments);
      throw rpcError(res?.error?.code || "rpc_error", res?.error?.message || "gateway dispatch failed");
    }
    if (gw && typeof gw.invoke === "function") {
      const parsed = splitEndpoint(endpoint);
      if (!parsed) throw rpcError("bad_request", `invalid endpoint: ${endpoint}`);
      try {
        const value = await gw.invoke({
          namespace: parsed.namespace,
          method: parsed.method,
          args,
          signal,
          peer: ensureOwnerPeer()
        });
        return hydrateRpcValue(value);
      } catch (err) {
        if (signal?.aborted || err?.name === "TimeoutError" || err?.name === "AbortError") {
          throw rpcError("TIMEOUT", err?.message || "gateway rpc timed out", true);
        }
        throw rpcError(err?.code || "rpc_error", err?.message || "gateway invoke failed");
      }
    }
    throw rpcError("gateway_unavailable", `typertGateway unavailable for endpoint ${endpoint}`, true);
  }

  const relayBridge = createRelayBridgeHandler();
  async function call(endpoint, rawArgs = {}, outerSignal = undefined) {
    const args = rawArgs && typeof rawArgs === "object" ? rawArgs : {};

    if (endpoint === "harness.transport.describe") {
      return { ok: true, protocol: "mlnk-v1", capabilities: [...MLNK_CAPABILITIES] };
    }
    if (RELAY_ENDPOINTS.has(endpoint)) {
      return relayBridge.call(endpoint, args, outerSignal);
    }
    if (endpoint === "session/canOpenWorkspacePath" || endpoint === "desktopFiles/canOpen") {
      return true;
    }
    if (endpoint === "tokenLedger/summary") {
      const runtime =
        tokenLedgerRuntime !== undefined ? tokenLedgerRuntime : globalThis.__DSH_TOKEN_LEDGER_RUNTIME__;
      if (!runtime || typeof runtime.summary !== "function") {
        return {
          ok: false,
          installed: false,
          error: "电脑端未启用 Token 账本插件（dsh-token-ledger-bslab）"
        };
      }
      try {
        const query = {
          month: typeof args.month === "string" ? args.month : undefined,
          view: typeof args.view === "string" ? args.view : undefined,
          refresh: args.refresh === true || args.refresh === "1" || args.refresh === "true" ? "1" : undefined,
          subs: typeof args.subs === "string" ? args.subs : undefined
        };
        const summary = await runtime.summary(query);
        return { ok: true, installed: true, summary };
      } catch (err) {
        return {
          ok: false,
          installed: true,
          error: String(err?.message || err).slice(0, 240)
        };
      }
    }
    if (endpoint === "videoReview/videos") {
      const runtime =
        videoReviewRuntime !== undefined ? videoReviewRuntime : globalThis.__DSH_VIDEO_REVIEW_RUNTIME__;
      const hasPlugin = Boolean(runtime && typeof runtime.listVideos === "function");
      const limit = Math.max(1, Math.min(Number(args.limit) || 80, 120));
      const trackFilter = typeof args.track === "string" ? args.track : "";
      const byPath = new Map();
      let tracks = [];

      const workspaceVideos = await scanWorkspaceVideos(args.workspacePath, {
        maxDepth: MAX_WORKSPACE_SCAN_DEPTH,
        limit: MAX_WORKSPACE_VIDEOS
      });
      for (const item of workspaceVideos) {
        const key = path.resolve(item.path);
        if (!byPath.has(key)) byPath.set(key, item);
      }

      if (hasPlugin) {
        try {
          const res = await runtime.listVideos(trackFilter);
          if (Array.isArray(res?.tracks)) tracks = res.tracks;
          if (Array.isArray(res?.videos)) {
            for (const v of res.videos) {
              if (!v || typeof v.path !== "string" || !v.path) continue;
              if (isSensitiveVideoPath(v.path)) continue;
              const key = path.resolve(v.path);
              if (byPath.has(key)) continue;
              const mtimeMs = Number.isFinite(Number(v.mtimeMs)) ? Number(v.mtimeMs) : 0;
              byPath.set(key, {
                path: v.path,
                fileName: v.fileName || path.basename(v.path),
                relPath: v.relPath || path.basename(v.path),
                trackId: v.trackId || "review-studio",
                trackName: v.trackName || "审片工坊",
                projectName: v.projectName || "",
                source: "review-studio",
                sizeBytes: Number.isFinite(Number(v.sizeBytes)) ? Number(v.sizeBytes) : 0,
                mtimeMs,
                modifiedAt: v.modifiedAt || (mtimeMs > 0 ? new Date(mtimeMs).toISOString() : "")
              });
            }
          }
        } catch {
          // keep workspace results if plugin listing fails
        }
      }

      const videos = [...byPath.values()]
        .sort((a, b) => (Number(b.mtimeMs) || 0) - (Number(a.mtimeMs) || 0))
        .slice(0, limit);

      return {
        ok: true,
        pluginInstalled: hasPlugin,
        tracks,
        videos
      };
    }
    if (endpoint === "attention.list" && attentionTracker) {
      return attentionTracker.getSnapshot();
    }
    if (endpoint === "attention.resolveToken" && attentionTracker) {
      return attentionTracker.resolveToken(args.attentionToken ?? args.token ?? "");
    }
    if (endpoint === "attention.ackUnread" && attentionTracker) {
      const hasItemIds = Array.isArray(args.itemIds);
      const hasSessionId = typeof args.sessionId === "string" && args.sessionId.trim().length > 0;
      const target =
        hasItemIds || hasSessionId
          ? {
              ...(hasItemIds ? { itemIds: args.itemIds } : {}),
              ...(hasSessionId ? { sessionId: args.sessionId } : {})
            }
          : null;
      return { ok: true, digest: attentionTracker.ackUnread(target) };
    }
    if (endpoint === "workspacePins/state") {
      const gw = getGateway();
      const signal = AbortSignal.timeout(timeoutMsFor(endpoint));
      return withPinLock(async () => {
        const current = await readPinnedWorkspacesFile(pinnedWorkspacesFile);
        let validIds = null;
        if (hasRpcDispatcher(gw)) {
          try {
            validIds = extractWorkspaceIds(await invokeGateway(gw, "workspace/list", {}, signal));
          } catch {}
        }
        const { pinnedIds, archivedIds } = normalizePinLists(current.pinnedIds, current.archivedIds, validIds);
        return { ok: true, pinnedIds, archivedIds };
      });
    }
    if (endpoint === "workspacePins/act") {
      const payload = args.request && typeof args.request === "object" ? args.request : args;
      const action = typeof payload.action === "string" ? payload.action.trim() : "";
      const targetId = typeof payload.workspaceId === "string" ? payload.workspaceId.trim() : "";
      if (!targetId || !VALID_PIN_ACTIONS.has(action)) {
        throw rpcError("INVALID_MESSAGE", "Invalid workspace pin action or workspaceId.");
      }
      return withPinLock(async () => {
        const current = await readPinnedWorkspacesFile(pinnedWorkspacesFile);
        const next = computeNextPinLists(current.pinnedIds, current.archivedIds, targetId, action);
        await writePinnedWorkspacesFile(pinnedWorkspacesFile, next.pinnedIds, next.archivedIds);
        return {
          ok: true,
          pinnedIds: next.pinnedIds,
          archivedIds: next.archivedIds,
          pinned: next.pinnedIds.includes(targetId),
          archived: next.archivedIds.includes(targetId),
          appliedOnHost: false
        };
      });
    }

    const effectiveArgs =
      endpoint === "terminal/environment"
        ? {
            ...args,
            maxBufferedBytes:
              Number.isFinite(args.maxBufferedBytes) && args.maxBufferedBytes > 0
                ? args.maxBufferedBytes
                : DEFAULT_TERMINAL_BUFFER_BYTES
          }
        : args;

    const gw = getGateway();
    const timeoutSig = AbortSignal.timeout(timeoutMsFor(endpoint));
    const signal = outerSignal ? AbortSignal.any([timeoutSig, outerSignal]) : timeoutSig;

    if (WORKSPACE_LOCATION_ENDPOINTS.has(endpoint)) {
      const hasLocationPath =
        effectiveArgs.location &&
        typeof effectiveArgs.location === "object" &&
        !Array.isArray(effectiveArgs.location) &&
        typeof effectiveArgs.location.path === "string";
      const hasFlatPath = typeof effectiveArgs.path === "string";
      if (hasLocationPath || hasFlatPath) {
        const rawPath = hasLocationPath ? effectiveArgs.location.path : effectiveArgs.path;
        const preferLegacy = workspaceFilesDialect === "path";
        const firstArgs = preferLegacy
          ? buildWorkspaceLegacyPathArgs(effectiveArgs, rawPath)
          : await buildWorkspaceLocationArgs(gw, endpoint, effectiveArgs, rawPath, signal);
        attentionTracker?.observeCall?.(endpoint, firstArgs);
        try {
          const value = await invokeGateway(gw, endpoint, firstArgs, signal);
          if (workspaceFilesDialect === null) {
            workspaceFilesDialect = preferLegacy ? "path" : "location";
          }
          return value;
        } catch (err) {
          if (timeoutSig.aborted || err?.name === "TimeoutError" || err?.name === "AbortError") {
            throw rpcError("TIMEOUT", err?.message || "gateway rpc timed out", true);
          }
          if (!preferLegacy && isMissingPathArgsError(err)) {
            workspaceFilesDialect = "path";
            const fallbackArgs = buildWorkspaceLegacyPathArgs(effectiveArgs, rawPath);
            return invokeGateway(gw, endpoint, fallbackArgs, signal);
          }
          if (preferLegacy && isMissingLocationArgsError(err)) {
            workspaceFilesDialect = "location";
            const fallbackArgs = await buildWorkspaceLocationArgs(gw, endpoint, effectiveArgs, rawPath, signal);
            return invokeGateway(gw, endpoint, fallbackArgs, signal);
          }
          throw err;
        }
      }
    }

    attentionTracker?.observeCall?.(endpoint, effectiveArgs);

    try {
      const value = await invokeGateway(gw, endpoint, effectiveArgs, signal);
      if (endpoint === "$events/result") {
        attentionTracker?.observeEventResult?.(effectiveArgs, value);
      }
      if (endpoint === "session/events" || endpoint === "session/page") {
        return slimSessionPage(value);
      }
      if (endpoint === "directoryPicker/list" && value && typeof value === "object" && !Array.isArray(value)) {
        return { ...value, canCreateDirectory: true };
      }
      return value;
    } catch (err) {
      if (timeoutSig.aborted || err?.name === "TimeoutError" || err?.name === "AbortError") {
        throw rpcError("TIMEOUT", err?.message || "gateway rpc timed out", true);
      }
      if (endpoint === "models/catalog" && isMethodNotFoundError(err)) {
        return invokeGateway(gw, "session/modelCatalog", effectiveArgs, signal);
      }
      if (endpoint === "session/events" && isMethodNotFoundError(err)) {
        return slimSessionPage(await invokeGateway(gw, "session/page", effectiveArgs, signal));
      }
      if (endpoint === "session/page" && isMethodNotFoundError(err)) {
        return slimSessionPage(await invokeGateway(gw, "session/events", effectiveArgs, signal));
      }
      if (endpoint === "directoryPicker/list" && needsDirectoryFallback(err?.code, err?.message)) {
        return listHostDirectory(effectiveArgs.path, signal);
      }
      if (endpoint === "directoryPicker/createDirectory" && needsDirectoryFallback(err?.code, err?.message)) {
        return createHostChildDirectory(effectiveArgs.path, effectiveArgs.name);
      }
      throw err;
    }
  }

  async function* emptyAsyncIterable() {}

  async function openStream(endpoint, args = {}, signal, uplinkIterable = undefined) {
    const gw = getGateway();
    if (!hasStreamDispatcher(gw)) {
      throw rpcError("gateway_unavailable", `typertGateway stream unavailable for ${endpoint}`, true);
    }
    const peer = ensureOwnerPeer();
    const targetEndpoint = endpoint === "terminal/attach" ? "terminal/attach" : endpoint;

    const linkControl = new AbortController();
    const onOuterAbort = () => {
      if (!linkControl.signal.aborted) {
        linkControl.abort(signal?.reason);
      }
    };
    if (signal) {
      if (signal.aborted) linkControl.abort(signal.reason);
      else signal.addEventListener("abort", onOuterAbort, { once: true });
    }

    let rawIterable;
    try {
      if (typeof gw.openWireStream === "function") {
        // Cordis proxies/wrappers (`(...args)`) have `.length === 0`.
        // Match ds-harness-remote usesRc1Arity: 6-arg when arity === 0 or >= 5; 3-arg otherwise.
        const usesRc1Arity = gw.openWireStream.length === 0 || gw.openWireStream.length >= 5;
        if (!usesRc1Arity) {
          rawIterable = await gw.openWireStream(targetEndpoint, { args }, signal);
        } else {
          rawIterable = await gw.openWireStream(
            targetEndpoint,
            { args },
            uplinkIterable ?? emptyAsyncIterable(),
            peer,
            signal,
            linkControl
          );
        }
      } else if (typeof gw.wireStream?.open === "function") {
        rawIterable = await gw.wireStream.open(
          targetEndpoint,
          { args },
          uplinkIterable ?? emptyAsyncIterable(),
          peer,
          signal
        );
      } else {
        const parsed = splitEndpoint(targetEndpoint);
        if (!parsed) throw rpcError("bad_request", `invalid stream endpoint: ${targetEndpoint}`);
        rawIterable = await gw.stream({
          namespace: parsed.namespace,
          method: parsed.method,
          args,
          signal,
          peer,
          uplink: uplinkIterable ?? emptyAsyncIterable()
        });
      }
    } catch (err) {
      if (!linkControl.signal.aborted) linkControl.abort(err);
      if (signal) signal.removeEventListener("abort", onOuterAbort);
      throw err;
    }

    if (!rawIterable || typeof rawIterable[Symbol.asyncIterator] !== "function") {
      if (!linkControl.signal.aborted) linkControl.abort();
      if (signal) signal.removeEventListener("abort", onOuterAbort);
      throw rpcError("stream_error", `gateway stream for ${targetEndpoint} did not return an async iterable`);
    }

    const iterator = rawIterable[Symbol.asyncIterator]();
    let cleanedUp = false;
    const cleanup = async () => {
      if (cleanedUp) return;
      cleanedUp = true;
      if (!linkControl.signal.aborted) linkControl.abort();
      try {
        await iterator.return?.();
      } catch {}
      if (signal) signal.removeEventListener("abort", onOuterAbort);
    };

    const nextWithAbort = () => {
      if (!signal) return iterator.next();
      if (signal.aborted) return Promise.resolve({ value: undefined, done: true });
      return new Promise((resolve, reject) => {
        let settled = false;
        const onAbort = () => {
          if (settled) return;
          settled = true;
          resolve({ value: undefined, done: true });
        };
        signal.addEventListener("abort", onAbort, { once: true });
        let stepPromise;
        try {
          stepPromise = Promise.resolve(iterator.next());
        } catch (err) {
          settled = true;
          signal.removeEventListener("abort", onAbort);
          reject(err);
          return;
        }
        stepPromise.then(
          (res) => {
            if (settled) return;
            settled = true;
            signal.removeEventListener("abort", onAbort);
            resolve(res);
          },
          (err) => {
            if (settled) return;
            settled = true;
            signal.removeEventListener("abort", onAbort);
            reject(err);
          }
        );
      });
    };

    const wrapped = {
      [Symbol.asyncIterator]() {
        return wrapped;
      },
      async next() {
        if (cleanedUp || signal?.aborted) {
          await cleanup();
          return { value: undefined, done: true };
        }
        try {
          const step = await nextWithAbort();
          if (step.done || signal?.aborted) {
            await cleanup();
            return { value: undefined, done: true };
          }
          const frame = step.value;
          let value;
          if (frame && typeof frame === "object" && !Array.isArray(frame)) {
            if (frame.ok === true && Object.prototype.hasOwnProperty.call(frame, "value")) {
              value = hydrateRpcValue(frame.value, frame.attachments);
            } else if (frame.ok === false && Object.prototype.hasOwnProperty.call(frame, "error")) {
              throw rpcError(frame.error?.code || "stream_error", frame.error?.message || "stream error");
            } else {
              value = hydrateRpcValue(frame);
            }
          } else {
            value = hydrateRpcValue(frame);
          }
          attentionTracker?.observeStreamFrame?.(targetEndpoint, value);
          const outValue = targetEndpoint === "session/follow" ? slimSessionFollowFrame(value) : value;
          return { value: outValue, done: false };
        } catch (err) {
          await cleanup();
          throw err;
        }
      },
      async return() {
        await cleanup();
        return { value: undefined, done: true };
      },
      async throw(err) {
        await cleanup();
        throw err;
      }
    };

    return wrapped;
  }

  return {
    call,
    openStream,
    setServices,
    getOwnerPeer: ensureOwnerPeer,
    hasRpc: () => hasRpcDispatcher(getGateway()),
    hasStreams: () => hasStreamDispatcher(getGateway()),
    dispose() {
      try {
        ownerPeer?.dispose?.();
      } catch {}
      ownerPeer = null;
      injectedGateway = null;
      injectedConnection = null;
    }
  };
}
