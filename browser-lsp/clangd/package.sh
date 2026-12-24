#!/usr/bin/env bash
# Turns the build output into static assets.
#
# usage: package.sh <dir with clangd-wasm.{js,wasm}> <llvm source> <emscripten> <download cache>
set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
bin=$1 llvm=$2 emscripten=$3 downloads=$4
out=${OUT:-$here/../../static/lsp/clangd}
stage=$(mktemp -d)
header_licenses=$(mktemp)
trap 'rm -rf "$stage" "$header_licenses"' EXIT

cp "$bin/clangd-wasm.js" "$stage/clangd.js"
# Not named .gz: some servers would announce that as Content-Encoding: gzip,
# and the worker would get data that is already decompressed.
gzip -9nc "$bin/clangd-wasm.wasm" > "$stage/clangd.wasm.gzip"
python3 "$here/pack_headers.py" "$downloads" "$llvm/clang/lib/Headers" "$stage/headers.bin" "$header_licenses"
total=$(cat "$bin/clangd-wasm.wasm" "$stage/headers.bin" | wc -c)
sed "s/^const TOTAL_BYTES = 0;/const TOTAL_BYTES = $total;/" "$here/worker.js" > "$stage/worker.js"
gzip -9n --suffix .gzip "$stage/headers.bin"

# These have to accompany every copy of the files above.
{
  section() { printf '%s\n%s\n%s\n\n' "${1//?/=}" "$1" "${1//?/=}"; }
  section "LLVM, modified (in clangd.wasm.gzip and headers.bin.gzip). Source code: https://github.com/llvm/llvm-project"
  cat "$llvm/llvm/LICENSE.TXT" "$llvm/llvm/lib/Support/COPYRIGHT.regex"
  # xxHash, which has its license in the source file.
  sed '/\*\//q' "$llvm/llvm/lib/Support/xxhash.cpp"
  section "Emscripten (in clangd.js and clangd.wasm.gzip)"
  cat "$emscripten/LICENSE"
  section "musl (in clangd.wasm.gzip)"
  cat "$emscripten/system/lib/libc/musl/COPYRIGHT"
  section "libstdc++, glibc, libxcrypt and Linux (headers from Ubuntu's packages, in headers.bin.gzip). Source code: https://launchpad.net/ubuntu/+source"
  cat "$header_licenses"
} > "$stage/LICENSES.txt"

# The directory name changes with the contents, so it can be cached forever.
version=$(cd "$stage" && sha256sum -- * | sha256sum | cut -c1-12)
rm -rf "$out" && mkdir -p "$out"
cp -r "$stage" "$out/$version" && chmod 755 "$out/$version"
echo "{ \"version\": \"$version\" }" > "$here/version.json"
ls -l "$out/$version"
