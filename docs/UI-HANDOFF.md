# DSH Muscle Go 界面与底座对接说明

安卓界面位于 `android/`（Kotlin + Jetpack Compose），通过 UniFFI 调用 Rust 底座 `crates/dsh-ffi`。一键构建：`scripts/build-android.sh`，产物为 `dist/dsh-muscle-go.apk` 及 `dist/dsh-muscle-go.apk.sha256`。

## 目录

| 位置 | 职责 |
|---|---|
| `crates/dsh-core` | 自建中转认证、Noise IK 加密隧道、DSHF 分片、RPC 与流事件 |
| `crates/dsh-ffi` | 给 Kotlin 的同步接口 `PocketBridge` 与事件回调 `HostEventListener` |
| `android/.../PocketRepository.kt` | 包装底座：IO 线程调用、凭证加密存储、主机指纹固定 |
| `android/.../AppViewModel.kt` | 页面状态、会话跟随流、历史分页、4 路分块传输与局域网直连、副屏/终端、设置与断线重连 |
| `android/.../data/ChatEngine.kt` | 主机会话事件、历史分页与每轮性能遥测（Token / 生成速度 / 缓存命中率）到聊天条目的转换 |
| `android/.../data/TurnTelemetry.kt` | 每轮性能遥测数据模型、流式 Token 估算与格式化工具 |
| `android/.../ui/` | 主题与完整移动界面：登录、我的电脑、抽屉工作台、电脑副屏、工作区文件与产出物墙、额度与续航面板、设置页 |

## 调用约束

1. `PocketBridge` 的方法都是阻塞调用，必须在 `Dispatchers.IO` 上执行；`HostEventListener` 回调跑在底座线程里，回调中只能转交数据，不能再调用底座。
2. 刷新令牌每次使用都会轮换，复用旧令牌会让服务器吊销整台设备。每次底座调用后都要用 `exportCredentialsJson()` 回存凭证（`PocketRepository.persisted` 已处理）。
3. 主机调用 `callEndpointJson` 已拆掉网关外层 `{ok, value}`，直接得到结果；主机报错以 `PocketException.Failure(code, detail)` 抛出。
4. 流式数据（`openStreamJson`）以 `harness.remote.frame` 事件送达，`data.streamId` 区分流，`data.value` 为条目；流结束为 `harness.remote.stream.closed`；隧道断开回调 `onDisconnected`。
5. 绑定必须从未剥离符号的库生成（发布版 `.so` 已 strip，读不到 UniFFI 元数据）。

## 常用主机接口

| 用途 | 接口 | 参数 |
|---|---|---|
| 会话列表 | `session/list` | `{"_request":{}}`，结果 `items[]` |
| 新建会话 | `session/create` | `{"request":{"workspaceId":…}}`，结果 `sessionId`。远程访问下必须带 `workspaceId` 或 `cwd`，否则被拒（`INVALID_MESSAGE`） |
| 跟随会话 | 流 `session/follow` | `{"request":{"address":{"kind":"session","sessionId":…},"activate":true,"maxMessages":30,"assistantStream":true}}` |
| 发消息 | `PocketBridge.prompt(sessionId, text)` | 返回 requestId，与 `user/message.source.rpcId` 对应 |
| 中断 | `PocketBridge.cancelTurn(sessionId)` | |

## 已接入的主机能力

| 能力 | 接口 |
|---|---|
| 模型与思考强度 | `models/catalog`（旧版 `session/modelCatalog`）、`session/selectModel` |
| 逐字流式、思考过程与性能遥测 | `session/follow` 带 `assistantStream: true`，快照 `assistantStream.activeAttempt`，事件 `usage` / `stream` / `turn/*` / `step/*` 聚合每轮 Token、生成速率与缓存命中率 |
| 审批与提问 | 流 `$events`（`ready` 给出 clientId，`waterfall` 为请求，`cancel` 撤回），应答 `$events/result` |
| 权限模式 | `permissionPresets/catalog`，切换走 `commands/execute` 的 `/permission <值>` |
| 智能体预设 | `agentPresets/list`，新建会话时 `session/create` 带 `agentPreset` |
| 斜杠命令 | `commands/list`、`commands/execute`（含 `/compact`、`/quota`、`/freefall-screen`） |
| 多模态附件与大文件分块传输 | 4 路 FIFO 流水线分块上传/下载（支持 50 MB）、同 WiFi 局域网直连下载回退、拍照/录像/相册/原声录音混发、运行中 `mode: steer` 插话 |
| 会话管理 | `session/rename`、`session/fork`、`workspace/archiveSession`、`workspace/unarchiveSession`、`workspace/pinSession`、`workspace/unpinSession`、`session/search` |
| 工作区 | 流 `workspace/follow`、`workspace/create`、`workspace/rename`、`workspace/delete`（只取消登记） |
| 目录浏览 | `directoryPicker/list`、`directoryPicker/createDirectory` |
| 历史分页 | `session/page`（`throughSeq` + `beforeSeq` 向前拉取更早消息） |
| 工作区文件浏览、预览与产出物墙 | `workspaceFiles/list`、`workspaceFiles/read`、`deliverables/presented`、内置视频/大图/排版预览与 APK 直装 |
| `@` 文件联想 | `fileReferences/list`（输入框输入 `@` 实时补全工作区文件路径） |
| 电脑副屏与远程终端 | `/freefall-screen` 画圈标注、双模式触控、语音控电脑与息屏亮屏锁屏；远程终端与电脑维护页 |
| 目标、定时、作业、MCP 与 Swarm | `goals/*`、`schedule/*`、`job/*`、`mcpManager/*`、`subagentCatalog` / `agentTeam` |
| 多端设备联动 | `deviceHub/list`、`deviceHub/requestLogout` |
| 主题与动态壁纸 | 7 套内置浅深双模配色、液态玻璃、日夜动态视频壁纸、DSH Go schema 1 `.zip` 主题包导入与从电脑一键同步 |
| 用量、缓存率与额度续航 | `session/projections` 的 `contextPressure`、`tokenUsage`（含 `cacheReadTokens` / `cacheWriteTokens`）、`todos`、`inbox`；`appAuth/usage` 与 `/quota` 龟兔赛跑续航 |
| 后台与小组件 | 前台服务 `LinkService` 保持隧道、锁屏实况进度与一键审批通知、原生桌面小组件 `MuscleWidgetProvider` |
