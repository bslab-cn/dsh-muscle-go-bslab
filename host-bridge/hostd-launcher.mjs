// Optional managed lifecycle launcher for dsh-hostd alongside DSH Desktop.
import { spawn } from "node:child_process";
import fs from "node:fs";
import net from "node:net";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";

const DEFAULT_MAX_RESTARTS_WINDOW = 5;
const RESTART_WINDOW_MS = 60_000;
const BASE_RESTART_DELAY_MS = 1000;
const MAX_RESTART_DELAY_MS = 15_000;
const MAX_STDERR_LINES = 20;

const MODULE_DIR = path.dirname(fileURLToPath(import.meta.url));

export function resolveDefaultHostdBinaryPath({
  pluginDir = MODULE_DIR,
  platform = process.platform,
  env = process.env,
  homedir = os.homedir(),
  existsSync = fs.existsSync
} = {}) {
  const envBin = typeof env?.DSH_HOSTD_BIN === "string" ? env.DSH_HOSTD_BIN.trim() : "";
  if (envBin && existsSync(envBin)) return envBin;

  const binName = platform === "win32" ? "dsh-hostd.exe" : "dsh-hostd";
  const candidates = [];
  if (pluginDir) {
    candidates.push(path.resolve(pluginDir, "..", binName));
    candidates.push(path.resolve(pluginDir, binName));
  }
  if (platform === "win32") {
    const localAppData = env?.LOCALAPPDATA || path.join(homedir, "AppData", "Local");
    candidates.push(path.join(localAppData, "BSLab", "muscle-link", binName));
  } else {
    candidates.push(path.join(homedir, ".local", "opt", "muscle-link", binName));
    candidates.push(path.join(homedir, ".local", "bin", binName));
  }

  for (const candidate of candidates) {
    try {
      if (candidate && existsSync(candidate)) return candidate;
    } catch {}
  }
  return null;
}

export function buildHostdArgs(
  config = {},
  { homedir = os.homedir(), hostname = os.hostname() } = {}
) {
  if (Array.isArray(config.hostdArgs)) {
    return config.hostdArgs.map((item) => String(item));
  }

  const dataDir =
    typeof config.hostdDataDir === "string" && config.hostdDataDir.trim()
      ? config.hostdDataDir.trim()
      : path.join(homedir, ".dsh", "muscle-link");

  const args = ["--data-dir", dataDir];

  const relayList = Array.isArray(config.hostdRelayUrls)
    ? config.hostdRelayUrls
    : Array.isArray(config.hostdRelayUrl)
      ? config.hostdRelayUrl
      : typeof config.hostdRelayUrl === "string" && config.hostdRelayUrl.trim()
        ? [config.hostdRelayUrl]
        : [];
  for (const rawRelay of relayList) {
    const url = String(rawRelay || "").trim();
    if (url) args.push("--relay-url", url);
  }

  const directScope =
    typeof config.hostdDirectScope === "string" && config.hostdDirectScope.trim()
      ? config.hostdDirectScope.trim()
      : "lan-only";
  args.push("--direct-scope", directScope);

  const allowRoots = Array.isArray(config.hostdAllowRoots)
    ? config.hostdAllowRoots
    : typeof config.hostdAllowRoot === "string" && config.hostdAllowRoot.trim()
      ? [config.hostdAllowRoot]
      : [homedir];
  for (const rawRoot of allowRoots) {
    const root = String(rawRoot || "").trim();
    if (root) args.push("--allow-root", root);
  }

  const deviceName =
    typeof config.hostdDeviceName === "string" && config.hostdDeviceName.trim()
      ? config.hostdDeviceName.trim()
      : hostname;
  if (deviceName) {
    args.push("--device-name", deviceName);
  }

  if (config.hostdRescueTerminalEnabled === true) {
    args.push("--rescue-terminal-enabled");
  }

  if (Array.isArray(config.hostdExtraArgs)) {
    for (const extra of config.hostdExtraArgs) {
      if (extra !== undefined && extra !== null && String(extra) !== "") {
        args.push(String(extra));
      }
    }
  }

  return args;
}

export function probeIpcAlive(socketPath, timeoutMs = 800) {
  return new Promise((resolve) => {
    if (!socketPath || typeof socketPath !== "string") {
      resolve(false);
      return;
    }
    let connOpts = null;
    if (socketPath.endsWith(".json")) {
      try {
        const ep = JSON.parse(fs.readFileSync(socketPath, "utf8"));
        const host = typeof ep?.host === "string" && ep.host ? ep.host : "127.0.0.1";
        const port = Number(ep?.port);
        if (!Number.isInteger(port) || port <= 0 || port > 65535) {
          resolve(false);
          return;
        }
        connOpts = { host, port };
      } catch {
        resolve(false);
        return;
      }
    } else {
      const isNamedPipe = /^(?:\\\\|\\\/|\/\/)[.?][\\/]pipe[\\/]/i.test(socketPath);
      if (!isNamedPipe && !fs.existsSync(socketPath)) {
        resolve(false);
        return;
      }
      connOpts = socketPath;
    }

    let settled = false;
    const sock = net.createConnection(connOpts);
    const timer = setTimeout(() => finish(false), timeoutMs);
    timer.unref?.();
    const finish = (alive) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      sock.removeAllListeners();
      sock.destroy();
      resolve(alive);
    };
    sock.once("connect", () => finish(true));
    sock.once("error", () => finish(false));
  });
}

function removeStaleEndpointFile(socketPath, expectedPid = null) {
  if (!socketPath || !socketPath.endsWith(".json")) return;
  try {
    if (!fs.existsSync(socketPath)) return;
    if (expectedPid !== null) {
      const ep = JSON.parse(fs.readFileSync(socketPath, "utf8"));
      if (Number(ep?.pid) !== Number(expectedPid)) return;
    }
    fs.unlinkSync(socketPath);
  } catch {}
}

export function createHostdLauncher({
  socketPath,
  binaryPath = null,
  args = [],
  stopOnDispose = true,
  readyTimeoutMs = 5_000,
  stopTimeoutMs = 3_000,
  spawnImpl = spawn,
  probeAlive = probeIpcAlive,
  onReady = null,
  onError = null
} = {}) {
  let child = null;
  let ownedPid = null;
  let mode = "idle"; // "idle" | "external" | "managed" | "error"
  let stopped = false;
  let restartTimer = null;
  let restartCount = 0;
  let recentExitTimes = [];
  let lastError = null;
  let stderrTail = [];
  let startPromise = null;

  const pushStderr = (chunk) => {
    const lines = String(chunk || "")
      .split(/\r?\n/)
      .map((l) => l.trim())
      .filter(Boolean);
    for (const line of lines) {
      stderrTail.push(line);
      if (stderrTail.length > MAX_STDERR_LINES) stderrTail.shift();
    }
  };

  async function waitUntilReady(proc, timeoutMs) {
    const deadline = Date.now() + Math.max(200, timeoutMs);
    while (!stopped && child === proc && Date.now() < deadline) {
      if (await probeAlive(socketPath, 400)) {
        try {
          onReady?.();
        } catch {}
        return true;
      }
      await new Promise((r) => {
        const t = setTimeout(r, 150);
        t.unref?.();
      });
    }
    return false;
  }

  function scheduleRestart() {
    if (stopped || restartTimer) return;
    const now = Date.now();
    recentExitTimes = recentExitTimes.filter((ts) => now - ts < RESTART_WINDOW_MS);
    if (recentExitTimes.length >= DEFAULT_MAX_RESTARTS_WINDOW) {
      mode = "error";
      lastError = `dsh-hostd exited ${recentExitTimes.length} times within ${RESTART_WINDOW_MS / 1000}s; auto-restart paused`;
      try {
        onError?.(new Error(lastError));
      } catch {}
      return;
    }
    const delay = Math.min(
      MAX_RESTART_DELAY_MS,
      BASE_RESTART_DELAY_MS * 2 ** Math.min(recentExitTimes.length - 1, 4)
    );
    restartTimer = setTimeout(() => {
      restartTimer = null;
      if (!stopped) {
        restartCount += 1;
        void ensureRunning();
      }
    }, delay);
    restartTimer.unref?.();
  }

  async function ensureRunning() {
    if (stopped) return false;
    if (child && child.exitCode === null && !child.killed) return true;

    if (await probeAlive(socketPath, 600)) {
      mode = "external";
      lastError = null;
      try {
        onReady?.();
      } catch {}
      return true;
    }

    const resolvedBin =
      (typeof binaryPath === "string" && binaryPath.trim() ? binaryPath.trim() : null) ||
      resolveDefaultHostdBinaryPath();

    if (!resolvedBin) {
      mode = "error";
      lastError = "dsh-hostd binary not found";
      return false;
    }

    // Clear stale endpoint file only after confirming nothing is listening on it.
    removeStaleEndpointFile(socketPath, null);

    let proc;
    try {
      proc = spawnImpl(resolvedBin, args, {
        stdio: ["ignore", "ignore", "pipe"],
        windowsHide: true
      });
    } catch (err) {
      mode = "error";
      lastError = String(err?.message || err);
      try {
        onError?.(err);
      } catch {}
      return false;
    }

    child = proc;
    ownedPid = proc.pid ?? null;
    mode = "managed";
    lastError = null;
    stderrTail = [];

    proc.stderr?.on?.("data", pushStderr);
    proc.on("error", (err) => {
      if (child === proc) {
        lastError = String(err?.message || err);
        mode = "error";
      }
      try {
        onError?.(err);
      } catch {}
    });
    proc.on("exit", (code, signal) => {
      const exitedPid = proc.pid ?? ownedPid;
      if (child === proc) {
        child = null;
        ownedPid = null;
      }
      removeStaleEndpointFile(socketPath, exitedPid);
      if (stopped) return;
      recentExitTimes.push(Date.now());
      lastError = `dsh-hostd exited unexpectedly (code=${code ?? "null"}, signal=${signal ?? "null"})`;
      scheduleRestart();
    });

    await waitUntilReady(proc, readyTimeoutMs);
    return true;
  }

  function start() {
    if (stopped) return Promise.resolve(false);
    if (!startPromise) {
      startPromise = ensureRunning().finally(() => {
        startPromise = null;
      });
    }
    return startPromise;
  }

  async function stop() {
    if (stopped) return;
    stopped = true;
    if (restartTimer) {
      clearTimeout(restartTimer);
      restartTimer = null;
    }
    const proc = child;
    const pid = proc?.pid ?? ownedPid;
    if (!proc || mode !== "managed") {
      return;
    }
    if (!stopOnDispose) {
      proc.unref?.();
      child = null;
      ownedPid = null;
      return;
    }

    if (proc.exitCode === null) {
      await new Promise((resolve) => {
        let settled = false;
        const done = () => {
          if (settled) return;
          settled = true;
          clearTimeout(killTimer);
          proc.removeListener("exit", done);
          resolve();
        };
        const killTimer = setTimeout(() => {
          try {
            proc.kill("SIGKILL");
          } catch {}
          setTimeout(done, 250).unref?.();
        }, stopTimeoutMs);
        killTimer.unref?.();
        proc.once("exit", done);
        try {
          proc.kill("SIGTERM");
        } catch {
          done();
        }
      });
    }

    child = null;
    ownedPid = null;
    removeStaleEndpointFile(socketPath, pid);
  }

  return {
    start,
    stop,
    getState() {
      return {
        enabled: true,
        mode,
        running: mode === "external" || Boolean(child && child.exitCode === null),
        pid: child?.pid ?? ownedPid,
        binaryPath:
          (typeof binaryPath === "string" && binaryPath.trim() ? binaryPath.trim() : null) ||
          resolveDefaultHostdBinaryPath(),
        restartCount,
        lastError,
        stderrTail: [...stderrTail]
      };
    }
  };
}
