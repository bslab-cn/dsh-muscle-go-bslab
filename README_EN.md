<div align="center">

<img src="docs/assets/banner.png" alt="DSH Muscle Go · BSLab Banner" width="100%" />

<br />
<br />

<h1>DSH Muscle Go · BSLab</h1>

[简体中文](README.md) · **English** · [Changelog](CHANGELOG.md) · [BSLab Website](https://bslab.cn)

<sub><em>Formerly <code>dsh-muscle-go</code>, renamed to <code>dsh-muscle-go-bslab</code> to align with the BSLab <code>-bslab</code> suite. Old links redirect automatically, and Android package ID <code>com.bslab.dshmuscle</code> stays unchanged for seamless in-place upgrades.</em></sub>

<h3>6.5 MB pure native Android client vs 250 MB heavy shells — live Mac secondary screen, floating-orb vision phone control &amp; zero-extra-cost driving voice cockpit, all in your pocket.</h3>
<p>Just <strong>6.5 MB APK</strong>, ~300ms cold start, zero cross-platform bloat. <strong>v2.0.0 Milestone</strong> turns your phone into an all-in-one pocket AI cockpit: <strong>hands-free Driving Mode that distills long answers into crisp spoken briefings with zero extra API billing</strong>; <strong>global floating voice orb that sees your phone screen, self-corrects missed taps, and runs multi-step actions across apps</strong>; <strong>live Mac secondary screen where you circle a bug and send it straight to AI</strong>; plus full-speed self-hosted cloud relay and automatic same-Wi-Fi LAN acceleration. Free, open source, end-to-end encrypted, zero telemetry.</p>

<p>
  <a href="https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest">
    <img src="https://img.shields.io/github/v/release/bslab-cn/dsh-muscle-go-bslab?style=for-the-badge&color=10b981&label=Release" alt="Latest Release" />
  </a>
  <a href="https://github.com/bslab-cn/dsh-muscle-go-bslab/releases">
    <img src="https://img.shields.io/github/downloads/bslab-cn/dsh-muscle-go-bslab/total?style=for-the-badge&color=0ea5e9&label=Downloads" alt="Downloads" />
  </a>
  <img src="https://img.shields.io/badge/APK-6.5%20MB%20(vs%20200--300%20MB)-34d399?style=for-the-badge" alt="APK Size 6.5 MB" />
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(arm64)-3ddc84?style=for-the-badge&logo=android&logoColor=white" alt="Android 8.0+" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-AGPL--3.0-f59e0b?style=for-the-badge" alt="AGPL-3.0" />
  </a>
  <img src="https://img.shields.io/badge/Telemetry-Zero-a78bfa?style=for-the-badge" alt="Zero Telemetry" />
</p>

<p>
  <a href="https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest">
    <img src="https://img.shields.io/badge/%E2%AC%87%20Download%20APK%20(v2.0.0)-10b981?style=for-the-badge&logo=android&logoColor=white" height="38" alt="Download APK v2.0.0" />
  </a>
  &nbsp;
  <a href="deploy/README.md">
    <img src="https://img.shields.io/badge/5-Min%20Self--Hosted%20Docker%20Relay-0f172a?style=for-the-badge&logo=docker&logoColor=38bdf8" height="38" alt="Self-Hosted Docker Relay" />
  </a>
</p>

</div>

---

## v2.0.0 Milestone: From Remote Chat Client to Pocket AI Cockpit

Four headline capabilities you feel the moment you install `v2.0.0`:

### 1. 🚗 Hands-Free Driving & Walking Voice Briefing Mode (Zero Extra API Cost)
- **Hear the point in 3 sentences — no staring at walls of text**: Tap the car icon in the chat top bar to launch the high-contrast, keep-screen-on Driving Cockpit (your full detailed Markdown stays untouched in chat). Instead of reading file paths and hashes aloud or blindly truncating the first line, replies are delivered as a crisp spoken briefing covering the conclusion, any risks, and numbered choices with the recommended option.
- **Zero extra API billing**: Your active session model appends a hidden spoken summary in the exact same turn (cleanly stripped from bubbles and live streaming text — instant playback with zero wait and zero extra model calls). Older history messages fall back to instant on-device structured extraction.
- **Car-friendly ducking TTS & half-screen blind voice pad**: Offline native Android `TextToSpeech` gently ducks Bluetooth/car music while speaking and restores volume immediately after, with `1.0x / 1.15x / 1.3x` rate presets. Tap the giant lower half-screen to interrupt speech; hold and speak to approve (with a 2-second cancelable safety countdown), deny, modify, pick `[1]/[2]`, or continue the conversation hands-free.
- **Concise Mode & Orb integration**: Enable the auto voice brief toggle under Concise Mode to get automatic spoken readouts for replies, approvals, and completed floating-orb phone actions even outside full-screen Driving Mode.

### 2. 🎙️ Global Floating Voice Orb × High-Speed Vision Phone Control
- **One sentence to drive any app on your phone**: Hold the edge voice orb from any screen to ask AI to check your latest message, inspect your stock watchlist, or complete a multi-step check-in (up to 24 steps), and optionally hear the summary read aloud.
- **Major leap in speed and precision**:
  - **Single-shot bulk screenshot upload**: Eliminates 30–50 chunk roundtrips over both self-hosted cloud relays and LAN direct via native file-attachment receipts (with seamless chunked fallback on older hosts);
  - **Event-driven UI settle & batch chains**: Advances the instant the screen stabilizes instead of blind sleeps, and runs deterministic multi-step chains (tap search → type → submit) in a single turn;
  - **Visual numbering + red-crosshair self-correction**: Screenshots overlay `1–9` rulers and non-overlapping interactive badges; if a tap misses on a mini-program or WebView, the next frame marks the previous tap with a red `⊕` crosshair for instant correction, backed by `16×16` perceptual pixel-change detection.
- **Unobtrusive & safe**: One-tap hide/show via Quick Settings tile or notification (background keep-alive stays online), automatic anti-tapjacking avoidance on Android 12+ PackageInstaller/permission dialogs, Android 14+ foreground microphone support, and strict confirmation guardrails on payments, transfers, orders, deletions, and uninstalls.

### 3. 🖥️ Live Mac Secondary Screen & Circle-to-Ask AI
- No separate remote-desktop app required: switch monitors, toggle HD/smooth, drive via direct touch or virtual trackpad + shortcuts, **draw red circles and arrows straight on a live bug to ask AI to fix it**, and trigger one-tap sleep, wake, or lock.

### 4. ⚡ 6.5 MB Pure Native Foundation
- Still just **6.5 MB APK** with ~300ms cold start and instant long-session loads;
- **Saturates your self-hosted public relay bandwidth over 5G/WAN**, automatically switches to full-speed same-Wi-Fi [`lan-direct/`](lan-direct/) at home/office, opens high-res images/SVGs/videos/PDF/Office/APKs directly in-app, and tracks true per-turn `tok/s` and quota endurance.

<details>
<summary><strong>🔧 Under the Hood for Engineers (v2.0.0 Architecture)</strong></summary>

- **Single-shot attachment transport (`result_attachment`)**: `/phone-bridge` declares `input.attachments = true`; large trees and screenshots upload once via `fileUploads/upload` and pass a file receipt (automatic fallback to 8-way concurrent `result_chunk` on legacy hosts).
- **Event-driven UI quiescence (`waitForUiSettle`)**: Observes `TYPE_WINDOW_STATE_CHANGED` / `TYPE_WINDOW_CONTENT_CHANGED` settle timestamps (~90ms on crisp screens, bounded wait on slow mini-programs).
- **3-layer visual grounding + perceptual diff**: Unified physical full-screen metrics (`WindowManager.maximumWindowMetrics`), `1–9` coordinate rulers, collision-avoided Set-of-Mark `[1][2]...` badges, red `⊕` last-tap marker on stuck retries, and `16×16` luminance hash `pixelSig`.
- **Guarded micro-batching (`phone_act_batch`)**: Executes 1–5 deterministic actions per roundtrip with per-step `PhoneControlGuard` evaluation and immediate abort on unexpected package switches or errors.
- **Zero-extra-cost voice brief pipeline**: Hidden `<!--VOICE_BRIEF-->...<!--/VOICE_BRIEF-->` extraction + streaming/bubble sanitizer + `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` focus management + structured offline fallback.

</details>

---

## Live Android Demo & Screenshots

> Captured on **Android 14** — demonstrating fast reconnect without endless spinners, instant long-session loads, full-speed remote file pulls with built-in video playback, direct in-app APK installation, **live desktop secondary screen with red-circle draw-to-ask AI**, instant camera/audio capture, per-turn `tok/s` receipts, and quota endurance forecasting:

https://github.com/user-attachments/assets/1434b752-8d51-4d99-9b89-46b4298c748f

<br />

<img src="docs/assets/showcase.png" alt="DSH Muscle Go · BSLab Android Screenshots" width="100%" />

---

## 9 Outcomes You Feel Immediately

| Everyday Scenario | Typical Cross-Platform Shell | With DSH Muscle Go · BSLab v2.0.0 |
| :--- | :--- | :--- |
| **1. Footprint & Launch** | 200–300 MB heavy shell, slow boot, high RAM | **6.5 MB APK** — tens of times smaller, ~300ms cold start, minimal RAM footprint |
| **2. Connection Stability** | Endless spinners on reconnect or thread switch | **Connects fast and stays alive** — swap seamlessly between self-hosted cloud relays and same-Wi-Fi LAN direct |
| **3. Long Sessions** | Multi-turn threads lag or time out on open | **Long sessions open instantly** — read the latest output and reply right away, load older history on demand |
| **4. Remote File Pulls** | Stalls on cellular / WAN networks | **Saturates your self-hosted relay over WAN** and shifts automatically to full-speed LAN on the same Wi-Fi; 50 MB transfers with resume & cancel |
| **5. Opening Deliverables** | File paths only; giant images, videos & APKs fail | **Inspect large images & SVGs, play videos, read Markdown/PDF/Office docs & mobile tables, and install freshly built APKs right inside the app** |
| **6. Driving Voice Cockpit** | Stare at tiny text or listen to raw file paths | **One-tap full-screen Driving Mode distills long replies into crisp spoken briefings with zero extra API cost; hold the lower half-screen to approve, pick options, or follow up hands-free** |
| **7. Voice-Orb Phone Control** | Chat-only; cannot operate other apps on your phone | **Hold the edge voice orb and let AI inspect the screen & drive multi-step actions** with single-shot bulk upload, visual numbering, red-crosshair self-correction, batch chains, and strict payment/delete guardrails |
| **8. Live Desktop Screen** | Chat-only blind control; requires extra remote-desktop apps | **Built-in live secondary screen for your Mac**: multi-monitor switch, direct touch/trackpad, **draw red circles/arrows straight on the live desktop to ask AI**, plus one-tap sleep/wake/lock |
| **9. Field Media Input** | Dig through system pickers; cross-session mix-ups | **Snap photos, shoot video, pick media, or record raw audio straight from the composer** into your desktop agent with strict per-session isolation |

---

## Power-User Tools Included

- **⚡ Per-Turn Speed & Cache Telemetry**: Compact monospace summary under each completed reply showing true `tok/s` (excluding tool execution and approval pauses), color-coded cache hit %, and duration — tap to inspect the full token & latency receipt.
- **🐇 vs 🐢 Quota Pace & Endurance**: Real-time 5-hour / weekly quota pools with a live time baseline and burn-rate endurance forecast.
- **🔒 End-to-End Encrypted & Relay-Independent**: Full end-to-end encryption with host public-key pinning; works over same-Wi-Fi LAN direct or a 5-minute self-hosted Docker relay that never sees plaintext.
- **📱 Native & Private**: Native 4×1 / 4×2 home widgets, lock-screen progress & one-tap approvals, SHA-256 verified one-tap in-app upgrades, zero telemetry, zero analytics SDKs, zero ads.

---

## Quick Start (3 Steps)

1. **Install the APK**: Download the signed `dsh-muscle-go-bslab.apk` (with `dsh-muscle-go-bslab.apk.sha256`) from [GitHub Releases](https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest) and verify via `shasum -a 256 -c dsh-muscle-go-bslab.apk.sha256`.
2. **Set Up Your Host**: Install the open-source `ds-harness-remote` plugin on your DeepSeek Harness desktop host, then deploy your own low-latency relay in 5 minutes with [`deploy/README.md`](deploy/README.md) and optionally add [`lan-direct/`](lan-direct/) for automatic full-speed same-Wi-Fi bypass. To enable floating voice-orb AI phone control, also enable [`phone-bridge/`](phone-bridge/README.md).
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
