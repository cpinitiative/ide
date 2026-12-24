import { PUBLIC_BROWSER_LSP_LANGUAGES, PUBLIC_LSP_SERVER } from '$env/static/public';
import type { Language } from '$lib/types';
import {
	connectToWebSocket,
	connectToWorker,
	type LoadProgress,
	type LspConnection
} from './connection';
import { BROWSER_SERVERS } from './browserServers';

export type Backend = {
	/** 'browser' runs on the user's machine for free; 'remote' costs us money while connected. */
	kind: 'browser' | 'remote';
	/** Stop the server after this long without user activity. */
	idleMs: number;
	/** Same, but while the tab is in the background. */
	hiddenIdleMs: number;
	connect: (
		signal: AbortSignal,
		onProgress: (progress: LoadProgress) => void
	) => Promise<LspConnection>;
};

const MINUTE = 60 * 1000;

/** Says why the browser version can't be used, or returns undefined if it can. */
const findObstacle = (language: Language) => {
	if (!PUBLIC_BROWSER_LSP_LANGUAGES.split(',').includes(language)) return 'disabled';

	const { minDeviceMemoryGB, isSupported } = BROWSER_SERVERS[language];
	if (typeof WebAssembly === 'undefined' || typeof DecompressionStream === 'undefined') {
		return 'unsupported';
	}
	if (isSupported && !isSupported()) return 'unsupported';

	// Only Chromium reports these.
	const { deviceMemory, connection } = navigator as Navigator & {
		deviceMemory?: number;
		connection?: { saveData?: boolean };
	};
	if (deviceMemory !== undefined && deviceMemory < minDeviceMemoryGB) return 'low-memory';
	if (connection?.saveData) return 'save-data';
};

/**
 * Returns the language servers to try, in order of preference. There may be none, because there is
 * no remote server if PUBLIC_LSP_SERVER is empty.
 *
 * For debugging, set localStorage.lspBackend to 'browser', 'remote', or 'off' to force a choice.
 */
export const getBackends = (language: Language, compilerOptions: string): Backend[] => {
	const forced = localStorage.getItem('lspBackend');
	if (forced === 'off') return [];

	const backends: Backend[] = [];
	const obstacle =
		forced === 'remote' ? 'forced' : forced === 'browser' ? undefined : findObstacle(language);
	if (!obstacle) {
		const { workerUrl } = BROWSER_SERVERS[language];
		backends.push({
			kind: 'browser',
			// Not about cost: this gives memory back to the user's other tabs.
			idleMs: Infinity,
			hiddenIdleMs: 15 * MINUTE,
			connect: (signal, onProgress) =>
				connectToWorker(workerUrl, { compilerOptions }, signal, onProgress)
		});
	}
	if (PUBLIC_LSP_SERVER && forced !== 'browser') {
		const name = { cpp: 'clangd', java: 'jdtls', py: 'pyright' }[language];
		const params = new URLSearchParams({
			// Tells the server that we can reconnect, so it may drop idle connections sooner.
			reconnect: '1',
			// Why this isn't running in the browser. The server logs it, so that we know how many users
			// still need the server.
			reason: obstacle ?? 'failed'
		});
		if (compilerOptions) params.set('compiler_options', compilerOptions);
		backends.push({
			kind: 'remote',
			idleMs: 2 * MINUTE,
			hiddenIdleMs: MINUTE / 2,
			connect: (signal) => connectToWebSocket(`${PUBLIC_LSP_SERVER}/${name}?${params}`, signal)
		});
	}
	return backends;
};
