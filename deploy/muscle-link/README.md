# dsh-relayd 部署说明

`dsh-relayd` 是 BSLab Muscle Link (`MLNK v1`) 的二进制零拷贝中转服务。所有应用数据均由电脑端与手机端通过 `Noise_IK_25519_ChaChaPoly_SHA256` 端到端加密，中转节点不持有主机私钥，也不解密隧道内容。

## 环境准备

- 已安装 Docker 与 Docker Compose 插件的 Linux 服务器（公网 IPv4 或 IPv6）
- 已解析到服务器公网地址的域名（如 `relay.example.com`）
- 防火墙放行 TCP `80`、TCP `443`（如需 HTTP/3，可同时放行 UDP `443`）

## 配置环境变量

在 `deploy/muscle-link/` 目录创建 `.env` 文件：

```dotenv
RELAY_DOMAIN=relay.example.com
RELAY_ADMIN_EMAIL=admin@example.com
RELAY_ADMIN_PASSWORD=请替换为高强度随机密码
TZ=Asia/Shanghai
```

首次启动时若数据目录为空，`dsh-relayd` 会自动使用上述邮箱与密码创建管理员账号。密码采用带随机盐的 PBKDF2-HMAC-SHA256（默认 60,000 次迭代）存储，状态文件以 `0600` 权限原子落盘。

## 启动与验证

```bash
cd deploy/muscle-link
docker compose up -d --build
```

查看运行状态与健康检查：

```bash
docker compose ps
curl -fsS https://relay.example.com/health
```

正常返回示例：

```json
{"ok":true,"protocol":"mlnk-v1","version":"0.1.0"}
```

## 常用运维命令

```bash
# 查看日志
docker compose logs -f relay

# 停止服务
docker compose down

# 重建并更新镜像
docker compose up -d --build
```

## 持久化数据

账户、设备与令牌哈希均存储在 Docker 卷 `relay_data`（容器内路径 `/data/relay-state.json`）中，请定期备份。
