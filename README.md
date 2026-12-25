<div align="center">

<img src="docs/assets/banner.png" alt="DSH Muscle Go · BSLab Banner" width="100%" />

<br />
<br />

<h1>DSH Muscle Go · BSLab</h1>

**简体中文** · [English](README_EN.md) · [更新日志](CHANGELOG.md) · [BSLab 官网](https://bslab.cn)

<sub><em>原仓库 <code>dsh-muscle-go</code> 已统一更名为 <code>dsh-muscle-go-bslab</code>（BSLab 系列）；旧链接自动 301 跳转，底层包名 <code>com.bslab.dshmuscle</code> 不变，已装手机可直接覆盖升级。</em></sub>

<h3>6.6 MB 纯原生安卓客户端，干翻 250 MB 跨端重壳——电脑副屏直控、悬浮球 AI 控手机、开车盲操语音简报，三合一装进口袋。</h3>
<p>安装包仅 <strong>6.6 MB</strong>，零跨端重壳、冷启 300ms 秒开。<strong>v2.1.0 大版本</strong>让随身 AI 驾驶舱再进化——全栈精修、百步重度长会话依然丝滑：<strong>开车盲操全闭环（支持电脑提问语音作答、多组选卡一句话合并口述、零额外 API 扣费）</strong>；<strong>按住屏幕边缘悬浮球一句话让 AI 睁眼控手机，模型异常自动切换、点停止秒级中断</strong>；<strong>手机秒变 Mac 实时副屏，双指放大精准点按不偏、报错直接画红圈喂给 AI 改</strong>；实时流首帧零丢包、16 MiB 超大帧严格保序重组、设备刷新令牌并发单飞防吊销。免费开源、端到端加密、零遥测。</p>

<p>
  <a href="https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest">
    <img src="https://img.shields.io/github/v/release/bslab-cn/dsh-muscle-go-bslab?style=for-the-badge&color=10b981&label=Release" alt="Latest Release" />
  </a>
  <a href="https://github.com/bslab-cn/dsh-muscle-go-bslab/releases">
    <img src="https://img.shields.io/github/downloads/bslab-cn/dsh-muscle-go-bslab/total?style=for-the-badge&color=0ea5e9&label=Downloads" alt="Downloads" />
  </a>
  <img src="https://img.shields.io/badge/APK-6.6%20MB%20(vs%20200--300%20MB)-34d399?style=for-the-badge" alt="APK Size 6.6 MB" />
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(arm64)-3ddc84?style=for-the-badge&logo=android&logoColor=white" alt="Android 8.0+" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-AGPL--3.0-f59e0b?style=for-the-badge" alt="AGPL-3.0" />
  </a>
  <img src="https://img.shields.io/badge/Telemetry-Zero-a78bfa?style=for-the-badge" alt="Zero Telemetry" />
</p>

<p>
  <a href="https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest">
    <img src="https://img.shields.io/badge/%E2%AC%87%20%E7%AB%8B%E5%8D%B3%E4%B8%8B%E8%BD%BD%20APK%20(v2.1.0)-10b981?style=for-the-badge&logo=android&logoColor=white" height="38" alt="立即下载 APK v2.1.0" />
  </a>
  &nbsp;
  <a href="deploy/README.md">
    <img src="https://img.shields.io/badge/5%20%E5%88%86%E9%92%9F%20Docker%20%E8%87%AA%E5%BB%BA%E4%B8%AD%E8%BD%AC-0f172a?style=for-the-badge&logo=docker&logoColor=38bdf8" height="38" alt="Docker 自建中转" />
  </a>
</p>

</div>

---

## v2.1.0 大版本：随身 AI 驾驶舱再进化，全栈精修、百步重度长会话依然丝滑

不堆概念，直接看装上 `v2.1.0` 后马上能用起来的 4 个王炸能力：

### 1. 🚗 开车 / 走路全屏语音简报模式（零眼盯 · 零额外 API 扣费 · 全闭环）
- **不再盯屏幕，也不再听机器傻读千字长文**：点聊天页顶栏小汽车图标一键进入全屏大字开车模式（屏幕常亮，原文完整留在原聊天记录里）。AI 写完长篇分析、代码改动或方案对比后，不再傻念文件路径和代码，而是**自动浓缩成 3 句大白话**（先说结论、再说风险、最后念出可选方案与推荐项）立刻念给你听。
- **真正零额外 API 扣费**：走当前会话已有主模型同轮顺带生成隐藏口播稿（聊天气泡与流式输出自动隐去标记、绝不脏屏），回复结束零等待直接念；查看历史旧消息时自动用手机本地结构化提炼，**不另起二次模型请求、一分钱额外余额都不扣**。
- **语音作答全闭环 & 多组选卡一句合并提交**：支持电脑端 `ask_question` 提问直接语音作答，不再卡在待答弹窗；多组编号方案/模型选卡支持一句话合并口述提交（如*「方案选 1 模型按推荐」*、*「选 2 其余按推荐」*）；支持最长 115 秒长录音自动收尾提交，WAV 单次直拼使长语音内存峰值减半。
- **车机压音防锁死 + 自然断句**：走 Android 系统原生离线 TTS，播报时自动轻压车机/蓝牙音乐音量、说完恢复，支持 `1.0x / 1.15x / 1.3x` 三档语速；修复车载蓝牙并发播报被旧回调误断与异常压音焦点锁死问题，升级自然标点断句衔接。下半屏超大盲操按住说话区轻点打断、松手直达审批（「同意」带 2 秒可撤回倒计时、「拒绝 / 改方案」直达）、选方案与免点续聊。
- **日常简洁版同步联动**：不想开全屏时，也可在设置「简洁版」下打开「简洁版与控机自动语音简报」，收到长回复、待审批或悬浮球控手机完成后自动轻声播报。

### 2. 🎙️ 全局悬浮语音球 × 极速视觉控手机（自愈、精准、秒级中断）
- **一句话跨 App 干活**：在任何应用里按住屏幕边缘悬浮球直接说话——*「打开微信点开第一个聊天给我念一下」*、*「打开同花顺自选看看前两只涨跌」*、*「去企业微信考勤打卡」*——AI 边看屏幕边替你完成多步操作（最高 24 步），干完结果弹在悬浮球上还能顺手念进耳朵里。
- **速度、精度与自愈能力大跃迁**：
  - **外网单次整包直传**：手机截屏与大控件树在自建公网中转和局域网直连上均告别 30–50 次分片往返，单次整包直达；
  - **等待后视觉记忆同步 & 稀疏页自动补图**：`phone_wait` 等待页面收敛后自动同步视觉记忆，稀疏树与自绘应用自动补拍带标尺截图；配合事件驱动防抖与批量连招，省一半等待；
  - **主备模型自动无感切换 & 秒级中断**：主控快模型遇到额度或接口异常自动切换备选模型；点停止或发起新口令时通过指令代际栅栏秒级中断在途动作与并发传片；
  - **标号精瞄 + 红点自动纠偏**：截图自带 `1–9` 坐标标尺与控件角标，点偏时下次自动标出红十字 `⊕` 辅助秒纠偏，后台单次标注截图并显式释放 `HardwareBuffer` 零句柄泄漏。
- **顺手又安全**：下拉快捷磁贴或通知栏一键藏球/呼出（后台保活不断连），进入系统安装器与权限页自动避让不卡按钮，Android 14+ 后台切出照常清晰收音；支付、转账、下单、删除、卸载严格护栏拦截并动态对齐 30 秒高危确认超时。

### 3. 🖥️ 手机秒变 Mac 实时副屏 & 画圈问 AI
- 不用另装第三方远程桌面，直接把电脑多显示器投到手机上：支持多屏切换、高清/流畅切换、直触与虚拟触控板双模操控、常用快捷键与语音控电脑；
- **`2x–4x` 双指放大平移像素级精准点按**：放大看细节时点击与右键经过中心锚点精确逆变换，指哪打哪绝不点偏；视口四边夹紧防拖丢，滚轮自动瞄准当前放大视口中心；
- **触控板与点击严格 FIFO 保序**：单协程调度队列合并连续滑动位移，点击前零延迟刷清残余位移，彻底告别快速滑点乱序超车；
- **看到报错直接用手指在电脑画面上画红圈、拉箭头，一键连图带话发给 AI 改**；并支持一键息屏、亮屏、安全锁屏与锁屏快速审批。

### 4. ⚡ 6.6 MB 纯原生极速底座：百步大工程长会话依然丝滑
- 对比动辄 200–300 MB 的跨端重壳，全功能 APK 依然严控在 **6.6 MB**，冷启约 300ms；
- **百步重度编程长会话零卡顿**：改动总览与产出物全面移至后台异步防抖提取，工具输出启用 `O(1)` 哈希索引与代理对安全的内存限流截断；流式回复改用增量缓冲 + 24ms 帧级合并 + Markdown 段落缓存；原生选区限定正文区，APK「下载安装」按钮置顶直达不误拦；
- **全栈传输与凭证加固**：实时流开流前预注册首帧零丢包、16 MiB 超大流帧严格 FIFO 保序重组；局域网直连旁路期间加密中继探针独立巡检防静默假死；长语音转写升级为 180 秒分级超时防重复提交；单次刷新令牌并发单飞轮换 + 安卓端凭证单调同步落盘防吊销；
- **外网跑满自建公网中转带宽**，同 Wi-Fi 自动无感切 [`lan-direct/`](lan-direct/) 局域网满速直连；AI 做完的超清图、SVG、视频、PDF/Office 文档、竖屏表格与新编译 APK 全部站内直开直装。

<details>
<summary><strong>🔧 给极客看的技术实现细节（v2.1.0 底层架构）</strong></summary>

- **实时流首帧保序与 16 MiB 大帧重组**：开流前预注册 `streamId` 消除首帧竞态丢包，溢出跳号自动重同步；按流隔离的超大帧 FIFO 重组管道防止普通帧超车 >4 MiB 分块快照，解码上限提升至 16 MiB。
- **单飞刷新令牌轮换与单调落盘**：Rust 客户端读锁快路径 + 写锁双重检查单飞轮换单次 `refresh_token`；安卓端引入凭证单调时间戳门卫与同步落盘，杜绝并发吊销与旧快照回滚。
- **通道独立巡检与分级超时**：`lan-direct` 直连激活期间保持加密中继探针独立巡检；长语音转写 180 秒分级超时并区分写出前后异常，消除非幂等双发。
- **百步长会话渲染管线**：改动/产出物后台防抖提取、工具输出 `O(1)` 索引与代理对安全截断、`StringBuilder` + `O(1)` 增量 Token 估算、24ms 合帧与 Markdown 段落缓存；文本选区限定正文区避免误拦文件链接点击。
- **副屏缩放逆变换与 FIFO 手势调度**：中心锚点坐标逆变换、多屏四边边界夹紧、放大视口中心滚轮，单协程队列合并触控板位移并在点击前零延迟清刷。
- **控机自愈与代际中断**：`result_attachment` 单次整包直传（旧宿主无感回退 8 路并发分片）、`waitForUiSettle` + `phone_wait` 视觉记忆同步、稀疏树自动补图、主备快模型故障无感切换、`commandEpoch` 秒级中断在途任务与传片、后台单次标注编码并显式释放 `HardwareBuffer`。
- **零额外扣费语音简报管线**：主模型同轮输出隐藏 `<!--VOICE_BRIEF-->...<!--/VOICE_BRIEF-->`（流式与气泡双层剥离）、`ask_question` 语音作答与多组选卡合并口述、`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` 压音焦点管理与 WAV 单次直拼。

</details>

---

## 实机演示与截屏

> 以下为 **Android 14 环境**实录演示，覆盖秒连不转圈、长会话首屏秒开、外网高速拉取并内置播放视频、手机直接点开安装 APK、**内置电脑副屏与红圈标注直问 AI**、现场拍录喂 AI、每轮真实 `tok/s` 账单与多模型额度续航预测：

https://github.com/user-attachments/assets/1434b752-8d51-4d99-9b89-46b4298c748f

<br />

<img src="docs/assets/showcase.png" alt="DSH Muscle Go · BSLab Android 实机截屏" width="100%" />

---

## 9 个直接能感知的结果

| 使用场景 | 常见跨端重壳的体验 | 换成 DSH Muscle Go · BSLab v2.1.0 后的结果 |
| :--- | :--- | :--- |
| **1. 体积与启动** | 动辄 200–300 MB，冷启慢、内存吃紧 | **全功能 APK 仅 6.6 MB**，比同类重壳小几十倍；冷启 ~300ms、极低内存常驻 |
| **2. 连接与切会话** | 切会话、切后台动不动一直转圈 | **首帧零丢包、16 MiB 大帧保序重组，直连旁路下中继独立巡检**，单飞令牌轮换防吊销 |
| **3. 打开百步长会话** | 几十轮会话卡顿、掉帧或超时 | **后台异步提取改动/产出物 + `O(1)` 增量流式合帧 + Markdown 段落缓存**，百步工程秒开丝滑 |
| **4. 外网拉文件** | 外网/5G 下几乎不可用，动不动卡死 | **外网跑满自建中转服务器带宽**，同 Wi-Fi 自动无感切局域网满速；50 MB 断点续传与 180 秒长语音分级超时 |
| **5. 手机直开成果** | 只有文件路径，大图崩、视频播不了、APK 装不了 | **超清大图、矢量 SVG、视频、文档、表格与新编译 APK 站内直开直装**，下载安装按钮置顶零误拦 |
| **6. 开车/走路语音简报** | 只能低头盯小字，或者傻读几百字代码路径 | **电脑提问语音直答、多组选卡一句合并口述、115 秒自动收尾**；车载蓝牙压音防锁死，零额外 API 扣费 |
| **7. 全局悬浮球 AI 控手机** | 手机端只能打字聊天，帮不了操作其他 App | **整包传图、等待后视觉记忆同步、稀疏页自动补图、主备模型无感切换、秒级中断在途任务**，支付删除严格护栏 |
| **8. 电脑副屏直控 & 画圈问 AI** | 放大点不准、滑动与点击乱序、要另装软件 | **`2x–4x` 放大平移像素级精准逆变换点按 + 触控板/点击严格 FIFO 保序**，画红圈直问 AI、一键息屏锁屏 |
| **9. 拍照/录像/原声喂 AI** | 来回切相册找文件，长语音耗内存或跨会话串台 | **输入框随手拍照、录像、相册、原声混发**，WAV 单次直拼长语音内存峰值减半，多会话严格隔离 |

---

## 顺手做好的硬核实用工具

- **⚡ 每轮真实速度与缓存账单**：每轮任务结束自动在回复底部给出精确 `tok/s`（剔除工具执行与人工审批等待时间）、缓存命中率色温与总耗时，点击可展开完整 Token 与耗时明细；生成中同步跳动实时速率，额度面板统计整会话累计缓存命中率。
- **🐇 vs 🐢 额度进度与续航预测**：实时查看多模型 5 小时 / 周池余量，对比时间进度并预测当前消耗节奏下的可用续航。
- **🔒 端到端加密与通道自由**：全程端到端加密并固定主机公钥指纹，支持同局域网直连与 5 分钟 Docker 自建公网中转，中转节点无法解密任何对话与文件。
- **📱 零负担原生体验**：原生 4×1 / 4×2 桌面小组件实时看在线状态与待审批数；锁屏进度条与一键审批；内置零依赖自动检查更新与 SHA-256 校验一键覆盖升级；零遥测、零统计 SDK、零广告。

---

## 3 步开始使用

1. **下载安装**：前往 [GitHub Releases](https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest) 下载正式签名的 `dsh-muscle-go-bslab.apk`（附带 `dsh-muscle-go-bslab.apk.sha256` 可用于 `shasum -a 256 -c` 核验完整性）。
2. **准备电脑端通道**：在 DeepSeek Harness 电脑端安装开源插件 `ds-harness-remote`，任选连接方式：
   - **外网高速自建公网中转**：参照 [`deploy/README.md`](deploy/README.md) 5 分钟 Docker 部署，外网速度只受你自己的服务器带宽限制；
   - **同局域网 Wi-Fi 满速旁路**：可选配套 [`lan-direct/`](lan-direct/)，回到家里/公司自动无感切换局域网满速直连；
   - **启用悬浮球 AI 视觉控手机（可选）**：参照 [`phone-bridge/README.md`](phone-bridge/README.md) 启用 `dsh-phone-bridge` 电脑端插件。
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
