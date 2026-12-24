/**
 * Worker entry point: downloads and unpacks the server and its data, then hands over to main.ts.
 *
 * Both are shipped gzip-compressed and unpacked here, so that what users download does not depend
 * on how the static host is configured.
 */

export {};

declare const self: DedicatedWorkerGlobalScope;
/** Combined size of the compressed files, filled in by build.mjs. */
declare const TOTAL_BYTES: number;

async function init(baseUrl: string) {
	const base = baseUrl.endsWith('/') ? baseUrl : baseUrl + '/';
	let loaded = 0;
	const load = async (name: string) => {
		const response = await fetch(base + name);
		if (!response.ok) throw new Error(`${name}: HTTP ${response.status}`);
		const count = new TransformStream<Uint8Array<ArrayBuffer>, Uint8Array<ArrayBuffer>>({
			transform(chunk, controller) {
				loaded += chunk.length;
				self.postMessage({ type: 'progress', loaded, total: TOTAL_BYTES });
				controller.enqueue(chunk);
			}
		});
		const compressed = response.body!.pipeThrough(count);
		return new Response(compressed.pipeThrough(new DecompressionStream('gzip')));
	};

	const [code, archive] = await Promise.all([
		load('server.js.gzip').then((response) => response.text()),
		load('library.bin.gzip').then((response) => response.arrayBuffer())
	]);
	const url = URL.createObjectURL(new Blob([code], { type: 'text/javascript' }));
	try {
		const server: typeof import('./main') = await import(url);
		server.start(self, new Uint8Array(archive));
	} finally {
		URL.revokeObjectURL(url);
	}
}

let ready = false;

/** After an uncaught error the server's view of the document can no longer be trusted. */
function onUncaught(error: unknown) {
	if (!ready) return;
	ready = false;
	self.postMessage({ type: 'fatal', message: String(error) });
}
self.addEventListener('error', (event) => onUncaught(event.error ?? event.message));
self.addEventListener('unhandledrejection', (event) => onUncaught(event.reason));

self.onmessage = async ({ data }: MessageEvent) => {
	if (data?.type !== 'init') return;
	try {
		await init(data.baseUrl);
		ready = true;
		self.postMessage({ type: 'ready' });
	} catch (error) {
		self.postMessage({ type: 'error', message: String(error) });
	}
};
