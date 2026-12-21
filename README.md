<div align="center">

<img src="docs/assets/banner.png" alt="DSH Muscle Go Banner" width="100%" />

<br />
<br />

**简体中文** · [English](README_EN.md) · [更新日志](CHANGELOG.md) · [BSLab 官网](https://bslab.cn)

<h3>专治手机远程用 DSH 的 5 个真痛点：不转圈、长会话秒开、外网满速拉文件、成果直接点开看、随手拍录喂 AI。</h3>
<p>6.0 MB 纯原生 Rust 底座 + Kotlin Compose，删掉一切拖慢速度的跨端壳子，用工程手段把连接、加载、传输、交付和输入链路逐条打穿。免费开源、零遥测、不绑中转。</p>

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
    <img src="https://img.shields.io/badge/%E2%AC%87%20%E7%AB%8B%E5%8D%B3%E4%B8%8B%E8%BD%BD%20APK%20(v1.2.2)-10b981?style=for-the-badge&logo=android&logoColor=white" height="38" alt="立即下载 APK" />
  </a>
  &nbsp;
  <a href="deploy/README.md">
    <img src="https://img.shields.io/badge/5%20%E5%88%86%E9%92%9F%20Docker%20%E8%87%AA%E5%BB%BA%E4%B8%AD%E8%BD%AC-0f172a?style=for-the-badge&logo=docker&logoColor=38bdf8" height="38" alt="Docker 自建中转" />
  </a>
</p>

</div>

---

## 为什么做这个客户端？

手机远程控电脑跑 AI，极客根本不关心花里胡哨的皮肤，真正在意的是**掏出手机那一刻能不能干活**。之前用常规手机端，天天踩 5 个死穴：

1. **连接极不稳定，动不动一直转圈圈**，切个会话或切回前台就卡死；
2. **长 Session 读半天打不开**，几十轮的工程会话点进去干等十几秒甚至超时；
3. **外网基本拉不动文件**，单线程一帧一帧等往返，拉张大图或视频直接卡死；
4. **AI 做完的成果在手机上打不开**，大图爆显存、视频播不了、表格挤成乱码、编好的 APK 装不了，最后还得跑回电脑看；
5. **想随手拍张照、录段视频或录段原声喂给 AI 麻烦得要命**，传着传着还容易串会话。

**DSH Muscle Go** 就是把这 5 个卡点一条一条拆到底层重写后的结果——不堆壳子，**6.0 MB 纯原生**，直接给你能落地的速度与稳定性。

---

## 实打实的 5 项工程优化与最终结果

| 痛点场景 | 常见做法的结果 | DSH Muscle Go 的做法 | 最终你能得到的结果 |
| :--- | :--- | :--- | :--- |
| **1. 连不上、切会话一直转圈** | 订阅竞态取消、回前台失联、卡死转圈 | Rust 原生 Noise IK 隧道 + 消除切会话订阅竞态 + 前台保活与重连/回前台静默刷新 + 支持局域网 / Tailscale / 自建中转切换 | **秒连、不莫名转圈，切后台切会话回来立刻接着干活** |
| **2. 长 Session 加载极慢** | 一次灌入整条历史 + 并发抢占接口，点开干等 | 首屏仅拉最近 30 条 + 附带请求错峰 + 配额 90s 节流 + 向上按需分页 | **几十轮的超长会话点开首屏秒出，立刻能看、能发指令** |
| **3. 外网拉文件基本不可用** | 单路串行分块，5G/外网高延迟下全程空转 | **4 路并发 FIFO 流水线预取** + 768KB 安全分片 + **同 WiFi 自动无感切局域网直连** | **外网跑满你中转服务器的带宽上限（中转有多快拉多快），同 WiFi 直接局域网满速；支持 50 MB 大文件且随时一键取消** |
| **4. 产出成果在手机上看不了** | 只有纯路径文本，大图崩、视频放不了、表格错乱 | **本会话产出物文件墙** + 大图 ≤3072px 异步防爆显存解码 + **内置视频播放器** + 竖屏 Markdown 逐行卡片表格 + **APK 直达系统安装器** | **AI 做完的图片、分镜、视频、文档、代码、甚至编译出的 APK，在软件里直接点开看、直接播、直接装，不用回电脑** |
| **5. 现场素材不好喂给 AI** | 只能切回相册翻文件，音视频发不出或跨会话串台 | 输入框直接调起系统相机**拍照 / 独立录像 / 统一相册 / 原声录音** + 跨会话上传与回显严格隔离 | **遇到报错、实物、屏幕或想法，随手拍/录/说直接混发给电脑端 AI，绝不串会话** |

---

## 顺手做透的硬核效率能力

解决完上面 5 个底层刚需之后，我们还把重度日常真用得上的工程工具一并集成进来了：

- **⚡ 每轮性能遥测 & 流式实时速率**：每轮任务结束自动在回复底部给出精确 `tok/s`（**自动剔除工具执行与人工审批等待时间**）、缓存命中率色温（`≥80%` 绿 / `40–79%` 琥珀）与总耗时；点击展开模型名、新输入 / 缓存命中 / 缓存写入、输出与思考 Token、首字延迟（TTFT）与步数账单；生成中同步跳动实时估算速率，顶部额度面板统计整会话累计缓存命中率。
- **🐇 vs 🐢 龟兔赛跑额度续航**：直读多模型 5 小时 / 周池真实余量，进度条叠加时间基准线，直接算按当前消耗节奏还能撑多久。
- **🎯 电脑副屏直控 + 锁屏一键审批**：支持多屏切换、触控/触控板双模式、直接在电脑画面上画圈标注问 AI、语音直发 Freefall 指令、电脑一键息屏/亮屏/锁屏；后台运行中在锁屏显示实时进度，高危工具审批锁屏一键放行或拒绝。
- **🔒 全链路端到端加密，拒绝锁死**：严格实现 `Noise_IK_25519_ChaChaPoly_SHA256` 端到端加密与主机公钥指纹固定（TOFU），支持局域网直连、Tailscale 与 5 分钟 Docker 自建中转，中转节点全程只见密文、无法解密任何对话或文件。
- **📱 极客友好小体积**：全功能仅 **6.0 MB**（相比 ~79 MB 跨端套壳瘦身 92%），冷启动快、后台内存占用低，附带原生 4×1 / 4×2 桌面小组件，零遥测、零统计 SDK、零广告。

---

## 3 步用起来

1. **下载正式版 APK**：前往 [GitHub Releases](https://github.com/bslab-cn/dsh-muscle-go/releases/latest) 下载 `dsh-muscle-go.apk`（附带 `dsh-muscle-go.apk.sha256`，可用 `shasum -a 256 -c` 核验）。
2. **电脑端配好通道**：在 DeepSeek Harness 电脑端安装开源插件 `ds-harness-remote`，按你的网络任选一种：
   - **同局域网 / Tailscale**：零中转直接连；
   - **外网稳定高速自建中转**：参照 [`deploy/README.md`](deploy/README.md) 5 分钟 Docker 跑起来，外网拉文件速度完全取决于你的服务器带宽。
3. **扫码或剪贴板一键配对**：在 App 登录页扫码、粘贴 `dshmuscle://pair?...` 或填入中转地址登录，首次核对主机公钥指纹即可直接干活。

---

## 系统架构

```mermaid
flowchart LR
    subgraph Phone["Android 原生端（DSH Muscle Go · 6.0 MB）"]
        UI["Kotlin Jetpack Compose\n首屏30条秒开 · 成果直开 · 拍录直传 · 遥测"]
        Pipe["4 路 FIFO 流水线 + 同 WiFi 局域网直连"]
        Rust["Rust 通信底座\nNoise IK 端到端加密 + DSHF 分片"]
        UI --> Pipe
        UI --> Rust
        Pipe --> Rust
    end

    subgraph Net["传输通道（不绑死）"]
        Relay["自建中转 / 局域网直连 / Tailscale\n（密文透传，中转无法解密）"]
    end

    subgraph PC["电脑端（DeepSeek Harness）"]
        Plugin["ds-harness-remote 插件"]
        Agent["Agent / 子智能体 / Swarm"]
        Files["工作区文件 / 产出物 / 副屏 / 终端"]
        Plugin --> Agent
        Plugin --> Files
    end

    Rust <-->|"Noise_IK_25519_ChaChaPoly_SHA256"| Relay
    Relay <-->|"端到端加密通道"| Plugin
```

---

<details>
<summary><strong>📦 展开查看其余完整功能（工作台 / 运维 / 辅助功能）</strong></summary>

- **会话与检索**：全部会话平铺与未读高亮、置顶、归档、重命名、分叉、全文搜索、长按/选段自由划词引用、交互式快捷选择卡、下一步预测胶囊。
- **开发与运维**：子智能体 / Swarm 状态监控、连续工具调用单框滚动、红绿代码 Diff、远程终端、电脑维护页、后台作业/定时任务/MCP 联动、连接保活一键诊断。
- **输出与分享**：原生中文朗读（TTS）、回复高清长图导出、系统分享菜单直接投递文件到工作区。
- **个性选项**：多套浅深双模配色与自定义主题包导入/电脑一键同步、原生 4×1 / 4×2 桌面小组件、触感反馈开关。

</details>

<details>
<summary><strong>🛠️ 展开查看从源码自行构建（Rust + Android）</strong></summary>

### 环境要求
- Rust 工具链 + `cargo-ndk` + `aarch64-linux-android` target
- Android SDK（API 36）与 NDK（推荐 28.x）
- JDK 17

### 一键构建
```bash
./scripts/build-android.sh
```
输出 `dist/dsh-muscle-go.apk` 与 `dist/dsh-muscle-go.apk.sha256`。

### 正式签名配置
支持 CI 环境变量 `DSH_KEYSTORE_PATH`、`DSH_KEYSTORE_PASSWORD`、`DSH_KEY_ALIAS`、`DSH_KEY_PASSWORD`，或本地 `android/keystore.properties` / `~/.dsh-muscle-go/keystore.properties`（已列入 `.gitignore`）。架构对接详见 [docs/UI-HANDOFF.md](docs/UI-HANDOFF.md)。

</details>

---

## 隐私、安全与开源协议

- **零遥测**：无任何广告、统计或追踪 SDK；凭证与轮换令牌采用 Android `EncryptedSharedPreferences` 本地加密存储，详见 [PRIVACY.md](PRIVACY.md) 与 [SECURITY.md](SECURITY.md)。
- **独立性与协议**：DSH Muscle Go（`com.bslab.dshmuscle`）由 [BSLab 宝世数字实验室](https://bslab.cn) 独立开发，以 **GNU AGPL-3.0** 协议开源（[LICENSE](LICENSE)），非 DeepSeek 官方产品，亦非其他移动客户端的换壳或打包版本。通信层遵循 MIT 开源的 **ds-harness-remote** 协议（[LICENSE-ds-harness-remote](LICENSE-ds-harness-remote)），详情见 [NOTICE.md](NOTICE.md)。
