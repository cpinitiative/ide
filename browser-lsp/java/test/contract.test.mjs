/** How the worker starts, schedules and survives; what it answers is up to parity.test.mjs. */

/* global harness, startWorker, sleep, format, endless -- set on the page's window */
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { openPage } from './browser.mjs';

let page, close;
before(async () => {
	({ page, close } = await openPage());
	await page.evaluate(() => {
		window.startWorker = harness.startWorker;
		window.sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
		window.format = (client) =>
			client.at('formatting', undefined, { options: { tabSize: 4, insertSpaces: true } });
		// Type inference takes time exponential in the depth.
		const calls = Array.from({ length: 30 }).reduce((inner, _, i) => `f(x${i} -> ${inner})`, '1');
		window.endless = `import java.util.function.*; class A {
			static <T, R> R f(Function<T, R> g) { return null; }
			static <T, R> R f(Supplier<R> g) { return null; }
			static <T, R> R f(BiFunction<T, T, R> g) { return null; }
			void m() { var z = ${calls}; } }`;
	});
});
after(() => close());

test('reports progress, then ready', async () => {
	const events = await page.evaluate(async () => (await startWorker()).events);
	assert.equal(events.at(-1).type, 'ready');
	const progress = events.slice(0, -1);
	assert.ok(progress.length > 0 && progress.every(({ type }) => type === 'progress'));
	assert.equal(progress.at(-1).loaded, progress.at(-1).total);
});

test('reports an error when files are missing', async () => {
	const message = await page.evaluate(() =>
		startWorker(new URL('/nowhere/', location.href).href).catch((error) => error.message)
	);
	assert.match(message, /404|runtime\.js/);
});

test('answers in order and drops cancelled requests', async () => {
	const answers = await page.evaluate(async () => {
		const { client } = await startWorker();
		client.open('class A { void f(String s) { s. } }');
		const position = { line: 0, character: 31 };
		const order = [];
		const requests = Array.from({ length: 6 }, (_, i) => {
			const request = client.at('completion', position);
			request.then(() => order.push(i));
			return request;
		});
		client.notify('$/cancelRequest', { id: requests[3].id });
		client.notify('$/cancelRequest', { id: 12345 });
		const results = await Promise.all(requests);
		return {
			order,
			results: results.map(({ error, result }) => error?.code ?? result.items.length)
		};
	});
	// The cancellation itself can be confirmed at any time before the request's turn.
	assert.deepEqual(
		answers.order.filter((i) => i !== 3),
		[0, 1, 2, 4, 5]
	);
	assert.equal(answers.results[3], -32800);
	assert.ok(answers.results.every((r, i) => i === 3 || r > 50));
});

test('publishes diagnostics once after a burst of edits, for the final text', async () => {
	const { published, waited } = await page.evaluate(async () => {
		const { client } = await startWorker();
		client.open('class A { int x = ; }');
		let lastEdit;
		for (let i = 0; i < 100; i++) {
			const at = { line: 0, character: 18 + i };
			client.change({ range: { start: at, end: at }, text: '1' });
			if (i % 10 === 0) client.at('documentSymbol');
			lastEdit = performance.now();
			await sleep(10);
		}
		await client.diagnostics();
		const waited = performance.now() - lastEdit;
		await sleep(1000);
		return { waited, published: client.notifications.map(({ params }) => params.diagnostics) };
	});
	assert.equal(published.length, 1);
	assert.match(published[0][0].message, /out of range/);
	assert.ok(waited >= 390, `after ${waited} ms`);
});

test('survives programs that exhaust the stack', async () => {
	const result = await page.evaluate(async () => {
		const { client } = await startWorker();
		const calls = '.append(1)'.repeat(15_000);
		client.open(`class A { Object o = new StringBuilder()${calls}; int bad = "x"; }`);
		const { error } = await client.at('semanticTokens/full');
		const formatting = await format(client);
		const deep = await client.diagnostics();
		client.open('class A { int bad = "x"; }');
		const [{ message }] = await client.diagnostics();
		return { error, formatting, deep, message };
	});
	assert.equal(result.error.code, -32801);
	assert.equal(result.formatting.error.code, -32801);
	assert.deepEqual(result.deep, []);
	assert.match(result.message, /Type mismatch/);
});

test('gives up on endless type inference and recovers', async () => {
	const { first, second, waited, message } = await page.evaluate(async () => {
		const { client } = await startWorker();
		const time = async (action) => {
			const start = performance.now();
			await action();
			return performance.now() - start;
		};
		client.open(endless);
		const first = await time(() => client.at('semanticTokens/full'));
		const second = await time(() => client.at('semanticTokens/full'));
		client.open('class A { int bad = "x"; }');
		let message;
		const waited = await time(async () => ([{ message }] = await client.diagnostics()));
		return { first, second, waited, message };
	});
	assert.ok(first < 4000, `${first} ms`);
	assert.ok(second < 1000, `${second} ms`);
	assert.ok(waited < 3000, `${waited} ms`);
	assert.match(message, /Type mismatch/);
});

test('gives up on formatting that takes too long and recovers', async () => {
	const { slow, edits } = await page.evaluate(async () => {
		const { client } = await startWorker();
		// Trying out where to wrap the lines takes long for nested calls.
		const calls = 'foo(aaaaa, bbb, '.repeat(60) + '1' + ', cccc, ddd)'.repeat(60);
		client.open(`class A { ${`int x = ${calls}; `.repeat(100)} }`);
		const slow = await format(client);
		client.open('class A {int x;\n}\n');
		return { slow, edits: (await format(client)).result };
	});
	assert.equal(slow.error.code, -32800);
	assert.deepEqual(
		edits.map(({ newText }) => newText),
		['\n    ']
	);
});
