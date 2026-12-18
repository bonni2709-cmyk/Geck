#!/usr/bin/env bash
# Build GeckRemote.exe (x86_64 Windows GUI) with zig cc cross-compilation.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CACHE="$ROOT/.cache"
ZIG="$CACHE/py/ziglang/zig"
OUT="${1:-$ROOT/release/GeckRemote.exe}"
BUILD="$ROOT/.cache/build_pc"
mkdir -p "$BUILD" "$(dirname "$OUT")"

# 1. Compile resource script (icon + embedded ViGEmBus installer)
(cd "$ROOT/pc" && "$ZIG" rc /:target x86_64-windows-gnu src/driver_res.rc "$BUILD/driver_res.res" 2>&1 | tail -2)

# 2. Compile and link
"$ZIG" cc -target x86_64-windows-gnu -O2 -municode -DUNICODE -D_UNICODE \
  -DGECK_NO_QT -Wall -Wextra -Wno-unused-parameter -Wno-unused-function -Wno-sign-compare -Wno-missing-field-initializers \
  -I "$ROOT/pc/src" -I "$ROOT/pc/src/core" -I "$ROOT/pc/src/win" \
  "$ROOT/pc/src/win/main.c" \
  "$ROOT/pc/src/win/net.c" \
  "$ROOT/pc/src/win/netinfo.c" \
  "$ROOT/pc/src/win/input_inject.c" \
  "$ROOT/pc/src/win/installer.c" \
  "$ROOT/pc/src/win/vigem.c" \
  "$ROOT/pc/src/win/file_log.c" \
  "$ROOT/pc/src/core/crypto.c" \
  "$ROOT/pc/src/core/x25519.c" \
  "$ROOT/pc/src/core/proto.c" \
  "$ROOT/pc/src/core/keys.c" \
  "$ROOT/pc/src/core/motion.c" \
  "$ROOT/pc/src/core/connection.c" \
  "$ROOT/pc/src/qrcodegen.c" \
  "$BUILD/driver_res.res" \
  -Wl,--subsystem,windows -Wl,--gc-sections \
  -o "$OUT" \
  -lws2_32 -lbcrypt -lsetupapi -liphlpapi -lshell32 -luser32 -lgdi32 -lcomctl32 -lole32 -ladvapi32 -lcomdlg32
echo "Built: $OUT"
ls -la "$OUT"
