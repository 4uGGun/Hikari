#!/usr/bin/env bash
# Builds the QuickJS JNI wrapper (wang.harlon.quickjs 3.2.3) for the host JVM so that the Sora
# module runtime can be unit-tested with the very same engine that ships in the APK.
# Output: app/build/quickjs-jvm/libquickjs-java-wrapper.so
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/app/build/quickjs-jvm"
WORK="$OUT/src"
WRAPPER_REV=cfdc05fa11   # "release 3.2.3"
QUICKJS_REV=f209a8556bc6e4e87cd0fb8c0932b47c5f3eeae5
JAVA_HOME="${JAVA_HOME:-/data/tools/jdk21}"
mkdir -p "$WORK/native/cpp"
if [ ! -f "$OUT/libquickjs-java-wrapper.so" ]; then
  cd "$WORK"
  for f in quickjs_context_jni.cpp quickjs_wrapper.cpp quickjs_wrapper.h quickjs_extend_libraries.h; do
    [ -f "native/cpp/$f" ] || curl -fsSL "https://raw.githubusercontent.com/HarlonWang/quickjs-wrapper/$WRAPPER_REV/native/cpp/$f" -o "native/cpp/$f"
  done
  if [ ! -d native/quickjs ]; then
    curl -fsSL "https://github.com/HarlonWang/quickjs/archive/$QUICKJS_REV.tar.gz" -o qjs.tar.gz
    tar -xzf qjs.tar.gz && mv "quickjs-$QUICKJS_REV" native/quickjs && rm qjs.tar.gz
  fi
  Q=native/quickjs
  VER="$(cat $Q/VERSION)"
  mkdir -p obj
  for c in cutils libbf libregexp libunicode quickjs; do
    gcc -c -O2 -fPIC -D_GNU_SOURCE -DCONFIG_VERSION="\"$VER\"" -DCONFIG_BIGNUM "$Q/$c.c" -o "obj/$c.o"
  done
  for c in native/cpp/*.cpp; do
    g++ -c -O2 -fPIC -std=c++11 -DCONFIG_VERSION="\"$VER\"" -DCONFIG_BIGNUM -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" -I"$Q" -Inative/cpp "$c" -o "obj/$(basename "$c" .cpp).o"
  done
  g++ -shared -o "$OUT/libquickjs-java-wrapper.so" obj/*.o -lm -lpthread -ldl
fi
echo "$OUT/libquickjs-java-wrapper.so"
