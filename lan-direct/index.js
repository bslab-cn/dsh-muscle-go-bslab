import crypto from "node:crypto";
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { listLanIpv4Addresses, startLanServer, createTokenStore } from "./lan-core.mjs";

export const name = "dsh-lan-direct";
export const inject = ["commands"];

const MAX_DIR_ENTRIES = 500;
const MESSAGE_FILE_PREFIX = ".dsh-remote-message-file/";
const UNSAFE_KEYS = new Set(["__proto__", "constructor", "prototype"]);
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

async function readPinnedWorkspacesFile(filePath) {
  try {
    const raw = await fs.readFile(filePath, "utf8");
    const parsed = JSON.parse(raw);
    return normalizePinLists(parsed?.pinnedIds, parsed?.archivedIds);
  } catch {
    return { pinnedIds: [], archivedIds: [] };
  }
}

async function writePinnedWorkspacesFile(filePath, pinnedIds, archivedIds) {
  const dir = path.dirname(filePath);
  await fs.mkdir(dir, { recursive: true });
  const tmpPath = path.join(dir, `.${path.basename(filePath)}.${process.pid}.${crypto.randomBytes(6).toString("hex")}.tmp`);
  const payload = JSON.stringify(
    {
      version: 2,
      pinnedIds,
      archivedIds,
      updatedAt: new Date().toISOString()
    },
    null,
    2
  );
  try {
    await fs.writeFile(tmpPath, payload, "utf8");
    await fs.rename(tmpPath, filePath);
  } catch (err) {
    await fs.unlink(tmpPath).catch(() => {});
    throw err;
  }
}

function computeNextPinLists(pinnedIds, archivedIds, targetId, action) {
  const isPinned = pinnedIds.includes(targetId);
  const isArchived = archivedIds.includes(targetId);
  const effectiveAction =
    action === "toggle"
      ? isPinned
        ? "unpin"
        : "pin"
      : action === "toggle-archive"
        ? isArchived
          ? "unarchive"
          : "archive"
        : action;
  if (effectiveAction === "pin" || effectiveAction === "move-top") {
    return {
      pinnedIds: [targetId, ...pinnedIds.filter((id) => id !== targetId)],
      archivedIds: archivedIds.filter((id) => id !== targetId)
    };
  }
  if (effectiveAction === "archive" || effectiveAction === "move-bottom") {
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

function getGateway(ctx) {
  try {
    return ctx.get?.("typertGateway") ?? null;
  } catch {
    return null;
  }
}

function createOwnerPeer(ctx) {
  try {
    const conn = ctx.get?.("connection");
    if (conn && typeof conn.createPeer === "function") {
      const p = conn.createPeer({ principal: { kind: "owner" }, interactions: "answer" });
      if (p && p.signal && p.signal.aborted === false) return p;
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

function hasGatewayDispatcher(gateway) {
  return Boolean(
    gateway &&
      (typeof gateway.dispatchRpc === "function" ||
        typeof gateway.dispatch === "function" ||
        typeof gateway.invoke === "function")
  );
}

function rpcError(code, message) {
  return Object.assign(new Error(message), { code });
}

function splitEndpoint(endpoint) {
  const parts = String(endpoint || "").split("/");
  if (parts.length !== 2 || !parts[0] || !parts[1]) return null;
  return { namespace: parts[0], method: parts[1] };
}

function needsDirectoryFallback(code, message) {
  const c = String(code || "").toLowerCase();
  const m = String(message || "").toLowerCase();
  return (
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
  let target;
  if (rawPath === undefined || rawPath === null || rawPath.trim() === "") {
    target = home;
  } else {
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
    /[/\\\0]/u.test(folderName) ||
    (process.platform === "win32" &&
      (/[<>:"|?*\x00-\x1f]|[. ]$/u.test(folderName) ||
        /^(con|prn|aux|nul|com[1-9¹²³]|lpt[1-9¹²³])(?:\.|$)/iu.test(folderName)))
  ) {
    throw rpcError("INVALID_MESSAGE", "Invalid parent path or folder name.");
  }
  try {
    const resolvedParent = await fs.realpath(parent);
    const target = path.join(resolvedParent, folderName);
    await fs.mkdir(target);
    return target;
  } catch (err) {
    if (err?.code === "EEXIST") {
      throw rpcError("directory-picker/exists", "The name is already in use.");
    }
    throw rpcError("directory-picker/create-failed", err?.message || "Could not create the folder.");
  }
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
        if (cursor === null || typeof cursor !== "object") {
          cursor = null;
          break;
        }
        cursor = cursor[att.path[i]];
      }
      if (cursor !== null && typeof cursor === "object") {
        cursor[att.path[att.path.length - 1]] = Buffer.from(att.bytes).toString("base64");
      }
    }
    return root;
  }
  if (root !== null && typeof root === "object" && !Array.isArray(root) && root.data instanceof Uint8Array) {
    return { ...root, data: Buffer.from(root.data).toString("base64") };
  }
  return root;
}

function requiresPrimaryRemotePeer(endpoint, args) {
  if (endpoint === "$events/result") return true;
  if (args && typeof args === "object" && typeof args.path === "string" && args.path.startsWith(MESSAGE_FILE_PREFIX)) {
    return true;
  }
  return false;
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

export function createDispatchRpc(
  ctx,
  getPeer = null,
  {
    timeoutMsFor = endpointTimeoutMs,
    pinnedWorkspacesFile = path.join(os.homedir(), ".dsh", "storages", "pinned-workspaces.json")
  } = {}
) {
  let fallbackPeer = null;
  let pinFileQueue = Promise.resolve();
  const withPinFileLock = (fn) => {
    const run = pinFileQueue.then(fn, fn);
    pinFileQueue = run.catch(() => {});
    return run;
  };
  const resolvePeer = () => {
    const external = typeof getPeer === "function" ? getPeer() : null;
    if (external && external.signal && external.signal.aborted === false) return external;
    if (!fallbackPeer || fallbackPeer.signal?.aborted) fallbackPeer = createOwnerPeer(ctx);
    return fallbackPeer;
  };
  async function invokeGateway(gateway, endpoint, args, signal) {
    if (gateway && typeof gateway.dispatchRpc === "function") {
      const peer = resolvePeer();
      const res = await gateway.dispatchRpc(endpoint, { args }, signal, peer);
      if (res && res.ok === true) return hydrateRpcValue(res.value, res.attachments);
      throw rpcError(res?.error?.code || "rpc_error", res?.error?.message || "gateway dispatchRpc failed");
    }
    if (gateway && typeof gateway.dispatch === "function") {
      const res = await gateway.dispatch(endpoint, { args }, signal);
      if (res && res.ok === true) return hydrateRpcValue(res.value, res.attachments);
      throw rpcError(res?.error?.code || "rpc_error", res?.error?.message || "gateway dispatch failed");
    }
    if (gateway && typeof gateway.invoke === "function") {
      const parsed = splitEndpoint(endpoint);
      if (!parsed) throw rpcError("bad_request", `invalid endpoint: ${endpoint}`);
      try {
        const peer = resolvePeer();
        const value = await gateway.invoke({ namespace: parsed.namespace, method: parsed.method, args, signal, peer });
        return hydrateRpcValue(value);
      } catch (err) {
        if (signal?.aborted || err?.name === "TimeoutError" || err?.name === "AbortError") {
          throw rpcError("TIMEOUT", err?.message || "lan rpc timed out");
        }
        throw rpcError(err?.code || "rpc_error", err?.message || "gateway invoke failed");
      }
    }
    if (endpoint === "commands/execute") {
      throw rpcError("gateway_unavailable", "typertGateway unavailable; fall back to cloud relay");
    }
    throw rpcError("gateway_unavailable", `typertGateway unavailable for endpoint ${endpoint}`);
  }
  return async function dispatchRpc(endpoint, args) {
    if (endpoint === "workspacePins/state") {
      const gateway = getGateway(ctx);
      const signal = AbortSignal.timeout(timeoutMsFor(endpoint));
      return withPinFileLock(async () => {
        const current = await readPinnedWorkspacesFile(pinnedWorkspacesFile);
        let validIds = null;
        if (hasGatewayDispatcher(gateway)) {
          try {
            const listRes = await invokeGateway(gateway, "workspace/list", {}, signal);
            validIds = extractWorkspaceIds(listRes);
          } catch {}
        }
        const { pinnedIds, archivedIds } = normalizePinLists(current.pinnedIds, current.archivedIds, validIds);
        return { ok: true, pinnedIds, archivedIds };
      });
    }
    if (endpoint === "workspacePins/act") {
      const payload = args?.request && typeof args.request === "object" ? args.request : args;
      const action = typeof payload?.action === "string" ? payload.action.trim() : "";
      const targetId = typeof payload?.workspaceId === "string" ? payload.workspaceId.trim() : "";
      if (!targetId || !VALID_PIN_ACTIONS.has(action)) {
        throw rpcError("INVALID_MESSAGE", "Invalid workspace pin action or workspaceId.");
      }
      return withPinFileLock(async () => {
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
    if (requiresPrimaryRemotePeer(endpoint, args)) {
      throw rpcError("gateway_unavailable", `${endpoint} requires primary remote peer; fall back to cloud relay`);
    }
    const gateway = getGateway(ctx);
    const signal = AbortSignal.timeout(timeoutMsFor(endpoint));
    try {
      const value = await invokeGateway(gateway, endpoint, args, signal);
      if (endpoint === "directoryPicker/list" && value && typeof value === "object" && !Array.isArray(value)) {
        return { ...value, canCreateDirectory: true };
      }
      return value;
    } catch (err) {
      if (signal.aborted || err?.name === "TimeoutError" || err?.name === "AbortError") {
        throw rpcError("TIMEOUT", err?.message || "lan rpc timed out");
      }
      if (endpoint === "directoryPicker/list" && needsDirectoryFallback(err?.code, err?.message)) {
        return listHostDirectory(args?.path, signal);
      }
      if (endpoint === "directoryPicker/createDirectory" && needsDirectoryFallback(err?.code, err?.message)) {
        return createHostChildDirectory(args?.path, args?.name);
      }
      throw err;
    }
  };
}

export function createCommandHandler({ tokenStore, getHandle, rpcReady }) {
  const lanUrls = () => {
    const h = getHandle();
    return h ? listLanIpv4Addresses().map((ip) => `http://${ip}:${h.port}`) : [];
  };
  return async function handler(invocation) {
    const raw = String(invocation?.rawInput ?? invocation?.input ?? "").trim().toLowerCase();
    const sub = raw.split(/\s+/)[0] || "ticket";
    const h = getHandle();
    if (!h) return { kind: "error", text: JSON.stringify({ ok: false, error: "lan server not running" }) };
    if (sub === "ticket") {
      const { token, expiresAtMs } = tokenStore.issueTicket();
      return { kind: "success", text: JSON.stringify({ ok: true, lanUrls: lanUrls(), token, expiresAtMs, rpcReady: rpcReady() }) };
    }
    if (sub === "status") {
      return {
        kind: "success",
        text: JSON.stringify({ ok: true, port: h.port, lanUrls: lanUrls(), rpcReady: rpcReady(), hitCount: h.hitCount, lastHitAtMs: h.lastHitAtMs })
      };
    }
    return { kind: "error", text: JSON.stringify({ ok: false, error: `unknown subcommand: ${sub}` }) };
  };
}

export function apply(ctx, _entryConfig = {}) {
  const tokenStore = createTokenStore();
  let ownerPeer = createOwnerPeer(ctx);
  const dispatchRpc = createDispatchRpc(ctx, () => ownerPeer);
  let handle = null;
  let disposed = false;
  startLanServer({ dispatchRpc, tokenStore })
    .then((h) => {
      if (disposed) h.close();
      else handle = h;
    })
    .catch((err) => console.error("[lan-direct] server failed:", err?.message || err));

  let commandsSvc = null;
  try {
    commandsSvc = ctx.commands ?? ctx.get?.("commands") ?? null;
  } catch {}
  const disposers = [];
  if (commandsSvc && typeof commandsSvc.register === "function") {
    const d = commandsSvc.register({
      name: "lan-direct",
      description: "局域网直连旁路：签发临时令牌 / 查看状态",
      input: { hint: "[ticket|status]" },
      handler: createCommandHandler({
        tokenStore,
        getHandle: () => handle,
        rpcReady: () => hasGatewayDispatcher(getGateway(ctx))
      })
    });
    if (typeof d === "function") disposers.push(d);
    else if (typeof d?.dispose === "function") disposers.push(() => d.dispose());
  }

  ctx.effect?.(() => () => {
    disposed = true;
    for (const d of disposers) {
      try {
        d();
      } catch {}
    }
    if (handle) handle.close();
    handle = null;
    try {
      ownerPeer?.dispose?.();
    } catch {}
    ownerPeer = null;
  });
}

export default { name, inject, apply };
