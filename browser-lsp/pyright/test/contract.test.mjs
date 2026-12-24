/** The protocol between the page and the worker, and how the worker schedules its work. */

/* global connect, harness, session -- set on the page's window */
import assert from 'node:assert/strict';
import { after, afterEach, before, test } from 'node:test';
import { openPage } from './browser.mjs';

let chromium, page;
before(async () => {
	chromium = await openPage();
	page = chromium.page;
	await page.evaluate(() => {
		window.connect = async (initialize) => {
			window.session = await harness.startWorker();
			await session.client.initialize(initialize);
			return session.client;
		};
	});
});
afterEach(() => page.evaluate(() => window.session?.worker.terminate()));
after(() => chromium?.close());

test('reports progress, then ready', async () => {
	const events = await page.evaluate(async () => {
		await connect();
		return session.events;
	});
	const progress = events.slice(0, -1);
	assert.ok(progress.length > 0);
	assert.ok(progress.every(({ type }) => type === 'progress'));
	const { loaded, total } = progress.at(-1);
	assert.equal(loaded, total);
	assert.deepEqual(events.at(-1), { type: 'ready' });
});

test('reports an error if its files are missing', async () => {
	const error = await page.evaluate(() => harness.startWorker('/lsp/nowhere/').catch(String));
	assert.match(error, /HTTP 404/);
});

test('works with and without a workspace folder', async () => {
	const messages = await page.evaluate(async () => {
		const uri = 'file:///workspace';
		const messages = [];
		for (const folder of [
			undefined,
			{ rootUri: uri, workspaceFolders: [{ uri, name: 'workspace' }] }
		]) {
			const client = await connect(folder);
			client.open('print(missing)');
			messages.push((await client.diagnostics()).map(({ message }) => message));
			session.worker.terminate();
		}
		return messages;
	});
	assert.deepEqual(messages, Array(2).fill(['"missing" is not defined']));
});

test('merges bursts of edits and checks once, after a pause', async () => {
	const { labels, published, delay } = await page.evaluate(async () => {
		const client = await connect();
		client.open('');
		const text = 'value = "x"\nvalue.isalp\nundefined_name';
		[...text].forEach((character, i) => {
			const { position } = harness.parseCursor(text.slice(0, i) + '|');
			client.change(character, { start: position, end: position });
		});
		const start = performance.now();
		const list = await client.at('completion', { line: 1, character: 11 });
		await client.diagnostics();
		const delay = performance.now() - start;
		return {
			labels: list.items.map(({ label }) => label),
			published: client.notifications.filter(
				({ method }) => method === 'textDocument/publishDiagnostics'
			),
			delay
		};
	});
	assert.deepEqual(labels.slice(0, 1), ['isalpha']);
	assert.equal(published.length, 1);
	assert.equal(published[0].params.version, 39);
	assert.ok(delay >= 390, `diagnostics after ${delay} ms`);
});

test('requests see the text as it was when they were sent', async () => {
	const hovers = await page.evaluate(async () => {
		const client = await connect();
		client.open('');
		const pending = [];
		for (const value of ['[1]', '["a"]', '{}']) {
			client.change(`x = ${value}`);
			pending.push(client.at('hover', { line: 0, character: 0 }));
		}
		return (await Promise.all(pending)).map(({ contents }) => contents.value);
	});
	assert.deepEqual(
		hovers.map((hover) => /x: (.*)/.exec(hover)[1]),
		['list[int]', 'list[str]', 'dict[Unknown, Unknown]']
	);
});

test('drops cancelled requests, and answers each request once', async () => {
	const responses = await page.evaluate(async () => {
		const client = await connect();
		client.open('import os\nos.');
		const requests = [];
		for (let i = 0; i < 20; i++) {
			const params = {
				textDocument: { uri: harness.URI },
				position: { line: 1, character: 3 },
				context: { triggerKind: 1 }
			};
			requests.push(client.rawRequest('textDocument/completion', params));
			if (i > 0) client.notify('$/cancelRequest', { id: requests[i - 1].id });
		}
		const responses = await Promise.all(requests.map(({ response }) => response));
		return responses.map(({ error, result }) => error?.code ?? result.items.length > 100);
	});
	assert.deepEqual(responses, [...Array(19).fill(-32800), true]);
});

test('answers requests while a long check is running', async () => {
	const answered = await page.evaluate(async () => {
		const client = await connect();
		const loop = `
    for i in range(n):
        while lo < hi:
            mid = (lo + hi) // 2
            if a[mid] < i: lo = mid + 1
            elif i % 2: hi = mid; res.append((i, mid))
            else: lo, hi = hi, lo
        res = sorted(res, key=lambda t: (t[1], -t[0]))[:n]`;
		client.open(`def solve(n, a):\n    lo = 0; hi = n; res = []${loop.repeat(60)}\n    a.\n`);
		let checked = false;
		client.diagnostics().then(() => (checked = true));
		// By now the check, which starts after a pause of 400 ms, is under way.
		await new Promise((resolve) => setTimeout(resolve, 450));
		let answered = 0;
		for (; !checked; answered++) await client.at('hover', { line: 1, character: 4 });
		return answered;
	});
	// If the check ran in one go, the first answer would come right before the diagnostics.
	assert.ok(answered > 3, `${answered} requests answered during the check`);
});

test('reports a crash', async () => {
	await page.evaluate(() => connect());
	const worker = page.workers().at(-1);
	await worker.evaluate(() => void setTimeout(() => Promise.reject(new Error('oops'))));
	await page.waitForFunction(() => session.events.at(-1).type === 'fatal');
	const event = await page.evaluate(() => session.events.at(-1));
	assert.deepEqual(event, { type: 'fatal', message: 'Error: oops' });
});
