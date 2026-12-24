# 局域网直连加密旁路技术设计（升级 1）

## 一、背景与目标

当前 `dsh-muscle-go` 手机端底层 [relay.rs](../crates/dsh-core/src/relay.rs) 仅声明并实现了云服务器中继（`transport.relay`），因此无论在家里局域网还是外出 5G 均走云服务器中继。电脑端 `ds-harness-remote` 的 `transport.lan` 底层基于完整 WebRTC DataChannel（ICE/DTLS/SCTP），若在安卓 NDK 中引入完整 WebRTC 栈，会显著增大 APK 体积并增加跨网络环境维护复杂度。

本方案采用**轻量局域网直连加密旁路**，在几乎不增加 APK 体积的前提下，实现：
1. 在家连上局域网 Wi-Fi 时自动优先切入 **`LAN 局域网直连`**，毫秒级低延迟、内网高带宽；
2. 出门切 5G 或局域网不可达时无感回退 **`云服务器联通`**，不中断当前会话；
3. 与已落地的左上角 [TransportRoute.kt](../android/app/src/main/java/com/bslab/dshmuscle/data/TransportRoute.kt) 实时通道指示器无缝联动。

## 二、总体架构

```
手机端 (DSH Muscle Go)
  ├── 探测优先：向电脑端局域网地址发起 800ms 短超时加密 WebSocket 握手
  │     ├── 成功 -> negotiatedTransport = "lan"（左上角亮绿灯「LAN 局域网直连」）
  │     └── 失败/超时 -> 自动回退云服务器中继，negotiatedTransport = "relay"（「云服务器联通」）
  └── 后台升级：若当前在 Wi-Fi 且走 relay，每隔 30 秒静默探测一次局域网直连，可达时平滑切换
```

## 三、电脑端设计（DSH 本地旁路插件）

1. **监听范围**：仅监听本机局域网接口（RFC1918 私网地址，如 `192.168.x.x` / `10.x.x.x` / `172.16-31.x.x`），不暴露公网，不修改系统代理或防火墙规则。
2. **端口与发现**：
   - 使用固定默认端口（如 `48791`，冲突时自动递增并记录实际端口）；
   - 通过现有加密隧道上的 `/dsh-host lan-direct-info`（或复用 `/dsh-host probe` 扩展字段）向已配对手机下发：
     - `lanUrls`: `["ws://192.168.x.x:48791/dsh-lan"]`
     - `hostPubKeyFingerprint`: 电脑身份指纹（复用现有配对指纹）
     - `ephemeralToken`: 短期一次性握手票据（TTL 120 秒）
3. **安全认证**：
   - 仅接受持有有效 `ephemeralToken` 且通过配对指纹校验的连接；
   - 载荷层复用现有端到端加密（Noise 通道或会话级 AEAD），避免局域网明文传输；
   - 连上后直接转发至本机 DSH RPC 总线，与云中继保持完全一致的 JSON-RPC 语义。

## 四、手机端设计（`dsh-pocket`）

1. **路由状态机（`LanDirectCoordinator`）**：
   - 仅在 `ConnectivityManager` 报告当前网络为 `TRANSPORT_WIFI` 时才触发局域网探测，蜂窝网络下直接走 `CloudRelay`，零额外耗电与超时等待；
   - 探测超时上限严格控制在 `800ms`，避免弱网或公共 Wi-Fi 卡顿。
2. **双通道切换与防丢包**：
   - 切入 `LAN` 或回退 `Relay` 时，等待当前正在进行的单次 RPC 回执或走统一的断线重连恢复逻辑，不丢失输入框草稿与离线蓄水池条目；
   - 连接建立后立刻更新 `UiState.negotiatedTransport` 为 `"lan"` 或 `"relay"`，左上角副标题自动切换为 **`LAN 局域网直连`** / **`云服务器联通`**。

## 五、实机验收标准（回家后联调）

1. **家里 Wi-Fi 场景**：打开 App 1 秒内左上角显示绿色 `LAN 局域网直连`，连续对话、副屏画面与大文件预览延迟明显下降。
2. **切 5G 场景**：关闭手机 Wi-Fi 切 5G，3 秒内自动无感重连，左上角切为 `云服务器联通`，继续对话不丢上下文。
3. **回家切回 Wi-Fi**：重新连上家里 Wi-Fi 后，自动探测并平滑切回 `LAN 局域网直连`。
4. **公共 Wi-Fi / 咖啡厅场景**：局域网探测 800ms 内快速失败并直接走 `云服务器联通`，无明显卡顿。
