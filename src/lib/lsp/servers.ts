import type { Language } from '$lib/types';
import clangd from '../../../browser-lsp/clangd/version.json';
import java from '../../../browser-lsp/java/version.json';
import pyright from '../../../browser-lsp/pyright/version.json';

type Server = {
	workerUrl: string;
	/**
	 * Compared with navigator.deviceMemory, which is rounded to a power of two, so a "4 GB" laptop
	 * reports 4.
	 */
	minDeviceMemoryGB: number;
	/** Checks for browser features that not every browser with WebAssembly has. */
	isSupported?: () => boolean;
};

/**
 * The language servers. They run in a web worker. Their files live in static/lsp and are built by the
 * scripts in browser-lsp/. Each path contains a content hash, so a rebuilt server gets a new URL.
 */
export const SERVERS: Record<Language, Server> = {
	cpp: {
		workerUrl: `/lsp/clangd/${clangd.version}/worker.js`,
		// The tab grows by 300 to 400 MB: fine next to other tabs with 4 GB, but not with 2 GB.
		minDeviceMemoryGB: 4
	},
	java: {
		workerUrl: `/lsp/java/${java.version}/worker.js`,
		// About 100 MB, less than the editor itself.
		minDeviceMemoryGB: 2,
		// Exception handling with try_table (Chrome 137, Firefox 131, Safari 18.4): a module with such a
		// block. Browsers got the garbage collection that the server also needs earlier.
		isSupported: () =>
			WebAssembly.validate(
				Uint8Array.of(
					...[0, 97, 115, 109, 1, 0, 0, 0, 1, 4, 1, 96, 0, 0, 3, 2, 1, 0],
					...[10, 8, 1, 6, 0, 31, 64, 0, 11, 11]
				)
			)
	},
	py: {
		workerUrl: `/lsp/pyright/${pyright.version}/worker.js`,
		// Up to 150 MB.
		minDeviceMemoryGB: 2
	}
};

/** Says why there is no code intelligence here, or returns undefined if there is. */
export const findObstacle = (language: Language): string | undefined => {
	const { minDeviceMemoryGB, isSupported } = SERVERS[language];
	if (
		typeof WebAssembly === 'undefined' ||
		typeof DecompressionStream === 'undefined' ||
		(isSupported && !isSupported())
	) {
		return 'IntelliSense needs a newer browser';
	}
	// Only Chromium reports this.
	const { deviceMemory } = navigator as Navigator & { deviceMemory?: number };
	if (deviceMemory !== undefined && deviceMemory < minDeviceMemoryGB) {
		return 'IntelliSense needs a device with more memory';
	}
};
