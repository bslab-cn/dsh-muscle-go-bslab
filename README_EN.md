<div align="center">

<img src="docs/assets/banner.png" alt="DSH Muscle Go -bslab Banner" width="100%" />

<br />
<br />

<h1>DSH Muscle Go -bslab</h1>

[简体中文](README.md) · **English** · [Changelog](CHANGELOG.md) · [BSLab Website](https://bslab.cn)

<sub><em>Formerly <code>dsh-muscle-go</code>, renamed to <code>dsh-muscle-go-bslab</code> to align with the BSLab <code>-bslab</code> suite. Old links redirect automatically, and Android package ID <code>com.bslab.dshmuscle</code> stays unchanged for seamless in-place upgrades.</em></sub>

<h3>6.2 MiB pure native vs typical 200–300 MB cross-platform shells — fast links, instant sessions, full-speed pulls &amp; built-in live Mac secondary screen.</h3>
<p>Just <strong>6.2 MiB APK</strong> (<strong>8.2 MiB unzipped</strong>). Instant reconnect with no endless spinners, instant long-session loads, full-speed WAN file pulls limited only by your relay bandwidth, direct in-app viewing for every deliverable, <strong>built-in live desktop secondary screen (multi-monitor, direct touch/trackpad, circle-to-ask AI, voice control &amp; remote sleep/lock)</strong>, and instant camera/audio capture. Free, open source, end-to-end encrypted, zero telemetry.</p>

<p>
  <a href="https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest">
    <img src="https://img.shields.io/github/v/release/bslab-cn/dsh-muscle-go-bslab?style=for-the-badge&color=10b981&label=Release" alt="Latest Release" />
  </a>
  <a href="https://github.com/bslab-cn/dsh-muscle-go-bslab/releases">
    <img src="https://img.shields.io/github/downloads/bslab-cn/dsh-muscle-go-bslab/total?style=for-the-badge&color=0ea5e9&label=Downloads" alt="Downloads" />
  </a>
  <img src="https://img.shields.io/badge/APK-6.2%20MiB-34d399?style=for-the-badge" alt="APK Size 6.2 MiB" />
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(arm64)-3ddc84?style=for-the-badge&logo=android&logoColor=white" alt="Android 8.0+" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-AGPL--3.0-f59e0b?style=for-the-badge" alt="AGPL-3.0" />
  </a>
  <img src="https://img.shields.io/badge/Telemetry-Zero-a78bfa?style=for-the-badge" alt="Zero Telemetry" />
</p>

<p>
  <a href="https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest">
    <img src="https://img.shields.io/badge/%E2%AC%87%20Download%20APK%20(v1.2.14)-10b981?style=for-the-badge&logo=android&logoColor=white" height="38" alt="Download APK" />
  </a>
  &nbsp;
  <a href="deploy/README.md">
    <img src="https://img.shields.io/badge/5-Min%20Self--Hosted%20Docker%20Relay-0f172a?style=for-the-badge&logo=docker&logoColor=38bdf8" height="38" alt="Self-Hosted Docker Relay" />
  </a>
</p>

</div>

---

## What's new in 1.2.14

Choose answers independently and submit them together. Open Markdown and text files in the app, export full conversations, and resume interrupted downloads. The compact composer keeps drafts and multiline input. Approvals are available in notifications and the home screen widget. The optional floating capsule shows progress over other apps.

To restart desktop DSH from your phone, first update the [desktop plugin to 0.13.0 or later](https://github.com/bslab-cn/dsh-quota-gemini-bslab/releases/tag/v0.13.0). Older versions may close DSH without reopening it. Try the first restart while you have access to the computer.

## Live Android Demo & Screenshots

> Captured on **Android 14** running the signed `v1.2.6` release (`6.0 MB` APK) — demonstrating fast reconnect without endless spinners, instant long-session loads, full-speed remote file pulls with built-in video playback, direct in-app APK installation, **live desktop secondary screen with red-circle draw-to-ask AI**, instant camera/audio capture, per-turn `tok/s` receipts, and quota endurance forecasting:

https://github.com/user-attachments/assets/1434b752-8d51-4d99-9b89-46b4298c748f

<br />

<img src="docs/assets/showcase.png" alt="DSH Muscle Go -bslab Android Screenshots" width="100%" />

---

## Why DSH Muscle Go -bslab?

Driving your desktop AI agents from Android shouldn't feel sluggish or fragile. Typical cross-platform shell clients suffer from 7 everyday frustrations:

1. **Massive 200–300 MB footprint** — slow cold starts, heavy memory usage, and frequent background kills;
2. **Flaky links & endless spinners** whenever you switch sessions or come back from the background;
3. **Slow long sessions** that hang for seconds or time out on multi-turn engineering threads;
4. **Unusable WAN file pulls** that stall or fail over cellular networks;
5. **Artifacts trapped on desktop** — giant images crash, videos won't play, tables wrap poorly, and compiled APKs can't be installed directly;
6. **Blind chat with no desktop screen** — whenever you need to inspect a desktop window, dismiss a dialog, or circle a UI bug for your AI, you have to juggle a separate remote-desktop app;
7. **Clunky field capture** when you want to snap a photo, shoot a quick video, or send raw audio straight into the active session.

**DSH Muscle Go -bslab** drops the cross-platform shell completely — shipping as a **6.2 MiB native APK (8.2 MiB unzipped)** focused purely on fast, dependable daily work.

---

## 7 Outcomes You Feel Immediately

| Everyday Scenario | Typical Cross-Platform Shell | With DSH Muscle Go -bslab |
| :--- | :--- | :--- |
| **1. Footprint & Launch** | 200–300 MB heavy shell, slow boot, high RAM | **6.2 MiB APK (8.2 MiB unzipped)** — tens of times smaller, instant startup, minimal memory footprint |
| **2. Connection Stability** | Endless spinners on reconnect or thread switch | **Connects fast and stays alive** — switch sessions or return from background and keep working; swap freely between LAN, Tailscale, and self-hosted relays |
| **3. Long Sessions** | Multi-turn threads lag or time out on open | **Long sessions open instantly** — read the latest output and send prompts right away, load older history on demand |
| **4. Remote File Pulls** | Stalls on cellular / WAN networks | **Saturates your relay's real bandwidth over WAN** (as fast as your relay can push), and automatically shifts to full-speed LAN on the same Wi-Fi; supports 50 MB transfers with instant cancel |
| **5. Opening Deliverables** | File paths only; giant images, videos & APKs fail | **Inspect large images & SVGs, play generated videos, read formatted docs & mobile-friendly tables, and install freshly built APKs directly inside the app** |
| **6. Live Desktop Secondary Screen** | Chat-only blind control; requires extra remote-desktop apps | **Built-in live secondary screen for your Mac**: switch monitors, toggle HD/smooth, drive via direct touch or virtual trackpad + shortcuts, **draw red circles/arrows straight on the live desktop to ask AI**, voice-control desktop actions, and one-tap sleep/wake/lock |
| **7. Field Media Input** | Dig through system pickers; cross-session mix-ups | **Snap photos, shoot video, pick media, or record raw audio straight from the composer** into your desktop agent with strict per-session isolation |

---

## Power-User Tools Included

- **⚡ Per-Turn Speed & Cache Telemetry**: Compact monospace summary under each completed reply showing true `tok/s` (excluding tool execution and approval pauses), color-coded cache hit %, and duration — tap to inspect the full token & latency receipt. Live stream rate ticks while generating, and cumulative session cache hit % appears in the quota sheet.
- **🐇 vs 🐢 Quota Pace & Endurance**: Real-time 5-hour / weekly quota pools with a live time baseline and burn-rate endurance forecast.
- **🎯 Remote Desktop & Lock-Screen Approvals**: Multi-monitor switching, direct touch / trackpad modes, circle-to-ask screen annotation, voice desktop commands, remote sleep/wake/lock, and one-tap lock-screen tool approvals.
- **🔒 End-to-End Encrypted & Relay-Independent**: Full end-to-end encryption with host public-key pinning; works over LAN, Tailscale, or a 5-minute self-hosted Docker relay that never sees plaintext.
- **📱 Native & Private**: Native 4×1 / 4×2 home widgets for live status & pending approvals; built-in zero-dependency auto-update checks, background notifications, and SHA-256 verified one-tap in-app upgrades; zero telemetry, zero analytics SDKs, zero ads.

---

## Quick Start (3 Steps)

1. **Install the APK**: Download the signed `dsh-muscle-go-bslab.apk` (with `dsh-muscle-go-bslab.apk.sha256`) from [GitHub Releases](https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest) and verify via `shasum -a 256 -c dsh-muscle-go-bslab.apk.sha256`.
2. **Set Up Your Host**: Install the open-source `ds-harness-remote` plugin on your DeepSeek Harness desktop host, then connect via **LAN / Tailscale** or deploy your own relay in 5 minutes with [`deploy/README.md`](deploy/README.md).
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

- **Zero Telemetry**: No ads, analytics, or crash SDKs; credentials and tokens are stored encrypted locally on-device. See [PRIVACY.md](PRIVACY.md) and [SECURITY.md](SECURITY.md).
- **Independence & License**: DSH Muscle Go -bslab (`com.bslab.dshmuscle`) is independently developed by [BSLab (Baoshi Digital Lab)](https://bslab.cn) under **GNU AGPL-3.0** ([LICENSE](LICENSE)). It is not an official DeepSeek product or a repackaging of another mobile client. Wire encryption and relay frames follow the MIT-licensed **ds-harness-remote** protocol ([LICENSE-ds-harness-remote](LICENSE-ds-harness-remote)); see [NOTICE.md](NOTICE.md).
