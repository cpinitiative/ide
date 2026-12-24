// Runs the Java language server in a dedicated module worker.
//
// Main thread -> worker: {type: 'init', baseUrl}, then JSON-RPC message objects.
// Worker -> main thread: {type: 'progress', loaded, total}, then {type: 'ready'} or
// {type: 'error', message}, then JSON-RPC message objects, and {type: 'fatal', message} if the
// server crashes.
//
// The server handles each message synchronously, so everything about time happens in this file.

/** How long after the last edit diagnostics are computed. */
const QUIET_MS = 400;
// Type inference can take practically forever on a few nested lambdas. Nothing else comes close.
const TIMEOUT_MS = 3000;
// While the program is known to be such a one, requests get less time and diagnostics wait for a
// longer pause, so that typing is possible. Diagnostics still get the full time, to find out when
// that is over.
const SLOW_TIMEOUT_MS = 500;
const SLOW_QUIET_MS = 2000;

const REQUEST_CANCELLED = -32800;
// Clients drop the request silently, whereas they tell the user about other errors.
const CONTENT_MODIFIED = -32801;

/** The exports of host/javalite/browser/Main.java. */
let server;
let dead = false;

/** Messages that have not been handled yet, in order. */
let queue = [];
/** The document that has no diagnostics since its last edit. */
let staleUri = null;
let lastEdit = 0;
let isSlow = false;
let quietTimer;

// Handles one message per task. Everything that has arrived in the meantime is then in the queue,
// where cancellations can find it. Unlike with setTimeout, there is no minimum delay.
const tick = new MessageChannel();
tick.port1.onmessage = handleNext;

self.onmessage = async ({ data }) => {
	if (data.type !== 'init') {
		if (!dead) receive(data);
		return;
	}
	try {
		await load(data.baseUrl);
		postMessage({ type: 'ready' });
	} catch (error) {
		dead = true;
		postMessage({ type: 'error', message: String(error) });
	}
};

/** A module with a function that has a try_table block, the newest feature that TeaVM uses. */
const TRY_TABLE = Uint8Array.of(
	...[0, 97, 115, 109, 1, 0, 0, 0, 1, 4, 1, 96, 0, 0, 3, 2, 1, 0],
	...[10, 8, 1, 6, 0, 31, 64, 0, 11, 11]
);

async function load(baseUrl) {
	if (!WebAssembly.validate(TRY_TABLE)) {
		throw new Error('This browser does not support WebAssembly exception handling');
	}
	const base = baseUrl.endsWith('/') ? baseUrl : baseUrl + '/';
	const fetchFile = async (name) => {
		const response = await fetch(base + name);
		if (!response.ok) throw new Error(`${name}: HTTP ${response.status}`);
		return response;
	};
	const [runtime, ...responses] = await Promise.all([
		import(/* @vite-ignore */ base + 'runtime.js'),
		fetchFile('java-lite.wasm.gzip'),
		fetchFile('api.bin.gzip')
	]);
	const progress = { loaded: 0, total: 0 };
	for (const { headers } of responses) progress.total += Number(headers.get('content-length'));
	const [wasm, api] = await Promise.all(
		responses.map(({ body }) => {
			const count = new TransformStream({
				transform(chunk, controller) {
					progress.loaded += chunk.byteLength;
					postMessage({ type: 'progress', ...progress });
					controller.enqueue(chunk);
				}
			});
			const file = body.pipeThrough(count).pipeThrough(new DecompressionStream('gzip'));
			return new Response(file).arrayBuffer();
		})
	);
	const { exports } = await runtime.load(new Uint8Array(wasm));
	exports.start(new Int8Array(api), (text) => postMessage(JSON.parse(text)));
	server = exports;
	loadDocs(base + 'docs.bin');
}

/** Documentation can come later, and is not worth failing for. Its parts are compressed already. */
async function loadDocs(url) {
	try {
		const response = await fetch(url, { priority: 'low' });
		if (response.ok) server.addDocs(new Int8Array(await response.arrayBuffer()));
	} catch (error) {
		console.warn('No Java documentation', error);
	}
}

function receive(message) {
	const { method, params } = message;
	if (method === 'exit') return self.close();
	if (method === '$/cancelRequest') {
		const index = queue.findIndex(({ id }) => id !== undefined && id === params.id);
		// Requests that are no longer queued have already been answered.
		if (index >= 0) fail(queue.splice(index, 1)[0].id, REQUEST_CANCELLED, 'Request cancelled');
		return;
	}
	if (method === 'textDocument/didOpen' || method === 'textDocument/didChange') {
		staleUri = params.textDocument.uri;
		lastEdit = performance.now();
	}
	queue.push(message);
	if (queue.length === 1) tick.port2.postMessage(null);
	clearTimeout(quietTimer);
}

function handleNext() {
	const message = queue.shift();
	if (message) {
		const timeout = isSlow ? SLOW_TIMEOUT_MS : TIMEOUT_MS;
		const start = performance.now();
		const isDone = run(() => server.receive(JSON.stringify(message), timeout));
		if (!isDone) fail(message.id, CONTENT_MODIFIED, 'Program too deeply nested');
		if (performance.now() - start >= timeout) isSlow = true;
	}
	if (dead) return;
	if (queue.length > 0) return tick.port2.postMessage(null);
	clearTimeout(quietTimer);
	const quiet = isSlow ? SLOW_QUIET_MS : lastEdit + QUIET_MS - performance.now();
	if (staleUri) quietTimer = setTimeout(publishDiagnostics, quiet);
}

function publishDiagnostics() {
	const uri = staleUri;
	staleUri = null;
	const start = performance.now();
	if (!run(() => server.publishDiagnostics(TIMEOUT_MS))) {
		// Better none than outdated ones.
		const params = { uri, diagnostics: [] };
		postMessage({ jsonrpc: '2.0', method: 'textDocument/publishDiagnostics', params });
	}
	isSlow = performance.now() - start >= TIMEOUT_MS;
}

/** Returns false if the compiler ran out of stack, which it survives but does not notice itself. */
function run(action) {
	try {
		action();
		return true;
	} catch (error) {
		// Firefox throws an InternalError.
		if (error instanceof RangeError || error.name === 'InternalError') return false;
		dead = true;
		queue = [];
		postMessage({ type: 'fatal', message: String(error) });
		return true;
	}
}

function fail(id, code, message) {
	if (id !== undefined) postMessage({ jsonrpc: '2.0', id, error: { code, message } });
}
