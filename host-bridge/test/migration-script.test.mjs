import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const SCRIPT_PATH = path.resolve(__dirname, '../../scripts/prepare-muscle-link-migration.mjs');

function generateRawX25519Pair() {
  const { publicKey, privateKey } = crypto.generateKeyPairSync('x25519');
  const spki = publicKey.export({ format: 'der', type: 'spki' });
  const pkcs8 = privateKey.export({ format: 'der', type: 'pkcs8' });
  const pub32 = spki.subarray(spki.length - 32);
  const priv32 = pkcs8.subarray(pkcs8.length - 32);
  const digest = crypto.createHash('sha256').update(pub32).digest();
  const hex = digest.subarray(0, 6).toString('hex').toUpperCase();
  return {
    publicKeyB64: pub32.toString('base64url'),
    privateKeyB64: priv32.toString('base64url'),
    fingerprint: `${hex.slice(0, 4)} ${hex.slice(4, 8)} ${hex.slice(8, 12)}`,
  };
}

test('prepare-muscle-link-migration generates 0600 files with verified keys and zero private keys in preseed', () => {
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'mlnk-mig-test-'));
  try {
    const legacyDir = path.join(tmp, 'legacy');
    const serverHash = crypto.createHash('sha256').update('https://relay.example.test').digest('hex');
    const hostDir = path.join(legacyDir, 'servers', serverHash, 'host');
    const outDir = path.join(tmp, 'staging');
    fs.mkdirSync(hostDir, { recursive: true });

    const hostKeys = generateRawX25519Pair();
    const phoneKeys = generateRawX25519Pair();
    const tabletKeys = generateRawX25519Pair();

    fs.writeFileSync(
      path.join(legacyDir, 'self-hosted-account.env'),
      'DSH_REMOTE_SERVER_URL=https://relay.example.test\nDSH_REMOTE_ACCOUNT=Owner@Example.com\nDSH_REMOTE_PASSWORD=super-secret-password\n',
    );
    fs.writeFileSync(
      path.join(hostDir, 'device.json'),
      JSON.stringify({
        schemaVersion: 1,
        deviceId: 'host-mac-1',
        name: 'Mac Studio',
        publicKey: hostKeys.publicKeyB64,
      }),
    );
    fs.writeFileSync(path.join(hostDir, 'device.key'), `${hostKeys.privateKeyB64}\n`);
    fs.writeFileSync(
      path.join(hostDir, 'trusted-peers.json'),
      JSON.stringify({
        schemaVersion: 1,
        peers: [
          {
            deviceId: 'phone-v2502a',
            name: 'V2502A',
            platform: 'android',
            publicKey: phoneKeys.publicKeyB64,
            fingerprint: phoneKeys.fingerprint,
            trustedAt: '2026-10-01T12:00:00.000Z',
            membershipId: 'mem-1',
          },
          {
            deviceId: 'tablet-opd2515',
            name: 'OPD2515',
            platform: 'android',
            publicKey: tabletKeys.publicKeyB64,
            fingerprint: tabletKeys.fingerprint,
            trustedAt: 1790000000000,
            membershipId: 'mem-2',
          },
        ],
      }),
    );

    const stdout = execFileSync(
      process.execPath,
      [SCRIPT_PATH, '--source', legacyDir, '--out', outDir],
      { encoding: 'utf8' },
    );
    assert.ok(stdout.includes(hostKeys.fingerprint));
    assert.ok(!stdout.includes('super-secret-password'));
    assert.ok(!stdout.includes(hostKeys.privateKeyB64));

    const hostIdentityPath = path.join(outDir, 'host-identity.json');
    const trustedPeersPath = path.join(outDir, 'trusted_peers.json');
    const relayPreseedPath = path.join(outDir, 'relay-preseed.json');

    for (const p of [hostIdentityPath, trustedPeersPath, relayPreseedPath]) {
      assert.equal(fs.statSync(p).mode & 0o777, 0o600);
    }

    const hostIdentity = JSON.parse(fs.readFileSync(hostIdentityPath, 'utf8'));
    assert.deepEqual(hostIdentity, {
      deviceId: 'host-mac-1',
      privateKeyB64: hostKeys.privateKeyB64,
      publicKeyB64: hostKeys.publicKeyB64,
    });

    const trustedPeers = JSON.parse(fs.readFileSync(trustedPeersPath, 'utf8'));
    assert.equal(Object.keys(trustedPeers.peers).length, 2);
    assert.equal(trustedPeers.peers['phone-v2502a'].fingerprint, phoneKeys.fingerprint);
    assert.equal(trustedPeers.peers['phone-v2502a'].publicKeyB64, phoneKeys.publicKeyB64);
    assert.equal(trustedPeers.peers['tablet-opd2515'].trustedAt, 1790000000000);

    const rawPreseed = fs.readFileSync(relayPreseedPath, 'utf8');
    assert.ok(!rawPreseed.includes('privateKey'));
    assert.ok(!rawPreseed.includes(hostKeys.privateKeyB64));
    assert.ok(!rawPreseed.includes('super-secret-password'));

    const preseed = JSON.parse(rawPreseed);
    assert.equal(preseed.email, 'owner@example.com');
    assert.equal(preseed.devices.length, 3);
    assert.equal(preseed.devices[0].role, 'host');
    assert.equal(preseed.devices[0].deviceId, 'host-mac-1');
    assert.equal(preseed.devices[1].role, 'client');
    assert.equal(preseed.devices[2].role, 'client');
  } finally {
    fs.rmSync(tmp, { recursive: true, force: true });
  }
});

test('prepare-muscle-link-migration rejects mismatched host keypair', () => {
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'mlnk-mig-bad-'));
  try {
    const legacyDir = path.join(tmp, 'legacy');
    const hostDir = path.join(legacyDir, 'servers', 'abc123', 'host');
    fs.mkdirSync(hostDir, { recursive: true });
    const k1 = generateRawX25519Pair();
    const k2 = generateRawX25519Pair();

    fs.writeFileSync(
      path.join(legacyDir, 'self-hosted-account.env'),
      'DSH_REMOTE_ACCOUNT=owner@example.com\n',
    );
    fs.writeFileSync(
      path.join(hostDir, 'device.json'),
      JSON.stringify({ deviceId: 'host-bad', name: 'Bad', publicKey: k1.publicKeyB64 }),
    );
    fs.writeFileSync(path.join(hostDir, 'device.key'), k2.privateKeyB64);

    assert.throws(
      () =>
        execFileSync(
          process.execPath,
          [SCRIPT_PATH, '--source', legacyDir, '--out', path.join(tmp, 'out')],
          { stdio: 'pipe' },
        ),
      /does NOT match/,
    );
  } finally {
    fs.rmSync(tmp, { recursive: true, force: true });
  }
});
