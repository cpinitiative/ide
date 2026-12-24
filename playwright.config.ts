import { defineConfig } from '@playwright/test';
import { existsSync } from 'node:fs';

// Not the default port of `vite preview` (4173). A server that already runs is reused, and that one
// could be using production.
const APP_PORT = 4174;

// The YJS server that stores the editor contents (https://github.com/cpinitiative/ide-yjs).
// By default we expect it to be checked out next to this repository.
const YJS_PORT = process.env.YJS_PORT ?? '1234';
const YJS_DIR = process.env.YJS_DIR ?? '../ide-yjs';
if (!existsSync(YJS_DIR)) {
	throw new Error(
		`Could not find the ide-yjs server at ${YJS_DIR}. Clone https://github.com/cpinitiative/ide-yjs ` +
			'next to this repository, or set YJS_DIR to where it is checked out.'
	);
}

export default defineConfig({
	// The tests create real files, so they must never run against production Firebase or the
	// production YJS server. They use the local Firebase emulators (`npm test` starts them with
	// `firebase emulators:exec`) and the local servers below.
	webServer: [
		{
			command: 'npm run dev',
			cwd: YJS_DIR,
			env: { HOST: '127.0.0.1', PORT: YJS_PORT },
			url: `http://127.0.0.1:${YJS_PORT}`,
			reuseExistingServer: !process.env.CI,
			timeout: 120_000
		},
		{
			command: `npm run build && npm run preview -- --port ${APP_PORT} --strictPort`,
			env: {
				PUBLIC_USE_FIREBASE_EMULATORS: 'true',
				PUBLIC_YJS_SERVER: `ws://localhost:${YJS_PORT}`
			},
			port: APP_PORT,
			reuseExistingServer: !process.env.CI,
			timeout: 300_000
		}
	],

	use: {
		baseURL: `http://localhost:${APP_PORT}`
	},

	// Monaco takes a while to load, and several tests wait on a second browser tab syncing.
	timeout: 60_000,
	expect: { timeout: 15_000 },

	testDir: 'e2e'
});
