import tailwindcss from '@tailwindcss/vite';
import { sveltekit } from '@sveltejs/kit/vite';
import { defineConfig, type Plugin } from 'vite';

/**
 * Leaves the desktop editor out of the server's code. The server never renders it (it is imported in
 * onMount), and vscode-languageclient/browser only exists for browsers.
 */
const noEditorOnServer: Plugin = {
	name: 'no-editor-on-server',
	enforce: 'pre',
	load: (id, options) =>
		options?.ssr && /editor\/monaco\/\w+\.svelte$/.test(id) ? '<!-- browser only -->' : undefined
};

export default defineConfig({
	plugins: [noEditorOnServer, sveltekit(), tailwindcss()],
	worker: { format: 'es' },
	server: {
		// src/lib/lsp/servers.ts reads the versions of the servers from here
		fs: { allow: ['browser-lsp'] }
	}
});
