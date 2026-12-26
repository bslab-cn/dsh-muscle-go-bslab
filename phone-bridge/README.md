# phone-bridge

Lets an AI agent on the computer observe and operate the paired Android phone (DSH Go app).

```
MCP client ──stdio──> mcp-server.mjs ──Unix socket HTTP──> index.js (DSH plugin) <──/phone-bridge <json>── phone
```

- `bridge-core.mjs`: command queue, long-poll, `result_chunk` reassembly, task cancellation, and emergency-stop state machine (no I/O).
- `voice-agent.mjs`: lightweight DeepSeek Flash multi-step voice control loop (up to 24 steps) with ruler-guided vision via DSH `attachments`, fuzzy app lookup, and automatic touch-coordinate fallback.
- `index.js`: DSH plugin. Registers `/phone-bridge` (`recordInput: false`) and serves `~/.dsh/phone-bridge.sock` (mode 0600).
- `mcp-server.mjs`: zero-dependency MCP server with `phone_status`, `phone_observe`, `phone_act`, `phone_emergency_stop`.
- `enable-in-dsh.mjs`: one-step installer helper for wiring the plugin into DSH Desktop.

Requires Node.js 20+, no npm dependencies.

## Tests

```sh
node --test test.mjs
```

Tests use a temporary socket via `DSH_PHONE_BRIDGE_SOCK`, so they never touch `~/.dsh`.

## DSH plugin

Install this directory as a DSH plugin and merge `cordis.patch.yml` into the bundle config:

```yaml
- insert:
    - id: phone-bridge
      name: "dsh-phone-bridge"
      config:
        enabled: true
```

## MCP registration

```json
{
  "mcpServers": {
    "phone": {
      "command": "node",
      "args": ["/absolute/path/to/phone-bridge/mcp-server.mjs"],
      "env": { "DSH_PHONE_BRIDGE_SOCK": "/Users/you/.dsh/phone-bridge.sock" }
    }
  }
}
```

`DSH_PHONE_BRIDGE_SOCK` is optional on both sides; it defaults to `~/.dsh/phone-bridge.sock`.

## Phone protocol

`/phone-bridge <json>` actions: `poll` (`device`, `timeoutMs`; returns `{ok, command}` with `command = {id,type,payload}` or `null`), `result` (`id`, `ok`, `data`, `error`), `result_attachment` (full result JSON delivered via a single `submittedAttachments` file receipt, bypassing the 2048-char command line cap), `result_chunk` (fallback chunked reassembly), `brief_summarize` (distills long assistant replies into 50–120 char spoken Chinese driving briefs via `deepseek-flash`), `voice_task`, `cancel_task`, `emergency_stop`, `status`.
Command types sent to the phone: `observe`, `act`, `act_batch`, `list_apps`, `notify`, `emergency_stop`.
For `observe`, the result `data` may carry a base64 JPEG in `screenshotBase64` (with `1–9` ruler, SoM badges, optional red crosshair for last failed tap) and a `16×16` perceptual `pixelSig`.
