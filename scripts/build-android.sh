#!/usr/bin/env bash
# Builds the Rust core for arm64 Android, regenerates the Kotlin bindings and
# assembles the release APK into dist/.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
export PATH="$HOME/.cargo/bin:$PATH"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$HOME/Library/Android/sdk/ndk/28.2.13676358}"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"

cd "$ROOT"
# Keep the local Cargo registry path out of release binaries.
if [[ -z "${CARGO_ENCODED_RUSTFLAGS:-}${RUSTFLAGS:-}" ]]; then
  export CARGO_ENCODED_RUSTFLAGS="--remap-path-prefix=$HOME=/build"
fi
cargo ndk -t arm64-v8a -P 26 -o dist/android/jniLibs build -p dsh-ffi --release --lib
if LC_ALL=C grep -aFq -- "$HOME/" dist/android/jniLibs/arm64-v8a/libdsh_ffi.so; then
  echo "Release library contains a local home path. Check the Rust path remapping flags." >&2
  exit 1
fi
# Bindings must come from an unstripped library: release strips UniFFI's metadata symbols.
cargo build -p dsh-ffi --lib
rm -rf dist/android/kotlin
cargo run -q -p dsh-ffi --bin uniffi-bindgen -- generate \
  --library "target/debug/libdsh_ffi.$( [[ $(uname) == Darwin ]] && echo dylib || echo so )" \
  --language kotlin --out-dir dist/android/kotlin --no-format

cd android
[[ -f local.properties ]] || echo "sdk.dir=$HOME/Library/Android/sdk" > local.properties
./gradlew --no-daemon --no-build-cache assembleRelease
cp app/build/outputs/apk/release/app-release.apk "$ROOT/dist/dsh-muscle-go-bslab.apk"
(cd "$ROOT/dist" && shasum -a 256 dsh-muscle-go-bslab.apk > dsh-muscle-go-bslab.apk.sha256)
bash "$ROOT/scripts/prepare-release-notes.sh" "$ROOT/dist"
ls -lh "$ROOT/dist/dsh-muscle-go-bslab.apk" "$ROOT/dist/更新说明.txt"
cat "$ROOT/dist/dsh-muscle-go-bslab.apk.sha256"
