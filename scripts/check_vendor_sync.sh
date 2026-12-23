#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PLANNER_ROOT="$(cd "$ROOT/.." && pwd)"

if [[ ! -d "$PLANNER_ROOT/client/src/client" ]]; then
  echo "Skipping vendor sync check: sibling client/ submodule not found at $PLANNER_ROOT/client"
  exit 0
fi

diff -u "$PLANNER_ROOT/client/src/client/noise_xx.c" "$ROOT/app/src/main/cpp/noise_xx.c"
diff -u "$PLANNER_ROOT/client/src/client/noise_xx.h" "$ROOT/app/src/main/cpp/noise_xx.h"
diff -u "$PLANNER_ROOT/client/vendor/monocypher.c" "$ROOT/app/src/main/cpp/monocypher.c"
diff -u "$PLANNER_ROOT/client/vendor/monocypher.h" "$ROOT/app/src/main/cpp/monocypher.h"

echo "OK: noise_xx.{c,h} and monocypher.{c,h} match client/ byte-for-byte."
