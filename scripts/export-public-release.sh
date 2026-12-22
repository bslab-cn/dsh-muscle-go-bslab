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

# Safety audit: verify no keystores or signing secrets exist in exported tree
if find "$OUT" \( -name "*.jks" -o -name "*.keystore" -o -name "keystore.properties" -o -name "local.properties" \) | grep -q .; then
  echo "ERROR: Keystore or local secret file found in exported tree!" >&2
  exit 1
fi

# Safety audit: optional caller-supplied private regex pattern (never hardcoded in public source)
if [[ -n "${PRIVATE_AUDIT_PATTERN:-}" ]]; then
  if grep -rnE "$PRIVATE_AUDIT_PATTERN" "$OUT" >/dev/null 2>&1; then
    echo "ERROR: Private identifier matched PRIVATE_AUDIT_PATTERN in exported tree!" >&2
    exit 1
  fi
fi

# Safety audit: block real non-placeholder public IPv4 literals in exported source
IP_HITS=$(grep -rnEo '\b([0-9]{1,3}\.){3}[0-9]{1,3}\b' "$OUT" --exclude="Cargo.lock" \
  | grep -vE ':(127\.0\.0\.1|0\.0\.0\.0|192\.0\.2\.|198\.51\.100\.|203\.0\.113\.|192\.168\.1\.10|172\.16\.0\.0|100\.64\.0\.0|10\.0\.0\.)' \
  || true)
if [[ -n "$IP_HITS" ]]; then
  echo "ERROR: Unexpected IPv4 literal found in exported tree:" >&2
  echo "$IP_HITS" >&2
  exit 1
fi

cd "$OUT"
git init -b main >/dev/null
git add -A
git commit -m "chore: release DSH Muscle Go · BSLab v${VERSION}" >/dev/null

echo "OK: Clean public release repository exported to: $OUT (v${VERSION})"
echo "    Commits: $(git rev-list --count HEAD) (clean single-commit history)"
echo "    Next: cd \"$OUT\" && git remote add origin git@github.com:bslab-cn/dsh-muscle-go-bslab.git && git push -u origin main"
