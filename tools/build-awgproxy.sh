#!/usr/bin/env bash
# Builds the tunnel of «Настройки → Сеть» (tools/awgproxy: amneziawg-go + gVisor netstack + a SOCKS5/HTTP proxy)
# for the ABIs of the APK. The results are kept in the sources (app/src/main/jniLibs/<abi>/libawgproxy.so), so the
# APK builds without Go; run this after changing tools/awgproxy. Needs Go 1.24+.
#
# arm64 is built for Android itself; armeabi-v7a and x86_64 as static Linux programs (Go wants the NDK for those as
# Android ones) — Android runs them just the same.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/tools/awgproxy"
OUT="$ROOT/app/src/main/jniLibs"
cd "$SRC"
export CGO_ENABLED=0
FLAGS=(-trimpath -ldflags "-s -w -buildid=")
build() { # abi goos goarch [goarm]
  mkdir -p "$OUT/$1"
  GOOS="$2" GOARCH="$3" GOARM="${4:-}" go build "${FLAGS[@]}" -o "$OUT/$1/libawgproxy.so" .
  echo "$1: $(du -h "$OUT/$1/libawgproxy.so" | cut -f1)"
}
build arm64-v8a android arm64
build armeabi-v7a linux arm 7
build x86_64 linux amd64
