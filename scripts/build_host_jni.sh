#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CPP_DIR="$ROOT/app/src/main/cpp"
OUT_DIR="$ROOT/app/src/test/resources/host-jni"

JAVA_HOME_RESOLVED="${JAVA_HOME:-}"
if [[ -z "$JAVA_HOME_RESOLVED" ]]; then
  if [[ -d "$HOME/.local/jdk-17" ]]; then
    JAVA_HOME_RESOLVED="$HOME/.local/jdk-17"
  else
    JAVA_HOME_RESOLVED="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"
  fi
fi

mkdir -p "$OUT_DIR"

gcc -shared -fPIC -O2 -std=c11 -Wall -Wextra \
  -I"$CPP_DIR" \
  -I"$JAVA_HOME_RESOLVED/include" \
  -I"$JAVA_HOME_RESOLVED/include/linux" \
  "$CPP_DIR/monocypher.c" \
  "$CPP_DIR/noise_xx.c" \
  "$CPP_DIR/noise_jni.c" \
  -o "$OUT_DIR/libcooloo_noise.so"

echo "Built host JNI library: $OUT_DIR/libcooloo_noise.so"
