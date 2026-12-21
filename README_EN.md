<div align="center">

<img src="docs/assets/banner.png" alt="DSH Muscle Go Banner" width="100%" />

<br />
<br />

[简体中文](README.md) · **English** · [Changelog](CHANGELOG.md) · [BSLab Website](https://bslab.cn)

<h3>Built to fix the 5 real bottlenecks of controlling DeepSeek Harness from Android.</h3>
<p>No endless connection spinners. No waiting 15 seconds for long sessions. Full-speed WAN file pulls limited only by your relay bandwidth. Open every artifact directly in-app. Snap photos, video, or raw audio straight to your desktop agent — all in a <strong>6.0 MB pure-native Rust + Kotlin</strong> APK.</p>

<p>
  <a href="https://github.com/bslab-cn/dsh-muscle-go/releases/latest">
    <img src="https://img.shields.io/github/v/release/bslab-cn/dsh-muscle-go?style=for-the-badge&color=10b981&label=Release" alt="Latest Release" />
  </a>
  <a href="https://github.com/bslab-cn/dsh-muscle-go/releases">
    <img src="https://img.shields.io/github/downloads/bslab-cn/dsh-muscle-go/total?style=for-the-badge&color=0ea5e9&label=Downloads" alt="Downloads" />
  </a>
  <img src="https://img.shields.io/badge/APK-6.0%20MB-34d399?style=for-the-badge" alt="APK Size 6.0 MB" />
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(arm64)-3ddc84?style=for-the-badge&logo=android&logoColor=white" alt="Android 8.0+" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-AGPL--3.0-f59e0b?style=for-the-badge" alt="AGPL-3.0" />
  </a>
  <img src="https://img.shields.io/badge/Telemetry-Zero-a78bfa?style=for-the-badge" alt="Zero Telemetry" />
</p>

<p>
  <a href="https://github.com/bslab-cn/dsh-muscle-go/releases/latest">
    <img src="https://img.shields.io/badge/%E2%AC%87%20Download%20APK%20(v1.2.2)-10b981?style=for-the-badge&logo=android&logoColor=white" height="38" alt="Download APK" />
  </a>
  &nbsp;
  <a href="deploy/README.md">
    <img src="https://img.shields.io/badge/5-Min%20Self--Hosted%20Docker%20Relay-0f172a?style=for-the-badge&logo=docker&logoColor=38bdf8" height="38" alt="Self-Hosted Docker Relay" />
  </a>
</p>

</div>

---

## Why This Exists

Engineers using a phone to drive desktop AI agents don't care about cosmetic eye candy — they care whether the app **actually works when they pull it out of their pocket**. Typical mobile clients hit 5 hard walls in daily work:

1. **Flaky connections & infinite spinners** whenever you switch sessions or return from the background;
2. **Painfully slow long sessions** where opening a 40-turn thread hangs or times out;
3. **Unusable remote file transfers over cellular/WAN** because single-stream chunking stalls on round-trip latency;
4. **Deliverables trapped on the desktop** — huge images crash GPU textures, videos won't play, tables break on narrow screens, and freshly built APKs can't be installed directly;
5. **Clunky multimodal capture** when you just want to snap a photo, record a clip, or send raw audio straight into a session without cross-session mix-ups.

**DSH Muscle Go** re-engineers those 5 bottlenecks from the wire layer up in **Rust + native Kotlin Compose** (6.0 MB APK, zero telemetry, zero vendor lock-in).

---

## 5 Concrete Engineering Fixes & Real Outcomes

| Bottleneck | Typical Behavior | What DSH Muscle Go Does | Real Outcome for You |
| :--- | :--- | :--- | :--- |
| **1. Flaky Links & Endless Spinners** | Subscription cancel races when switching threads; stalled reconnects | Native Rust Noise IK tunnel + race-free session switching + foreground keep-alive + silent refresh on reconnect/resume + LAN / Tailscale / custom relay switching | **Connects fast, stays alive, and resumes immediately when you switch back** |
| **2. Slow Long-Session Loads** | Pulls full thread history & concurrent metadata in one burst | Fetches latest 30 items first + staggers secondary requests + 90s quota throttling + on-demand upward pagination | **Long engineering threads open instantaneously — read and prompt right away** |
| **3. Broken WAN File Pulls** | Sequential single-chunk round trips stall on 5G / WAN RTT | **4-way concurrent FIFO prefetch pipeline** + safe 768 KB relay chunks + **automatic zero-config LAN direct acceleration** on same Wi-Fi | **WAN transfers saturate your relay's real bandwidth (up to 50 MB, cancel anytime); same Wi-Fi switches silently to full-speed LAN** |
| **4. Artifacts You Can't Open on Mobile** | Raw file paths only; giant images OOM; videos & APKs unusable | **Per-session Artifact Wall** + async ≤3072 px GPU-safe image decode + **built-in video player** + portrait card-mode Markdown tables + **one-tap APK installer** | **Inspect generated images, storyboards, videos, docs, code, and install freshly compiled APKs directly inside the app** |
| **5. Friction Sending Field Media** | Dig through file pickers; media uploads bleed across sessions | Composer triggers system camera **photo / video capture, unified gallery & raw audio recording** with strict per-session upload & echo isolation | **Snap a bug, shoot a clip, or send raw voice straight to your desktop agent — zero cross-session leaks** |

---

## Built-In Power-User Utilities

- **⚡ Per-Turn Telemetry & Live Stream Rate**: Compact monospace receipt at the end of every turn showing real `tok/s` (**excluding tool execution & human approval pauses**), color-coded cache hit %, total tokens, and wall time — tap to inspect model, uncached/cache-read/cache-write breakdown, reasoning tokens, TTFT, and steps. Live estimated `~tok/s` runs while streaming; cumulative session cache hit % appears in the quota sheet.
- **🐇 vs 🐢 Quota Pace & Endurance Forecast**: Live 5h/weekly quota pools with an embedded time-elapsed marker and burn-rate endurance prediction.
- **🎯 Remote Desktop Control & Lock-Screen Approval**: Multi-monitor switching, touch/trackpad modes, circle-to-ask screen annotation, voice Freefall commands, remote screen sleep/wake/lock, and lock-screen one-tap tool approvals.
- **🔒 End-to-End Encrypted & Relay-Independent**: `Noise_IK_25519_ChaChaPoly_SHA256` with TOFU host key pinning; works over LAN, Tailscale, or a 5-minute self-hosted Docker relay that never sees plaintext.
- **📱 6.0 MB Native Footprint**: 92% smaller than ~79 MB cross-platform wrappers, millisecond cold start, native 4×1 / 4×2 home widgets, zero telemetry, zero ads.

---

## Quick Start (3 Steps)

1. **Install APK**: Download the signed `dsh-muscle-go.apk` (and `dsh-muscle-go.apk.sha256`) from [GitHub Releases](https://github.com/bslab-cn/dsh-muscle-go/releases/latest) and verify with `shasum -a 256 -c dsh-muscle-go.apk.sha256`.
2. **Prepare Your Host**: Install the open-source `ds-harness-remote` plugin in DeepSeek Harness, then connect via **LAN / Tailscale** or deploy your own relay in 5 minutes with [`deploy/README.md`](deploy/README.md).
3. **Pair & Verify**: Scan QR, paste `dshmuscle://pair?...`, or enter your relay URL and verify the host public-key fingerprint (TOFU).

---

## Architecture

```mermaid
flowchart LR
    subgraph Phone["Native Android Client (DSH Muscle Go · 6.0 MB)"]
        UI["Kotlin Jetpack Compose\nFast 30-msg Open · Artifact Viewer · Snap/Mic · Telemetry"]
        Pipe["4-Way FIFO Pipeline + Automatic LAN Direct"]
        Rust["Rust Core\nNoise IK E2EE + DSHF Framing"]
        UI --> Pipe
        UI --> Rust
        Pipe --> Rust
    end

    subgraph Net["Transport (No Lock-In)"]
        Relay["Self-Hosted Relay / LAN Direct / Tailscale\n(Zero-Knowledge Ciphertext Forwarding)"]
    end

    subgraph PC["Desktop Host (DeepSeek Harness)"]
        Plugin["ds-harness-remote Plugin"]
        Agent["Agent / Subagents / Swarm"]
        Files["Workspace Files / Deliverables / Screen / Terminal"]
        Plugin --> Agent
        Plugin --> Files
    end

    Rust <-->|"Noise_IK_25519_ChaChaPoly_SHA256"| Relay
    Relay <-->|"E2E Encrypted Tunnel"| Plugin
```

---

<details>
<summary><strong>🛠️ Build from Source (Rust + Android)</strong></summary>

### Prerequisites
- Rust toolchain + `cargo-ndk` + `aarch64-linux-android` target
- Android SDK (API 36) & NDK (28.x recommended)
- JDK 17

### Build Command
```bash
./scripts/build-android.sh
```
Outputs `dist/dsh-muscle-go.apk` and `dist/dsh-muscle-go.apk.sha256`. Configure `DSH_KEYSTORE_PATH`, `DSH_KEYSTORE_PASSWORD`, `DSH_KEY_ALIAS`, and `DSH_KEY_PASSWORD` for release signing (or local `android/keystore.properties` / `~/.dsh-muscle-go/keystore.properties`, both git-ignored).

</details>

---

## Privacy, Security & License

- **Zero Telemetry**: No ad, analytics, or crash SDKs; credentials and rotating refresh tokens are encrypted locally via Android `EncryptedSharedPreferences`. See [PRIVACY.md](PRIVACY.md) and [SECURITY.md](SECURITY.md).
- **Independence & License**: DSH Muscle Go (`com.bslab.dshmuscle`) is independently developed by [BSLab (Baoshi Digital Lab)](https://bslab.cn) under **GNU AGPL-3.0** ([LICENSE](LICENSE)). It is not an official DeepSeek product or a repackaging of another client. Wire encryption and relay control frames follow the MIT-licensed **ds-harness-remote** protocol ([LICENSE-ds-harness-remote](LICENSE-ds-harness-remote)); see [NOTICE.md](NOTICE.md).
