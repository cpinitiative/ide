# pyright in a web worker

Runs the stock [pyright](https://github.com/microsoft/pyright) language server in the user's browser.
pyright is written in TypeScript, so there is no WebAssembly involved: `build.mjs` bundles the
unmodified `packages/pyright-internal` from a pinned upstream commit with a thin host (`src/`) that
replaces what needs an operating system.

```sh
npm ci
npm run build   # needs git and python3 >= 3.12; writes static/lsp/pyright/<version>/ and version.json
npm run check   # type-checks src/ against upstream
npm test        # needs a Chromium: `npx playwright install chromium`, or set CHROMIUM_PATH
node test/bench.mjs     # cold start, latencies, CPU, heap
node test/stress.mjs 4  # four minutes of typing and garbage
```

The app starts `static/lsp/pyright/<version>/worker.js` as a module worker, posts
`{type: 'init', baseUrl}` with the URL of that directory, waits for `{type: 'ready'}`, and exchanges
JSON-RPC message objects from then on. It works without cross-origin isolation. `LICENSES.txt` next to
the worker has the licenses of everything that is shipped; the worker does not load it.

## How it differs from pyright-langserver

- **Files** (`src/files.ts`): a read-only archive with typeshed's standard library stubs and the
  documentation of CPython's library, which hover texts are taken from (`strip-stdlib.py`). There are
  no third-party stubs, so `import requests` is an error like `import numpy`, not a warning.
- **Environment** (`src/server.ts`): always Python 3.12 on Linux, default settings, English messages.
- **Scheduling** (`src/connection.ts`, `src/analysis.ts`): there is no background thread and no
  cancellation file to poll. Instead, queued requests can be cancelled, runs of edits are merged, and
  diagnostics are pushed by a check that starts 400 ms after the last edit and pauses regularly to answer
  waiting requests. For that, `src/analysis.ts` wraps upstream's `Checker.walk` at runtime; it is the
  only upstream method that is patched.
- **Go to definition** of a library symbol returns a location inside the archive, which the page has no
  file for. Production's locations are paths on the server, so nothing opens there either.

`test/parity.test.mjs` compares everything else with the `pyright` npm package of the same version.

## Updating pyright

Change the tag and commit in `build.mjs` and the `pyright` version in `package.json`, bring the other
dependencies in line with upstream's `pnpm-lock.yaml`, then build, check and test. The parts of upstream
that `src/` relies on are internal, so expect the type check to complain now and then.
