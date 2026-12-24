/** The worker must answer like the stock pyright-langserver it replaces. */

/* global harness -- set on the page's window */
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { openPage } from './browser.mjs';
import { startNative } from './native.mjs';
import { observe } from './observe.mjs';
import { programs } from './programs.mjs';

let chromium;
before(async () => (chromium = await openPage()));
after(() => chromium?.close());

async function observeNative(program) {
	const { client, stop } = startNative();
	try {
		await client.initialize();
		return await observe(client, program);
	} finally {
		stop();
	}
}

// Every program gets new servers: which auto-imports pyright offers depends on what it has loaded.
for (const [name, program] of Object.entries(programs)) {
	test(name, async () => {
		const [expected, actual] = await Promise.all([
			observeNative(program),
			chromium.page.evaluate(async (program) => {
				const { observe } = await import('/observe.mjs');
				const { client, worker } = await harness.startWorker();
				await client.initialize();
				const results = await observe(client, program);
				worker.terminate();
				return results;
			}, program)
		]);
		for (const [request, result] of Object.entries(expected)) {
			assert.deepEqual(actual[request], result, request);
		}
	});
}
