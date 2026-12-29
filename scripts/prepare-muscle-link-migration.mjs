#!/usr/bin/env node
// Prepare Muscle Link (MLNK v1) migration files from an existing ds-harness-remote v1 installation.
// Reads legacy device identity and trusted peers, verifies X25519 key correspondence and fingerprints,
// and writes host-identity.json, trusted_peers.json, and relay-preseed.json (mode 0600).
// Does NOT modify the live ~/.dsh/muscle-link directory unless --apply is explicitly passed.

import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const X25519_PKCS8_PREFIX = Buffer.from('302e020100300506032b656e04220420', 'hex');

function usage() {
  console.log(
    [
      'Usage: node scripts/prepare-muscle-link-migration.mjs [options]',
      '',
      'Options:',
      '  --source <dir>      Legacy ds-harness-remote directory (default: ~/.dsh/ds-harness-remote)',
      '  --server-dir <dir>  Explicit legacy host directory (servers/<hash>/host)',
      '  --out <dir>         Staging output directory (default: ~/.dsh/muscle-link-staging)',
      '  --email <email>     Account email override (defaults to DSH_REMOTE_ACCOUNT from env file)',
      '  --apply             Allow writing directly into ~/.dsh/muscle-link',
      '  --help              Show this help text',
    ].join('\n'),
  );
}

function parseArgs(argv) {
  const args = {
    source: path.join(os.homedir(), '.dsh', 'ds-harness-remote'),
    serverDir: null,
    out: null,
    email: null,
    apply: false,
    help: false,
  };
  for (let i = 0; i < argv.length; i += 1) {
    const flag = argv[i];
    if (flag === '--help' || flag === '-h') {
      args.help = true;
    } else if (flag === '--apply') {
      args.apply = true;
    } else if (flag === '--source' && argv[i + 1]) {
      args.source = path.resolve(argv[++i]);
    } else if (flag === '--server-dir' && argv[i + 1]) {
      args.serverDir = path.resolve(argv[++i]);
    } else if (flag === '--out' && argv[i + 1]) {
      args.out = path.resolve(argv[++i]);
    } else if (flag === '--email' && argv[i + 1]) {
      args.email = argv[++i].trim();
    } else {
      throw new Error(`Unknown or incomplete argument: ${flag}`);
    }
  }
  const liveDir = path.resolve(path.join(os.homedir(), '.dsh', 'muscle-link'));
  if (!args.out) {
    args.out = args.apply
      ? liveDir
      : path.resolve(path.join(os.homedir(), '.dsh', 'muscle-link-staging'));
  }
  if (path.resolve(args.out) === liveDir && !args.apply) {
    throw new Error('Refusing to write to live ~/.dsh/muscle-link without --apply');
  }
  return args;
}

function parseEnvFile(filePath) {
  if (!fs.existsSync(filePath)) return {};
  const out = {};
  const lines = fs.readFileSync(filePath, 'utf8').split(/\r?\n/);
  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line || line.startsWith('#')) continue;
    const eq = line.indexOf('=');
    if (eq <= 0) continue;
    const key = line.slice(0, eq).trim();
    let value = line.slice(eq + 1).trim();
    if (
      (value.startsWith('"') && value.endsWith('"')) ||
      (value.startsWith("'") && value.endsWith("'"))
    ) {
      value = value.slice(1, -1);
    }
    out[key] = value;
  }
  return out;
}

function decodeKey32(b64url, label) {
  if (typeof b64url !== 'string' || !b64url.trim()) {
    throw new Error(`${label} is missing or empty`);
  }
  const trimmed = b64url.trim();
  if (!/^[A-Za-z0-9_-]+$/.test(trimmed)) {
    throw new Error(`${label} is not valid base64url`);
  }
  const buf = Buffer.from(trimmed, 'base64url');
  if (buf.length !== 32) {
    throw new Error(`${label} must decode to 32 bytes (got ${buf.length})`);
  }
  return buf;
}

function deriveX25519PublicKey(privateKey32) {
  const pkcs8 = Buffer.concat([X25519_PKCS8_PREFIX, privateKey32]);
  const privObj = crypto.createPrivateKey({ key: pkcs8, format: 'der', type: 'pkcs8' });
  const pubObj = crypto.createPublicKey(privObj);
  const spki = pubObj.export({ format: 'der', type: 'spki' });
  return spki.subarray(spki.length - 32);
}

function computeFingerprint(publicKeyBytes) {
  const digest = crypto.createHash('sha256').update(publicKeyBytes).digest();
  const hex = digest.subarray(0, 6).toString('hex').toUpperCase();
  return `${hex.slice(0, 4)} ${hex.slice(4, 8)} ${hex.slice(8, 12)}`;
}

function normalizeFingerprint(raw) {
  if (typeof raw !== 'string') return '';
  return raw.replace(/\s+/g, '').toUpperCase();
}

function parseTrustedAtMs(value) {
  if (typeof value === 'number' && Number.isFinite(value) && value > 0) {
    return Math.floor(value);
  }
  if (typeof value === 'string' && value.trim()) {
    const parsed = Date.parse(value);
    if (Number.isFinite(parsed) && parsed > 0) return parsed;
  }
  return Date.now();
}

function findHostDir(sourceDir, serverUrl) {
  const serversRoot = path.join(sourceDir, 'servers');
  if (!fs.existsSync(serversRoot)) {
    throw new Error(`Legacy servers directory not found: ${serversRoot}`);
  }
  const candidates = [];
  for (const entry of fs.readdirSync(serversRoot, { withFileTypes: true })) {
    if (!entry.isDirectory()) continue;
    const hostDir = path.join(serversRoot, entry.name, 'host');
    const devPath = path.join(hostDir, 'device.json');
    const keyPath = path.join(hostDir, 'device.key');
    if (fs.existsSync(devPath) && fs.existsSync(keyPath)) {
      const mtimeMs = Math.max(fs.statSync(devPath).mtimeMs, fs.statSync(keyPath).mtimeMs);
      candidates.push({ hash: entry.name, hostDir, mtimeMs });
    }
  }
  if (candidates.length === 0) {
    throw new Error(`No legacy host directories with device.json and device.key found under ${serversRoot}`);
  }

  if (serverUrl) {
    const normalized = serverUrl.trim().replace(/\/+$/, '');
    const expectedHash = crypto.createHash('sha256').update(normalized).digest('hex');
    const exact = candidates.find(
      (c) => c.hash === expectedHash || expectedHash.startsWith(c.hash),
    );
    if (exact) return exact.hostDir;
  }

  candidates.sort((a, b) => b.mtimeMs - a.mtimeMs);
  return candidates[0].hostDir;
}

function writeAtomic0600(filePath, content) {
  fs.mkdirSync(path.dirname(filePath), { recursive: true, mode: 0o700 });
  const tmpPath = `${filePath}.tmp.${process.pid}.${crypto.randomBytes(6).toString('hex')}`;
  const fd = fs.openSync(tmpPath, 'w', 0o600);
  try {
    fs.writeFileSync(fd, content, 'utf8');
    fs.fsyncSync(fd);
  } finally {
    fs.closeSync(fd);
  }
  fs.renameSync(tmpPath, filePath);
  fs.chmodSync(filePath, 0o600);
}

function main() {
  const args = parseArgs(process.argv.slice(2));
  if (args.help) {
    usage();
    return;
  }

  const envPath = path.join(args.source, 'self-hosted-account.env');
  const envMap = parseEnvFile(envPath);
  const email = (args.email || envMap.DSH_REMOTE_ACCOUNT || '').trim().toLowerCase();
  if (!email) {
    throw new Error(`Missing account email; provide --email or set DSH_REMOTE_ACCOUNT in ${envPath}`);
  }

  const hostDir = args.serverDir || findHostDir(args.source, envMap.DSH_REMOTE_SERVER_URL);
  const deviceJsonPath = path.join(hostDir, 'device.json');
  const deviceKeyPath = path.join(hostDir, 'device.key');
  const trustedPeersPath = path.join(hostDir, 'trusted-peers.json');

  const deviceMeta = JSON.parse(fs.readFileSync(deviceJsonPath, 'utf8'));
  const privateKeyB64 = fs.readFileSync(deviceKeyPath, 'utf8').trim();
  const publicKeyB64 = (deviceMeta.publicKey || '').trim();
  const hostDeviceId = (deviceMeta.deviceId || '').trim();
  const hostName = (deviceMeta.name || os.hostname() || 'DSH Host').trim();

  if (!hostDeviceId) {
    throw new Error(`device.json missing deviceId: ${deviceJsonPath}`);
  }

  const privBytes = decodeKey32(privateKeyB64, 'device.key');
  const pubBytes = decodeKey32(publicKeyB64, 'device.json publicKey');
  const derivedPubBytes = deriveX25519PublicKey(privBytes);
  if (!crypto.timingSafeEqual(pubBytes, derivedPubBytes)) {
    throw new Error('Host private key (device.key) does NOT match publicKey in device.json');
  }
  const hostFingerprint = computeFingerprint(pubBytes);

  const legacyTrusted = fs.existsSync(trustedPeersPath)
    ? JSON.parse(fs.readFileSync(trustedPeersPath, 'utf8'))
    : { peers: [] };
  const rawPeers = Array.isArray(legacyTrusted.peers) ? legacyTrusted.peers : [];

  const peersMap = {};
  const preseedDevices = [
    {
      deviceId: hostDeviceId,
      role: 'host',
      name: hostName,
      platform: os.platform(),
      identityKey: publicKeyB64,
    },
  ];

  for (const peer of rawPeers) {
    const peerId = String(peer.deviceId || '').trim();
    const peerPubB64 = String(peer.publicKey || '').trim();
    if (!peerId || !peerPubB64) continue;
    const peerPubBytes = decodeKey32(peerPubB64, `trusted peer ${peerId} publicKey`);
    const computedFp = computeFingerprint(peerPubBytes);
    if (peer.fingerprint && normalizeFingerprint(peer.fingerprint) !== normalizeFingerprint(computedFp)) {
      throw new Error(
        `Trusted peer ${peerId} fingerprint mismatch: recorded=${peer.fingerprint}, computed=${computedFp}`,
      );
    }
    const peerName = peer.name ? String(peer.name) : null;
    const peerPlatform = peer.platform ? String(peer.platform) : 'android';
    peersMap[peerId] = {
      deviceId: peerId,
      publicKeyB64: peerPubB64,
      fingerprint: computedFp,
      name: peerName,
      platform: peerPlatform,
      clientVersion: null,
      trustedAt: parseTrustedAtMs(peer.trustedAt),
    };
    preseedDevices.push({
      deviceId: peerId,
      role: 'client',
      name: peerName || peerId,
      platform: peerPlatform,
      identityKey: peerPubB64,
    });
  }

  fs.mkdirSync(args.out, { recursive: true, mode: 0o700 });
  fs.chmodSync(args.out, 0o700);

  const hostIdentityOut = {
    deviceId: hostDeviceId,
    privateKeyB64,
    publicKeyB64,
  };
  const trustedPeersOut = {
    peers: peersMap,
  };
  const relayPreseedOut = {
    email,
    devices: preseedDevices,
  };

  writeAtomic0600(
    path.join(args.out, 'host-identity.json'),
    `${JSON.stringify(hostIdentityOut, null, 2)}\n`,
  );
  writeAtomic0600(
    path.join(args.out, 'trusted_peers.json'),
    `${JSON.stringify(trustedPeersOut, null, 2)}\n`,
  );
  writeAtomic0600(
    path.join(args.out, 'relay-preseed.json'),
    `${JSON.stringify(relayPreseedOut, null, 2)}\n`,
  );

  console.log(`Prepared Muscle Link migration files in: ${args.out}`);
  console.log(`  Source host dir:  ${hostDir}`);
  console.log(`  Account email:    ${email}`);
  console.log(`  Host deviceId:    ${hostDeviceId}`);
  console.log(`  Host fingerprint: ${hostFingerprint}`);
  console.log(`  Trusted clients:  ${Object.keys(peersMap).length}`);
  console.log('  Files written (0600): host-identity.json, trusted_peers.json, relay-preseed.json');
}

try {
  main();
} catch (err) {
  console.error(`Migration preparation failed: ${err.message}`);
  process.exit(1);
}
