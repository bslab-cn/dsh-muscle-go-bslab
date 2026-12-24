import crypto from "node:crypto";
import { listLanIpv4Addresses, startLanServer, createTokenStore } from "./lan-core.mjs";

export const name = "dsh-lan-direct";
export const inject = ["commands"];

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

export function createDispatchRpc(ctx, getPeer = null) {
  let fallbackPeer = null;
  const resolvePeer = () => {
    const external = typeof getPeer === "function" ? getPeer() : null;
    if (external && external.signal && external.signal.aborted === false) return external;
    if (!fallbackPeer || fallbackPeer.signal?.aborted) fallbackPeer = createOwnerPeer(ctx);
    return fallbackPeer;
  };
  return async function dispatchRpc(endpoint, args) {
    const gateway = getGateway(ctx);
    const signal = AbortSignal.timeout(25_000);
    if (gateway && typeof gateway.dispatchRpc === "function") {
      const peer = resolvePeer();
      const res = await gateway.dispatchRpc(endpoint, { args }, signal, peer);
      if (res && res.ok === true) return res.value;
      throw rpcError(res?.error?.code || "rpc_error", res?.error?.message || "gateway dispatchRpc failed");
    }
    if (gateway && typeof gateway.dispatch === "function") {
      const res = await gateway.dispatch(endpoint, { args }, signal);
      if (res && res.ok === true) return res.value;
      throw rpcError(res?.error?.code || "rpc_error", res?.error?.message || "gateway dispatch failed");
    }
    if (gateway && typeof gateway.invoke === "function") {
      const parsed = splitEndpoint(endpoint);
      if (!parsed) throw rpcError("bad_request", `invalid endpoint: ${endpoint}`);
      try {
        const peer = resolvePeer();
        return await gateway.invoke({ namespace: parsed.namespace, method: parsed.method, args, signal, peer });
      } catch (err) {
        throw rpcError(err?.code || "rpc_error", err?.message || "gateway invoke failed");
      }
    }
    if (endpoint === "commands/execute") {
      throw rpcError("gateway_unavailable", "typertGateway unavailable; fall back to cloud relay");
    }
    throw rpcError("gateway_unavailable", `typertGateway unavailable for endpoint ${endpoint}`);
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
