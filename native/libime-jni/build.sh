#!/usr/bin/env bash
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
REPO=$(cd "$HERE/../.." && pwd)
WORK=${WM_LIBIME_WORK:-${TMPDIR:-/tmp}/wmkeyboard-libime-1.1.18}
OUT=${WM_LIBIME_OUT:-$REPO/core/input/src/main/jniLibs}
NDK=${ANDROID_NDK:-${ANDROID_NDK_HOME:-}}
test -f "$NDK/build/cmake/android.toolchain.cmake" || { echo 'Set ANDROID_NDK' >&2; exit 1; }
mkdir -p "$WORK"
fetch() {
    local name=$1 url=$2 commit=$3
    if [ ! -d "$WORK/$name/.git" ]; then
        git init -q "$WORK/$name"
        git -C "$WORK/$name" remote add origin "$url"
        git -C "$WORK/$name" fetch -q --depth 1 origin "$commit"
        git -C "$WORK/$name" checkout -q --detach FETCH_HEAD
    fi
    test "$(git -C "$WORK/$name" rev-parse HEAD)" = "$commit"
}
fetch libime https://github.com/fcitx/libime.git 53df6a248793f9a00c1769e658630de313f3e419
if ! git -C "$WORK/libime" apply --reverse --check "$HERE/segmentgraph-check.patch" 2>/dev/null; then
    git -C "$WORK/libime" apply "$HERE/segmentgraph-check.patch"
fi
git -C "$WORK/libime" submodule update --init --depth 1
test "$(git -C "$WORK/libime/src/libime/core/kenlm" rev-parse HEAD)" = 4cb443e60b7bf2c0ddf3c745378f76cb59e254e5
fetch fcitx5 https://github.com/fcitx/fcitx5.git 373a3ad4983ac07054d6ce3967a59c356af942ec
fetch zstd https://github.com/facebook/zstd.git f8745da6ff1ad1e7bab384bd1f9d742439278e99
BOOST=${BOOST_HEADERS:-$WORK/boost-1.92.0}
if [ ! -d "$BOOST" ]; then
    curl -fL --retry 3 -o "$WORK/boost.tar.xz" https://github.com/boostorg/boost/releases/download/boost-1.92.0/boost-1.92.0-cmake.tar.xz
    echo "9bed76128d4e46755dbe818487788c6fceb6f72b378f4daa49b7e1e600d9088d  $WORK/boost.tar.xz" | sha256sum -c -
    tar -xf "$WORK/boost.tar.xz" -C "$WORK"
fi
for abi in ${WMKB_ABIS:-arm64-v8a armeabi-v7a}; do
    cmake -S "$HERE" -B "$WORK/build-$abi" -G Ninja \
        -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-24 -DANDROID_STL=c++_static \
        -DCMAKE_BUILD_TYPE=Release -DLIBIME_SRC="$WORK/libime" -DFCITX_SRC="$WORK/fcitx5" \
        -DZSTD_SRC="$WORK/zstd" -DBOOST_HEADERS="$BOOST"
    cmake --build "$WORK/build-$abi" --parallel "${CMAKE_BUILD_PARALLEL_LEVEL:-4}"
    mkdir -p "$OUT/$abi"
    cp "$WORK/build-$abi/libwm_libime.so" "$OUT/$abi/libwm_libime.so"
    strip=$(find "$NDK/toolchains/llvm/prebuilt" -name llvm-strip -type f -print -quit)
    "$strip" --strip-unneeded "$OUT/$abi/libwm_libime.so"
done
