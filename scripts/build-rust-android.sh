#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

# Auto-discover Android SDK & NDK from environment or Nix profile
if [[ -z "${ANDROID_HOME:-}" ]]; then
  if command -v sdkmanager >/dev/null 2>&1; then
    SDK_BIN="$(readlink -f "$(command -v sdkmanager)")"
    export ANDROID_HOME="$(cd "$(dirname "$SDK_BIN")/../../.." && pwd)"
  elif [[ -d "$HOME/Library/Android/sdk" ]]; then
    export ANDROID_HOME="$HOME/Library/Android/sdk"
  fi
fi

if [[ -z "${ANDROID_NDK_HOME:-}" && -n "${ANDROID_HOME:-}" ]]; then
  if [[ -d "$ANDROID_HOME/ndk-bundle" ]]; then
    export ANDROID_NDK_HOME="$(readlink -f "$ANDROID_HOME/ndk-bundle")"
  elif [[ -d "$ANDROID_HOME/ndk" ]]; then
    LATEST_NDK="$(ls -1 "$ANDROID_HOME/ndk" | sort -V | tail -n 1)"
    if [[ -n "$LATEST_NDK" ]]; then
      export ANDROID_NDK_HOME="$(readlink -f "$ANDROID_HOME/ndk/$LATEST_NDK")"
    fi
  fi
fi

echo "Using ANDROID_HOME=${ANDROID_HOME:-<unset>}"
echo "Using ANDROID_NDK_HOME=${ANDROID_NDK_HOME:-<unset>}"

JNI_OUT="$ROOT_DIR/android/app/src/main/jniLibs"
KT_OUT="$ROOT_DIR/android/app/src/main/java"
mkdir -p "$JNI_OUT" "$KT_OUT"

if [[ $# -eq 0 ]]; then
  TARGETS=(arm64-v8a x86_64)
else
  TARGETS=("$@")
fi
NDK_ARGS=()
for abi in "${TARGETS[@]}"; do
  NDK_ARGS+=(-t "$abi")
done

echo "==> Building libor_core.so via cargo-ndk (${TARGETS[*]})"
cargo ndk "${NDK_ARGS[@]}" -o "$JNI_OUT" build -p or-core

echo "==> Building host library to generate UniFFI Kotlin bindings"
cargo build -p or-core
if [[ "$(uname -s)" == "Darwin" ]]; then
  HOST_LIB="$ROOT_DIR/target/debug/libor_core.dylib"
else
  HOST_LIB="$ROOT_DIR/target/debug/libor_core.so"
fi

cargo run -p uniffi-bindgen -- generate \
  --library "$HOST_LIB" \
  --language kotlin \
  --out-dir "$KT_OUT" \
  --no-format

if [[ -n "${ANDROID_HOME:-}" ]]; then
  printf "sdk.dir=%s\n" "$ANDROID_HOME" > "$ROOT_DIR/android/local.properties"
fi

echo "==> Done. Native libs in $JNI_OUT, Kotlin bindings in $KT_OUT/uniffi/or_core/"
