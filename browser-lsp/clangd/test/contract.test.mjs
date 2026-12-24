// The protocol between the page and the worker, and how the worker schedules
// its work: node --test contract.test.mjs
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { ASSETS, DEFAULT_FLAGS, marked, URI, WorkerClient } from './client.mjs';

let client;
let published;

before(async () => {
	client = await WorkerClient.launch(ASSETS);
	const receive = client.receive.bind(client);
	client.receive = (message) => {
		if (message.method === 'textDocument/publishDiagnostics') published.push(message.params);
		receive(message);
	};
});
after(() => client?.close());

/** A session in a new worker. */
async function restart(flags = DEFAULT_FLAGS) {
	published = [];
	assert.deepEqual(await client.start(flags), { type: 'ready' });
	await client.initialize();
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const messages = (diagnostics) => diagnostics.map(({ message }) => message);

test('reports progress, then ready', async () => {
	const events = [];
	const started = client.start();
	const { onControl } = client;
	client.onControl = (data) => (events.push(data), onControl(data));
	await started;
	assert.equal(events.at(-1).type, 'ready');
	const progress = events.slice(0, -1);
	assert.ok(progress.length > 0 && progress.every(({ type }) => type === 'progress'));
	assert.equal(progress.at(-1).loaded, progress.at(-1).total);
});

test('reports an error if the download breaks off', async () => {
	assert.equal((await client.start(DEFAULT_FLAGS, '/broken/')).type, 'error');
});

test('reports an error if its files are missing', async () => {
	const { type, message } = await client.start(DEFAULT_FLAGS, '/nowhere/');
	assert.equal(type, 'error');
	assert.match(message, /404|import/);
});

test('reports an error if there is not enough memory', async () => {
	await client.page.route('**/worker.js', async (route) => {
		const response = await route.fetch();
		const fail =
			"WebAssembly.instantiate = () => Promise.reject(new RangeError('Out of memory'));\n";
		await route.fulfill({ response, body: fail + (await response.text()) });
	});
	assert.deepEqual(await client.start(), { type: 'error', message: 'RangeError: Out of memory' });
	await client.page.unroute('**/worker.js');
});

test('uses the compiler options, and ignores those only GCC knows', async () => {
	const code = '#include <bits/stdc++.h>\nint main() { std::print("hi"); int x = 1.5; }\n';
	await restart('-std=c++17 -Wduplicated-cond -Wlogical-op');
	assert.match(messages(await client.open(code)).join(), /No member named 'print'/);
	await restart('-std=c++20 -Wconversion -Wno-unused -Wlogical-op');
	const { text } = marked('#include <span>\nint main() { std::span<int> s; int x = 1.5;@@ }\n');
	assert.deepEqual(messages(await client.open(text)), [
		"Implicit conversion from 'double' to 'int' changes value from 1.5 to 1"
	]);
});

test('survives compiler options that make clang write files', async () => {
	await restart('-std=c++20 -fmodules');
	assert.deepEqual(messages(await client.open('#include <vector>\nstd::vector<int> v = x;\n')), [
		"Use of undeclared identifier 'x'"
	]);
});

test('survives code and options that need what server/Unused.cpp leaves out', async () => {
	const programs = {
		'-std=c++23': 'const char *s = "\\N{DIGIT ONE}";\n',
		'-fms-extensions': 'int main() { __asm { nop } __asm nop\n }\n',
		'-fexperimental-new-constant-interpreter': 'static_assert(1 + 1 == 2);\n',
		'-fprofile-use=x -fapinotes': 'int main() {}\n',
		'--target=aarch64-linux-gnu': 'int main() {}\n'
	};
	for (const [flags, code] of Object.entries(programs)) {
		await restart(flags);
		await client.open(code);
	}
});

test('merges bursts of edits and publishes diagnostics once, after a pause', async () => {
	await restart();
	const head = '#include <bits/stdc++.h>\nusing namespace std;\n';
	await client.open(head);
	published = [];
	const typed = 'int main() { vector<int> v; v.push_b';
	[...typed].forEach((char, character) => {
		const position = { line: 2, character };
		client.change([{ range: { start: position, end: position }, text: char }]);
	});
	const list = await client.query('completion', { line: 2, character: typed.length });
	assert.equal(list.items[0].filterText, 'push_back');
	assert.equal(published.length, 0);
	assert.match(messages(await client.nextDiagnostics()).join(), /No member named 'push_b'/);
	assert.equal(published.length, 1);
});

test('answers a request with the edits before it, not those after it', async () => {
	await restart();
	await client.open('int first; int main() { }\n');
	client.change([{ text: 'int second; int main() { sec }\n' }]);
	const early = client.query('completion', { line: 0, character: 28 });
	client.change([{ text: 'int third_; int main() { thi }\n' }]);
	const late = client.query('completion', { line: 0, character: 28 });
	const names = ({ items }) => items.map((item) => item.filterText);
	assert.ok(names(await early).includes('second'));
	assert.ok(names(await late).includes('third_'));
});

test('waits for the text of a document that is opened empty', async () => {
	await restart();
	client.open('').catch(() => {});
	const passive = client.request('textDocument/documentSymbol', { textDocument: { uri: URI } });
	await sleep(1000);
	assert.deepEqual(published, []);
	const start = { line: 0, character: 0 };
	client.change([{ range: { start, end: start }, text: 'int main() { return x; }\n' }]);
	assert.equal((await passive).error.code, -32801);
	assert.deepEqual(messages(await client.nextDiagnostics()), ["Use of undeclared identifier 'x'"]);
	// But not forever, because it may really be empty.
	await restart();
	const opened = client.open('');
	const symbols = await client.query('documentSymbol');
	assert.deepEqual([symbols, await opened], [[], []]);
	// And not if it is needed.
	await restart();
	client.open('').catch(() => {});
	const { items } = await client.query('completion', start);
	assert.ok(items.length > 0);
});

test('drops queued requests that are cancelled or outdated', async () => {
	await restart();
	// Everything is queued behind the preamble.
	client.open('#include <bits/stdc++.h>\nint main() { }\n');
	const params = { textDocument: { uri: URI } };
	const cancelled = client.request('textDocument/hover', {
		...params,
		position: { line: 1, character: 5 }
	});
	const outdated = client.request('textDocument/documentSymbol', params);
	client.notify('$/cancelRequest', { id: cancelled.id });
	client.change([{ text: 'int main() { }\n' }]);
	assert.equal((await cancelled).error.code, -32800);
	assert.equal((await outdated).error.code, -32801);
});

test('survives a definition outside the document', async () => {
	await restart();
	const { text, position } = marked('#include <bits/stdc++.h>\nstd::vec@@tor<int> v;\n');
	await client.open(text);
	const [{ uri }] = await client.query('definition', position);
	assert.equal(uri, 'file:///usr/include/c%2B%2B/12/bits/stl_vector.h');
});

const PROGRAM =
	'#include <bits/stdc++.h>\nusing namespace std;\nint main() { vector<int> v = 3; }\n';
const PROGRAM_ERRORS = ["No viable conversion from 'int' to 'vector<int>'"];

/** What the worker has stored: cache name -> size of the parsed headers. */
const stored = () =>
	client.page.evaluate(async () => {
		const sizes = {};
		for (const name of await caches.keys()) {
			const cache = await caches.open(name);
			const [entry] = await cache.matchAll();
			sizes[name] = (await entry?.arrayBuffer())?.byteLength ?? 0;
		}
		return sizes;
	});
const clearStorage = () =>
	client.page.evaluate(async () => {
		for (const name of await caches.keys()) await caches.delete(name);
	});
/** Longer than the worker waits before it saves something. */
const SAVED_MS = 8000;

/** Opens a program and waits until the worker has saved what it wants to save. */
async function openAndSave(code) {
	const diagnostics = await client.open(code);
	await client.query('hover', { line: 0, character: 0 });
	await sleep(SAVED_MS);
	return messages(diagnostics);
}

test('keeps the parsed headers for the next visit', async () => {
	await clearStorage();
	await client.page.evaluate(() =>
		Promise.all([caches.open('clangd preamble old'), caches.open('x')])
	);
	await restart();
	assert.deepEqual(await openAndSave(PROGRAM), PROGRAM_ERRORS);
	const { x, ...sizes } = await stored();
	assert.equal(x, 0, 'the cache of something else is still there');
	assert.equal(Object.keys(sizes).length, 1, 'that of an old version is not');
	assert.ok(Object.values(sizes)[0] > 10e6);

	await restart();
	await clearStorage();
	assert.deepEqual(await openAndSave(PROGRAM), PROGRAM_ERRORS);
	assert.deepEqual(await stored(), {}, 'nothing was parsed, so nothing was saved again');
});

test('uses the kept headers only for the same #includes and options', async () => {
	await clearStorage();
	await restart();
	await openAndSave(PROGRAM);
	const missing = ["No member named 'vector' in namespace 'std'"];
	await restart();
	const other = '#include <iostream>\nint main() { std::vector<int> v; }\n';
	assert.deepEqual(messages(await client.open(other)).slice(0, 1), missing);
	await restart('-std=c++17');
	const print = '#include <bits/stdc++.h>\nint main() { std::print("hi"); }\n';
	assert.match(messages(await client.open(print)).join(), /No member named 'print'/);
});

test('does not keep anything else that the user wrote', async () => {
	await clearStorage();
	await restart();
	await openAndSave(`// My name\n${PROGRAM}`);
	await client.replace(`#define SECRET\n${PROGRAM}`);
	await openAndSave(PROGRAM.replace('\n', ' // My name\n'));
	assert.deepEqual(await stored(), {});
});

test('ignores damaged headers, and replaces them', async () => {
	const damage = {
		changed: (bytes) => ((bytes[bytes.length >> 1] ^= 1), bytes),
		truncated: (bytes) => bytes.subarray(0, bytes.length >> 1),
		empty: () => new Uint8Array()
	};
	await clearStorage();
	await restart();
	await openAndSave(PROGRAM);
	const [size] = Object.values(await stored());
	for (const [what, change] of Object.entries(damage)) {
		await client.page.evaluate(async (change) => {
			const cache = await caches.open((await caches.keys())[0]);
			const [request] = await cache.keys();
			const response = await cache.match(request);
			const bytes = eval(change)(new Uint8Array(await response.arrayBuffer()));
			await cache.put(request, new Response(bytes, response));
		}, String(change));
		await restart();
		assert.deepEqual(await stored(), {}, `${what} headers are deleted before they are used`);
		assert.deepEqual(await openAndSave(PROGRAM), PROGRAM_ERRORS);
		assert.deepEqual(Object.values(await stored()), [size]);
	}
});

test('works without storage', async () => {
	await clearStorage();
	const broken = {
		missing: 'delete self.caches; delete WorkerGlobalScope.prototype.caches;',
		forbidden:
			"Object.defineProperty(self, 'caches', { get() { throw new DOMException('No', 'SecurityError'); } });",
		full: "Cache.prototype.put = async () => { throw new DOMException('Full', 'QuotaExceededError'); };",
		stuck: 'CacheStorage.prototype.keys = () => new Promise(() => {});'
	};
	for (const code of Object.values(broken)) {
		await client.page.route('**/worker.js', async (route) => {
			const response = await route.fetch();
			await route.fulfill({ response, body: code + (await response.text()) });
		});
		await restart();
		assert.deepEqual(await openAndSave(PROGRAM), PROGRAM_ERRORS);
		await client.page.unroute('**/worker.js');
	}
});

test('forgets the kept headers after a crash', async () => {
	await clearStorage();
	await restart();
	await openAndSave(PROGRAM);
	await restart();
	await client.open(PROGRAM);
	const event = client.nextControl();
	client.change([{ text: `${PROGRAM}int x = ${'- '.repeat(200000)}1;\n` }]);
	assert.equal((await event).type, 'fatal');
	assert.deepEqual(await stored(), {});
});

test('reports a crash, and a new worker takes over', async () => {
	await restart();
	await client.open('int main() {}\n');
	const event = new Promise((resolve) => (client.onControl = resolve));
	// Unary operators nest without limit.
	client.change([{ text: `int x = ${'- '.repeat(200000)}1;\n` }]);
	const { type, message } = await event;
	assert.equal(type, 'fatal');
	assert.match(message, /RangeError|RuntimeError/);
	await restart();
	assert.deepEqual(messages(await client.open('int main() { return x; }\n')), [
		"Use of undeclared identifier 'x'"
	]);
});
