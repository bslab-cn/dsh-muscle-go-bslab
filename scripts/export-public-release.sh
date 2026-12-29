#!/usr/bin/env bash
# Exports a clean, history-scrubbed standalone Git repository ready for public GitHub release.
# Ensures zero legacy commits, zero keystores, zero build artifacts, and zero personal identifiers.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT="${1:-$ROOT/dist/public-release-repo}"
VERSION=$(sed -nE 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/p' "$ROOT/android/app/build.gradle.kts" | head -n 1)
VERSION="${VERSION:-1.0.0}"

rm -rf "$OUT"
mkdir -p "$OUT"

cd "$ROOT"
git archive --format=tar HEAD | tar -x -C "$OUT"

# Keep internal developer handoff notes out of public release mirrors
rm -f "$OUT/docs/UI-HANDOFF.md"

# Safety audit 1: verify no keystores, env files, private keys, or runtime audit logs exist
if find "$OUT" \( \
  -name "*.jks" -o -name "*.keystore" -o -name "keystore.properties" -o -name "local.properties" \
  -o -name ".env" -o -name ".env.*" -o -name "*.pem" -o -name "*.key" -o -name "audit.jsonl" \
\) | grep -q .; then
  echo "ERROR: Keystore, secret, env, private key, or audit log file found in exported tree!" >&2
  exit 1
fi

# Safety audit 2: optional caller-supplied private regex pattern (never hardcoded in public source)
if [[ -n "${PRIVATE_AUDIT_PATTERN:-}" ]]; then
  if grep -rnE "$PRIVATE_AUDIT_PATTERN" "$OUT" >/dev/null 2>&1; then
    echo "ERROR: Private identifier matched PRIVATE_AUDIT_PATTERN in exported tree!" >&2
    exit 1
  fi
fi

# Safety audit 3: block non-placeholder public IPv4 literals & personal /Users/<name> paths across exported tree
python3 - "$OUT" <<'PY'
import os
import re
import sys

root = sys.argv[1]
ip_re = re.compile(r"(?<![0-9.])(?:[0-9]{1,3}\.){3}[0-9]{1,3}(?![0-9.])")
user_path_re = re.compile(r"/Users/([^/\s\"'`)>:;,]+)")

allowed_user_placeholders = {
    "you",
    "user",
    "alice",
    "bob",
    "demo",
    "me",
    "a",
    "a.png",
    "private",
    "replace_user",
    "<you>",
    "<user>",
    "<name>",
}

def is_allowed_ipv4(ip: str, rel_path: str) -> bool:
    parts = [int(p) for p in ip.split(".")]
    if any(p > 255 for p in parts):
        return True  # Not an IPv4 address (e.g. SVG path coordinate)
    if ip in ("127.0.0.1", "0.0.0.0", "255.255.255.0", "255.255.255.255"):
        return True
    a, b, c, _ = parts
    # RFC 5737 documentation ranges
    if (a, b, c) in ((192, 0, 2), (198, 51, 100), (203, 0, 113)):
        return True
    # RFC 1918 private LAN examples and CGNAT example
    if a == 10 or (a == 192 and b == 168) or (a == 172 and 16 <= b <= 31) or (a == 100 and b == 64):
        return True
    # Public DNS resolver literal in risk-detection unit test or non-sending route probe
    if parts == [1, 1, 1, 1] and rel_path.endswith("ApprovalRiskTest.kt"):
        return True
    if parts == [223, 5, 5, 5] and rel_path.endswith("lan_discover.rs"):
        return True
    # Historical dotted version strings inside changelog/release notes
    if rel_path == "CHANGELOG.md" or rel_path.startswith("release-notes/"):
        return True
    # SVG vector path data
    if rel_path.endswith("Icons.kt") or rel_path.endswith(".svg"):
        return True
    return False

ip_hits = []
path_hits = []
host_bridge_checked = 0

skip_exts = (".png", ".jpg", ".jpeg", ".webp", ".gif", ".ico", ".jar", ".zip", ".apk", ".ttf", ".woff", ".woff2")

for dirpath, _, filenames in os.walk(root):
    for fn in filenames:
        full = os.path.join(dirpath, fn)
        rel = os.path.relpath(full, root).replace(os.sep, "/")
        if rel == "Cargo.lock" or fn.lower().endswith(skip_exts):
            continue
        if rel.startswith("host-bridge/"):
            host_bridge_checked += 1
        try:
            with open(full, "r", encoding="utf-8") as fh:
                for lineno, line in enumerate(fh, 1):
                    for m in ip_re.finditer(line):
                        ip = m.group(0)
                        if not is_allowed_ipv4(ip, rel):
                            ip_hits.append(f"{rel}:{lineno}: {ip}")
                    if rel != "scripts/export-public-release.sh":
                        for m in user_path_re.finditer(line):
                            uname = m.group(1)
                            if uname.lower() not in allowed_user_placeholders and not uname.startswith("[^"):
                                path_hits.append(f"{rel}:{lineno}: /Users/{uname}")
        except UnicodeDecodeError:
            continue

if ip_hits:
    print("ERROR: Unexpected IPv4 literal found in exported tree:", file=sys.stderr)
    for h in ip_hits:
        print(f"  {h}", file=sys.stderr)
    sys.exit(1)

if path_hits:
    print("ERROR: Personal /Users/<name> path found in exported tree:", file=sys.stderr)
    for h in path_hits:
        print(f"  {h}", file=sys.stderr)
    sys.exit(1)

print(f"Audit passed: 0 unexpected IPv4 literals, 0 personal /Users paths (host-bridge files checked: {host_bridge_checked})")
PY

cd "$OUT"
git init -b main >/dev/null
git add -A
git commit -m "chore: release DSH Muscle Go · BSLab v${VERSION}" >/dev/null

echo "OK: Clean public release repository exported to: $OUT (v${VERSION})"
echo "    Commits: $(git rev-list --count HEAD) (clean single-commit history)"
echo "    Next: cd \"$OUT\" && git remote add origin git@github.com:bslab-cn/dsh-muscle-go-bslab.git && git push -u origin main"
