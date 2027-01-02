<div align="center">

<img src="docs/assets/banner.png" alt="DSH Muscle Go · BSLab Banner" width="100%" />

<br />
<br />

<h1>DSH Muscle Go · BSLab</h1>

[简体中文](README.md) · **English** · [Changelog](CHANGELOG.md) · [BSLab Website](https://bslab.cn)

<sub><em>Formerly <code>dsh-muscle-go</code>, renamed to <code>dsh-muscle-go-bslab</code> to align with the BSLab <code>-bslab</code> suite. Old links redirect automatically, and Android package ID <code>com.bslab.dshmuscle</code> stays unchanged for seamless in-place upgrades.</em></sub>

<h3>Control your computer, review approvals and annotate files from an Android phone or tablet.</h3>
<p><strong>v2.6.12</strong> powers the <strong>Muscle Link (<code>MLNK v1</code>)</strong> pure binary encrypted engine: adds <strong>latest-wins concurrent reconnect protection &amp; active 5G relay tunnel Ping/Pong keepalive</strong> (with faster 5G fallback by skipping failed LAN endpoints), a <strong>Token Ledger with total &amp; monthly cost estimates</strong>, video hold-to-speedup and lightweight review workbench, instant download cancellation without ghost transfers, inline chat image reliability fixes, tap-to-answer open-ended numbered question cards, up to <strong>20 images per message</strong>, zero-cloud LAN hash discovery, on-demand QUIC bidirectional hole-punching, and ready-to-run macOS, Windows, and Linux all-in-one installer kits.</p>

<p>
  <a href="https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest">
    <img src="https://img.shields.io/github/v/release/bslab-cn/dsh-muscle-go-bslab?style=for-the-badge&color=10b981&label=Release" alt="Latest Release" />
  </a>
  <a href="https://github.com/bslab-cn/dsh-muscle-go-bslab/releases">
    <img src="https://img.shields.io/github/downloads/bslab-cn/dsh-muscle-go-bslab/total?style=for-the-badge&color=0ea5e9&label=Downloads" alt="Downloads" />
  </a>
  <img src="https://img.shields.io/badge/APK-9.0%20MB%20(vs%20200--300%20MB)-34d399?style=for-the-badge" alt="APK Size 9.0 MB" />
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(arm64)-3ddc84?style=for-the-badge&logo=android&logoColor=white" alt="Android 8.0+" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-AGPL--3.0-f59e0b?style=for-the-badge" alt="AGPL-3.0" />
  </a>
  <img src="https://img.shields.io/badge/Telemetry-Zero-a78bfa?style=for-the-badge" alt="Zero Telemetry" />
</p>

<p>
  <a href="https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest">
    <img src="https://img.shields.io/badge/%E2%AC%87%20Download%20APK%20(v2.6.12)-10b981?style=for-the-badge&logo=android&logoColor=white" height="38" alt="Download APK v2.6.12" />
  </a>
  &nbsp;
  <a href="deploy/muscle-link/README.md">
    <img src="https://img.shields.io/badge/5-Min%20Self--Hosted%20Docker%20Relay-0f172a?style=for-the-badge&logo=docker&logoColor=38bdf8" height="38" alt="Self-Hosted Docker Relay" />
  </a>
</p>

</div>

---

## Muscle Link v2.6.12 (`MLNK v1`): Next-Gen Encrypted Direct Link & Zero-Trust Armor

**DSH Muscle Go · BSLab v2.6.12** pairs the standalone Rust daemon `dsh-hostd` with the desktop plugin `dsh-muscle-link-bslab` to deliver latest-wins 5G reconnect safety, active relay tunnel keepalive, Token Ledger & cost valuation, lightweight video review workbench, instant download cancellation, tap-to-answer open-question cards, 20-image multi-upload, native binary chat image previews, zero-cloud LAN discovery, and defense-in-depth security without any centralized cloud dependency.

### Architecture

```text
+----------------------------------+
|  Android App (DSH Muscle Go)     |
|  com.bslab.dshmuscle · 8.8 MB    |
+----------------+-----------------+
                 |  End-to-End Encrypted (Noise_IK_25519_ChaChaPoly_SHA256)
    +------------+------------+-------------------------------+
    |                         |                               |
    v                         v                               v
[LAN Direct]       [On-Demand QUIC Hole-Punch]    [Self-Hosted dsh-relayd]
IPv4 / LAN          TLS 1.3 Pinning + 1-Shot Nonce Zero-Plaintext · 429 Limits
    |                         |                               |
    +------------+------------+-------------------------------+
                 v
+----------------------------------+
|  dsh-hostd (Rust Daemon)         |  --direct-scope lan-only (0 public ports)
|  Sensitive-Path Block · Audit    |
+----------------+-----------------+
                 |  Unix Socket (macOS/Linux) / Loopback Auth TCP (Windows)
                 v
+----------------------------------+
|  dsh-muscle-link-bslab (Plugin)  |  QR Pair · Route Diagnostics · Lockdown
+----------------+-----------------+
                 v
+----------------------------------+
|  DeepSeek Harness Desktop        |
+----------------------------------+
```

### Comparison vs `ds-harness-remote`

| Capability | `ds-harness-remote` (Legacy) | Muscle Link v2.6.12 (`MLNK v1`) |
| :--- | :--- | :--- |
| **Host Runtime** | In-process JS desktop plugin | Standalone Rust daemon `dsh-hostd` + thin bridge `dsh-muscle-link-bslab` |
| **Public Listening Ports** | Depends on forwarded ports / relay | Default `lan-only`: **zero persistently open public IPv6 ports** |
| **NAT / Firewall Traversal** | Not supported | **On-demand bidirectional QUIC hole-punching** (TLS 1.3 cert pinning + one-shot nonce) |
| **Transfer Efficiency** | No stream compression / basic framing | **Transparent DEFLATE compression** + **16 MiB chunked framing & reassembly** |
| **Resilience** | Full resync on link drop | **`ResumeBind` incremental resume** across flaky Wi-Fi / 5G handoffs |
| **Zero-Trust Security** | Basic pairing auth | **Sensitive-path iron curtain** + local `audit.jsonl` + **persistent one-click lockdown** |
| **Multi-Tenant Relay** | Single forwarding service | Built-in `dsh-relayd` multi-tenant CLI (live user ops, `429` anti-bruteforce rate limits) |
| **Host OS Support** | Desktop plugin host | **macOS / Windows / Linux** native daemons (Windows zip ready to run) |
| **Scope Note** | **Desktop-to-desktop stays with `ds-harness-remote`** | Built for **mobile/tablet-to-desktop**; can run side by side with `ds-harness-remote` |

### Two-Path Quick Start

#### Path A: Zero-Cloud Pure LAN (1 Minute, No Server Needed)

Ideal for home or office Wi-Fi:

1. Download an all-in-one installer bundle from [GitHub Releases](https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest) (`muscle-link-windows-v2.6.12.zip` for Windows or `muscle-link-desktop-kit-v2.6.12.zip` for macOS/Windows/Linux — each bundles `dsh-hostd` / `dsh-hostd.exe`, the `dsh-muscle-link-bslab` desktop plugin, one-click installer scripts, and the Android APK).
2. Extract and run the installer for your OS (press Enter with an empty relay URL for zero-cloud pure LAN mode), or start the daemon manually:
   ```bash
   # Windows PowerShell (recommended: installs dsh-hostd.exe + desktop plugin + logon task)
   powershell -ExecutionPolicy Bypass -File .\install-windows.ps1

   # macOS / Linux manual start
   ./dsh-hostd --direct-scope lan-only
   ```
3. Restart DSH Desktop, click **Muscle Link** in the bottom-left sidebar (when offline, the modal displays an OS-aware 3-step onboarding card with one-click copy commands), generate a QR code, and scan it from the bundled Android APK. On the same Wi-Fi, devices automatically discover and reconnect over zero-leakage UDP 9444 hash probes even when offline from any cloud relay.

#### Path B: 5-Minute Self-Hosted Docker Relay (WAN + On-Demand QUIC Punching)

Ideal for cellular / remote access or isolated team/friend accounts:

1. Deploy `dsh-relayd` on a Linux server using [`deploy/muscle-link/README.md`](deploy/muscle-link/README.md):
   ```bash
   cd deploy/muscle-link
   docker compose up -d --build
   ```
2. Provision isolated accounts with the live multi-tenant CLI (hot-reloads without restarting):
   ```bash
   dsh-relayd user add friend@example.com --generate
   dsh-relayd user list
   ```
3. Run the installer in [`deploy/friend-kit/`](deploy/friend-kit/使用指南.md) (or pass `--relay-url https://relay.example.com/mlnk` to `dsh-hostd`), restart DSH Desktop, and scan the QR code.

### Platform Support Matrix

| Platform | Status | Notes |
| :--- | :--- | :--- |
| **Android** | Supported (8.0+ / arm64) | Full native APK **8.8 MB**, published with `.sha256` checksum |
| **macOS** | Supported (Apple Silicon) | Prebuilt arm64 `dsh-hostd`; build from source for Intel Macs |
| **Windows** | Supported (x64) | Prebuilt `dsh-hostd.exe` (currently unsigned — SmartScreen may prompt on first run; verify checksum or build from source) |
| **Linux** | Supported (x64) | Static binary or build from source, managed via `systemd --user` |
| **iOS** | **Not currently supported** | Focused on Android phones and tablets |

---

## What's New in v2.3.1

- Switch providers from a menu. Reasoning levels wrap onto multiple lines on narrow screens.
- Completed conversations return to their projects once viewed. Manual pins and pending approvals or questions stay visible.
- A check mark and a brief vibration signal completion while you watch a task. Returning to the app won't replay the vibration.

## Highlights from v2.2.3

- **🔔 Cross-Host Task Completion & Approval Alerts**: Integrates the zero-plaintext `attention.signal.v1` digest protocol so that when connected to multiple computers (e.g., home & office), completions, failures, approvals, and questions on Computer B still alert you while viewing Computer A — high-priority heads-up notifications when backgrounded/locked (per-host grouped with host name), and a non-intrusive top alert banner with sound cue when in the foreground, backed by first-seen baseline suppression, deduplication, adaptive low-power polling, and a Settings toggle.
- **🚀 One-Tap Host Switch to Target Session**: Tapping a cross-host notification or foreground banner automatically verifies the trusted fingerprint, switches to the target computer, resolves the exact session via encrypted `attention.resolveToken` / `attention.list`, and clears handled alerts.
- **📊 Live Multi-Host Status Badges**: The Multi-Host overview bar now aggregates running and pending counts across all online computers, and inactive online host cards display live Running, Pending Approval, Pending Question, and Unread Completed badges.

## Highlights from v2.2.2

- **📌 Workspace Action Sheet & Explicit `⋯` Button**: Replaced fragile narrow-drawer dropdowns with a responsive `WorkspaceActionSheet` triggered by either row long-press or an explicit `⋯` button — covering pin/unpin, move-top, sink/un-sink, move-bottom, new session, browse project files, copy path, rename, archive all active sessions, and remove workspace, paired with clearer pin/sink badges.
- **🗂️ Default "By Workspace" View & Complete Session Menus**: One-time migration switches the sidebar default to "By Workspace" (manual switches to "All Sessions" stay persisted); dashboard pending/recent cards and sidebar all-session/search rows now include full session actions plus direct "Manage Workspace…" access.
- **📂 Cross-Workspace File Browsing**: Browse files, preview code/text, and open documents directly from any workspace action sheet even when no chat session is open.
- **🔄 Restart-Free Dual-End Sync & Reorder Protection**: Added `workspacePins/state` and `workspacePins/act` LAN-direct endpoints for session-free reads and atomic writes to `pinned-workspaces.json`, with 3-tier sync (`LAN direct → /wspin → legacy /pin list`) and single-target fallback moves when a full remote baseline is unavailable.

## Highlights from v2.2.1 (All Upgrades Since v2.1.5)

- **✍️ Stylus Drag-to-Quote Basket, Live Mac Hover Cursor & All-Format Numbered Annotation**:
  - **Clean Finger / Stylus Separation**: Fingers keep scrolling, tapping links, and selecting text normally, while stylus drags (>10dp) highlight text live across chat replies, code blocks, and file previews, snap cleanly to natural word/line bounds, and collect up to 12 numbered (`①②③`) quotes with file/line citations (tap the stylus eraser end to undo).
  - **True Stylus Hover & Barrel Double-Tap on Mac Screen**: Hovering a stylus over the live desktop view moves the real Mac cursor in real time; stylus double-tap (tuned for OPPO Pencil 3 Pro and Android styli) toggles Mac right-click in control mode or pen/eraser in annotation mode.
  - **Unified Red-Pen Source Feedback Across Every Deliverable**: Annotate **Word, Excel, PPT, PDF (with page numbers), Images, paused Video frames (with timestamps), HTML, and Code/Text** using auto-renumbered `①②③` circles, arrows, freehand ink, and an eraser, then send a structured source-revision prompt straight back to AI (with left-hand Bluetooth remote voice send right inside the annotator).
- **🎮 Bluetooth HID Remote Control, Unlock-Free Tablet Wake & 45s Smart Keep-Awake**: Tuned for Bluetooth remotes such as Xiaomi RC003 (with micro-switch debounce and auto-repeat suppression) — one-click voice dictation to send or stage drafts, D-pad scrolling, approval/choice card navigation, sidebar switching, jump-to-next-actionable session, two-tap safety stop during generation, optional lock-screen wake-to-console (off by default; first press wakes without accidental recording), and dynamic 45-second `SmartKeepAwakePolicy`.
- **📌 Three-Section Workspace Pin/Sink, Batch Archiving & Desktop Order Sync**: Pin active projects to the top or sink dormant ones to the bottom with visual dividers, sync workspace ordering bidirectionally with desktop via `workspace/insertBefore` (safe fallback on older hosts), and batch-archive all active sessions inside a workspace with confirmation.
- **🎯 Root Fix for >8192px Tall-Bubble Touch Dead Zone & Inline Video Links**: Eliminated asymmetric `.clip(...)` paths on chat/image bubbles that triggered Compose 1.7 + Skia `Path.op` empty hit-tests at `y >= 8192px`, restoring full-length link, pill, and selection responsiveness on tall high-DPI replies; added recursive `MarkdownInlineParser` for bold-nested/parenthesized/literal-`%` file links, line-bound tap hit-testing for multi-line filenames, APK/video-first pill sorting, and poll-induced list-churn suppression.

---

## Core Pillars (Pocket & Tablet AI Cockpit)

Four headline capabilities built into the `v2.2.1` native foundation:

### 1. 🚗 Closed-Loop Driving & Walking Voice Cockpit (Zero Extra API Cost)
- **Hear the point in 3 sentences — no staring at walls of text**: Open the “⋮” menu in a chat and choose Driving Mode to launch the high-contrast, keep-screen-on Driving Cockpit (your full detailed Markdown stays untouched in chat). Replies are distilled into a crisp spoken briefing covering the conclusion, any risks, and numbered choices with the recommended option.
- **Zero extra API billing**: Your active session model appends a hidden spoken summary in the exact same turn (cleanly stripped from bubbles and live streaming text — instant playback with zero extra model calls). Older history messages fall back to instant on-device structured extraction.
- **Voice replies to prompts & multi-card dictation**: Answer desktop `ask_question` prompts straight by voice instead of stalling on a modal card; submit multi-group plan/model cards in one spoken sentence (e.g., *"pick 1 for the plan and follow the recommended model"*); and rely on automatic wrap-up submission at 115 seconds with single-pass WAV assembly that halves peak memory.
- **Reliable car-Bluetooth TTS & natural phrasing**: Offline native Android `TextToSpeech` ducks Bluetooth/car music while speaking and restores volume cleanly, with `1.0x / 1.15x / 1.3x` rate presets. Eliminates stale-callback cutoffs and stuck audio-focus ducking, and improves punctuation phrasing. Tap the giant lower half-screen to interrupt; hold and speak to approve (2-second cancelable safety countdown), deny, modify, pick options, or follow up hands-free.
- **Concise Mode & Orb integration**: Enable the auto voice brief toggle under Concise Mode for automatic spoken readouts of replies, approvals, and completed floating-orb phone actions outside full-screen Driving Mode.

### 2. 🎙️ Global Floating Voice Orb × Self-Healing Vision Phone Control
- **One sentence to drive any app on your phone**: Hold the edge voice orb from any screen to ask AI to check your latest message, inspect your stock watchlist, or complete a multi-step check-in (up to 24 steps), and optionally hear the summary read aloud.
- **Faster, sharper, and resilient**:
  - **Single-shot bulk screenshot upload**: Eliminates 30–50 chunk roundtrips over both self-hosted cloud relays and LAN direct via native file-attachment receipts (with seamless chunked fallback on older hosts);
  - **Post-wait visual memory sync & sparse-page snapshots**: Syncs visual context right after `phone_wait` settles and automatically attaches ruled screenshots on sparse or custom-drawn apps; event-driven settle detection and guarded micro-batches cut wait times in half;
  - **Automatic model failover & instant cancellation**: Routes around quota or API faults on the fast control model automatically, while `commandEpoch` fencing aborts in-flight actions and concurrent uploads within seconds when you tap Stop or issue a new command;
  - **Visual numbering, red-crosshair self-correction & zero leaks**: Overlays `1–9` rulers and interactive badges, marks missed taps with a red `⊕` crosshair on retry, and performs single-pass off-main-thread screenshot annotation with explicit `HardwareBuffer` release.
- **Unobtrusive & safe**: One-tap hide/show via Quick Settings tile or notification (background keep-alive stays online), anti-tapjacking avoidance on Android 12+ installers/permission dialogs, Android 14+ foreground microphone support, and strict guardrails aligned with a 30-second high-risk confirmation timeout.

### 3. 🖥️ Live Mac Secondary Screen & Circle-to-Ask AI
- No separate remote-desktop app required: switch monitors, toggle HD/smooth, drive via direct touch or virtual trackpad + shortcuts, **draw red circles and arrows straight on a live bug to ask AI to fix it**, and trigger one-tap sleep, wake, or lock.
- **Pixel-accurate `2x–4x` zoomed taps & right-clicks**: Center-anchor inverse coordinate mapping keeps taps dead-on while zoomed and panned, with multi-monitor edge clamping so the viewport reaches every corner without drifting off-screen; scroll events automatically target the zoomed viewport center.
- **Strict FIFO gesture ordering**: A single-coroutine dispatch queue coalesces rapid trackpad moves and flushes residual deltas synchronously before every click, eliminating out-of-order jumps.

### 4. ⚡ 8.8 MB Pure Native Foundation Built for Heavy Sessions
- Still just **8.8 MB APK** with ~300ms cold start, now including the full `MLNK v1` & QUIC hole-punching stack;
- **Zero-jank hundred-step coding sessions**: Extracts diffs and deliverables off the UI thread with debouncing, indexes tool outputs in `O(1)` with surrogate-safe memory caps, and streams replies with `StringBuilder`, `O(1)` incremental token estimates, 24ms frame coalescing, and Markdown paragraph caching; native text selection stays strictly scoped to message bodies and APK install buttons pin to the top so links never get blocked;
- **Hardened transport & credentials**: Pre-registers `streamId` before opening streams to prevent first-frame race drops, reassembles >4 MiB frames strictly in FIFO order up to 16 MiB, keeps encrypted relay probes running independently alongside LAN direct, enforces 180-second tiered transcription timeouts to prevent duplicate submits, and protects single-use `refresh_token` values with concurrent single-flight rotation and monotonic synchronous persistence;
- **Saturates your self-hosted public relay over 5G/WAN** and shifts seamlessly to [`lan-direct/`](lan-direct/) on the same Wi-Fi, opening high-res images/SVGs/videos/PDF/Office/APKs directly in-app.

<details>
<summary><strong>🔧 Under the Hood for Engineers (v2.1.0 Architecture)</strong></summary>

- **Zero-loss streaming & 16 MiB ordered reassembly**: Pre-registered `streamId` before stream open eliminates initial snapshot races with auto-resync on overflow; per-stream FIFO reassembly prevents ordinary frames from overtaking >4 MiB chunked snapshots, decoding frames up to 16 MiB.
- **Single-flight token rotation & monotonic storage**: Rust client uses read-lock fast-path reuse plus write-lock double-checked single-flight rotation for single-use `refresh_token` values; Android adds a monotonic timestamp guard and synchronous persistence to prevent stale rollback and redundant encrypted writes.
- **Independent relay health & tiered timeouts**: Encrypted relay probes remain active while LAN direct bypass is engaged; speech transcription uses 180-second tiered timeouts distinguishing pre-send vs. post-send failures to avoid non-idempotent retries.
- **Heavy-session rendering pipeline**: Off-main-thread debounced diff/artifact extraction, `O(1)` tool-output hashing with surrogate-safe truncation, `StringBuilder` + `O(1)` incremental token estimation, 24ms coalesced updates, and Markdown paragraph caching; body-scoped selection avoids intercepting file links.
- **Zoom inverse math & FIFO input queue**: Center-anchor inverse mapping, multi-display edge clamping, zoomed-viewport-center scrolling, and a single-coroutine FIFO queue coalescing trackpad moves with zero-delay pre-click flush.
- **Self-healing control & epoch fencing**: Single-shot `result_attachment` transport (automatic 8-way `result_chunk` fallback on legacy hosts), `phone_wait` visual memory sync, sparse-tree auto-screenshots, automatic fast-model failover, `commandEpoch` cancellation of in-flight actions and uploads, and off-thread single-pass screenshot annotation with explicit `HardwareBuffer` release.
- **Zero-extra-cost voice brief pipeline**: Hidden `<!--VOICE_BRIEF-->...<!--/VOICE_BRIEF-->` stripping, `ask_question` voice answers, multi-card combined dictation, `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` focus management, and single-pass WAV encoding.

</details>

---

## Live Android Demo & Screenshots

> Captured on **Android 14** — demonstrating fast reconnect without endless spinners, instant long-session loads, full-speed remote file pulls with built-in video playback, direct in-app APK installation, **live desktop secondary screen with red-circle draw-to-ask AI**, instant camera/audio capture, per-turn `tok/s` receipts, and quota endurance forecasting:

https://github.com/user-attachments/assets/1434b752-8d51-4d99-9b89-46b4298c748f

<br />

<img src="docs/assets/showcase.png" alt="DSH Muscle Go · BSLab Android Screenshots" width="100%" />

---

## 10 Outcomes You Feel Immediately

| Everyday Scenario | Typical Cross-Platform Shell | With DSH Muscle Go · BSLab v2.2.1 |
| :--- | :--- | :--- |
| **1. Footprint & Launch** | 200–300 MB heavy shell, slow boot, high RAM | **8.8 MB APK** — tens of times smaller, ~300ms cold start, minimal RAM footprint |
| **2. Connection Stability** | Endless spinners on reconnect or thread switch | **Zero-loss first frames, 16 MiB ordered reassembly & independent relay probes** alongside LAN direct, with single-flight token rotation |
| **3. Hundred-Step Sessions** | Long threads stutter, lag, or time out | **Off-thread diff/artifact extraction, `O(1)` incremental streaming & Markdown caching** keep hundred-step sessions effortless |
| **4. Remote File Pulls** | Stalls on cellular / WAN networks | **Saturates your self-hosted relay over WAN** and shifts to LAN on the same Wi-Fi; 50 MB resumable transfers & 180s tiered audio timeouts |
| **5. Opening Deliverables** | File paths only; giant images, videos & APKs fail | **Inspect images/SVGs, play videos, read docs/tables & install APKs in-app**, with pinned install buttons and unblocked links |
| **6. Driving Voice Cockpit** | Stare at tiny text or listen to raw file paths | **Voice answers to prompts, one-shot multi-card dictation & 115s auto-submit** with ducking-safe car TTS and zero extra API cost |
| **7. Voice-Orb Phone Control** | Chat-only; cannot operate other apps on your phone | **Single-shot uploads, post-wait visual sync, sparse auto-screenshots, model failover & instant cancel** with strict payment/delete guardrails |
| **8. Live Desktop Screen** | Misaligned zoomed taps; out-of-order gestures | **Pixel-accurate `2x–4x` zoomed taps & strict FIFO trackpad/click ordering**, red-circle draw-to-ask AI, and one-tap sleep/wake/lock |
| **9. Field Media Input** | Heavy audio buffers & cross-session mix-ups | **Snap photos, shoot video, pick media & record audio in the composer** with single-pass WAV encoding and strict session isolation |
| **10. Tablet Stylus, Remote & Workspaces** | Finger-only tapping; dead bottom links; messy sidebar | **Stylus quote basket + all-format numbered annotation + live hover cursor**; **Bluetooth remote voice/approvals/lock-screen wake**; **synced workspace pin/sink + full-length >8192px taps** |

---

## Power-User Tools Included

- **⚡ Per-Turn Speed & Cache Telemetry**: Compact monospace summary under each completed reply showing true `tok/s` (excluding tool execution and approval pauses), color-coded cache hit %, and duration — tap to inspect the full token & latency receipt.
- **🐇 vs 🐢 Quota Pace & Endurance**: Real-time 5-hour / weekly quota pools with a live time baseline and burn-rate endurance forecast.
- **🔒 End-to-End Encrypted & Relay-Independent**: Full end-to-end encryption with host public-key pinning; works over same-Wi-Fi LAN direct or a 5-minute self-hosted Docker relay that never sees plaintext.
- **📱 Native & Private**: Native 4×1 / 4×2 home widgets, lock-screen progress & one-tap approvals, SHA-256 verified one-tap in-app upgrades, zero telemetry, zero analytics SDKs, zero ads.

---

## Quick Start (3 Steps)

1. **Install the APK**: Download the signed `dsh-muscle-go-bslab.apk` (with `dsh-muscle-go-bslab.apk.sha256`) from [GitHub Releases](https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest) and verify via `shasum -a 256 -c dsh-muscle-go-bslab.apk.sha256`.
2. **Set Up Your Host**: Use **Muscle Link v2.6.12 (`dsh-hostd` + [`dsh-muscle-link-bslab`](host-bridge/README.en.md))** above (Windows and all-in-one installer zips are attached to Releases) for zero-cloud LAN discovery, on-demand QUIC hole-punching, QR pairing, and built-in phone-control push. Legacy `ds-harness-remote` hosts remain supported via [`deploy/README.md`](deploy/README.md), [`lan-direct/`](lan-direct/), and [`phone-bridge/README.md`](phone-bridge/README.md).
3. **Pair & Go**: Scan a QR code, paste a `dshmuscle://pair?...` URI, or enter your relay URL and verify the host public-key fingerprint on first connect.

---

<details>
<summary><strong>🛠️ Build from Source</strong></summary>

### Prerequisites
- Rust toolchain + `cargo-ndk` + `aarch64-linux-android` target
- Android SDK (API 36) & NDK (28.x recommended)
- JDK 17

### Build Command
```bash
./scripts/build-android.sh
```
Outputs `dist/dsh-muscle-go-bslab.apk` and `dist/dsh-muscle-go-bslab.apk.sha256`. Release signing reads `DSH_KEYSTORE_PATH`, `DSH_KEYSTORE_PASSWORD`, `DSH_KEY_ALIAS`, and `DSH_KEY_PASSWORD` (or git-ignored local `android/keystore.properties` / `~/.dsh-muscle-go/keystore.properties`).

</details>

---

## Privacy, Security & License

- **Zero Telemetry**: No ad, analytics, or tracking SDKs; credentials and tokens are stored encrypted locally. See [PRIVACY.md](PRIVACY.md) and [SECURITY.md](SECURITY.md).
- **Independence & License**: DSH Muscle Go · BSLab (`com.bslab.dshmuscle`) is independently developed by [BSLab (Baoshi Digital Lab)](https://bslab.cn) under **GNU AGPL-3.0** ([LICENSE](LICENSE)). It is not an official DeepSeek product or a repackaging of another mobile client. Wire encryption and relay frames follow the MIT-licensed **ds-harness-remote** protocol ([LICENSE-ds-harness-remote](LICENSE-ds-harness-remote)); see [NOTICE.md](NOTICE.md).
