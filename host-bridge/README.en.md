# dsh-muscle-link-bslab

`dsh-muscle-link-bslab` is the zero-dependency DSH Desktop bridge plugin for **BSLab Muscle Link (`MLNK v1`)**, built with Node.js built-in modules only. It pairs with the `dsh-hostd` daemon and the **DSH Muscle Go · BSLab** Android app.

It unifies gateway RPC/stream forwarding, LAN and on-demand QUIC hole-punching status monitoring, cross-host attention tracking, zero-polling phone visual-control push, QR pairing, local audit logging, and persistent one-click lockdown in a single plugin package.

## Quick Start (Zero-Cloud Pure LAN, 1 Minute)

1. **Download `dsh-hostd`**: Grab the binary for your OS from [GitHub Releases](https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest).
2. **Run in pure LAN mode** (no cloud server needed on the same Wi-Fi):
   - macOS / Linux: `./dsh-hostd --direct-scope lan-only`
   - Windows PowerShell: `.\dsh-hostd.exe --direct-scope lan-only`
3. **Restart DSH Desktop & pair**: Click the **Muscle Link** status button at the bottom of the sidebar. When `dsh-hostd` is offline, the modal renders an OS-aware 3-step onboarding card with one-click copy commands. Once connected, click **Generate Pairing Code** and scan the QR code from Android.

## Self-Hosted Relay Mode (Remote Access + On-Demand QUIC Punching)

For remote access over WAN/5G, deploy `dsh-relayd` using [deploy/muscle-link/README.md](../deploy/muscle-link/README.md) and pass `--relay-url` to `dsh-hostd`:

```bash
# macOS / Linux
./dsh-hostd --direct-scope lan-only --relay-url https://relay.example.com/mlnk

# Windows PowerShell
.\dsh-hostd.exe --direct-scope lan-only --relay-url https://relay.example.com/mlnk
```

The default `--direct-scope lan-only` posture keeps zero public IPv6 ports persistently open and opens encrypted bidirectional QUIC connections only on demand.

## Background Service Setup

- **macOS (`launchd`)**: Copy `launchd/com.bslab.dsh-hostd.plist.template` to `~/Library/LaunchAgents/com.bslab.dsh-hostd.plist`, replace `REPLACE_USER` with your username, adjust `--relay-url` if needed, then run:
  ```bash
  launchctl bootstrap gui/$(id -u) ~/Library/LaunchAgents/com.bslab.dsh-hostd.plist
  launchctl print gui/$(id -u)/com.bslab.dsh-hostd
  ```
- **Windows / Linux**: Use `deploy/friend-kit/install-windows.ps1` or `deploy/friend-kit/install-linux.sh` to register the Scheduled Task or `systemd --user` service and link this plugin automatically.
- **Managed Auto-Start with DSH Desktop (Optional)**: Set `autoStartHostd: true` under the `muscle-link` entry in `cordis.patch.yml` (with optional `hostdBinaryPath`, `hostdRelayUrl`, `hostdDirectScope`, `hostdAllowRoots`, `hostdDeviceName`, `hostdRescueTerminalEnabled`, `hostdStopOnDispose`). If an external `dsh-hostd` is already running, the launcher reuses it without spawning a duplicate or killing it on exit.

Rescue terminal access is disabled by default; set `HOSTD_RESCUE_TERMINAL_ENABLED=true` (or pass `--rescue-terminal-enabled`) only if required. Restrict direct file transfer roots with one or more `--allow-root <path>` flags.

## Modules

- `ipc-client.mjs`: NDJSON IPC client for `dsh-hostd` (Unix Socket `~/.dsh/muscle-link/hostd.sock` on macOS/Linux; loopback authenticated `ipc-endpoint.json` on Windows) with 8 MiB line cap, exponential reconnect, surrogate sanitization, and stream cleanup.
- `hostd-launcher.mjs`: Optional managed lifecycle launcher that starts `dsh-hostd` alongside DSH Desktop (`windowsHide: true` on Windows), reuses an already-running external daemon if present, restarts on unexpected exit with backoff, and stops cleanly on dispose.
- `gateway-adapter.mjs`: Adapts DSH `typertGateway` with wire-stream compatibility fallbacks, atomic workspace-pin persistence, local directory picker fallback, and prototype-pollution guards.
- `attention-tracker.mjs`: Cross-host attention digest state machine with automatic full resync on reconnect.
- `phone-push-server.mjs`: Keeps `~/.dsh/phone-bridge.sock` compatible while sending encrypted `PhonePush (0x0C)` / `PhoneAck (0x0D)` frames directly via `dsh-hostd`.
- `client.js`: Sidebar footer status badge, offline first-run onboarding card, zero-dependency QR encoder, active session transport/`DEFLATE` badges, two-step peer revocation, security posture & persistent lockdown, and recent audit log viewer.
- `index.js`: Cordis plugin entry preserving `/muscle-link pair|status|peers|revoke <deviceId>`, HTTP endpoints under `/plugins/muscle-link/*`, and transitional `/phone-bridge`.

## Migrating from `ds-harness-remote`

> If you still need desktop-to-desktop remote control, keep `ds-harness-remote` running alongside `dsh-muscle-link-bslab`. Disable the legacy plugin only if you use mobile-to-desktop exclusively.

1. Confirm `dsh-hostd` is running and `~/.dsh/muscle-link/hostd.sock` (or `ipc-endpoint.json` on Windows) exists.
2. Add `dsh-muscle-link-bslab` in your DSH Desktop `cordis.patch.yml` (see `cordis.patch.yml` in this package) and optionally disable `dsh-lan-direct`, `dsh-phone-bridge`, and `ds-harness-remote`.
3. Restart DSH Desktop. Existing MCP tools continue talking to `~/.dsh/phone-bridge.sock` unchanged.
4. Click **Muscle Link** → **Generate Pairing Code** (or run `/muscle-link pair`) and scan from the Android app.
5. To roll back, re-enable your previous plugins and disable `dsh-muscle-link-bslab`; local `dsh-hostd` trust records remain intact.

## Tests

```bash
node --test test/*.test.mjs
```

## License

Licensed under [GNU AGPL-3.0](LICENSE).
