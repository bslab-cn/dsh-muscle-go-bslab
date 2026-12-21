# DSH Muscle Go

轻量、硬核、零臃肿的 DeepSeek Harness 独立原生安卓客户端（Rust 通信底座 + Kotlin Jetpack Compose 界面）。

> **独立性声明**：DSH Muscle Go（包名 `com.bslab.dshmuscle`）是由 BSLab（宝世数字实验室）以 GNU AGPL-3.0 协议公开发布的独立第三方开源客户端，非 DeepSeek 官方产品，亦非其他移动客户端的换壳或打包版本。

---

## 核心对比

| 维度 | DSH Muscle Go（v1.2.2） | 传统跨端套壳客户端 |
| --- | --- | --- |
| 安装包体积 | **约 6.0 MB** | 约 79 MB |
| 技术架构 | 原生 Rust 底座 + Kotlin Jetpack Compose | 跨端运行时 / WebView 壳 |
| 通信加密 | `Noise_IK_25519_ChaChaPoly_SHA256` 端到端加密 | 依赖传输层或平台中转 |
| 冷启动与内存 | 毫秒级冷启动，低内存常驻 | 启动较慢，常驻内存较高 |
| 桌面小组件 | 纯原生 `AppWidgetProvider`，零额外依赖 | 需桥接层或缺失 |
| 隐私与遥测 | 零遥测、零统计 SDK、零广告 | 视实现而定 |

---

## 核心特性（v1.2.2）

- **原生轻量架构**：Rust 核心底座（Noise IK 端到端加密 + DSHF 分片）配合 Jetpack Compose 原生界面，全功能安装包约 **6.0 MB**，冷启动迅速、内存占用低，长会话首屏秒开（首屏分页 + 请求错峰）。
- **每轮性能遥测与流式实时速率**：每轮任务底部提供紧凑等宽遥测胶囊（生成速度 `tok/s`、缓存命中率色温、总 Token 与耗时），自动剔除工具执行与审批等待时间；点击展开完整账单（新输入 / 缓存命中 / 缓存写入 / 输出与思考 Token / 首字延迟 TTFT / 步数与工具次数）；流式生成期间实时显示估算速率与计时，额度面板同步统计整会话累计缓存命中率。
- **龟兔赛跑额度与续航预测**：实时读取多模型订阅与号池 5 小时 / 周池真实余量，进度条内嵌时间基准线（🐇 余量 vs 🐢 时间进度）并预测当前消耗节奏下的续航时长。
- **4 路 FIFO 流水线传输 + 同 WiFi 局域网直连加速**：支持最高 50 MB 大文件与媒体分块传输，上传下载采用 4 路并发流水线预取消除高延迟空转；手机与电脑同处局域网时自动无感切换直连下载，失败即平滑回退加密中继。
- **原生多模态附件输入**：输入框一键调起系统相机拍照、录像、相册多选与原生原声录音，支持图文/音视频混合发送、内置视频播放器与超大图异步防爆显存解码。
- **全链路端到端加密**：遵循 MIT 开源的 `ds-harness-remote` 协议规范，采用 `Noise_IK_25519_ChaChaPoly_SHA256` 握手与主机公钥指纹固定（TOFU），中转服务器无法解密任何对话内容。
- **锁屏实况进度与一键审批**：后台任务运行期间在通知栏与锁屏展示实时进度，待审批操作支持直接一键通过或拒绝，点击直达对应会话；内置连接保活一键诊断。
- **电脑副屏画圈指哪打哪与语音控电脑**：支持主副屏切换、直触 / 触控板双模式、快捷键直灌、窗口快切、画面直接圈选标注截屏问 AI，以及一键息屏/亮屏/锁屏与语音下发 Freefall 指令（含演练模式提醒）。
- **子智能体 / Swarm 监控**：实时查看子智能体与 Swarm 协作节点运行状态、任务进展与汇总结果。
- **桌面小组件（Widget）**：提供 4×1 / 4×2 自适应原生桌面小组件，实时显示主机名、在线状态、运行中任务与待审批数；点击主体直达聊天，点击右侧「副屏」按钮直达电脑副屏。
- **完整的移动工作台**：
  - 多工作区与会话管理（全部会话平铺与未读高亮、重连/回前台静默刷新、置顶、归档、重命名、分叉、搜索、历史分页）；
  - 实时流式输出、连续工具调用单框滚动与思考过程自动收折、红绿代码 Diff 对比、竖屏 Markdown 逐行卡片表格与传统网格表一键切换；
  - 本会话产出物文件墙、原生中文语音朗读（TTS）与轻音效、回复高清长图导出、长按/选段自由划词引用、交互式快捷选择卡与下一步预测胶囊；
  - 预设中文人话、四档线性马达脆震（轻触 / 点击 / 确认 / 拒绝）、工作区文件浏览与排版预览、远程终端与电脑维护页；
  - 通用液态玻璃与指尖光晕涟漪、内置 7 套双模主题、全动态日夜视频壁纸（静音防抢音频焦点）、DSH Go schema 1 动态主题包导入及从电脑一键同步主题；
  - 剪贴板一键配对，支持扫码配对、局域网直连、Tailscale 组网与 5 分钟 Docker 自建中转切换。

---

## 系统架构

```mermaid
flowchart LR
    subgraph Phone["Android 客户端（DSH Muscle Go）"]
        UI["Jetpack Compose 界面"]
        Widget["原生桌面小组件\nAppWidgetProvider"]
        Notif["锁屏实况通知\n一键审批"]
        Rust["Rust 通信底座\nNoise IK + DSHF 分片"]
        UI --> Rust
        Widget --> UI
        Notif --> Rust
    end

    subgraph Net["加密传输层"]
        Relay["自建中转 / 局域网 / Tailscale\n（密文透传，无法解密）"]
    end

    subgraph PC["电脑端（DeepSeek Harness）"]
        Plugin["ds-harness-remote 插件"]
        Agent["Agent / 子智能体 / Swarm"]
        Screen["电脑副屏 / 终端 / 文件"]
        Plugin --> Agent
        Plugin --> Screen
    end

    Rust <-->|"Noise_IK_25519_ChaChaPoly_SHA256"| Relay
    Relay <-->|"端到端加密通道"| Plugin
```

---

## 下载与快速上手

前往 [GitHub Releases](https://github.com/bslab-cn/dsh-muscle-go/releases) 下载最新版 `dsh-muscle-go.apk`（附带 `dsh-muscle-go.apk.sha256` 校验文件），3 步连接你的电脑：

1. **电脑端安装远程插件**：在你的 DeepSeek Harness 电脑端安装开源的 `ds-harness-remote` 插件。
2. **选择连接方式**：
   - **扫码 / 局域网 / Tailscale**：在同一局域网或 Tailscale 网络内直接配对；
   - **自建中转（5 分钟 Docker 部署）**：参照 [`deploy/README.md`](deploy/README.md) 部署自建中转容器并填入中转地址（如 `https://relay.example.com`）。
3. **登录并核对指纹**：在 App 登录页扫码、剪贴板粘贴配对链接或输入中转地址与账号密码，首次连接核对主机公钥指纹即可开始使用。

---

## 从源码构建

### 环境要求

- Rust 工具链 + `cargo-ndk` + `aarch64-linux-android` target
- Android SDK（API 36）与 NDK（推荐 28.x）
- JDK 17

### 构建步骤

```bash
# 一键编译 Rust 动态库、生成 UniFFI Kotlin 绑定并打包 Release APK
./scripts/build-android.sh
```

输出产物位于 `dist/dsh-muscle-go.apk`，同时生成 `dist/dsh-muscle-go.apk.sha256` 校验文件。

### 正式发布签名配置

构建脚本优先读取环境变量（推荐用于 CI/CD）：

- `DSH_KEYSTORE_PATH`
- `DSH_KEYSTORE_PASSWORD`
- `DSH_KEY_ALIAS`
- `DSH_KEY_PASSWORD`

本地构建也可将以上字段写入 `android/keystore.properties` 或 `~/.dsh-muscle-go/keystore.properties`（字段名：`storeFile`、`storePassword`、`keyAlias`、`keyPassword`），密钥文件已列入 `.gitignore`，不会被提交。

---

## 隐私与安全

- 零遥测、零统计 SDK、零广告；
- 所有账号凭证与主机指纹均通过 Android `EncryptedSharedPreferences` 本地加密保存；
- 详情请参阅 [PRIVACY.md](PRIVACY.md) 与 [SECURITY.md](SECURITY.md)。

---

## 开源协议与致谢

- 本项目整体以 **GNU AGPL-3.0** 协议开源，全文见 [LICENSE](LICENSE)。
- 遵循 **ds-harness-remote**（MIT 协议，见 [LICENSE-ds-harness-remote](LICENSE-ds-harness-remote)）公开通信协议规范实现，更多声明见 [NOTICE.md](NOTICE.md)。
