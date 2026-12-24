# clangd in a web worker

Runs [clangd](https://clangd.llvm.org) in the user's browser, compiled to WebAssembly from the
official LLVM release. It is single-threaded, so it works without cross-origin isolation.

```sh
./build.sh [work dir]   # downloads pinned sources and compilers; writes static/lsp/clangd/<version>/ and version.json
node --test test/contract.test.mjs            # the worker's protocol and scheduling
node test/stress.mjs [seconds]                # typing, garbage, deep recursion; prints memory use
node test/bench.mjs [<clangd> <sysroot>]      # latencies, optionally next to a native clangd
node test/compare.mjs [<clangd> <sysroot>]    # answers with parsed and with kept headers, or next to
                                              # those of a native clangd
```

The tests need Playwright and a Chromium; set `CHROMIUM` to use another one than Playwright's own, and
`ASSETS` to test another directory than the current version. A sysroot is a directory with the
packages listed in `pack_headers.py`, unpacked with `dpkg-deb -x`.

The app starts `static/lsp/clangd/<version>/worker.js` as a module worker, posts
`{type: 'init', baseUrl, compilerOptions}` with the URL of that directory, waits for
`{type: 'ready'}`, and exchanges JSON-RPC message objects from then on. `LICENSES.txt` next to the
worker has the licenses of everything that is shipped, and must stay there.

## Starting fast

The first visit downloads 8 MB, and the first program with `<bits/stdc++.h>` takes some 4 seconds
until its diagnostics appear. The user can type meanwhile. On later visits it is under a second,
because the browser keeps two things:

- **The compiled code.** Chromium keeps it with the file in its HTTP cache, but only if the web
  server sends `clangd.wasm.br` with the headers below. In Firefox we saw no difference.

- **The parsed headers** of the last program, about 20 MB in Cache Storage. They are used if a program
  starts with exactly the same `#include` lines and has the same compiler options, and are checked
  against a hash before that. Otherwise clangd parses as usual. They are only kept if there is nothing
  but `#include <...>` and `#pragma GCC optimize` or `target` before the first line of code: no
  comments, no macros, no errors. A new version of the server deletes those of the old one, and a
  crash deletes them too.

## What the web server has to send

`package.sh` compresses the two big files with Brotli, a third smaller than gzip. The browser unpacks
them, so the server must send `clangd.wasm.br` as it is, with these headers, and `headers.bin.br` with
at least the second one:

```
Content-Type: application/wasm
Content-Encoding: br
Cache-Control: public, max-age=31536000, immutable
```

`vercel.json` says so for Vercel. `vite dev` and `vite preview` do it because of the names of the files.
Chromium and Firefox only accept Brotli over HTTPS or from localhost. To try the IDE from another
device, use a preview deployment or a tunnel: with `http://192.168.x.x` C++ has no IntelliSense.

## Parts

- `server/main.cpp`: the entry point. JavaScript calls it once per message, and clangd answers before
  the call returns, using its synchronous mode.
- `server/TidyModule.cpp`: only the clang-tidy checks that clangd enables by default.
- `server/Unused.cpp`: keeps out parts of clang that nobody needs here, such as other processors than
  x86-64. Without it, the download would be 1.4 MB larger.
- `server/PreambleArchive.cpp`: turns the parsed headers into bytes and back.
- `patches/`: what clangd needs to run without threads and with the small stack of a worker. The reason
  for each is at its top.
- `worker.js`: loads everything and decides when clangd does what. Edits are merged until a request needs
  them, diagnostics wait for a pause, and queued requests can be cancelled.
- `pack_headers.py`: the headers of GCC 12 and glibc 2.35 on x86-64 Linux, plus clang's own, in one
  archive that is served from memory.

A definition in a header is reported as a `file:///usr/include/...` location, like a remote clangd does.

If clangd crashes, the worker posts `{type: 'fatal', message}` and must be replaced.
Without [JavaScript Promise Integration](https://v8.dev/blog/jspi), compile-time recursion is limited to
50 template instantiations and 120 `constexpr` calls, because the engine's stack is small.

## Updating LLVM

Change the version and hash in `build.sh`. If a patch does not apply, its header says what it is for.
`server/CMakeLists.txt` and `TidyModule.cpp` repeat the check names from `provideDefaultChecks()` in
clangd's `TidyProvider.cpp`. If a function in `server/Unused.cpp` does not compile any more, it can be
deleted. If `clangd.wasm.br` gets much larger than its 5.8 MB, something in there no longer has an
effect.
