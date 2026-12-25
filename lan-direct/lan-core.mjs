import crypto from "node:crypto";
import http from "node:http";
import os from "node:os";

export const DEFAULT_PORT = 48791;
export const DEFAULT_TTL_MS = 30 * 60 * 1000;
export const MAX_TOKENS = 8;
export const MAX_BODY_BYTES = 16 * 1024 * 1024;

function parseIpv4(ip) {
  const m = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(ip);
  if (!m) return null;
  const parts = m.slice(1).map(Number);
  return parts.every((n) => n >= 0 && n <= 255) ? parts : null;
}

function isPrivateV4(p) {
  const [a, b] = p;
  return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168);
}

function interfacePriority(ifName, parts) {
  const n = String(ifName || "").toLowerCase();
  const isVirtual = /^(bridge|docker|veth|br-|virbr|vmnet|vboxnet|utun|tun|tap|awdl|llw|anpi|ap|lo)/.test(n);
  const isPhysicalLan = /^(en\d+|eth\d+|wlan\d+|wl\w+|wi-?fi)$/.test(n);
  const subnetRank = parts[0] === 192 && parts[1] === 168 ? 0 : parts[0] === 10 ? 1 : 2;
  const ifaceRank = isPhysicalLan ? 0 : isVirtual ? 2 : 1;
  return ifaceRank * 10 + subnetRank;
}

export function listLanIpv4Addresses(nets = os.networkInterfaces() || {}) {
  const candidates = [];
  const seen = new Set();
  for (const [ifName, list] of Object.entries(nets)) {
    for (const ni of list || []) {
      const fam = typeof ni.family === "string" ? ni.family : ni.family === 4 ? "IPv4" : "";
      if (fam !== "IPv4" || ni.internal) continue;
      const p = parseIpv4(ni.address);
      if (p && isPrivateV4(p) && !seen.has(ni.address)) {
        seen.add(ni.address);
        candidates.push({ address: ni.address, priority: interfacePriority(ifName, p) });
      }
    }
  }
  candidates.sort((a, b) => a.priority - b.priority);
  return candidates.map((c) => c.address);
}

export function isPrivateOrLoopbackIp(ip) {
  if (typeof ip !== "string") return false;
  let s = ip.trim().toLowerCase();
  const zone = s.indexOf("%");
  if (zone >= 0) s = s.slice(0, zone);
  const mapped = /^::ffff:(\d{1,3}(?:\.\d{1,3}){3})$/.exec(s);
  if (mapped) s = mapped[1];
  const p = parseIpv4(s);
  if (p) return p[0] === 127 || isPrivateV4(p);
  return s === "::1";
}

export function createTokenStore({ now = () => Date.now() } = {}) {
  let tickets = [];
  const prune = () => {
    const t = now();
    tickets = tickets.filter((x) => x.expiresAtMs > t);
  };
  function issueTicket(ttlMs = DEFAULT_TTL_MS) {
    prune();
    const token = crypto.randomBytes(32).toString("hex");
    const expiresAtMs = now() + ttlMs;
    tickets.push({ token, expiresAtMs });
    if (tickets.length > MAX_TOKENS) tickets = tickets.slice(-MAX_TOKENS);
    return { token, expiresAtMs };
  }
  function verifyToken(authHeader) {
    if (typeof authHeader !== "string") return false;
    const m = /^Bearer\s+(\S+)$/i.exec(authHeader.trim());
    if (!m) return false;
    prune();
    const given = Buffer.from(m[1]);
    let ok = false;
    for (const t of tickets) {
      const exp = Buffer.from(t.token);
      if (exp.length === given.length && crypto.timingSafeEqual(exp, given)) ok = true;
    }
    return ok;
  }
  return { issueTicket, verifyToken };
}

const defaultStore = createTokenStore();
export const issueTicket = (ttlMs) => defaultStore.issueTicket(ttlMs);
export const verifyToken = (h) => defaultStore.verifyToken(h);
export const defaultTokenStore = defaultStore;

export function safeJsonStringify(value) {
  const raw = JSON.stringify(value);
  if (typeof raw !== "string") return raw;
  if (!raw.includes("\\ud") && !raw.includes("\\uD")) return raw;
  return JSON.stringify(value, (_, v) =>
    typeof v === "string" && typeof v.toWellFormed === "function" ? v.toWellFormed() : v
  );
}

function send(res, status, body) {
  const data = safeJsonStringify(body);
  res.writeHead(status, {
    "content-type": "application/json; charset=utf-8",
    "content-length": Buffer.byteLength(data),
    "cache-control": "no-store"
  });
  res.end(data);
}

function readBody(req, limit) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on("data", (c) => {
      size += c.length;
      if (size > limit) {
        reject(Object.assign(new Error("body too large"), { code: "body_too_large" }));
        req.destroy();
        return;
      }
      chunks.push(c);
    });
    req.on("end", () => resolve(Buffer.concat(chunks).toString("utf8")));
    req.on("error", reject);
  });
}

export async function startLanServer({
  port = DEFAULT_PORT,
  host = "0.0.0.0",
  dispatchRpc,
  tokenStore = defaultStore
} = {}) {
  const stats = { hitCount: 0, lastHitAtMs: 0 };
  const sockets = new Set();

  const server = http.createServer(async (req, res) => {
    try {
      if (!isPrivateOrLoopbackIp(req.socket.remoteAddress)) {
        return send(res, 403, { ok: false, error: { code: "forbidden", message: "non-private source ip" } });
      }
      const url = new URL(req.url || "/", "http://localhost");
      const isHealth = req.method === "GET" && url.pathname === "/health";
      const isRpc = req.method === "POST" && url.pathname === "/rpc";
      if (!isHealth && !isRpc) {
        return send(res, 404, { ok: false, error: { code: "not_found", message: "not found" } });
      }
      if (!tokenStore.verifyToken(req.headers.authorization)) {
        return send(res, 401, { ok: false, error: { code: "unauthorized", message: "invalid or expired token" } });
      }
      stats.hitCount += 1;
      stats.lastHitAtMs = Date.now();
      if (isHealth) {
        return send(res, 200, { ok: true, lan: true, rpcReady: typeof dispatchRpc === "function" });
      }
      let payload;
      try {
        const raw = await readBody(req, MAX_BODY_BYTES);
        payload = raw ? JSON.parse(raw) : {};
      } catch (err) {
        const tooBig = err?.code === "body_too_large";
        return send(res, tooBig ? 413 : 400, {
          ok: false,
          error: { code: tooBig ? "body_too_large" : "bad_request", message: String(err?.message || err) }
        });
      }
      const endpoint = payload?.endpoint;
      if (typeof endpoint !== "string" || !endpoint) {
        return send(res, 400, { ok: false, error: { code: "bad_request", message: "endpoint required" } });
      }
      if (typeof dispatchRpc !== "function") {
        return send(res, 200, { ok: false, error: { code: "rpc_unavailable", message: "rpc dispatcher not ready" } });
      }
      try {
        const value = await dispatchRpc(endpoint, payload.args ?? {});
        return send(res, 200, { ok: true, value: value === undefined ? null : value });
      } catch (err) {
        return send(res, 200, {
          ok: false,
          error: { code: String(err?.code || "rpc_error"), message: String(err?.message || err) }
        });
      }
    } catch (err) {
      if (!res.headersSent) send(res, 500, { ok: false, error: { code: "internal", message: String(err?.message || err) } });
    }
  });
  server.on("connection", (s) => {
    sockets.add(s);
    s.on("close", () => sockets.delete(s));
  });

  const listen = (p) =>
    new Promise((resolve, reject) => {
      const onError = (e) => reject(e);
      server.once("error", onError);
      server.listen(p, host, () => {
        server.off("error", onError);
        resolve();
      });
    });
  try {
    await listen(port);
  } catch (err) {
    if (err?.code === "EADDRINUSE" && port !== 0) await listen(0);
    else throw err;
  }

  return {
    server,
    get port() {
      return server.address().port;
    },
    get hitCount() {
      return stats.hitCount;
    },
    get lastHitAtMs() {
      return stats.lastHitAtMs;
    },
    close() {
      return new Promise((resolve) => {
        server.close(() => resolve());
        for (const s of sockets) s.destroy();
      });
    }
  };
}
