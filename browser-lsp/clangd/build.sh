#!/usr/bin/env bash
# Builds clangd for the browser from official LLVM sources.
#
# usage: build.sh [work dir]     (default: ./.build, needs about 4 GB)
#
# Needs a Linux host with clang, lld, cmake, ninja, python3, node, xz, dpkg-deb.
# Takes about 25 minutes on 4 cores. The result goes to static/lsp/clangd/<version>
# and the version into version.json.
set -euo pipefail

LLVM_VERSION=23.1.8
LLVM_SHA256=3c29e3e3f31b01df916fabbbf3590bb1901e6e88f96daa1891f9722a33916433
# The compiler that emsdk installs for version 7.0.5, see emsdk's
# emscripten-releases-tags.json. Unlike emsdk, we check its hash.
EMSCRIPTEN_BUILD=0c579737e35d4ae5609d3984dbda51ac113f7dff
EMSCRIPTEN_SHA256=7f9040402eddaa48a673ba1d4268a83b3271222fe6534d7d579f8607e715ebd0
JOBS=${JOBS:-$(nproc)}

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
work=$(mkdir -p "${1:-$here/.build}" && cd "${1:-$here/.build}" && pwd)
src=$work/llvm-$LLVM_VERSION
mkdir -p "$work/downloads"

if [ ! -d "$src" ]; then
  archive=$work/downloads/llvm-$LLVM_VERSION.tar.xz
  [ -f "$archive" ] || curl -fL -o "$archive" \
    "https://github.com/llvm/llvm-project/releases/download/llvmorg-$LLVM_VERSION/llvm-project-$LLVM_VERSION.src.tar.xz"
  echo "$LLVM_SHA256  $archive" | sha256sum -c
  rm -rf "$src.tmp" && mkdir "$src.tmp"
  tar -xf "$archive" -C "$src.tmp" --strip-components=1 \
    --exclude='*/test/*' --exclude='*/unittests/*' --exclude='*/docs/*' \
    "llvm-project-$LLVM_VERSION.src"/{cmake,llvm,clang,clang-tools-extra,libc,third-party}
  for patch in "$here"/patches/*.patch; do
    patch -d "$src.tmp" -p1 < "$patch"
  done
  mv "$src.tmp" "$src"
fi

if [ ! -d "$work/emscripten" ]; then
  archive=$work/downloads/emscripten-$EMSCRIPTEN_BUILD.tar.xz
  [ -f "$archive" ] || curl -fL -o "$archive" \
    "https://storage.googleapis.com/webassembly/emscripten-releases-builds/linux/$EMSCRIPTEN_BUILD/wasm-binaries.tar.xz"
  echo "$EMSCRIPTEN_SHA256  $archive" | sha256sum -c
  rm -rf "$work/emscripten.tmp" && mkdir "$work/emscripten.tmp"
  tar -xf "$archive" -C "$work/emscripten.tmp" --strip-components=1
  mv "$work/emscripten.tmp" "$work/emscripten"
fi
export EM_CONFIG=$work/emscripten.config
cat > "$EM_CONFIG" <<EOF
LLVM_ROOT = '$work/emscripten/bin'
BINARYEN_ROOT = '$work/emscripten'
NODE_JS = '$(command -v node)'
EOF

common=(
  -G Ninja
  -DCMAKE_BUILD_TYPE=Release
  -DLLVM_ENABLE_PROJECTS="clang;clang-tools-extra"
  # clangd only needs to know the target, not to generate code for it.
  -DLLVM_TARGETS_TO_BUILD=X86
  -DLLVM_ENABLE_ZLIB=OFF -DLLVM_ENABLE_ZSTD=OFF -DLLVM_ENABLE_LIBXML2=OFF
  -DLLVM_INCLUDE_TESTS=OFF -DLLVM_INCLUDE_EXAMPLES=OFF
  -DLLVM_INCLUDE_BENCHMARKS=OFF -DLLVM_INCLUDE_DOCS=OFF
)

# Code generators that run during the build must be native.
cmake -S "$src/llvm" -B "$work/native" "${common[@]}" \
  -DCMAKE_C_COMPILER=clang -DCMAKE_CXX_COMPILER=clang++ -DLLVM_USE_LINKER=lld
ninja -C "$work/native" -j "$JOBS" \
  llvm-min-tblgen llvm-tblgen clang-tblgen clang-tidy-confusable-chars-gen

# Compared with this, -Os is 16% smaller to download but 10-15% slower, and
# ThinLTO is 14% larger and not faster. -Oz for only clangd itself, the driver,
# the formatter and other code that takes little time is 5% smaller but 1-2%
# slower.
optimize="-O2 -DNDEBUG"
"$work/emscripten/emscripten/emcmake" cmake -S "$src/llvm" -B "$work/wasm" "${common[@]}" \
  -DCMAKE_C_FLAGS_RELEASE="$optimize" -DCMAKE_CXX_FLAGS_RELEASE="$optimize" \
  -DLLVM_NATIVE_TOOL_DIR="$work/native/bin" \
  -DLLVM_EXTERNAL_PROJECTS=clangd-wasm \
  -DLLVM_EXTERNAL_CLANGD_WASM_SOURCE_DIR="$here/server" \
  -DLLVM_DEFAULT_TARGET_TRIPLE=x86_64-unknown-linux-gnu \
  -DLLVM_HOST_TRIPLE=x86_64-unknown-linux-gnu \
  -DLLVM_ENABLE_THREADS=OFF -DLLVM_ENABLE_PIC=OFF \
  -DLLVM_ENABLE_BACKTRACES=OFF -DLLVM_ENABLE_CRASH_OVERRIDES=OFF \
  -DLLVM_ENABLE_UNWIND_TABLES=OFF -DLLVM_INCLUDE_UTILS=OFF -DLLVM_BUILD_TOOLS=OFF \
  -DCLANG_ENABLE_STATIC_ANALYZER=OFF -DCLANG_PLUGIN_SUPPORT=OFF \
  -DCLANG_TIDY_ENABLE_STATIC_ANALYZER=OFF \
  -DCLANG_TIDY_ENABLE_QUERY_BASED_CUSTOM_CHECKS=OFF \
  -DCLANGD_TIDY_CHECKS=OFF -DCLANGD_BUILD_DEXP=OFF -DCLANGD_BUILD_XPC=OFF
ninja -C "$work/wasm" -j "$JOBS" clangd-wasm

"$here/package.sh" "$work/wasm/bin" "$src" "$work/emscripten/emscripten" "$work/downloads"
