<div align="center">

<img src="docs/assets/banner.png" alt="DSH Muscle Go · BSLab Banner" width="100%" />

<br />
<br />

<h1>DSH Muscle Go · BSLab</h1>

**简体中文** · [English](README_EN.md) · [更新日志](CHANGELOG.md) · [BSLab 官网](https://bslab.cn)

<sub><em>原仓库 <code>dsh-muscle-go</code> 已统一更名为 <code>dsh-muscle-go-bslab</code>（BSLab 系列）；旧链接自动 301 跳转，底层包名 <code>com.bslab.dshmuscle</code> 不变，已装手机可直接覆盖升级。</em></sub>

<h3>同类跨端重壳动辄 200–300 MB，这个纯原生只要 6.5 MB——集电脑副屏直控、全局悬浮语音球 AI 视觉控机、局域网直连满速于一体。</h3>
<p>安装包仅 <strong>6.5 MB</strong>，纯原生无重壳、冷启秒开；实打实解决连接不稳、长 Session 等待、外网传大文件、手机直开成果、现场拍录喂 AI、<strong>手机秒变电脑实时副屏（多屏切换 / 触控板直控 / 红圈标注直发 AI / 语音控电脑 / 一键息屏锁屏）</strong>，以及全新 <strong>v1.3.0 全局悬浮语音球与 AI 带标尺视觉控机（按住说话跨应用多步操机、自动看屏纠偏、快捷磁贴一键隐藏）</strong>。免费开源、端到端加密、零遥测、不绑中转。</p>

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
    <img src="https://img.shields.io/badge/%E2%AC%87%20%E7%AB%8B%E5%8D%B3%E4%B8%8B%E8%BD%BD%20APK%20(v1.3.0)-10b981?style=for-the-badge&logo=android&logoColor=white" height="38" alt="立即下载 APK" />
  </a>
  &nbsp;
  <a href="deploy/README.md">
    <img src="https://img.shields.io/badge/5%20%E5%88%86%E9%92%9F%20Docker%20%E8%87%AA%E5%BB%BA%E4%B8%AD%E8%BD%AC-0f172a?style=for-the-badge&logo=docker&logoColor=38bdf8" height="38" alt="Docker 自建中转" />
  </a>
</p>

</div>

---

## 实机演示与截屏

> 以下为 **Android 14 环境**运行正式签名 `v1.2.6`（`6.0 MB` APK）的实录演示，覆盖秒连不转圈、长会话首屏秒开、外网高速拉取并内置播放视频、手机直接点开安装 APK、**内置电脑副屏与红圈标注直问 AI**、现场拍录喂 AI、每轮真实 `tok/s` 账单与多模型额度续航预测：

https://github.com/user-attachments/assets/1434b752-8d51-4d99-9b89-46b4298c748f

<br />

<img src="docs/assets/showcase.png" alt="DSH Muscle Go · BSLab Android 实机截屏" width="100%" />

---

## 为什么做这个客户端？

手机远程控电脑跑 AI，真正影响体验的从来不是花哨皮肤，而是**轻、快、不断、能直接干活**。常规跨端重壳客户端在日常使用里绕不开 7 个硬伤：

1. **体积极其臃肿**：同类跨端重壳客户端动辄 **200–300 MB**，装完占空间、冷启慢、后台容易被杀；
2. **连接不稳、容易一直转圈**：切会话或切回前台经常卡住重连失败；
3. **长 Session 打开等半天**：几十轮的工程会话点进去干等十几秒甚至超时；
4. **外网基本拉不动文件**：在 5G 或外网环境下拉张大图、视频动辄卡死失败；
5. **成果在手机里看不了**：大图崩、视频播不了、表格错乱、刚编好的 APK 装不了，最后还得跑回电脑；
6. **看不到也控不了电脑屏幕**：需要核对电脑桌面窗口、随手点一下报错弹窗或把界面圈给 AI 改时，还得另外装远程桌面软件来回切；
7. **现场素材不好喂给 AI**：想随手拍张照、录段视频或录段原声直接发给 AI 很别扭，还容易串会话。

**DSH Muscle Go · BSLab** 甩掉一切跨端重壳，纯原生重写，**整包仅 6.5 MB**，只交付你掏出手机那一刻能直接感知的结果。

---

## v1.4.0 大版本亮点：极速视觉控机底座 × 开车/简略模式 TTS 语音闭环

- **⚡ 极速视觉控机底座（整包直传 + 防抖抓屏 + SoM 标号红点精瞄 + 批量连点）**：
  - **云中转单次整包直传**：截屏与大控件树优先走 DSH 原生大附件通道单次上传（自建公网中转与局域网直连均告别 30–50 片分片往返，旧宿主自动回退分片保兼容）；
  - **事件驱动防抖抓屏**：监听系统界面变更收敛信号，快页面 ~90ms 立即推进、慢小程序自动等到加载完再拍，彻底告别固定盲等；
  - **SoM 控件角标 + 失误红点回显 + 像素指纹 + 批量连点**：截图在 `1–9` 刻度标尺上叠加 `[1][2]...` 可点角标；点偏无变化时在下次截图标记醒目红十字 `⊕(上次)` 秒级纠偏；新增 `16×16` 像素变化检测专治小程序/WebView 树不变误判；支持 `phone_act_batch` 一轮连跑多步确定性操作。
- **🚗 开车模式 & 简略模式 TTS 语音简报闭环（零第三方 API）**：
  - **真·语义口语简报**：聊天页顶栏一键切入全屏大字「开车模式」（屏幕常亮，长文原文完整留存），并在设置「简洁版」下提供「自动语音简报」开关；自动复用电脑端 `deepseek-flash` 将千字总结提炼为 60–120 字纯中文车内口播稿（含核心结论、关键风险与末尾编号选项要点，断连时手机端结构化摘要自动兜底）；
  - **车机压音 TTS + 半屏盲操语音直达**：原生 `TextToSpeech` 自动申请瞬时压音焦点（播报时轻压蓝牙/车机音乐音量、说完恢复）并支持 `1.0x / 1.15x / 1.3x` 语速；下半屏超大盲操按住说话区轻点即打断播报，松手走现有 `speech/transcribe` 自动执行「同意（2 秒防误触倒计时）/ 拒绝 / 改方案 / 选 1 / 按推荐的做 / 继续」，悬浮球控机结果也可自动播报。
- **🎙️ 全局悬浮语音球与安全底座**：边缘按住说话、快捷磁贴与通知栏一键藏球、系统安装器与权限页防劫持自动避让、Android 14+ 后台麦克风保活、24 步多步控机、模糊选应用与高危支付删除护栏；同 WiFi 自动无感切换 `dsh-lan-direct` 局域网满速旁路，外网走你的自建公网中转服务器直连。

---

## 8 个直接能感知的结果

| 使用场景 | 常见跨端重壳的体验 | 换成 DSH Muscle Go · BSLab 后的结果 |
| :--- | :--- | :--- |
| **1. 体积与启动** | 动辄 200–300 MB，冷启慢、内存吃紧 | **全功能 APK 仅 6.5 MB**，比同类重壳小几十倍；点开即用，极低内存常驻 |
| **2. 连接与切会话** | 切会话、切后台动不动一直转圈 | **秒连、稳在线，切回前台与切换会话直接接着干活**；自建公网中转与局域网直连无缝切换 |
| **3. 打开长 Session** | 几十轮会话读取半天、干等或超时 | **长会话首屏秒开**，点开立刻能看最新回复、立刻发下一条指令，历史记录按需上翻 |
| **4. 外网拉文件** | 外网/5G 下几乎不可用，动不动卡死 | **外网直接跑满你中转服务器的带宽上限（中转有多快就能拉多快）**，同 WiFi 自动无感切局域网满速；支持 50 MB 大文件、断点续传与随时一键取消 |
| **5. 手机直开成果** | 只有文件路径，大图崩、视频播不了、APK 装不了 | **AI 做完的超清大图、矢量 SVG、视频、Markdown/PDF/Office 文档、竖屏表格，甚至刚编译好的 APK，在软件里直接点开看、直接播、直接装，不用回电脑** |
| **6. 电脑副屏直控 & 画圈问 AI** | 只能盲聊，看不到桌面、要另装远程软件 | **不用装第三方远控，手机秒变电脑实时副屏**：支持多显示器切换、高清/流畅切换、直触/触控板双模操作与快捷键；**遇到报错直接在电脑画面上画红圈/箭头一键发给 AI 改**，还支持语音控电脑、AI 实操急停与一键息屏/亮屏/锁屏 |
| **7. 全局悬浮语音球 AI 控机** | 手机端只能打字聊天，帮不了操作其他 App | **按住边缘悬浮球直接说话，AI 边看屏幕边替你点开微信/同花顺/企微/B站完成多步操作**；支持带标尺视觉定位、模糊应用纠错、快捷磁贴一键隐藏与高危支付删除护栏 |
| **8. 拍照/录像/原声喂 AI** | 来回切相册找文件，音视频难发或跨会话串台 | **输入框随手拍照、独立录像、选相册、录原声直接混发给电脑端 AI**，多会话上传与回显互不串台 |

---

## 顺手做好的硬核实用工具

- **⚡ 每轮真实速度与缓存账单**：每轮任务结束自动在回复底部给出精确 `tok/s`（剔除工具执行与人工审批等待时间）、缓存命中率色温与总耗时，点击可展开完整 Token 与耗时明细；生成中同步跳动实时速率，额度面板统计整会话累计缓存命中率。
- **🐇 vs 🐢 额度进度与续航预测**：实时查看多模型 5 小时 / 周池余量，对比时间进度并预测当前消耗节奏下的可用续航。
- **🎯 电脑副屏直控 & 锁屏一键审批**：多屏切换、触控/触控板双模式、直接在电脑画面上画圈标注问 AI、语音直控电脑、一键息屏/亮屏/锁屏；后台运行中在锁屏展示进度，待审批操作锁屏一键放行或拒绝。
- **🔒 端到端加密与通道自由**：全程端到端加密并固定主机公钥指纹，支持局域网直连与 5 分钟 Docker 自建公网中转，中转节点无法解密任何对话与文件。
- **📱 零负担原生体验**：原生 4×1 / 4×2 桌面小组件实时看在线状态与待审批数；内置零依赖自动检查更新、后台通知提醒与 SHA-256 校验一键覆盖升级；零遥测、零统计 SDK、零广告。

---

## 3 步开始使用

1. **下载安装**：前往 [GitHub Releases](https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest) 下载正式签名的 `dsh-muscle-go-bslab.apk`（附带 `dsh-muscle-go-bslab.apk.sha256` 可用于 `shasum -a 256 -c` 核验完整性）。
2. **准备电脑端通道**：在 DeepSeek Harness 电脑端安装开源插件 `ds-harness-remote`，任选连接方式：
   - **同局域网 Wi-Fi**：零中转直接连接（可选配套 [`lan-direct/`](lan-direct/) 开启局域网满速旁路）；
   - **外网高速自建中转**：参照 [`deploy/README.md`](deploy/README.md) 5 分钟 Docker 部署，外网速度只受你自己的服务器带宽限制；
   - **启用 AI 语音控机（可选）**：参照 [`phone-bridge/README.md`](phone-bridge/README.md) 启用 `dsh-phone-bridge` 电脑端插件，即可使用悬浮语音球与 DeepSeek Flash 视觉控机。
3. **扫码或粘贴配对**：在 App 登录页扫码、剪贴板粘贴 `dshmuscle://pair?...` 或输入中转地址登录，首次核对主机公钥指纹即可开始使用。

---

<details>
<summary><strong>📦 展开查看其余功能</strong></summary>

- **多工作区与会话管理**：全部会话平铺与未读高亮、置顶折叠与一键清空、归档、重命名、分叉、全文搜索、长按/选段自由划词引用、对话简洁/详细双显示模式、交互式快捷选择卡、下一步预测胶囊。
- **工程与运维**：子智能体 / Swarm 运行状态监控、连续工具调用单框滚动、红绿代码 Diff、远程终端、电脑维护页、后台作业/定时任务/MCP 联动、连接保活一键诊断。
- **输出与分享**：本会话产出物文件墙、内置高清 SVG 矢量图预览、原生中文朗读（TTS）、回复高清长图导出、系统分享菜单一键投递文件。
- **个性化**：多套浅深双模配色、自定义主题包导入与从电脑一键同步、原生桌面小组件。

</details>

<details>
<summary><strong>🛠️ 展开查看从源码自行构建</strong></summary>

### 环境要求
- Rust 工具链 + `cargo-ndk` + `aarch64-linux-android` target
- Android SDK（API 36）与 NDK（推荐 28.x）
- JDK 17

### 一键构建
```bash
./scripts/build-android.sh
```
构建产物输出至 `dist/dsh-muscle-go-bslab.apk` 与 `dist/dsh-muscle-go-bslab.apk.sha256`。正式签名支持环境变量 `DSH_KEYSTORE_PATH`、`DSH_KEYSTORE_PASSWORD`、`DSH_KEY_ALIAS`、`DSH_KEY_PASSWORD`，或本地 `android/keystore.properties` / `~/.dsh-muscle-go/keystore.properties`（已列入 `.gitignore`）。

</details>

---

## 隐私、安全与开源协议

- **零遥测**：无任何广告、统计或追踪 SDK；登录凭证与令牌均本地加密存储，详见 [PRIVACY.md](PRIVACY.md) 与 [SECURITY.md](SECURITY.md)。
- **独立性与开源协议**：DSH Muscle Go · BSLab（`com.bslab.dshmuscle`）由 [BSLab 宝世数字实验室](https://bslab.cn) 独立开发，以 **GNU AGPL-3.0** 协议开源（[LICENSE](LICENSE)），非 DeepSeek 官方产品，亦非其他移动客户端的换壳或打包版本。通信协议遵循 MIT 开源的 **ds-harness-remote** 规范（[LICENSE-ds-harness-remote](LICENSE-ds-harness-remote)），完整致谢见 [NOTICE.md](NOTICE.md)。
