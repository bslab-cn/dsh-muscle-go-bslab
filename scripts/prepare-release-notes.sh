#!/usr/bin/env bash
# Copies the single-source release notes matching android/app/build.gradle.kts versionName
# into <out_dir>/更新说明.txt. Validates optional expected tag without eval/expression injection.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT_DIR="${1:-$ROOT/dist}"
EXPECTED_TAG="${2:-${RELEASE_TAG:-}}"
GRADLE_FILE="$ROOT/android/app/build.gradle.kts"

if [[ ! -f "$GRADLE_FILE" ]]; then
  echo "error: gradle file not found: $GRADLE_FILE" >&2
  exit 1
fi

VERSION_NAME=$(awk -F'"' '/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"/ { print $2; exit }' "$GRADLE_FILE")
if [[ -z "$VERSION_NAME" ]]; then
  echo "error: failed to read versionName from $GRADLE_FILE" >&2
  exit 1
fi

if [[ ! "$VERSION_NAME" =~ ^[A-Za-z0-9._-]+$ ]]; then
  echo "error: invalid versionName format: $VERSION_NAME" >&2
  exit 1
fi

if [[ -n "$EXPECTED_TAG" ]]; then
  if [[ "$EXPECTED_TAG" != "v$VERSION_NAME" ]]; then
    echo "error: tag '$EXPECTED_TAG' does not match versionName 'v$VERSION_NAME'" >&2
    exit 1
  fi
fi

SOURCE_NOTES="$ROOT/release-notes/$VERSION_NAME.txt"
if [[ ! -f "$SOURCE_NOTES" ]]; then
  echo "error: release notes file not found: $SOURCE_NOTES" >&2
  exit 1
fi

if ! grep -q '[^[:space:]]' "$SOURCE_NOTES"; then
  echo "error: release notes file is empty: $SOURCE_NOTES" >&2
  exit 1
fi

mkdir -p "$OUT_DIR"
DEST_NOTES="$OUT_DIR/更新说明.txt"
cp "$SOURCE_NOTES" "$DEST_NOTES"

echo "Prepared release notes: $DEST_NOTES (from release-notes/$VERSION_NAME.txt)"
if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
  printf 'version=%s\n' "$VERSION_NAME" >> "$GITHUB_OUTPUT"
  printf 'notes_path=%s\n' "$DEST_NOTES" >> "$GITHUB_OUTPUT"
fi
