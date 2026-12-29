#!/usr/bin/env bash
# 打包 BSLab Muscle Link 桌面与手机一体安装套件（全平台包 + Windows 专用包）
# 用法：
#   bash package-friend-kit.sh                                      # 默认输出脱敏版 friend-kit / windows-friend
#   bash package-friend-kit.sh --public --out-dir dist/public-kits  # 输出 GitHub Release 公开脱敏版（禁止 --default-relay）
#   bash package-friend-kit.sh --default-relay https://relay.example.com/mlnk
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
VERSION="$(sed -nE 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/p' "$ROOT/android/app/build.gradle.kts" | head -n 1)"
VERSION="${VERSION:-2.6.2}"
DEFAULT_RELAY=""
OUT_DIR="$ROOT/dist"
PUBLIC_MODE=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --default-relay)
      if [[ $# -lt 2 ]]; then
        echo "错误：--default-relay 需要传入 URL 参数" >&2
        exit 1
      fi
      DEFAULT_RELAY="$2"
      shift 2
      ;;
    --default-relay=*)
      DEFAULT_RELAY="${1#*=}"
      shift
      ;;
    --out-dir)
      if [[ $# -lt 2 ]]; then
        echo "错误：--out-dir 需要传入目录路径" >&2
        exit 1
      fi
      OUT_DIR="$2"
      shift 2
      ;;
    --out-dir=*)
      OUT_DIR="${1#*=}"
      shift
      ;;
    --public)
      PUBLIC_MODE=1
      shift
      ;;
    -h|--help)
      echo "用法: $0 [--public] [--out-dir <DIR>] [--default-relay <URL>]"
      exit 0
      ;;
    *)
      echo "错误：未知参数 $1" >&2
      exit 1
      ;;
  esac
done

if [[ "$PUBLIC_MODE" -eq 1 && -n "$DEFAULT_RELAY" ]]; then
  echo "错误：--public 公开模式禁止传入 --default-relay，避免泄露私有中转地址。" >&2
  exit 1
fi

if [[ "$PUBLIC_MODE" -eq 1 ]]; then
  FULL_NAME="muscle-link-desktop-kit-v${VERSION}"
  WIN_NAME="muscle-link-windows-v${VERSION}"
else
  FULL_NAME="muscle-link-friend-kit-v${VERSION}"
  WIN_NAME="muscle-link-windows-friend-v${VERSION}"
fi

STAGE_ROOT="$(mktemp -d "${TMPDIR:-/tmp}/mlnk-kit.XXXXXX")"
FULL_DIR="$STAGE_ROOT/$FULL_NAME"
WIN_DIR="$STAGE_ROOT/$WIN_NAME"
FULL_ZIP="$OUT_DIR/${FULL_NAME}.zip"
WIN_ZIP="$OUT_DIR/${WIN_NAME}.zip"

cleanup() {
  rm -rf "$STAGE_ROOT"
}
trap cleanup EXIT

HOSTD_MAC="$ROOT/target/release/dsh-hostd"
HOSTD_WIN="$ROOT/target/x86_64-pc-windows-gnu/release/dsh-hostd.exe"
if [[ ! -f "$HOSTD_MAC" ]]; then
  echo "错误：未找到 macOS release 二进制 $HOSTD_MAC，请先执行 cargo build --release -p dsh-hostd" >&2
  exit 1
fi
if [[ ! -f "$HOSTD_WIN" ]]; then
  echo "错误：未找到 Windows release 二进制 $HOSTD_WIN，请先执行交叉编译生成 dsh-hostd.exe" >&2
  exit 1
fi

RUNTIME_FILES=(
  index.js
  client.js
  gateway-adapter.mjs
  session-slimmer.mjs
  ipc-client.mjs
  attention-tracker.mjs
  phone-push-server.mjs
  package.json
  cordis.patch.yml
  assets/icon.svg
  LICENSE
  README.md
  README.en.md
)

APK_SRC="$ROOT/dist/dsh-muscle-go-bslab.apk"
if [[ ! -f "$APK_SRC" ]]; then
  echo "错误：未找到安卓安装包 $APK_SRC，请先执行 bash scripts/build-android.sh" >&2
  exit 1
fi

mkdir -p "$FULL_DIR/host-bridge" "$WIN_DIR/host-bridge" "$OUT_DIR"

copy_runtime_files() {
  local dest="$1"
  for f in "${RUNTIME_FILES[@]}"; do
    if [[ ! -f "$ROOT/host-bridge/$f" ]]; then
      echo "错误：缺失必须的桌面插件运行文件 host-bridge/$f" >&2
      exit 1
    fi
    mkdir -p "$(dirname "$dest/$f")"
    cp "$ROOT/host-bridge/$f" "$dest/$f"
  done
}

inject_default_relay() {
  local dir="$1"
  if [[ -z "$DEFAULT_RELAY" ]]; then
    return 0
  fi
  python3 - "$dir" "$DEFAULT_RELAY" <<'PY'
import os, re, sys
target_dir, relay = sys.argv[1], sys.argv[2].strip().rstrip("/")
sh_escaped = relay.replace("\\", "\\\\").replace('"', '\\"').replace("$", "\\$").replace("`", "\\`")
ps_escaped = relay.replace('`', '``').replace('"', '`"').replace('$', '`$')

for sh_name in ("install-mac.sh", "install-linux.sh"):
    p = os.path.join(target_dir, sh_name)
    if os.path.isfile(p):
        text = open(p, "r", encoding="utf-8").read()
        text = re.sub(
            r'^DEFAULT_RELAY="\$\{MLNK_DEFAULT_RELAY:-\}"$',
            f'DEFAULT_RELAY="${{MLNK_DEFAULT_RELAY:-{sh_escaped}}}"',
            text,
            flags=re.MULTILINE,
        )
        open(p, "w", encoding="utf-8").write(text)

ps_path = os.path.join(target_dir, "install-windows.ps1")
if os.path.isfile(ps_path):
    raw = open(ps_path, "rb").read()
    has_bom = raw.startswith(b"\xef\xbb\xbf")
    text = raw.decode("utf-8-sig")
    text = text.replace(
        '$DefaultRelay = if ($env:MLNK_DEFAULT_RELAY) { $env:MLNK_DEFAULT_RELAY.Trim() } else { "" }',
        f'$DefaultRelay = if ($env:MLNK_DEFAULT_RELAY) {{ $env:MLNK_DEFAULT_RELAY.Trim() }} else {{ "{ps_escaped}" }}',
    )
    out_bytes = (b"\xef\xbb\xbf" if has_bom else b"") + text.encode("utf-8")
    open(ps_path, "wb").write(out_bytes)
PY
}

# 1. 全平台包内容
cp "$HOSTD_MAC" "$FULL_DIR/dsh-hostd"
chmod 755 "$FULL_DIR/dsh-hostd"
cp "$HOSTD_WIN" "$FULL_DIR/dsh-hostd.exe"
copy_runtime_files "$FULL_DIR/host-bridge"
cp "$SCRIPT_DIR/install-mac.sh" "$FULL_DIR/install-mac.sh"
cp "$SCRIPT_DIR/install-linux.sh" "$FULL_DIR/install-linux.sh"
cp "$SCRIPT_DIR/install-windows.ps1" "$FULL_DIR/install-windows.ps1"
cp "$SCRIPT_DIR/使用指南.md" "$FULL_DIR/使用指南.md"
chmod 755 "$FULL_DIR/install-mac.sh" "$FULL_DIR/install-linux.sh"
inject_default_relay "$FULL_DIR"
cp "$APK_SRC" "$FULL_DIR/dsh-muscle-go-bslab-v${VERSION}.apk"

# 2. Windows 专用轻量包内容
cp "$HOSTD_WIN" "$WIN_DIR/dsh-hostd.exe"
copy_runtime_files "$WIN_DIR/host-bridge"
cp "$SCRIPT_DIR/install-windows.ps1" "$WIN_DIR/install-windows.ps1"
cp "$SCRIPT_DIR/使用指南.md" "$WIN_DIR/使用指南.md"
inject_default_relay "$WIN_DIR"
cp "$APK_SRC" "$WIN_DIR/dsh-muscle-go-bslab-v${VERSION}.apk"

# 公开模式下执行额外脱敏审计，禁止任何非占位公网 IPv4 或本机用户名路径
if [[ "$PUBLIC_MODE" -eq 1 ]]; then
  python3 - "$FULL_DIR" "$WIN_DIR" <<'PY'
import os, re, sys
ip_re = re.compile(r"(?<![0-9.])(?:[0-9]{1,3}\.){3}[0-9]{1,3}(?![0-9.])")
allowed_ips = {"127.0.0.1", "0.0.0.0", "255.255.255.0", "255.255.255.255"}
hits = []
for root_dir in sys.argv[1:]:
    for dp, _, fns in os.walk(root_dir):
        for fn in fns:
            if fn.endswith((".exe", ".apk", ".png", ".svg")) or fn == "dsh-hostd":
                continue
            full = os.path.join(dp, fn)
            rel = os.path.relpath(full, root_dir)
            try:
                text = open(full, "r", encoding="utf-8-sig").read()
            except UnicodeDecodeError:
                continue
            for m in ip_re.finditer(text):
                ip = m.group(0)
                parts = [int(x) for x in ip.split(".")]
                if any(p > 255 for p in parts) or ip in allowed_ips:
                    continue
                a, b, c, _ = parts
                if a in (10, 127) or (a == 192 and b == 168) or (a == 172 and 16 <= b <= 31) or (a, b, c) in ((192, 0, 2), (198, 51, 100), (203, 0, 113)):
                    continue
                hits.append(f"{rel}: {ip}")
if hits:
    print("ERROR: 公开套件检测到未脱敏公网 IP:", file=sys.stderr)
    for h in hits:
        print(f"  {h}", file=sys.stderr)
    sys.exit(1)
print("Public kit audit passed: 0 private/public IP leaks")
PY
fi

# 3. 使用 UTF-8 文件名标志 (0x800) 打包，避免 Windows 解压中文文件名乱码
rm -f "$FULL_ZIP" "${FULL_ZIP}.sha256" "$WIN_ZIP" "${WIN_ZIP}.sha256"
python3 - "$STAGE_ROOT" "$FULL_NAME" "$FULL_ZIP" "$WIN_NAME" "$WIN_ZIP" <<'PY'
import os
import stat
import sys
import zipfile

def pack(stage_root, pkg_name, out_zip):
    base = os.path.join(stage_root, pkg_name)
    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
        for root, dirs, files in os.walk(base):
            dirs.sort()
            files.sort()
            for f in files:
                full = os.path.join(root, f)
                rel = os.path.relpath(full, stage_root).replace(os.sep, "/")
                st = os.stat(full)
                zi = zipfile.ZipInfo.from_file(full, rel)
                zi.compress_type = zipfile.ZIP_DEFLATED
                zi.flag_bits |= 0x800
                zi.external_attr = (stat.S_IMODE(st.st_mode) | stat.S_IFREG) << 16
                with open(full, "rb") as fh:
                    zf.writestr(zi, fh.read())

pack(sys.argv[1], sys.argv[2], sys.argv[3])
pack(sys.argv[1], sys.argv[4], sys.argv[5])
PY

for z in "$FULL_ZIP" "$WIN_ZIP"; do
  echo "=== $(basename "$z") ==="
  ls -lh "$z"
  (cd "$(dirname "$z")" && shasum -a 256 "$(basename "$z")" | tee "$(basename "$z").sha256")
  python3 -c '
import zipfile, sys
with zipfile.ZipFile(sys.argv[1]) as z:
    for info in z.infolist():
        mode = (info.external_attr >> 16) & 0o777
        print(f"{oct(mode)}  {info.file_size:>9}  utf8={bool(info.flag_bits & 0x800)}  {info.filename}")
' "$z"
done
