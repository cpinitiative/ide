# Realtime Collaborative IDE

A realtime collaborative IDE with code execution, intellisense, and built-in USACO submissions. Designed primarily for Competitive Programming and USACO, with mobile support for coding on the go.

This IDE is built and maintained by [Nathan Wang](https://github.com/thecodingwizard) and [Benjamin Qi](https://github.com/bqi343/), and is part of the [Competitive Programming Initiative](https://joincpi.org/).

## Running Locally

This project uses the [Firebase Realtime Database](https://firebase.google.com/docs/database). [This tutorial](https://firebase.google.com/codelabs/firestore-web) is helpful (even though Cloud Firestore is not what's being used here). You'll need to install the [firebase CLI](https://firebase.google.com/docs/cli#install_the_firebase_cli) and Node.js 18.

```
npm install
npm run dev
```

`npm run dev` will start a Firebase emulator for you. By default, the dev server uses a local firebase emulator and the production YJS server.

If you want to use the production Firebase server, run `npx vite dev` instead. Note that creating new files will not work.

If you want to use the local YJS server, modify the `.env` file.

Note: If you get a firebase emulators timeout error on Mac, see [firebase/firebase-tools#2379 (comment)](https://github.com/firebase/firebase-tools/issues/2379#issuecomment-951884721) and Issue #67 in this repo.

### Playwright Tests

The e2e tests never touch production. They run against the Firebase emulators (Auth and Realtime Database) and a local copy of the YJS server, which is where the editor contents are stored.

You need Node.js 24, the [firebase CLI](https://firebase.google.com/docs/cli#install_the_firebase_cli) and Java 25 or newer (for the emulators), and [ide-yjs](https://github.com/cpinitiative/ide-yjs) checked out next to this repository:

```
git clone https://github.com/cpinitiative/ide-yjs.git ../ide-yjs
(cd ../ide-yjs && npm install)
npx playwright install chromium
npm test
```

`npm test` starts the emulators, starts the YJS server on port 1234, builds the IDE with the emulators enabled, serves it on port 4174 and then runs the tests in `e2e/`. Set `YJS_DIR` or `YJS_PORT` if your YJS server is somewhere else.

The emulators can't be started twice, so stop `npm run dev` before running `npm test`. Alternatively, keep `npm run dev` running and run `npx playwright test` directly.

### Configuring Firebase

You can update the Firebase configuration (if you want to use a custom firebase project, for example) by modifying `src/lib/firebase/firebase.svelte`.

## Tech Stack

- Code execution through a custom [Serverless Online Judge](https://github.com/cpinitiative/online-judge-rust)
- Realtime collaboration with [YJS](https://github.com/yjs/yjs)
- Codingame's VSCode / Monaco Editor (desktop)
- Codemirror 6 Editor (mobile)
- Code intellisense with language servers that run in the browser ([`browser-lsp/`](browser-lsp/README.md))
- Svelte 5 and SvelteKit
- Tailwind CSS 4
- Firebase Realtime Database
- Playwright for end-to-end testing

Infrastructure monitoring is generously provided by Datadog's OSS program.

<img src="./src/lib/assets/datadog-logo-rgb.svg" width="200" />

## Updating VSCode

We use TypeFox's monaco-langaugeclient, which internally uses codingame's monaco-vscode packages. To update monaco-languageclient:

1. Consult the [Changelog](https://github.com/TypeFox/monaco-languageclient/blob/main/packages/wrapper/CHANGELOG.md)
2. Test that the language client still works, and that the EOL patch still works.

## Contact Info

If you have any questions, please open an issue or reach out to us at usacoguide@gmail.com.

## Misc Notes

### VSCode + YJS EOL Browser Incompatibility

See https://github.com/yjs/y-monaco/issues/6 for steps to reproduce the issue.

To fix, replace something similar to

```javascript
var n = this.configurationService.getValue('files.eol', {
  overrideIdentifier: t,
  resource: e,
});
return n && 'auto' !== n ? n : d.isLinux || d.isMacintosh ? '\n' : '\r\n';
```

with

```javascript
var n = this.configurationService.getValue('files.eol', {
  overrideIdentifier: t,
  resource: e,
});
return n && 'auto' !== n ? n : d.isLinux || d.isMacintosh ? '\n' : '\n';
```

using `package-patch`. You can use `grep -r "this.configurationService.getValue('files.eol'" node_modules/ -l` to find relevant files to patch.

### Troubleshooting `firebase emulators:exec`

If `firebase emulators:exec` fails for unknown reason, try running `firebase emulators:exec "yarn playwright test" || cat firebase-debug.log`.

### Tests that should be written

- Compile error, stdout, stderr
- Too large input
- Too large output
- Classrooms
- Copying files (#64, this broke already lol)
