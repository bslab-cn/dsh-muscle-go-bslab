import assert from "node:assert/strict";
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import test from "node:test";

import { createGatewayAdapter } from "../gateway-adapter.mjs";

test("tokenLedger/summary returns installed: false when runtime is absent", async () => {
  const prev = globalThis.__DSH_TOKEN_LEDGER_RUNTIME__;
  delete globalThis.__DSH_TOKEN_LEDGER_RUNTIME__;
  try {
    const adapter = createGatewayAdapter(null);
    const res = await adapter.call("tokenLedger/summary", { month: "2026-12" });
    assert.equal(res.ok, false);
    assert.equal(res.installed, false);
    assert.match(res.error, /dsh-token-ledger-bslab/);
  } finally {
    if (prev !== undefined) globalThis.__DSH_TOKEN_LEDGER_RUNTIME__ = prev;
  }
});

test("tokenLedger/summary forwards query params and returns summary", async () => {
  const received = [];
  const adapter = createGatewayAdapter(null, {
    tokenLedgerRuntime: {
      async summary(query) {
        received.push(query);
        return { selectedMonth: query.month, view: query.view, totalTokens: 12345 };
      }
    }
  });

  const res1 = await adapter.call("tokenLedger/summary", {
    month: "2026-12",
    view: "month",
    refresh: true,
    subs: "codex:20"
  });
  assert.equal(res1.ok, true);
  assert.equal(res1.installed, true);
  assert.deepEqual(res1.summary, {
    selectedMonth: "2026-12",
    view: "month",
    totalTokens: 12345
  });
  assert.deepEqual(received[0], {
    month: "2026-12",
    view: "month",
    refresh: "1",
    subs: "codex:20"
  });

  const res2 = await adapter.call("tokenLedger/summary", { refresh: "false" });
  assert.equal(res2.ok, true);
  assert.equal(received[1].refresh, undefined);
});

test("tokenLedger/summary catches runtime errors safely", async () => {
  const adapter = createGatewayAdapter(null, {
    tokenLedgerRuntime: {
      async summary() {
        throw new Error("ledger scan exploded");
      }
    }
  });
  const res = await adapter.call("tokenLedger/summary", {});
  assert.equal(res.ok, false);
  assert.equal(res.installed, true);
  assert.equal(res.error, "ledger scan exploded");
});

test("videoReview/videos scans workspace recursively, filters noise, merges and sorts", async () => {
  const tmpRoot = await fs.mkdtemp(path.join(os.tmpdir(), "dsh-vr-test-"));
  try {
    const subDir = path.join(tmpRoot, "exports", "final");
    const nodeModulesDir = path.join(tmpRoot, "node_modules");
    const sshDir = path.join(tmpRoot, ".ssh");
    await fs.mkdir(subDir, { recursive: true });
    await fs.mkdir(nodeModulesDir, { recursive: true });
    await fs.mkdir(sshDir, { recursive: true });

    const bigVideo1 = path.join(tmpRoot, "root-cut.mp4");
    const bigVideo2 = path.join(subDir, "nested-clip.mov");
    const tinyVideo = path.join(tmpRoot, "tiny.mp4");
    const nonVideo = path.join(tmpRoot, "notes.txt");
    const hiddenVideo = path.join(tmpRoot, ".hidden.mp4");
    const nodeModVideo = path.join(nodeModulesDir, "ignored.mp4");
    const sshVideo = path.join(sshDir, "secret.mp4");
    const envVideo = path.join(tmpRoot, ".env.mp4");

    await fs.writeFile(bigVideo1, Buffer.alloc(2048, 1));
    await fs.writeFile(bigVideo2, Buffer.alloc(4096, 2));
    await fs.writeFile(tinyVideo, Buffer.alloc(512, 3));
    await fs.writeFile(nonVideo, "hello world");
    await fs.writeFile(hiddenVideo, Buffer.alloc(2048, 4));
    await fs.writeFile(nodeModVideo, Buffer.alloc(2048, 5));
    await fs.writeFile(sshVideo, Buffer.alloc(2048, 6));
    await fs.writeFile(envVideo, Buffer.alloc(2048, 7));

    const nowSec = Math.floor(Date.now() / 1000);
    await fs.utimes(bigVideo1, nowSec - 100, nowSec - 100);
    await fs.utimes(bigVideo2, nowSec - 50, nowSec - 50);

    const studioOnlyVideo = "/Users/demo/Movies/studio-promo.webm";
    const sensitivePluginVideo = "/Users/demo/.aws/creds.mp4";
    const tracked = [];

    const adapter = createGatewayAdapter(null, {
      videoReviewRuntime: {
        async listVideos(track) {
          tracked.push(track);
          return {
            tracks: [{ id: "commercial", name: "商用视频" }],
            videos: [
              // duplicate of workspace video — workspace entry must win
              {
                path: bigVideo1,
                fileName: "root-cut.mp4",
                trackId: "commercial",
                trackName: "商用视频",
                sizeBytes: 2048,
                mtimeMs: (nowSec - 10) * 1000
              },
              // newest plugin-only video
              {
                path: studioOnlyVideo,
                fileName: "studio-promo.webm",
                trackId: "commercial",
                trackName: "商用视频",
                projectName: "推广",
                sizeBytes: 8192,
                mtimeMs: (nowSec - 5) * 1000
              },
              // sensitive path from plugin must be filtered out
              {
                path: sensitivePluginVideo,
                fileName: "creds.mp4",
                sizeBytes: 8192,
                mtimeMs: nowSec * 1000
              }
            ]
          };
        }
      }
    });

    const res = await adapter.call("videoReview/videos", {
      workspacePath: tmpRoot,
      track: "commercial",
      limit: 10
    });

    assert.equal(res.ok, true);
    assert.equal(res.pluginInstalled, true);
    assert.deepEqual(tracked, ["commercial"]);
    assert.deepEqual(res.tracks, [{ id: "commercial", name: "商用视频" }]);

    assert.equal(res.videos.length, 3);
    assert.equal(res.videos[0].path, studioOnlyVideo);
    assert.equal(res.videos[0].source, "review-studio");

    assert.equal(res.videos[1].path, bigVideo2);
    assert.equal(res.videos[1].source, "workspace");
    assert.equal(res.videos[1].relPath, path.join("exports", "final", "nested-clip.mov"));

    assert.equal(res.videos[2].path, bigVideo1);
    assert.equal(res.videos[2].source, "workspace");
    assert.equal(res.videos[2].trackId, "workspace");

    // Sensitive workspacePath returns empty workspace list safely
    const blockedRes = await adapter.call("videoReview/videos", {
      workspacePath: path.join(tmpRoot, ".ssh")
    });
    assert.equal(blockedRes.ok, true);
    assert.equal(blockedRes.videos.some((v) => v.path.includes(".ssh")), false);
  } finally {
    await fs.rm(tmpRoot, { recursive: true, force: true });
  }
});

test("videoReview/videos handles plugin errors gracefully without losing workspace scan", async () => {
  const tmpRoot = await fs.mkdtemp(path.join(os.tmpdir(), "dsh-vr-err-"));
  try {
    const validVideo = path.join(tmpRoot, "clip.mkv");
    await fs.writeFile(validVideo, Buffer.alloc(2048, 9));

    const adapter = createGatewayAdapter(null, {
      videoReviewRuntime: {
        async listVideos() {
          throw new Error("plugin boom");
        }
      }
    });
    const res = await adapter.call("videoReview/videos", { workspacePath: tmpRoot });
    assert.equal(res.ok, true);
    assert.equal(res.pluginInstalled, true);
    assert.equal(res.videos.length, 1);
    assert.equal(res.videos[0].path, validVideo);
    assert.equal(res.videos[0].source, "workspace");
  } finally {
    await fs.rm(tmpRoot, { recursive: true, force: true });
  }
});
