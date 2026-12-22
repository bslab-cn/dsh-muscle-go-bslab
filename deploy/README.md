# 5 分钟自建私有中转服务（Docker Compose）

本目录提供了一套基于 Docker Compose 与 Caddy 自动 HTTPS 反代的 `ds-harness-remote` 私有中转部署模板，适用于希望完全掌控中转节点与数据路径的用户。

## 前置条件

- 一台具备公网 IPv4 或 IPv6 的 Linux 服务器，已安装 Docker 与 Docker Compose 插件
- 一个已解析到该服务器公网 IP 的域名（例如 `relay.example.com`）
- 服务器防火墙放行 TCP `80`、TCP `443`（可选放行 UDP `443` 以启用 HTTP/3）

## 环境变量说明

在 `deploy/` 目录下创建 `.env` 文件：

```dotenv
RELAY_DOMAIN=relay.example.com
RELAY_SESSION_SECRET=please-replace-with-a-random-long-string
RELAY_ADMIN_EMAIL=you@example.com
TZ=Asia/Shanghai
```

| 变量名 | 必填 | 说明 |
| --- | --- | --- |
| `RELAY_DOMAIN` | 是 | 中转服务公网域名，Caddy 将自动申请并续期 TLS 证书 |
| `RELAY_SESSION_SECRET` | 是 | 会话签名密钥，可使用 `openssl rand -hex 32` 生成 |
| `RELAY_ADMIN_EMAIL` | 否 | 管理员邮箱，用于初始化或联系标识 |
| `TZ` | 否 | 容器时区，默认 `Asia/Shanghai` |

> 请根据你实际使用的 `ds-harness-remote` 兼容中转镜像，将 `docker-compose.yml` 中的 `image` 替换为真实镜像地址。

## 一键启动

```bash
cd deploy
openssl rand -hex 32   # 生成随机密钥并填入 .env
docker compose up -d
```

检查服务状态与日志：

```bash
docker compose ps
docker compose logs -f relay
docker compose logs -f caddy
```

## 电脑端连接步骤

1. 在电脑端 DSH 中安装开源插件 `ds-harness-remote`（MIT）。
2. 将 插件配置中的中转地址设为 `https://relay.example.com`。
3. 使用在该中转服务注册的账号登录并启用远程连接。
4. 若手机与电脑处于同一局域网或 Tailscale 网络，也可直接使用局域网地址（`http://192.168.x.x:端口`）或 Tailscale 地址（`http://100.x.y.z:端口` / `https://your-host.ts.net`）实现零中转直连。

## 生成手机端配对链接与二维码

DSH Muscle Go · BSLab 支持导入 `dshmuscle://pair` 配对链接、JSON 文本或直接 URL。你可以在电脑端通过以下命令生成配对链接：

```bash
SERVER="https://relay.example.com"
EMAIL="you@example.com"
FINGERPRINT="你的设备指纹（可选）"
NAME="我的开发机"

python3 - <<EOF
import urllib.parse
params = {
    "server": "$SERVER",
    "email": "$EMAIL",
    "fingerprint": "$FINGERPRINT",
    "name": "$NAME",
}
params = {k: v for k, v in params.items() if v}
print("dshmuscle://pair?" + urllib.parse.urlencode(params))
EOF
```

若本机已安装 `qrencode`，可直接输出终端二维码供手机扫码或复制导入：

```bash
PAIR_URI="dshmuscle://pair?server=https%3A%2F%2Frelay.example.com&email=you%40example.com"
qrencode -t ansiutf8 "$PAIR_URI"
```

在手机端登录页点击 **「粘贴配对链接 / 二维码内容」**，粘贴上述内容后会自动填入服务器地址与邮箱；当识别到局域网或 Tailscale 地址时，界面会显示 **「局域网 / Tailscale 零中转直连」** 提示。

## 常用维护命令

```bash
# 更新镜像并重启
docker compose pull && docker compose up -d

# 停止服务
docker compose down
```
