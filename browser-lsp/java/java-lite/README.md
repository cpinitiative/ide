# java-lite

A Java language server for single-file programs. The IDE uses `core/` compiled to WebAssembly, see
[the parent directory](../README.md). It can also run on a JVM, where one small process serves many
users. That is what the tests compare the browser version with, and it isn't deployed.

It uses the same compiler, completion engine and formatter as jdtls (Eclipse JDT), but none of the workspace,
build, indexing and plug-in machinery around them. What remains is a library that is given one file
and the public API of the JDK, and some code that turns its results into LSP.

Supported: diagnostics, completion (with imports, snippets, documentation), signature help, hover,
go to definition, references, highlights, outline, semantic tokens, rename, formatting, organize
imports, and quick fixes for the errors that are common in contest programs.
Programs are compiled as Java 21; see `RELEASE` in `build.sh`. The class may have any name.

- **Rename** compiles the program again with the new name and refuses, with a message for the user, if
  that would cause an error or make any name mean something else. It doesn't touch comments.
- **Quick fixes** are chosen by the id of the compiler's problem, never by its message. `QuickFixes.fix`
  lists them. Creating variables, fields and methods needs the most code, with `Place.expectedType`,
  so drop that first if this becomes a burden. jdtls also has "Add unimplemented
  methods", "Create constructor", "Create class" and "Extract to method", which are missing here.
- **Formatting** is Eclipse's formatter with the options that jdtls sets by default, see `Formatting`.
  Two things differ: examples in Javadoc's `<pre>` are only formatted if they are whole classes; and
  nothing is changed if Eclipse's formatter fails or would change more than white space and comments,
  which happens with some syntax errors. `test/formatting.txt` was recorded from jdtls 1.64 with its
  default settings and four spaces. If a new JDT version formats something differently, look at the
  difference and put java-lite's own output there.

## Build, test, run

    JAVA_HOME=/opt/java ./build.sh dist        # JDK 25; downloads two jars from Maven Central
    JAVA_LITE=$PWD/dist pytest test            # takes about a minute
    dist/java-lite --stdio                     # one session
    dist/java-lite --listen /run/java.sock     # one session per connection; or a localhost port

At run time only `dist` (without `dist/work`) and the same JDK are needed. `java-lite.aot` is tied to
that JDK and jar; with another one the JVM ignores it and takes about half a second longer to start.

Settings: `JAVA_LITE_HEAP` (default 256m), and system properties `javalite.workers` (compiler
threads, default 2), `javalite.timeoutMillis` (4000), `javalite.diagnosticsDelay` (400),
`javalite.maxSessions` (200).

## Layout

- `core/`: the language server itself, `javalite.Session`: messages in, messages out. It has no
  threads, files, sockets or clocks, so that it can also be compiled to WebAssembly. The host passes
  in the JDK archive as a `byte[]`, documentation, and a function that says when to give up, and
  calls `publishDiagnostics` when the user pauses.
- `server/`: the host for the JVM: transport, worker threads, timeouts.
- `shim/`: stand-ins for the Eclipse classes that need a workspace, with the original names. The formatter
  needs those in `dom`, `jface` and `text`.
- `tools/Link.java`: merges everything into one jar with only what is reachable (`shim/` wins over
  Eclipse's classes), and fails if a class or member is missing. This is what to look at after
  changing the JDT version. It also inserts cancellation checks into the compiler and the formatter.
- `tools/BuildApi.java`: writes `api.bin` and `docs.bin` from the JDK's `ct.sym` and `src.zip`.
- `tools/Train.java`: the session recorded into `java-lite.aot`.

## Isolation

Sessions share only the immutable JDK archive. A few worker threads take turns over the sessions, one
message at a time. A request that takes over 4 seconds is given up, and a session that keeps causing
that gets less time with each attempt and regains it slowly; until then it may show no diagnostics
for a big program. A client that sends or leaves unread over 8 MB is disconnected. If a thread hangs in spite of that, its session is closed and
another thread takes its place; after three of those the process exits. Files over 200,000 characters
or nested over 200 levels deep are not analyzed.

## Licenses

`java-lite.jar` contains parts of Eclipse JDT (EPL-2.0), and `shim/` follows its interfaces. `api.bin`
and `docs.bin` are derived from OpenJDK (GPL-2.0 with Classpath Exception). The build puts their
license texts into `dist/licenses`; ship that directory along with the files.
