# java-lite in a web worker

Runs a Java language server in the user's browser. [`java-lite/core`](java-lite/README.md) is Eclipse
JDT's compiler, completion engine and formatter with a thin LSP layer. [TeaVM](https://teavm.org)
compiles its bytecode ahead of time to WebAssembly, so nothing is interpreted and no JVM is shipped.
This directory adds what the browser needs around it.

```sh
JAVA_HOME=/path/to/jdk-25 ./build.sh
                             # needs curl; writes static/lsp/java/<version>/ and version.json
node --test --test-concurrency=1 'test/*.test.mjs'
                             # needs a Chromium: `npx playwright install chromium`, or set CHROMIUM_PATH
node test/bench.mjs          # cold start, latencies, CPU, memory
node test/stress.mjs 4       # four minutes of random edits
```

The app starts `static/lsp/java/<version>/worker.js` as a module worker, posts `{type: 'init', baseUrl}`
with the URL of that directory, waits for `{type: 'ready'}`, and exchanges JSON-RPC message objects from
then on. It works without cross-origin isolation. It needs WebAssembly garbage collection and exception
handling with `try_table` (Chrome 137, Firefox 131, Safari 18.4) and answers `{type: 'error'}` without
them.

## Layout

- `host/`: `Main.java`, the functions that `worker.js` calls, and `Jre.java`, the methods of the Java
  library that JDT needs and TeaVM lacks.
- `shim/`: replaces two JDT classes, one because it uses threads and one because it reads files. They
  come on top of those in `java-lite/shim`.
- `teavm/`: runs TeaVM, and tells it which resources and reflection JDT uses. In strict mode the build
  fails if a class or method is missing. **Resources are not checked**: a missing one only shows as a
  stack trace on the console, or as odd results on the inputs that need it.
- `worker.js`: loading, scheduling, timeouts. A program that takes too long to compile makes one request
  fail after 3 seconds, and the following ones after 0.5 seconds until it is fixed.
- `downloads.txt`: hashes, names and URLs of what the build downloads besides Eclipse JDT.

Exhausting the stack is a JavaScript `RangeError` that Java code cannot catch, so `worker.js` does. That
skips Java's `finally` blocks, which is safe because nothing outlives a request but the text and the
results of finished analyses.

`test/parity.test.mjs` compares the answers with the same server on the JVM, which `build.sh` leaves in
`.cache/java-lite`. They have to be identical.

## Updating

For another JDT or Java version, change `java-lite` and rebuild. If TeaVM then reports something missing,
add it to `Jre.java` and `JdtSupport.java`. For another TeaVM version, change `downloads.txt`.

`LICENSES.txt` next to the worker has the licenses of everything that is shipped, and must stay there.
