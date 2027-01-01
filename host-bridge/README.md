# dsh-muscle-link-bslab

`dsh-muscle-link-bslab` 是 **BSLab Muscle Link (`MLNK v1`)** 的 DSH Desktop 加密桥接插件，零外部 npm 运行时依赖，仅使用 Node.js 内置模块，配套守护进程 `dsh-hostd` 与安卓端 **DSH Muscle Go · BSLab** 使用。

该插件在一个包内整合了网关转发、局域网与 QUIC 穿墙通道状态监控、跨机待办同步、免轮询手机视觉操控推送、二维码配对、安全审计与一键全员熔断，可替代旧版 `ds-harness-remote`（仅手机连电脑场景）、`dsh-lan-direct` 与 `dsh-phone-bridge`。

## 快速上手（零云端纯局域网，1 分钟）

1. **下载 `dsh-hostd`**：前往 [GitHub Releases](https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest) 下载对应系统的二进制文件。
2. **启动守护进程**（同 Wi-Fi 下无需任何云服务器）：
   - macOS / Linux：`./dsh-hostd --direct-scope lan-only`
   - Windows PowerShell：`.\dsh-hostd.exe --direct-scope lan-only`
3. **重启 DSH 桌面端并扫码**：点击左下角 **Muscle Link** 状态按钮（若守护进程尚未运行，弹窗会展示分系统 3 步引导卡片与一键复制命令），连接就绪后点击「生成配对码」，使用安卓端扫描二维码完成绑定。

## 自建中转模式（公网远程 + 按需 QUIC 穿墙）

需要跨外网连接时，可按 [deploy/muscle-link/README.md](../deploy/muscle-link/README.md) 部署 `dsh-relayd` 中转服务，然后为 `dsh-hostd` 追加 `--relay-url` 参数：

```bash
# macOS / Linux
./dsh-hostd --direct-scope lan-only --relay-url https://relay.example.com/mlnk

# Windows PowerShell
.\dsh-hostd.exe --direct-scope lan-only --relay-url https://relay.example.com/mlnk
```

默认 `--direct-scope lan-only` 模式下电脑端不常开任何公网 IPv6 监听端口，仅在需要大文件或会话同步时按需发起加密 QUIC 双向穿墙直连。

## 常驻托管

- **macOS (`launchd`)**：复制 `launchd/com.bslab.dsh-hostd.plist.template` 为 `~/Library/LaunchAgents/com.bslab.dsh-hostd.plist`，将 `REPLACE_USER` 替换为实际用户名，按需调整 `--relay-url` 后执行：
  ```bash
  launchctl bootstrap gui/$(id -u) ~/Library/LaunchAgents/com.bslab.dsh-hostd.plist
  launchctl print gui/$(id -u)/com.bslab.dsh-hostd
  ```
- **Windows / Linux**：推荐直接使用 `deploy/friend-kit/` 中的 `install-windows.ps1` 或 `install-linux.sh`，自动注册登录自启计划任务或 `systemd --user` 服务并挂载桌面端插件。
- **伴随 DSH 桌面端自动启停（可选）**：如不想额外维护系统服务/计划任务，可在 `cordis.patch.yml` 的 `muscle-link` 配置中开启 `autoStartHostd: true`（可按需配置 `hostdBinaryPath`、`hostdRelayUrl`、`hostdDirectScope`、`hostdAllowRoots`、`hostdDeviceName`、`hostdRescueTerminalEnabled`、`hostdStopOnDispose`）。若本机已有外部运行的 `dsh-hostd`，插件会自动探测并复用，不会重复拉起也不会在退出时误杀外部进程。

如需启用应急终端，将 `HOSTD_RESCUE_TERMINAL_ENABLED` 设为 `true`（或传 `--rescue-terminal-enabled`）；默认保持关闭。如需限制二进制文件直传根目录，可传一个或多个 `--allow-root <路径>`。

## 组成模块

- `ipc-client.mjs`：连接 `dsh-hostd`（macOS/Linux Unix Socket `~/.dsh/muscle-link/hostd.sock`，Windows 本机环回鉴权端点 `ipc-endpoint.json`）的 NDJSON 客户端，支持 8 MiB 行上限防护、退避重连、孤立代理项清洗与断线流级联清理。
- `hostd-launcher.mjs`：可选的 `dsh-hostd` 随 DSH 桌面端托管启动器，优先探测并复用已运行的外部守护进程，未运行时按配置拉起（Windows 隐藏控制台窗口）、支持崩溃退避重启与插件卸载时优雅停止。
- `gateway-adapter.mjs`：适配 DSH `typertGateway`，提供流兼容回退、工作区置顶原子持久化、本地目录选择回退与原型污染防护。
- `attention-tracker.mjs`：跨主机待办状态机，断线重连后自动全量同步至 `dsh-hostd`。
- `phone-push-server.mjs`：兼容 `~/.dsh/phone-bridge.sock`，将手机操控请求直接经 `dsh-hostd` 发送加密 `PhonePush (0x0C)` 帧并等待 `PhoneAck (0x0D)`。
- `client.js`：侧栏底部状态徽章、首次未检测到守护进程时的分系统上手引导卡片、离线零依赖二维码生成、实时活跃通道与 `DEFLATE` 标签、二次确认一键解绑、安全装甲与一键熔断、最近安全审计日志。
- `index.js`：Cordis 插件入口，保留 `/muscle-link pair|status|peers|revoke <deviceId>` 指令、HTTP 端点 `/plugins/muscle-link/*` 及过渡期 `/phone-bridge` 指令。

## 从 `ds-harness-remote` 迁移

> 如仍需「电脑连电脑」，请保留 `ds-harness-remote` 与 `dsh-muscle-link-bslab` 并存；仅用于手机/平板连电脑时可停用旧插件。

1. 确认 `dsh-hostd` 已运行且 `~/.dsh/muscle-link/hostd.sock`（或 Windows 下 `ipc-endpoint.json`）已就绪。
2. 在 DSH Desktop 的 `cordis.patch.yml` 中引入 `dsh-muscle-link-bslab`（参考本目录 `cordis.patch.yml`），按需停用 `dsh-lan-direct`、`dsh-phone-bridge` 与 `ds-harness-remote`。
3. 重启 DSH Desktop；MCP 工具无需修改配置，继续连接 `~/.dsh/phone-bridge.sock`。
4. 在桌面端点击左下角 **Muscle Link** →「生成配对码」（或执行 `/muscle-link pair`），手机扫码完成配对。
5. 若需回滚，恢复原有配置并停用 `dsh-muscle-link-bslab` 即可，不会影响 `dsh-hostd` 的本地信任库与历史记录。

## 运行测试

```bash
node --test test/*.test.mjs
```

## 开源协议

基于 [GNU AGPL-3.0](LICENSE) 开源。
