// DSH Desktop plugin entry for BSLab Muscle Link (MLNK v1).
import { createAttentionTracker } from "./attention-tracker.mjs";
import { createGatewayAdapter } from "./gateway-adapter.mjs";
import { buildHostdArgs, createHostdLauncher } from "./hostd-launcher.mjs";
import { createIpcClient, defaultHostdSocketPath } from "./ipc-client.mjs";
import { defaultPhoneSocketPath, startPhonePushServer } from "./phone-push-server.mjs";

export const name = "dsh-muscle-link-bslab";
export const inject = ["commands"];

function readOptionalService(ctx, serviceName) {
  try {
    if (typeof ctx?.get === "function") {
      const svc = ctx.get(serviceName);
      if (svc) return svc;
    }
  } catch {}
  try {
    return ctx?.[serviceName] ?? null;
  } catch {
    return null;
  }
}

function sendJson(res, status, body) {
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "X-Content-Type-Options": "nosniff",
    "Cache-Control": "no-store"
  });
  res.end(JSON.stringify(body));
}

function readJsonBody(req, maxBytes = 8192) {
  return new Promise((resolve, reject) => {
    const tooLarge = () => {
      const err = new Error("request body too large");
      err.code = "PAYLOAD_TOO_LARGE";
      err.status = 413;
      return err;
    };
    const invalidJson = (msg = "invalid json body") => {
      const err = new Error(msg);
      err.code = "INVALID_JSON";
      err.status = 400;
      return err;
    };

    const rawLength = Number(req?.headers?.["content-length"]);
    if (Number.isFinite(rawLength) && rawLength > maxBytes) {
      reject(tooLarge());
      return;
    }

    if (typeof req?.on !== "function") {
      if (typeof req?.body === "string") {
        if (Buffer.byteLength(req.body, "utf8") > maxBytes) {
          reject(tooLarge());
          return;
        }
        try {
          const parsed = JSON.parse(req.body || "{}");
          if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
            reject(invalidJson("json body must be an object"));
            return;
          }
          resolve(parsed);
        } catch {
          reject(invalidJson());
        }
        return;
      }
      if (req?.body && typeof req.body === "object" && !Array.isArray(req.body)) {
        const serialized = JSON.stringify(req.body);
        if (Buffer.byteLength(serialized, "utf8") > maxBytes) {
          reject(tooLarge());
          return;
        }
        resolve(req.body);
        return;
      }
      reject(invalidJson("missing request body"));
      return;
    }

    const chunks = [];
    let total = 0;
    let settled = false;
    req.on("data", (chunk) => {
      if (settled) return;
      const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
      total += buf.length;
      if (total > maxBytes) {
        settled = true;
        reject(tooLarge());
        return;
      }
      chunks.push(buf);
    });
    req.on("end", () => {
      if (settled) return;
      settled = true;
      const text = Buffer.concat(chunks).toString("utf8").trim();
      if (!text) {
        reject(invalidJson("empty request body"));
        return;
      }
      try {
        const parsed = JSON.parse(text);
        if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
          reject(invalidJson("json body must be an object"));
          return;
        }
        resolve(parsed);
      } catch {
        reject(invalidJson());
      }
    });
    req.on("error", (err) => {
      if (settled) return;
      settled = true;
      reject(err);
    });
  });
}

function isOwnerPeer(peer) {
  if (!peer || typeof peer !== "object") return false;
  if (peer.signal?.aborted) return false;
  if (peer.principal && typeof peer.principal === "object" && "kind" in peer.principal) {
    return peer.principal.kind === "owner";
  }
  return true;
}

export function checkDshConnectionRejection(connection, req) {
  if (!connection) return 401;
  if (typeof connection.requestRejection === "function") {
    try {
      return connection.requestRejection(req);
    } catch {
      return 503;
    }
  }
  if (typeof connection.admit === "function") {
    try {
      const admission = connection.admit(req);
      if (admission && "rejection" in admission) return admission.rejection;
      if (admission?.peer && !isOwnerPeer(admission.peer)) return 403;
      return undefined;
    } catch {
      return 503;
    }
  }
  return 401;
}

export function isAllowedOrigin(req) {
  const secFetchSite = String(req?.headers?.["sec-fetch-site"] || "").trim().toLowerCase();
  if (secFetchSite === "cross-site") return false;
  const origin = req?.headers?.origin;
  if (!origin) return true;
  if (origin === "null") return false;
  if (origin.startsWith("dsh-app://")) return true;
  try {
    const parsed = new URL(origin);
    if (parsed.protocol !== "http:" && parsed.protocol !== "https:") return false;
    const reqHost = String(req?.headers?.host || "").trim().toLowerCase();
    if (reqHost && parsed.host.toLowerCase() === reqHost) return true;
    return (
      parsed.hostname === "localhost" ||
      parsed.hostname === "127.0.0.1" ||
      parsed.hostname === "::1" ||
      parsed.hostname === "[::1]"
    );
  } catch {
    return false;
  }
}

export function guardDshRouteHandler(connection, handler) {
  return (req, res, peer) => {
    const hasPeer = Boolean(peer && typeof peer === "object");
    if (hasPeer && !peer.signal?.aborted) {
      if (!isOwnerPeer(peer)) {
        sendJson(res, 403, { ok: false, error: "forbidden" });
        return;
      }
    } else {
      const rejection = checkDshConnectionRejection(connection, req);
      if (rejection !== undefined) {
        sendJson(res, rejection, {
          ok: false,
          error: rejection === 401 ? "unauthorized" : rejection === 503 ? "service unavailable" : "forbidden"
        });
        return;
      }
    }
    if (!isAllowedOrigin(req)) {
      sendJson(res, 403, { ok: false, error: "forbidden cross-origin request" });
      return;
    }
    Promise.resolve()
      .then(() => handler(req, res, peer))
      .catch((err) => {
        if (!res.headersSent) {
          sendJson(res, 500, {
            ok: false,
            error: String(err?.message || err),
            code: String(err?.code || "INTERNAL_ERROR")
          });
        }
      });
  };
}

function getMountedServerMap() {
  if (!(globalThis.__DSH_MUSCLE_LINK_MOUNTED_MAP__ instanceof WeakMap)) {
    globalThis.__DSH_MUSCLE_LINK_MOUNTED_MAP__ = new WeakMap();
  }
  return globalThis.__DSH_MUSCLE_LINK_MOUNTED_MAP__;
}

function hasDshConnectionGate(connection) {
  return Boolean(
    connection &&
      (typeof connection.requestRejection === "function" ||
        typeof connection.admit === "function")
  );
}

export function mountMuscleLinkRoutes(scope, webServer, connection, runtime) {
  if (!webServer || typeof webServer.register !== "function") return false;
  if (!hasDshConnectionGate(connection)) return false;
  const mountedMap = getMountedServerMap();

  const existing = mountedMap.get(webServer);
  if (existing) {
    existing.connection = connection;
    existing.runtime = runtime;
    const ownerToken = {};
    existing.owners.add(ownerToken);
    if (typeof scope?.effect === "function") {
      scope.effect(() => () => {
        existing.owners.delete(ownerToken);
        if (existing.owners.size === 0 && mountedMap.get(webServer) === existing) {
          mountedMap.delete(webServer);
          for (const disposer of existing.disposers) {
            try {
              if (typeof disposer === "function") disposer();
              else disposer?.dispose?.();
            } catch {}
          }
        }
      });
    }
    return true;
  }

  const ownerToken = {};
  const entry = {
    connection,
    runtime,
    disposers: [],
    owners: new Set([ownerToken])
  };
  mountedMap.set(webServer, entry);

  const routes = [
    {
      kind: "exact",
      path: "/plugins/muscle-link/status",
      handler: (req, res, peer) =>
        guardDshRouteHandler(entry.connection, async (r, s) => {
          if ((r?.method || "GET").toUpperCase() !== "GET") {
            return sendJson(s, 405, { ok: false, error: "method not allowed" });
          }
          const payload = await entry.runtime.getStatusPayload();
          return sendJson(s, 200, payload);
        })(req, res, peer)
    },
    {
      kind: "exact",
      path: "/plugins/muscle-link/peers",
      handler: (req, res, peer) =>
        guardDshRouteHandler(entry.connection, async (r, s) => {
          if ((r?.method || "GET").toUpperCase() !== "GET") {
            return sendJson(s, 405, { ok: false, error: "method not allowed" });
          }
          try {
            const peers = await entry.runtime.ipcClient.listPeers();
            return sendJson(s, 200, { ok: true, peers });
          } catch (err) {
            const status = err?.code === "DSH_BRIDGE_OFFLINE" ? 503 : 500;
            return sendJson(s, status, {
              ok: false,
              peers: [],
              error: String(err?.message || err),
              code: String(err?.code || "IPC_ERROR")
            });
          }
        })(req, res, peer)
    },
    {
      kind: "exact",
      path: "/plugins/muscle-link/pair",
      handler: (req, res, peer) =>
        guardDshRouteHandler(entry.connection, async (r, s) => {
          if ((r?.method || "").toUpperCase() !== "POST") {
            return sendJson(s, 405, { ok: false, error: "method not allowed" });
          }
          try {
            const created = await entry.runtime.ipcClient.createPairing();
            return sendJson(s, 200, { ok: true, ...created });
          } catch (err) {
            const status = err?.code === "DSH_BRIDGE_OFFLINE" ? 503 : 500;
            return sendJson(s, status, {
              ok: false,
              error: String(err?.message || err),
              code: String(err?.code || "IPC_ERROR")
            });
          }
        })(req, res, peer)
    },
    {
      kind: "exact",
      path: "/plugins/muscle-link/revoke",
      handler: (req, res, peer) =>
        guardDshRouteHandler(entry.connection, async (r, s) => {
          if ((r?.method || "").toUpperCase() !== "POST") {
            return sendJson(s, 405, { ok: false, error: "method not allowed" });
          }
          let body;
          try {
            body = await readJsonBody(r, 8192);
          } catch (err) {
            const status = err?.status === 413 ? 413 : 400;
            return sendJson(s, status, {
              ok: false,
              error: String(err?.message || err),
              code: String(err?.code || "INVALID_JSON")
            });
          }
          const deviceId = typeof body?.deviceId === "string" ? body.deviceId.trim() : "";
          if (!deviceId) {
            return sendJson(s, 400, {
              ok: false,
              error: "deviceId is required",
              code: "INVALID_DEVICE_ID"
            });
          }
          try {
            const revoked = await entry.runtime.ipcClient.revokePeer(deviceId);
            return sendJson(s, 200, { ok: true, revoked: Boolean(revoked), deviceId });
          } catch (err) {
            const status = err?.code === "DSH_BRIDGE_OFFLINE" ? 503 : 500;
            return sendJson(s, status, {
              ok: false,
              error: String(err?.message || err),
              code: String(err?.code || "IPC_ERROR")
            });
          }
        })(req, res, peer)
    },
    {
      kind: "exact",
      path: "/plugins/muscle-link/audit",
      handler: (req, res, peer) =>
        guardDshRouteHandler(entry.connection, async (r, s) => {
          if ((r?.method || "GET").toUpperCase() !== "GET") {
            return sendJson(s, 405, { ok: false, error: "method not allowed" });
          }
          let limit = 20;
          try {
            const parsedUrl = new URL(r?.url || "/plugins/muscle-link/audit", "http://127.0.0.1");
            const rawLimit = parsedUrl.searchParams.get("limit");
            if (rawLimit !== null && rawLimit !== "") {
              const n = Number.parseInt(rawLimit, 10);
              if (Number.isFinite(n)) limit = Math.max(1, Math.min(100, n));
            }
          } catch {}
          try {
            const entries = await entry.runtime.ipcClient.getAuditRecent(limit);
            return sendJson(s, 200, { ok: true, entries: Array.isArray(entries) ? entries : [] });
          } catch (err) {
            const status = err?.code === "DSH_BRIDGE_OFFLINE" ? 503 : 500;
            return sendJson(s, status, {
              ok: false,
              entries: [],
              error: String(err?.message || err),
              code: String(err?.code || "IPC_ERROR")
            });
          }
        })(req, res, peer)
    },
    {
      kind: "exact",
      path: "/plugins/muscle-link/lockdown",
      handler: (req, res, peer) =>
        guardDshRouteHandler(entry.connection, async (r, s) => {
          if ((r?.method || "").toUpperCase() !== "POST") {
            return sendJson(s, 405, { ok: false, error: "method not allowed" });
          }
          let body;
          try {
            body = await readJsonBody(r, 4096);
          } catch (err) {
            const status = err?.status === 413 ? 413 : 400;
            return sendJson(s, status, {
              ok: false,
              error: String(err?.message || err),
              code: String(err?.code || "INVALID_JSON")
            });
          }
          if (typeof body?.enabled !== "boolean") {
            return sendJson(s, 400, {
              ok: false,
              error: "enabled must be a boolean",
              code: "INVALID_LOCKDOWN_FLAG"
            });
          }
          const reason = typeof body?.reason === "string" ? body.reason : "";
          try {
            const result = await entry.runtime.ipcClient.setLockdown(body.enabled, reason);
            return sendJson(s, 200, {
              ok: true,
              lockdown: result?.lockdown === true,
              reason: result?.reason ?? null
            });
          } catch (err) {
            const status = err?.code === "DSH_BRIDGE_OFFLINE" ? 503 : 500;
            return sendJson(s, status, {
              ok: false,
              error: String(err?.message || err),
              code: String(err?.code || "IPC_ERROR")
            });
          }
        })(req, res, peer)
    }
  ];

  const registerAll = () => {
    const registered = [];
    try {
      for (const route of routes) {
        registered.push(webServer.register(route));
      }
      entry.disposers = registered;
    } catch (err) {
      for (const disposer of registered) {
        try {
          if (typeof disposer === "function") disposer();
          else disposer?.dispose?.();
        } catch {}
      }
      if (mountedMap.get(webServer) === entry) {
        mountedMap.delete(webServer);
      }
      throw err;
    }
    return () => {
      entry.owners.delete(ownerToken);
      if (entry.owners.size === 0 && mountedMap.get(webServer) === entry) {
        mountedMap.delete(webServer);
        for (const disposer of entry.disposers) {
          try {
            if (typeof disposer === "function") disposer();
            else disposer?.dispose?.();
          } catch {}
        }
      }
    };
  };

  if (typeof scope?.effect === "function") {
    scope.effect(registerAll);
  } else {
    registerAll();
  }
  return true;
}

export function createMuscleLinkRuntime(ctx, config = {}) {
  const hostdSocketPath = config.hostdSocketPath || defaultHostdSocketPath();
  const phoneSocketPath = config.phoneSocketPath || defaultPhoneSocketPath();
  const enablePhoneServer = config.enablePhoneServer !== false;
  const autoStartHostd =
    config.autoStartHostd === true ||
    (typeof config.hostdBinaryPath === "string" && config.hostdBinaryPath.trim().length > 0);

  const attentionTracker = createAttentionTracker();
  const gatewayAdapter = createGatewayAdapter(ctx, {
    attentionTracker,
    pinnedWorkspacesFile: config.pinnedWorkspacesFile
  });
  const ipcClient = createIpcClient({
    socketPath: hostdSocketPath,
    gatewayAdapter,
    getAttentionSnapshot: () => attentionTracker.getSnapshot()
  });

  let hostdLauncher = null;
  if (autoStartHostd) {
    hostdLauncher = createHostdLauncher({
      socketPath: hostdSocketPath,
      binaryPath: config.hostdBinaryPath || null,
      args: buildHostdArgs(config),
      stopOnDispose: config.hostdStopOnDispose !== false,
      onReady: () => ipcClient.reconnectNow(),
      onError: (err) => {
        console.error("[dsh-muscle-link-bslab] managed dsh-hostd error:", err?.message || err);
      }
    });
    void hostdLauncher.start();
  }

  const unsubscribeAttention = attentionTracker.onChange((snap) => {
    ipcClient.syncAttention(snap.digest, snap.items);
  });

  let watcherStarted = false;
  if (config.enableAttentionWatcher !== false) {
    watcherStarted = true;
    attentionTracker.startWatching(gatewayAdapter);
  }

  let phoneServer = null;
  let phoneServerPromise = null;
  let disposed = false;
  const disposeController = new AbortController();

  if (enablePhoneServer) {
    phoneServerPromise = startPhonePushServer({
      ipcClient,
      socketPath: phoneSocketPath
    })
      .then((srv) => {
        if (disposed) {
          void srv.close();
          return null;
        }
        phoneServer = srv;
        return srv;
      })
      .catch((err) => {
        console.error("[dsh-muscle-link-bslab] phone push socket failed:", err?.message || err);
        return null;
      });
  }

  async function getStatusPayload() {
    const ipcConnected = ipcClient.isConnected();
    let liveStatus = null;
    if (ipcConnected && typeof ipcClient.getHostdStatus === "function") {
      try {
        liveStatus = await ipcClient.getHostdStatus(2000);
      } catch {}
    }
    const baseHost = ipcClient.getHostInfo();
    const host = liveStatus
      ? {
          deviceId: liveStatus.deviceId ?? baseHost?.deviceId ?? null,
          fingerprint: liveStatus.fingerprint ?? baseHost?.fingerprint ?? null,
          protocol: liveStatus.protocol ?? baseHost?.protocol ?? "mlnk-v1",
          connectedSessions: Number.isFinite(liveStatus.connectedSessions)
            ? Number(liveStatus.connectedSessions)
            : ipcClient.getConnectedSessions(),
          uptimeMs: Number.isFinite(liveStatus.uptimeMs) ? Number(liveStatus.uptimeMs) : null
        }
      : baseHost;
    const relays = Array.isArray(liveStatus?.relays)
      ? liveStatus.relays
      : Array.isArray(baseHost?.relays)
        ? baseHost.relays
        : [];
    const directIpv4 = liveStatus?.directIpv4 ?? baseHost?.directIpv4 ?? null;
    const directIpv6 = liveStatus?.directIpv6 ?? baseHost?.directIpv6 ?? null;
    const directEndpoints = Array.isArray(liveStatus?.directEndpoints) ? liveStatus.directEndpoints : [];
    const connectedSessions = Number.isFinite(liveStatus?.connectedSessions)
      ? Number(liveStatus.connectedSessions)
      : ipcClient.getConnectedSessions();
    const activeSessions = Array.isArray(liveStatus?.activeSessions)
      ? liveStatus.activeSessions.map((item) => ({
          clientDeviceId: item?.clientDeviceId ?? "",
          clientName: item?.clientName ?? null,
          route: item?.route ?? "",
          remoteAddr: item?.remoteAddr ?? null,
          connectedAt: Number.isFinite(item?.connectedAt) ? Number(item.connectedAt) : null,
          deflateEnabled: Boolean(item?.deflateEnabled),
          txWireBytes: Number.isFinite(item?.txWireBytes) ? Number(item.txWireBytes) : 0,
          rxWireBytes: Number.isFinite(item?.rxWireBytes) ? Number(item.rxWireBytes) : 0
        }))
      : [];

    const lockdown =
      typeof liveStatus?.lockdown === "boolean"
        ? liveStatus.lockdown
        : typeof baseHost?.lockdown === "boolean"
          ? baseHost.lockdown
          : false;
    const directScope =
      typeof liveStatus?.directScope === "string" && liveStatus.directScope
        ? liveStatus.directScope
        : typeof baseHost?.directScope === "string" && baseHost.directScope
          ? baseHost.directScope
          : "lan-only";
    const quicPunchEnabled =
      typeof liveStatus?.quicPunchEnabled === "boolean"
        ? liveStatus.quicPunchEnabled
        : typeof baseHost?.quicPunchEnabled === "boolean"
          ? baseHost.quicPunchEnabled
          : true;

    return {
      ok: true,
      ipcConnected,
      host,
      relays,
      directIpv4,
      directIpv6,
      directEndpoints,
      lockdown,
      directScope,
      quicPunchEnabled,
      connectedSessions,
      activeSessions,
      activeStreams: ipcClient.getActiveStreamCount(),
      attention: attentionTracker.getSnapshot().digest,
      phoneBridge: phoneServer ? phoneServer.getStatus() : null,
      hostdLauncher: hostdLauncher ? hostdLauncher.getState() : null
    };
  }

  async function handleMuscleLinkCommand(invocation) {
    const raw = String(invocation?.rawInput ?? invocation?.input ?? "").trim();
    const parts = raw ? raw.split(/\s+/) : [];
    const sub = (parts[0] || "status").toLowerCase();
    try {
      if (sub === "pair") {
        const res = await ipcClient.createPairing();
        return { kind: "success", text: JSON.stringify({ ok: true, ...res }) };
      }
      if (sub === "status") {
        const payload = await getStatusPayload();
        return {
          kind: "success",
          text: JSON.stringify({
            ...payload,
            connected: payload.ipcConnected
          })
        };
      }
      if (sub === "peers") {
        const peers = await ipcClient.listPeers();
        return { kind: "success", text: JSON.stringify({ ok: true, peers }) };
      }
      if (sub === "revoke") {
        const deviceId = parts[1] || "";
        if (!deviceId) {
          return { kind: "error", text: JSON.stringify({ ok: false, error: "usage: /muscle-link revoke <deviceId>" }) };
        }
        const ok = await ipcClient.revokePeer(deviceId);
        return { kind: "success", text: JSON.stringify({ ok, deviceId }) };
      }
      return { kind: "error", text: JSON.stringify({ ok: false, error: `unknown subcommand: ${sub}` }) };
    } catch (err) {
      return { kind: "error", text: JSON.stringify({ ok: false, error: String(err?.message || err), code: err?.code || "error" }) };
    }
  }

  async function handleLegacyPhoneBridgeCommand(invocation) {
    const raw = String(invocation?.rawInput ?? invocation?.input ?? "").trim();
    let payload = { action: "status" };
    if (raw) {
      try {
        payload = JSON.parse(raw);
      } catch {
        return { kind: "error", text: JSON.stringify({ ok: false, error: "invalid json payload" }) };
      }
    }
    if (payload.action === "status") {
      const status = phoneServer ? phoneServer.getStatus() : { ok: true, online: ipcClient.isConnected(), transport: "mlnk-push" };
      return { kind: "success", text: JSON.stringify(status) };
    }
    if (payload.action === "emergency_stop") {
      if (phoneServer?.triggerEmergencyStop) {
        phoneServer.triggerEmergencyStop(payload.reason || "emergency stop from /phone-bridge");
      } else {
        void ipcClient.sendPhoneCommand(
          { type: "emergency_stop", payload: { reason: payload.reason || "emergency stop from /phone-bridge" } },
          2000
        ).catch(() => {});
      }
      return { kind: "success", text: JSON.stringify({ ok: true, emergencyStopped: true, transport: "mlnk-push" }) };
    }
    if (payload.action === "poll") {
      // Transitional no-op: MLNK pushes commands directly over PhonePush (0x0C).
      // Honor requested long-poll timeout (capped to 15s) instead of returning in 1ms,
      // preventing legacy mobile pollers from spinning at 2 req/s and flooding session logs.
      const rawTimeout = Number(payload.timeoutMs);
      const waitMs = Number.isFinite(rawTimeout)
        ? Math.max(0, Math.min(15_000, Math.round(rawTimeout)))
        : 8_000;
      if (waitMs > 0 && !disposed) {
        const invSignal = invocation?.signal;
        if (!invSignal?.aborted && !disposeController.signal.aborted) {
          await new Promise((resolve) => {
            let settled = false;
            const done = () => {
              if (settled) return;
              settled = true;
              clearTimeout(timer);
              disposeController.signal.removeEventListener("abort", done);
              invSignal?.removeEventListener?.("abort", done);
              resolve();
            };
            const timer = setTimeout(done, waitMs);
            timer.unref?.();
            disposeController.signal.addEventListener("abort", done, { once: true });
            invSignal?.addEventListener?.("abort", done, { once: true });
          });
        }
      }
      return { kind: "success", text: JSON.stringify({ ok: true, command: null, transport: "mlnk-push" }) };
    }
    return {
      kind: "success",
      text: JSON.stringify({ ok: true, transport: "mlnk-push", note: "legacy poll superseded by PhonePush" })
    };
  }

  return {
    attentionTracker,
    gatewayAdapter,
    ipcClient,
    getStatusPayload,
    ensureAttentionWatching() {
      if (disposed || config.enableAttentionWatcher === false) return false;
      if (!watcherStarted) {
        watcherStarted = true;
        return attentionTracker.startWatching(gatewayAdapter);
      }
      return gatewayAdapter.hasStreams();
    },
    getPhoneServer: () => phoneServer,
    waitPhoneServer: () => phoneServerPromise ?? Promise.resolve(null),
    getHostdLauncher: () => hostdLauncher,
    handleMuscleLinkCommand,
    handleLegacyPhoneBridgeCommand,
    async dispose() {
      if (disposed) return;
      disposed = true;
      if (!disposeController.signal.aborted) {
        disposeController.abort(new Error("muscle-link runtime disposed"));
      }
      unsubscribeAttention();
      attentionTracker.dispose();
      ipcClient.close();
      gatewayAdapter.dispose();
      const srv = phoneServer || (phoneServerPromise ? await phoneServerPromise : null);
      if (srv) await srv.close();
      phoneServer = null;
      if (hostdLauncher) {
        await hostdLauncher.stop();
      }
    }
  };
}

export function apply(ctx, entryConfig = {}) {
  const runtime = createMuscleLinkRuntime(ctx, entryConfig);
  const commandsSvc = readOptionalService(ctx, "commands");
  const disposers = [];
  let disposed = false;

  ctx.effect?.(() => () => {
    disposed = true;
    for (const d of disposers) {
      try {
        d();
      } catch {}
    }
    return runtime.dispose();
  });

  if (commandsSvc && typeof commandsSvc.register === "function") {
    const register = (spec) => {
      const d = commandsSvc.register(spec);
      if (typeof d === "function") disposers.push(d);
      else if (typeof d?.dispose === "function") disposers.push(() => d.dispose());
    };
    register({
      name: "muscle-link",
      description: "BSLab Muscle Link (MLNK v1)：配对、状态、授权设备管理",
      input: { hint: "[pair|status|peers|revoke <deviceId>]" },
      handler: runtime.handleMuscleLinkCommand
    });
    if (entryConfig.registerLegacyPhoneBridge !== false) {
      try {
        register({
          name: "phone-bridge",
          description: "DSH Go 手机远程操作桥接兼容指令（过渡期）",
          input: { hint: "<json>" },
          recordInput: false,
          handler: runtime.handleLegacyPhoneBridgeCommand
        });
      } catch (err) {
        console.warn("[dsh-muscle-link-bslab] skipping legacy /phone-bridge registration:", err?.message || err);
      }
    }
  }

  const bindGateway = (gw) => {
    if (disposed || !gw) return;
    const hadStreams = runtime.gatewayAdapter.hasStreams();
    runtime.gatewayAdapter.setServices({ typertGateway: gw });
    if (!hadStreams && entryConfig.enableAttentionWatcher !== false) {
      runtime.attentionTracker.startWatching(runtime.gatewayAdapter);
    }
  };

  const bindConnection = (conn) => {
    if (disposed || !conn) return;
    runtime.gatewayAdapter.setServices({ connection: conn });
  };

  const tryMountRoutes = (scope) => {
    if (disposed) return false;
    const ws = readOptionalService(scope, "webServer") ?? readOptionalService(ctx, "webServer");
    const conn = readOptionalService(scope, "connection") ?? readOptionalService(ctx, "connection");
    if (ws && conn) {
      bindConnection(conn);
      return mountMuscleLinkRoutes(scope, ws, conn, runtime);
    }
    return false;
  };

  const initialGw = readOptionalService(ctx, "typertGateway");
  if (initialGw) bindGateway(initialGw);
  const initialConn = readOptionalService(ctx, "connection");
  if (initialConn) bindConnection(initialConn);
  tryMountRoutes(ctx);

  if (typeof ctx?.inject === "function") {
    ctx.inject(["typertGateway"], (sub) => {
      bindGateway(readOptionalService(sub, "typertGateway"));
    });
    ctx.inject(["connection"], (sub) => {
      bindConnection(readOptionalService(sub, "connection"));
      tryMountRoutes(sub);
    });
    ctx.inject(["webServer", "connection"], (sub) => {
      tryMountRoutes(sub);
    });
  }
}

export default { name, inject, apply };
