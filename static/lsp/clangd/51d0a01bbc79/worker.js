// Runs clangd in a dedicated module worker.
//
// Main thread -> worker: {type: 'init', baseUrl, compilerOptions}, then JSON-RPC
// message objects. Worker -> main thread: {type: 'progress', loaded, total},
// then {type: 'ready'} or {type: 'error', message}, then JSON-RPC message
// objects, and {type: 'fatal', message} if clangd crashes.
//
// clangd is single-threaded here and handles each message synchronously, so
// scheduling happens in this file:
//  - Edits are held back until something needs them, and merged meanwhile.
//  - Diagnostics are computed once the document has been quiet for a while.
//  - Requests the editor sends on its own after every edit wait for that too.
//  - A document that is opened empty waits a moment for its text: the app opens it before the text
//    arrives, and clangd would start with seconds of work that is only useful for a program without
//    #includes.

const QUIET_MS = 400;
const TEXT_TIMEOUT_MS = 3000;

// Requests that editors send unprompted. They need a full parse of the current
// text, so they are not worth answering while the user is still typing.
const PASSIVE = new Set([
	'textDocument/codeAction',
	'textDocument/documentHighlight',
	'textDocument/documentLink',
	'textDocument/documentSymbol',
	'textDocument/foldingRange',
	'textDocument/inlayHint',
	'textDocument/semanticTokens/full',
	'textDocument/semanticTokens/full/delta'
]);

// JavaScript Promise Integration lets clangd continue on another stack when it
// is about to overflow the small one a worker has.
const canSwitchStacks = 'Suspending' in WebAssembly;

const EXTRA_FLAGS = [
	// The judge's compiler knows '#pragma GCC optimize' and friends, clang does not.
	'-Wno-unknown-pragmas',
	// clang's advice to use less stack, meant for its own developers.
	'-Wno-stack-exhausted',
	// The parser does not switch stacks. Safari's workers have the smallest ones: 512 KiB.
	'-fbracket-depth=128',
	// Without a second stack, programs that recurse deeply at compile time get an
	// error message instead, well before the depth that would crash.
	...(canSwitchStacks ? [] : ['-ftemplate-depth=50', '-fconstexpr-depth=120'])
];

// Parsing <bits/stdc++.h> takes most of the time from opening a program to its first diagnostics. So
// the last parsed #include block is kept in Cache Storage, in a cache named after our URL, which
// changes with every version. Without storage, clangd just parses again.
const CACHE_PREFIX = 'clangd preamble ';
const HASH_HEADER = 'sha-256';
/** Typing several #includes should not save several times. */
const SAVE_DELAY_MS = 5000;
const STORAGE_TIMEOUT_MS = 2000;

/** Size of the unpacked files, filled in by package.sh. */
const TOTAL_BYTES = 52512930;
let loadedBytes = 0;

const REQUEST_CANCELLED = -32800;
const CONTENT_MODIFIED = -32801;

/** Calls into clangd, see load(). */
let clangd;
let running = false;
let fallbackFlags = [];
let dead = false;

/** JSON-RPC messages clangd has not seen yet, in order. */
let queue = [];
/** Document whose latest text has no diagnostics yet, as {uri, version}. */
let stale = null;
let lastEdit = 0;
let hasDeferredTasks = false;
let timer;
let base;
let saveTimer;

self.onmessage = async ({ data }) => {
	if (data.type === 'memory') {
		// For the tests: the wasm heap is invisible to the page's own statistics.
		return postMessage({ type: 'memory', bytes: clangd.heapSize() });
	}
	if (data.type !== 'init') {
		if (!dead) receive(data);
		return;
	}
	fallbackFlags = [...(data.compilerOptions ?? '').split(/\s+/).filter(Boolean), ...EXTRA_FLAGS];
	try {
		await load(data.baseUrl);
		postMessage({ type: 'ready' });
	} catch (error) {
		dead = true;
		postMessage({ type: 'error', message: String(error) });
	}
};

/**
 * Downloads a gzipped file; resolves to a response with its unpacked contents.
 *
 * We gzip the files ourselves, so that the download size does not depend on the web server. The
 * server should still announce the wasm file with 'Content-Type: application/wasm' and
 * 'Content-Encoding: gzip'. Then the browser unpacks it, and can keep the compiled code for the
 * next visit, which it only does if compileStreaming() gets the response of a fetch.
 */
async function fetchFile(url) {
	let response = await fetch(url);
	if (!response.ok) throw new Error(`${url}: HTTP ${response.status}`);
	const reader = response.clone().body.getReader();
	const { value: start } = await reader.read();
	reader.cancel();
	const isPacked = start[0] === 0x1f && start[1] === 0x8b;
	if (isPacked || response.headers.get('content-type') !== 'application/wasm') {
		response = new Response(
			isPacked ? response.body.pipeThrough(new DecompressionStream('gzip')) : response.body,
			{ headers: { 'content-type': 'application/wasm' } }
		);
	}
	const count = new WritableStream({
		write(chunk) {
			loadedBytes += chunk.byteLength;
			postMessage({ type: 'progress', loaded: loadedBytes, total: TOTAL_BYTES });
		}
	});
	// Whoever reads the response gets the error.
	response
		.clone()
		.body.pipeTo(count)
		.catch(() => {});
	return response;
}

/** Storage must not hold up anything, whatever happens to it. */
const orTimeout = (promise) =>
	Promise.race([promise, new Promise((resolve) => setTimeout(resolve, STORAGE_TIMEOUT_MS))]);

async function sha256(bytes) {
	return new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)).join();
}

/** Resolves to undefined if there is no intact preamble. */
async function loadPreamble() {
	try {
		for (const name of await caches.keys()) {
			if (name.startsWith(CACHE_PREFIX) && name !== CACHE_PREFIX + base) await caches.delete(name);
		}
		const response = await caches.match(base + 'preamble', { cacheName: CACHE_PREFIX + base });
		const bytes = await response?.arrayBuffer();
		if (bytes && (await sha256(bytes)) === response.headers.get(HASH_HEADER)) {
			return new Uint8Array(bytes);
		}
	} catch (error) {
		console.debug('[clangd] cannot load the parsed headers:', error);
	}
	await forgetPreamble();
}

function savePreamble(parts) {
	clearTimeout(saveTimer);
	saveTimer = setTimeout(async () => {
		try {
			const bytes = await new Blob(parts).arrayBuffer();
			const response = new Response(bytes, { headers: { [HASH_HEADER]: await sha256(bytes) } });
			const cache = await caches.open(CACHE_PREFIX + base);
			await cache.put(base + 'preamble', response);
		} catch (error) {
			console.debug('[clangd] cannot save the parsed headers:', error);
		}
	}, SAVE_DELAY_MS);
}

async function forgetPreamble() {
	clearTimeout(saveTimer);
	try {
		await caches.delete(CACHE_PREFIX + base);
	} catch {
		// There is no storage.
	}
}

async function load(baseUrl) {
	base = baseUrl.endsWith('/') ? baseUrl : baseUrl + '/';
	const preamble = orTimeout(loadPreamble());
	const createClangd = import(/* @vite-ignore */ base + 'clangd.js');
	const archive = fetchFile(base + 'headers.bin.gzip').then((response) => response.arrayBuffer());
	const module = await WebAssembly.compileStreaming(fetchFile(base + 'clangd.wasm.gzip'));
	const { default: createRuntime } = await createClangd;
	let exports;
	let instantiationFailed;
	const failure = new Promise((_, reject) => (instantiationFailed = reject));
	const creation = createRuntime({
		instantiateWasm(imports, done) {
			if (canSwitchStacks) {
				imports.env.clang_run_on_new_stack = new WebAssembly.Suspending(async (fn) => {
					// Safari still uses the old stack until this function has really been suspended.
					await null;
					await WebAssembly.promising(exports.clang_continue_on_new_stack)(fn);
					return true;
				});
			}
			WebAssembly.instantiate(module, imports).then((instance) => {
				exports = instance.exports;
				done(instance, module);
			}, instantiationFailed);
			return {};
		},
		onPreamble: savePreamble,
		onLspMessage: (text) => postMessage(JSON.parse(text)),
		printErr: (text) => console.warn('[clangd]', text)
	});
	// Emscripten waits forever if there is not enough memory for an instance.
	const runtime = await Promise.race([creation, failure]);
	const passBytes = (receive, bytes) => {
		const pointer = runtime._malloc(bytes.length);
		runtime.HEAPU8.set(bytes, pointer);
		receive(pointer, bytes.length);
	};
	passBytes(runtime._clangd_mount, new Uint8Array(await archive));
	const savedPreamble = await preamble;
	if (savedPreamble) passBytes(runtime._clangd_set_saved_preamble, savedPreamble);
	runtime._clangd_start();

	const enter = canSwitchStacks ? WebAssembly.promising : (f) => f;
	const handleMessage = enter(exports.clangd_message);
	clangd = {
		message: (message) => handleMessage(runtime.stringToNewUTF8(JSON.stringify(message))),
		idle: enter(exports.clangd_idle),
		heapSize: () => runtime.HEAPU8.length
	};
}

function receive(message) {
	const { method, params } = message;
	if (method === 'exit') return self.close();
	if (method === '$/cancelRequest') {
		// Requests that are no longer queued have already been answered.
		return dropRequests((queued) => queued.id === params.id, REQUEST_CANCELLED);
	}
	if (method === 'textDocument/didChange') {
		lastEdit = performance.now();
		dropRequests((queued) => PASSIVE.has(queued.method), CONTENT_MODIFIED);
		const previous = queue.at(-1);
		if (previous && isOpenedEmpty(previous) && params.contentChanges.length === 1) {
			const [{ text }] = params.contentChanges;
			Object.assign(previous.params.textDocument, { text, version: params.textDocument.version });
			return schedule();
		}
		if (previous?.method === method && sameDocument(previous, message)) {
			previous.params.contentChanges.push(...params.contentChanges);
			previous.params.textDocument = params.textDocument;
			return schedule();
		}
	}
	if (method === 'textDocument/didOpen') lastEdit = performance.now();
	if (method === 'initialize') {
		params.initializationOptions = { fallbackFlags, ...params.initializationOptions };
	}
	queue.push(message);
	schedule();
}

function dropRequests(predicate, code) {
	queue = queue.filter((message) => {
		if (message.id === undefined || !message.method || !predicate(message)) return true;
		postMessage({ jsonrpc: '2.0', id: message.id, error: { code, message: 'Request dropped' } });
		return false;
	});
}

const sameDocument = (a, b) => a.params.textDocument.uri === b.params.textDocument.uri;
const isOpenedEmpty = ({ method, params }) =>
	method === 'textDocument/didOpen' && !params.textDocument.text;
const canWait = ({ method }) => method === 'textDocument/didChange' || PASSIVE.has(method);

/** Runs step() in a later task, so that messages that arrived meanwhile go first. */
function schedule() {
	// step() calls this again when it is done.
	if (running) return;
	clearTimeout(timer);
	let delay = 0;
	if (
		queue.some(isOpenedEmpty) &&
		queue.every((message) => canWait(message) || isOpenedEmpty(message))
	) {
		delay = Math.max(0, lastEdit + TEXT_TIMEOUT_MS - performance.now());
	} else if (queue.every(canWait)) {
		if (stale || queue.some((message) => !PASSIVE.has(message.method))) {
			delay = Math.max(0, lastEdit + QUIET_MS - performance.now());
		} else if (!queue.length && !hasDeferredTasks) {
			return;
		}
	}
	timer = setTimeout(step, delay);
}

async function step() {
	running = true;
	try {
		const urgent = queue.findIndex((message) => !canWait(message));
		if (urgent >= 0) {
			// Passive requests are overtaken. That is safe: they are all for the
			// current version, because a later edit would have dropped them.
			const edit = queue.findIndex((message) => message.method === 'textDocument/didChange');
			const next = queue.splice(edit >= 0 && edit < urgent ? edit : urgent, 1)[0];
			if (next.method === 'textDocument/didChange') await sendEdit(next, false);
			else await send(next);
		} else if (queue.length || stale) {
			const edit = queue.findIndex((message) => !PASSIVE.has(message.method));
			if (edit >= 0) await sendEdit(queue.splice(edit, 1)[0], true);
			else if (stale) await sendEdit({ params: { textDocument: stale, contentChanges: [] } }, true);
			else await send(queue.shift());
		} else {
			hasDeferredTasks = (await clangd.idle()) !== 0;
		}
	} catch (error) {
		// The heap is in an unknown state after a trap, so there is no way back.
		dead = true;
		queue = [];
		// In case it is the reason, don't crash again on the next visit.
		await orTimeout(forgetPreamble());
		postMessage({ type: 'fatal', message: String(error) });
		return;
	}
	running = false;
	schedule();
}

function sendEdit({ params }, wantDiagnostics) {
	stale = wantDiagnostics ? null : params.textDocument;
	return send({
		jsonrpc: '2.0',
		method: 'textDocument/didChange',
		params: { ...params, wantDiagnostics }
	});
}

function send(message) {
	if (message.method === 'textDocument/didClose') stale = null;
	// Parsing a preamble queues index updates.
	hasDeferredTasks = true;
	return clangd.message(message);
}
