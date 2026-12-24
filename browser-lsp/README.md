# Language servers in the browser

Completion, diagnostics, hover and so on come from a language server for each language. These run in a web worker on the user's machine, so they answer quickly and cost us nothing.

| Language | Directory                       | Server                                                            | Download | Memory        |
| -------- | ------------------------------- | ----------------------------------------------------------------- | -------- | ------------- |
| C++      | [`clangd/`](clangd/README.md)   | clangd, compiled to WebAssembly                                   | 14 MB    | 300 to 400 MB |
| Java     | [`java/`](java/README.md)       | Eclipse JDT with a thin server around it, compiled to WebAssembly | 4 MB     | 100 MB        |
| Python   | [`pyright/`](pyright/README.md) | pyright                                                           | 1 MB     | 100 to 150 MB |

The first C++ program takes several seconds, most of them for parsing `<bits/stdc++.h>`. The result is saved on the user's device, so that later visits take about one second.

- Each directory here has the sources, build script and tests of one server, and a `version.json`.
- `static/lsp/<name>/<version>/` has the files that are built from it and served as they are. They are committed, so building and deploying the IDE doesn't need any of the compilers.
- `src/lib/lsp/` is the IDE's side: which server to use (`backends.ts`), talking to it (`connection.ts`), and starting, stopping and restarting it (`LanguageSession.ts`).

The editor doesn't wait for a language server. Typing, highlighting and collaboration work before it is there and without it.

## The remote server

Where a server can't run in the browser, the IDE connects to the same kind of server on Modal ([ide-lsp-modal](https://github.com/cpinitiative/ide-lsp-modal)). It passes the reason in the URL, and the server logs it with each session:

- `disabled`: the language is not in `PUBLIC_BROWSER_LSP_LANGUAGES`.
- `unsupported`, `low-memory`, `save-data`: the browser is too old, the device has too little memory, or the user asked for less traffic.
- `failed`: it didn't start or didn't work, twice.
- `forced`: see [Debugging](#debugging).

What would be lost without it:

- Java in older browsers. It needs the newest ones (Chrome 137, Firefox 131, Safari 18.4), and about one in seven desktop browsers worldwide is older (caniuse data of 2026, not our users). Count the `unsupported` sessions of `jdtls` before removing it.
- Renaming and formatting in Java, and some quick fixes such as "Create class". Only the remote server has them, so they are already missing where Java runs in the browser.

## Configuration

In `.env`:

- `PUBLIC_BROWSER_LSP_LANGUAGES`: remove a language from this list to use the remote server for it.
- `PUBLIC_LSP_SERVER`: the remote server. If this is empty there is none, and users who would need it see "IntelliSense is not available in this browser" in the status bar.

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

Browsers may keep these files forever (see `vercel.json`), so never change a file without changing its directory's name. `vercel.json` also declares `clangd.wasm.gzip` to be compressed WebAssembly, which lets browsers save the compiled code. The other `*.gzip` files must not get such headers, because the workers unpack them.

## Checking a deployment

C++ depends on how the web server treats `clangd.wasm.gzip`, and we don't know for certain what Vercel does with the headers in `vercel.json`. So before the first deployment to production, and after changing them, open a preview deployment with a C++ program. The console must say `Connected to LSP (browser).` Then check that the file arrives unchanged:

```sh
file=lsp/clangd/$(jq -r .version browser-lsp/clangd/version.json)/clangd.wasm.gzip
curl -fsS -D - -o /tmp/clangd.wasm.gzip -H 'Accept-Encoding: gzip, br' "https://<host>/$file"
cmp /tmp/clangd.wasm.gzip "static/$file"
```

`cmp` must print nothing, and the headers must include `content-type: application/wasm`, `content-encoding: gzip` and the `cache-control` from `vercel.json`.

If C++ doesn't start, remove the rule for `clangd.wasm.gzip` from `vercel.json`. The worker then unpacks the file itself, and only the browser's copy of the compiled code is lost, so that later visits take longer. Don't try this out in production: browsers keep the files for a year, also with wrong headers.

## Debugging

`localStorage.lspBackend = 'browser'`, `'remote'` or `'off'` forces a choice. The console says which one is connected.

## Licenses

Each directory in `static/lsp/` has a `LICENSES.txt` with the licenses of everything in it. The build scripts write it, and it must stay there.
