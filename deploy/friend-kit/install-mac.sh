#!/usr/bin/env bash
# BSLab Muscle Link (v2.6.2) macOS 一键安装脚本
# 支持两种模式：
#   1) 零云端纯局域网模式（默认留空中转地址，无需任何服务器）
#   2) 自建中转模式（填入自建 mlnk-v1 中转地址，支持公网远程与按需 QUIC 穿墙）
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEFAULT_RELAY="${MLNK_DEFAULT_RELAY:-}"
INSTALL_DIR="$HOME/.local/opt/muscle-link"
DATA_DIR="$HOME/.dsh/muscle-link"
SOCK_PATH="$DATA_DIR/hostd.sock"
LOG_DIR="$HOME/Library/Logs"
PLIST_PATH="$HOME/Library/LaunchAgents/com.bslab.dsh-hostd.plist"
PROFILE_DIR="$HOME/.dsh/profiles/desktop"
BIN_SRC="$SCRIPT_DIR/dsh-hostd"
BRIDGE_SRC="$SCRIPT_DIR/host-bridge"
PLUGIN_PKG="dsh-muscle-link-bslab"

echo "=== BSLab Muscle Link (macOS v2.6.2) 安装向导 ==="

ARCH="$(uname -m)"
if [[ "$ARCH" != "arm64" ]]; then
  if [[ -x "$SCRIPT_DIR/dsh-hostd-x86_64" ]]; then
    BIN_SRC="$SCRIPT_DIR/dsh-hostd-x86_64"
  else
    echo "提示：当前 Mac 架构为 ${ARCH}，本安装包内含 Apple Silicon (arm64) 版本 dsh-hostd。"
    echo "如需在 Intel Mac 上运行，请使用 x86_64 版本二进制并命名为 dsh-hostd-x86_64 放到本目录。"
    exit 1
  fi
fi

if [[ ! -f "$BIN_SRC" ]]; then
  echo "错误：未找到 $BIN_SRC"
  exit 1
fi
if [[ ! -d "$BRIDGE_SRC" ]]; then
  echo "错误：未找到 $BRIDGE_SRC"
  exit 1
fi

if [[ -n "$DEFAULT_RELAY" ]]; then
  read -r -p "请输入中转服务地址 [默认: ${DEFAULT_RELAY}，输入 lan 使用纯局域网模式]: " INPUT_RELAY
  if [[ "${INPUT_RELAY:-}" == "lan" ]]; then
    RELAY_URL=""
  else
    RELAY_URL="${INPUT_RELAY:-$DEFAULT_RELAY}"
  fi
else
  echo "提示：直接回车将启用「零云端纯局域网模式」（无需任何云服务器）；"
  echo "      如需外网远程连接，请输入自建中转地址（例如 https://relay.example.com/mlnk）。"
  read -r -p "请输入中转服务地址 [留空=纯局域网模式]: " INPUT_RELAY
  RELAY_URL="${INPUT_RELAY:-}"
fi
RELAY_URL="${RELAY_URL%/}"

read -r -p "请输入此电脑显示名称 [默认: $(scutil --get ComputerName 2>/dev/null || hostname -s)]: " INPUT_NAME
DEVICE_NAME="${INPUT_NAME:-$(scutil --get ComputerName 2>/dev/null || hostname -s)}"

# 1. 原子安装二进制与桌面插件
mkdir -p "$INSTALL_DIR" "$DATA_DIR" "$LOG_DIR" "$(dirname "$PLIST_PATH")"
TMP_BIN="$INSTALL_DIR/.dsh-hostd.tmp.$$"
cp "$BIN_SRC" "$TMP_BIN"
chmod 755 "$TMP_BIN"
mv -f "$TMP_BIN" "$INSTALL_DIR/dsh-hostd"

TMP_BRIDGE="$INSTALL_DIR/.host-bridge.tmp.$$"
rm -rf "$TMP_BRIDGE"
cp -R "$BRIDGE_SRC" "$TMP_BRIDGE"
rm -rf "$INSTALL_DIR/host-bridge"
mv "$TMP_BRIDGE" "$INSTALL_DIR/host-bridge"

echo "[1/4] 已安装程序至 $INSTALL_DIR"

# 2. 若填写了中转地址，则向中转服务注册主机身份（密码仅经标准输入传递）
if [[ -n "$RELAY_URL" ]]; then
  read -r -p "请输入你的中转账号邮箱: " ACCOUNT_EMAIL
  if [[ -z "${ACCOUNT_EMAIL// }" ]]; then
    echo "错误：账号邮箱不能为空。"
    exit 1
  fi

  read -r -s -p "请输入账号密码（输入时不显示）: " ACCOUNT_PASSWORD
  echo ""
  if [[ -z "$ACCOUNT_PASSWORD" ]]; then
    echo "错误：账号密码不能为空。"
    exit 1
  fi

  printf '%s\n' "$ACCOUNT_PASSWORD" | "$INSTALL_DIR/dsh-hostd" enroll \
    --data-dir "$DATA_DIR" \
    --relay-url "$RELAY_URL" \
    --email "$ACCOUNT_EMAIL" \
    --device-name "$DEVICE_NAME" \
    --password-stdin
  unset ACCOUNT_PASSWORD
  echo "[2/4] 主机身份已注册到中转服务（$RELAY_URL）"
else
  echo "[2/4] 已选择零云端纯局域网模式，跳过中转注册"
fi

# 3. 写入并加载 LaunchAgent（默认 lan-only：零公网监听端口，按需 QUIC 穿墙）
UID_NUM="$(id -u)"
xml_escape() {
  local s="$1"
  s="${s//&/&amp;}"
  s="${s//</&lt;}"
  s="${s//>/&gt;}"
  s="${s//\"/&quot;}"
  printf '%s' "$s"
}

RELAY_PLIST_ARGS=""
if [[ -n "$RELAY_URL" ]]; then
  RELAY_PLIST_ARGS="    <string>--relay-url</string>
    <string>$(xml_escape "$RELAY_URL")</string>"
fi

cat > "$PLIST_PATH" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>com.bslab.dsh-hostd</string>

  <key>ProgramArguments</key>
  <array>
    <string>$(xml_escape "$INSTALL_DIR/dsh-hostd")</string>
    <string>--data-dir</string>
    <string>$(xml_escape "$DATA_DIR")</string>
    <string>--ipc-socket</string>
    <string>$(xml_escape "$SOCK_PATH")</string>
    <string>--device-name</string>
    <string>$(xml_escape "$DEVICE_NAME")</string>
${RELAY_PLIST_ARGS:+$RELAY_PLIST_ARGS
}    <string>--direct-scope</string>
    <string>lan-only</string>
    <string>--rescue-terminal-enabled</string>
  </array>

  <key>EnvironmentVariables</key>
  <dict>
    <key>HOSTD_DATA_DIR</key>
    <string>$(xml_escape "$DATA_DIR")</string>
    <key>HOSTD_IPC_SOCKET</key>
    <string>$(xml_escape "$SOCK_PATH")</string>
  </dict>

  <key>RunAtLoad</key>
  <true/>

  <key>KeepAlive</key>
  <dict>
    <key>SuccessfulExit</key>
    <false/>
  </dict>

  <key>ThrottleInterval</key>
  <integer>3</integer>

  <key>StandardOutPath</key>
  <string>$(xml_escape "$LOG_DIR/dsh-hostd.log")</string>

  <key>StandardErrorPath</key>
  <string>$(xml_escape "$LOG_DIR/dsh-hostd.err.log")</string>
</dict>
</plist>
EOF

launchctl bootout "gui/${UID_NUM}" "$PLIST_PATH" >/dev/null 2>&1 || true
launchctl bootstrap "gui/${UID_NUM}" "$PLIST_PATH"
launchctl kickstart -k "gui/${UID_NUM}/com.bslab.dsh-hostd" >/dev/null 2>&1 || true
echo "[3/4] 已配置后台常驻服务 (com.bslab.dsh-hostd)"

# 4. 挂载 DSH 桌面端插件
DISABLE_OLD="y"
read -r -p "如已安装旧版远程插件 ds-harness-remote，是否同时禁用以避免冲突? [Y/n]: " INPUT_DISABLE
if [[ "${INPUT_DISABLE:-Y}" =~ ^[Nn]$ ]]; then
  DISABLE_OLD="n"
fi

if [[ -d "$PROFILE_DIR" ]]; then
  TS="$(date +%Y%m%d%H%M%S)"
  [[ -f "$PROFILE_DIR/package.json" ]] && cp "$PROFILE_DIR/package.json" "$PROFILE_DIR/package.json.bak.${TS}"
  [[ -f "$PROFILE_DIR/cordis.patch.yml" ]] && cp "$PROFILE_DIR/cordis.patch.yml" "$PROFILE_DIR/cordis.patch.yml.bak.${TS}"

  if command -v node >/dev/null 2>&1; then
    node -e '
      const fs = require("fs");
      const path = require("path");
      const profileDir = process.argv[1];
      const bridgeDir = process.argv[2];
      const disableOld = process.argv[3] === "y";
      const sockPath = process.argv[4];
      const phoneSockPath = process.argv[5];
      const pkgName = process.argv[6];

      const nmDir = path.join(profileDir, "node_modules");
      fs.mkdirSync(nmDir, { recursive: true });
      const oldLink = path.join(nmDir, "dsh-muscle-link");
      try { fs.rmSync(oldLink, { recursive: true, force: true }); } catch {}
      const linkPath = path.join(nmDir, pkgName);
      try { fs.rmSync(linkPath, { recursive: true, force: true }); } catch {}
      fs.symlinkSync(bridgeDir, linkPath, "dir");

      const pkgPath = path.join(profileDir, "package.json");
      let pkg = { name: "dsh-profile-desktop", private: true, dependencies: {}, dsh: { profile: { bundles: [] } } };
      if (fs.existsSync(pkgPath)) {
        pkg = JSON.parse(fs.readFileSync(pkgPath, "utf8"));
      }
      pkg.dependencies = pkg.dependencies || {};
      delete pkg.dependencies["dsh-muscle-link"];
      pkg.dependencies[pkgName] = `link:${bridgeDir}`;
      pkg.dsh = pkg.dsh || {};
      pkg.dsh.profile = pkg.dsh.profile || {};
      let bundles = Array.isArray(pkg.dsh.profile.bundles) ? [...pkg.dsh.profile.bundles] : [];
      bundles = bundles.filter((b) => b !== "dsh-muscle-link");
      if (disableOld) {
        bundles = bundles.filter((b) => b !== "ds-harness-remote");
      }
      if (!bundles.includes(pkgName)) bundles.push(pkgName);
      pkg.dsh.profile.bundles = bundles;
      fs.writeFileSync(pkgPath, JSON.stringify(pkg, null, 2) + "\n", "utf8");

      const ymlPath = path.join(profileDir, "cordis.patch.yml");
      let lines = fs.existsSync(ymlPath) ? fs.readFileSync(ymlPath, "utf8").split(/\r?\n/) : [];
      if (disableOld) {
        const out = [];
        let inDhr = false;
        let addedDisabled = false;
        for (const line of lines) {
          if (line.startsWith("- id: ds-harness-remote")) {
            inDhr = true;
            addedDisabled = false;
            out.push(line);
            continue;
          }
          if (inDhr && (/^- /.test(line) || line.startsWith("#"))) {
            if (!addedDisabled) {
              out.push("  disabled: true");
              addedDisabled = true;
            }
            inDhr = false;
          }
          if (inDhr) {
            if (/^  disabled:/.test(line)) {
              out.push("  disabled: true");
              addedDisabled = true;
              continue;
            }
            if (/^    enabled:\s*true\s*$/.test(line)) {
              out.push("    enabled: false");
              continue;
            }
            if (/^  config:/.test(line) && !addedDisabled) {
              out.push("  disabled: true");
              addedDisabled = true;
            }
          }
          out.push(line);
        }
        if (inDhr && !addedDisabled) out.push("  disabled: true");
        lines = out;
      }
      let yml = lines.join("\n").replace(/\n?# >>> dsh-muscle-link(?:-bslab)? begin >>>[\s\S]*?# <<< dsh-muscle-link(?:-bslab)? end <<<\n?/g, "\n");
      const block = [
        "# >>> dsh-muscle-link-bslab begin >>>",
        "- id: muscle-link",
        `  name: "${pkgName}"`,
        "  config:",
        "    enabled: true",
        `    hostdSocketPath: ${JSON.stringify(sockPath)}`,
        `    phoneSocketPath: ${JSON.stringify(phoneSockPath)}`,
        "# <<< dsh-muscle-link-bslab end <<<"
      ].join("\n");
      yml = (yml.trimEnd() ? yml.trimEnd() + "\n\n" : "") + block + "\n";
      fs.writeFileSync(ymlPath, yml, "utf8");
    ' "$PROFILE_DIR" "$INSTALL_DIR/host-bridge" "$DISABLE_OLD" "$SOCK_PATH" "$HOME/.dsh/phone-bridge.sock" "$PLUGIN_PKG"
    echo "[4/4] 已挂载 DSH 桌面端插件 ${PLUGIN_PKG}（原配置已自动备份）"
  else
    echo "提示：未检测到 node，请参考《使用指南.md》手动将 ${PLUGIN_PKG} 加入 $PROFILE_DIR。"
  fi
else
  echo "提示：未找到 $PROFILE_DIR，请先启动一次 DSH 桌面端后再重新运行脚本，或参考《使用指南.md》手动挂载。"
fi

# 检查 hostd.sock 是否就绪
READY=0
for _ in $(seq 1 20); do
  if [[ -S "$SOCK_PATH" ]]; then
    READY=1
    break
  fi
  sleep 0.3
done

echo ""
if [[ "$READY" -eq 1 ]]; then
  echo "安装完成！守护进程已在线（$SOCK_PATH）。"
else
  echo "安装已完成，但尚未检测到 $SOCK_PATH，请查看日志：$LOG_DIR/dsh-hostd.err.log"
fi
echo ""
echo "接下来只需 2 步："
echo "  1. 完全退出并重新打开 DSH 桌面端。"
echo "  2. 点击左下角「Muscle Link」状态按钮 ->「生成配对码」，用安卓端（v2.6.2）扫码即可连接。"
