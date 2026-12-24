# Language servers in the browser

Completion, diagnostics, hover and so on come from a language server for each language. These run in a web worker on the user's machine, so they answer quickly and cost us nothing.

| Language | Directory                       | Server                                                            | Download | Memory        |
| -------- | ------------------------------- | ----------------------------------------------------------------- | -------- | ------------- |
| C++      | [`clangd/`](clangd/README.md)   | clangd, compiled to WebAssembly                                   | 8 MB     | 300 to 400 MB |
| Java     | [`java/`](java/README.md)       | Eclipse JDT with a thin server around it, compiled to WebAssembly | 4 MB     | 100 MB        |
| Python   | [`pyright/`](pyright/README.md) | pyright                                                           | 1 MB     | 100 to 150 MB |

The first C++ program takes several seconds, most of them for parsing `<bits/stdc++.h>`. The result is saved on the user's device, so that later visits take about one second.

- Each directory here has the sources, build script and tests of one server, and a `version.json`.
- `static/lsp/<name>/<version>/` has the files that are built from it and served as they are. They are committed, so building and deploying the IDE doesn't need any of the compilers.
- `src/lib/lsp/` is the IDE's side: what each server needs (`servers.ts`), talking to it (`connection.ts`), and starting, stopping and restarting it (`LanguageSession.ts`).

The editor doesn't wait for a language server. Typing, highlighting and collaboration work before it is there and without it.

## Who doesn't get them

There is no server to fall back to. The status bar says why there is no IntelliSense, and the rest of the editor works as usual.

- Older browsers. C++ and Python need Chrome 94, Firefox 114 or Safari 16.4, which leaves out under 1% of desktop browsers worldwide. Java needs Chrome 137, Firefox 131 or Safari 18.4, which leaves out about 14% (caniuse data of 2026, not our users).
- Devices that report less than 4 GB of memory for C++, or 2 GB for Java and Python. Only Chromium reports this.
- Phones, which get another editor (CodeMirror). iPads normally identify as a Mac, and get the language servers.

## What a worker has to do

The IDE starts `static/lsp/<name>/<version>/worker.js` as a module worker. All messages are objects sent with `postMessage`.

1. The IDE sends `{type: 'init', baseUrl, compilerOptions}`. `baseUrl` is the directory of `worker.js`.
2. The worker may send `{type: 'progress', loaded, total}`, in bytes, any number of times.
3. The worker sends `{type: 'ready'}`, or `{type: 'error', message}` if it can't start.
4. From then on both sides send [LSP](https://microsoft.github.io/language-server-protocol/) messages, one JSON-RPC object each. The document is `file:///workspace/main.<cpp|java|py>`.
5. If the server crashes, the worker sends `{type: 'fatal', message}`. The IDE replaces the worker.

There is no shutdown: the IDE terminates the worker. Every request needs an answer, also a cancelled one. If one is missing and the worker has sent nothing at all for 30 seconds, the IDE assumes that it is stuck and replaces it. Until the first diagnostics it waits for 90 seconds.

Workers must not need cross-origin isolation, which would break signing in with Firebase.

## Rebuilding

See the README of each server. The build scripts replace the directory in `static/lsp/<name>/` with one that is named after a hash of the new files, and put that hash into `version.json`, which is where the IDE gets it from. Commit both.

Browsers may keep these files forever (see `vercel.json`), so never change a file without changing its directory's name. `vercel.json` also declares all `*.br` files to be compressed with Brotli, so the browser unpacks them, and `*.wasm.br` to be WebAssembly, which lets browsers save the compiled code. The `*.gzip` files must not get such headers, because the workers unpack them.

## Checking a deployment

C++ depends on how the web server treats `*.br` files. Vercel does what `vercel.json` says. After changing that file, check on a preview deployment that a C++ program shows errors, and that the file arrives unchanged:

```sh
file=lsp/clangd/$(jq -r .version browser-lsp/clangd/version.json)/clangd.wasm.br
curl -fsS -D - -o /tmp/clangd.wasm.br -H 'Accept-Encoding: gzip, br' "https://<host>/$file"
cmp /tmp/clangd.wasm.br "static/$file"
```

`cmp` must print nothing, and the headers must include `content-type: application/wasm`, `content-encoding: br` and the `cache-control` from `vercel.json`. Don't try this out in production: browsers keep the files for a year, also with wrong headers.

## Licenses

Each directory in `static/lsp/` has a `LICENSES.txt` with the licenses of everything in it. The build scripts write it, and it must stay there.
