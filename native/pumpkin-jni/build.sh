#!/usr/bin/env bash
# ANDROID_NDK=/path/to/ndk bash native/pumpkin-jni/build.sh
# Link to the same OrtGetApiBase stub as sherpa. The APK supplies the runtime.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../.." && pwd)
ndk=${ANDROID_NDK:-${ANDROID_NDK_HOME:-}}
: "${ndk:?Set ANDROID_NDK to the Android NDK directory}"
bins=("$ndk"/toolchains/llvm/prebuilt/*/bin)
bin=${bins[0]}
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
for abi in ${WMKB_ABIS:-arm64-v8a armeabi-v7a}; do
    case "$abi" in
        arm64-v8a) target=aarch64-linux-android24 ;;
        armeabi-v7a) target=armv7a-linux-androideabi24 ;;
        *) echo "Unsupported ABI $abi" >&2; exit 1 ;;
    esac
    out="${PUMPKIN_OUT:-$repo/core/input/src/main/jniLibs}/$abi"
    mkdir -p "$out"
    "$bin/clang" --target="$target" -shared -fPIC -Wl,-soname,libonnxruntime.so \
        "$here/../sherpa-onnx-jni/ort_stub.c" -o "$work/libonnxruntime.so"
    "$bin/clang++" --target="$target" -std=c++17 -shared -O2 -s -fPIC -static-libstdc++ \
        -fvisibility=hidden -Wl,-z,max-page-size=16384 -Wl,-soname,libwm_pumpkin.so \
        "-ffile-prefix-map=$repo=." "-ffile-prefix-map=$ndk=ndk" -I"$here/../onnxruntime-headers" \
        "$here/pumpkin.cpp" "$work/libonnxruntime.so" -o "$out/libwm_pumpkin.so"
done
