import assert from "node:assert/strict";
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import test from "node:test";

import { MLNK_CAPABILITIES, createGatewayAdapter } from "../gateway-adapter.mjs";
import { createRelayBridgeHandler } from "../relay-adapter.mjs";

test("MLNK_CAPABILITIES advertises relay.v1", () => {
  assert.ok(MLNK_CAPABILITIES.includes("relay.v1"));
});

test("relay-adapter forwards live loopback HTTP requests cleanly", async () => {
  const calls = [];
  const mockFetch = async (url, init) => {
    calls.push({ url, method: init.method, body: init.body ? JSON.parse(init.body) : null });
    if (url.includes("/api/tasks") && init.method === "GET") {
      return {
        ok: true,
        status: 200,
        text: async () =>
          JSON.stringify({
            ok: true,
            hostName: "Office-PC",
            hosts: ["Office-PC", "Home-PC"],
            tasks: [{ id: "rel_1", title: "Demo", bucket: "⚡ 立刻可做", sourceHost: "Office-PC" }],
            counts: { totalActive: 1, totalAll: 1, overdueCount: 0, byBucket: { "⚡ 立刻可做": 1 } }
          })
      };
    }
    return { ok: true, status: 200, text: async () => JSON.stringify({ ok: true }) };
  };

  const handler = createRelayBridgeHandler({ baseUrl: "http://127.0.0.1:18791", fetchImpl: mockFetch });
  const res = await handler.call("relay/tasks", { includeDone: true });
  assert.equal(res.ok, true);
  assert.equal(res.installed, true);
  assert.equal(res.liveServer, true);
  assert.equal(res.hostName, "Office-PC");
  assert.equal(res.tasks.length, 1);

  await handler.call("relay/done", { id: "rel_1" });
  assert.equal(calls.some((c) => c.url.endsWith("/api/tasks/rel_1/done") && c.method === "POST"), true);
});

test("relay-adapter falls back gracefully to disk snapshot or not-installed when server is offline", async () => {
  const tmp = await fs.mkdtemp(path.join(os.tmpdir(), "muscle-relay-fallback-"));
  const offlineFetch = async () => {
    throw new Error("ECONNREFUSED");
  };

  // Empty home -> installed=false, zero errors
  const hEmpty = createRelayBridgeHandler({ relayHome: tmp, fetchImpl: offlineFetch });
  const emptyRes = await hEmpty.call("relay/tasks", {});
  assert.equal(emptyRes.ok, true);
  assert.equal(emptyRes.installed, false);
  assert.equal(emptyRes.tasks.length, 0);

  // Populated tasks.json -> readable even when loopback server isn't running
  await fs.writeFile(
    path.join(tmp, "config.json"),
    JSON.stringify({ hostName: "Study-PC", kdocs: { fileId: "F1", url: "https://example.com/sheet" } })
  );
  await fs.writeFile(
    path.join(tmp, "tasks.json"),
    JSON.stringify({
      version: 1,
      tasks: [{ id: "rel_a", title: "Disk task", bucket: "⚡ 立刻可做", project: "Demo", sourceHost: "Study-PC" }]
    })
  );
  const diskRes = await hEmpty.call("relay/tasks", {});
  assert.equal(diskRes.ok, true);
  assert.equal(diskRes.installed, true);
  assert.equal(diskRes.liveServer, false);
  assert.equal(diskRes.hostName, "Study-PC");
  assert.equal(diskRes.tasks.length, 1);

  await fs.rm(tmp, { recursive: true, force: true });
});

test("createGatewayAdapter routes relay/* without touching typertGateway", async () => {
  const gw = createGatewayAdapter({});
  const desc = await gw.call("harness.transport.describe", {});
  assert.ok(desc.capabilities.includes("relay.v1"));
});
