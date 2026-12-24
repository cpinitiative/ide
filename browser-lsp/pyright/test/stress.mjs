/**
 * Types and mangles programs for a while, watching memory, then checks that the server still gives
 * the same answers as a new one. Usage: node test/stress.mjs [minutes]
 */

/* global harness, round, session -- set on the page's window */
import assert from 'node:assert/strict';
import { heapMiB, openPage } from './browser.mjs';
import { programs } from './programs.mjs';

const minutes = Number(process.argv[2] ?? 4);
const { page, close } = await openPage();

await page.evaluate(async () => {
	const { type } = await import('/typing.mjs');
	window.session = await harness.startWorker();
	await session.client.initialize();
	session.client.open('');

	/** Random cuts, copies and typos, without waiting for anything. Returns the resulting text. */
	const mangle = (text) => {
		const { client } = session;
		client.change(text);
		const pick = (length) => Math.floor(Math.random() * length);
		for (let i = 0; i < 30; i++) {
			const start = pick(text.length);
			const end = Math.min(text.length, start + pick(12));
			const from = pick(text.length);
			const insert =
				Math.random() < 0.5 ? text.slice(from, from + pick(40)) : '([{"\'\\:\n\t#=.'[pick(14)];
			const { position } = harness.parseCursor(text.replaceAll('|', '!').slice(0, start) + '|');
			const range = {
				start: position,
				end: harness.parseCursor(text.replaceAll('|', '!').slice(0, end) + '|').position
			};
			client.change(insert ?? '', range);
			text = text.slice(0, start) + (insert ?? '') + text.slice(end);
			client.rawRequest(`textDocument/${['completion', 'hover', 'signatureHelp'][i % 3]}`, {
				textDocument: { uri: harness.URI },
				position,
				context: { triggerKind: 1, isRetrigger: false }
			});
		}
		return text;
	};

	window.round = async (texts) => {
		await type(session.client, 15);
		for (const text of texts) {
			mangle(text);
			await session.client.diagnostics();
		}
	};
});

const texts = Object.values(programs).map((program) => program.replace('|', ''));
const end = Date.now() + minutes * 60_000;
while (Date.now() < end) {
	await page.evaluate((texts) => round(texts), texts);
	const left = Math.max(0, (end - Date.now()) / 60_000).toFixed(1);
	console.log(`heap ${(await heapMiB(page)).toFixed(1)} MiB, ${left} minutes left`);
}

const { events, errors, used, fresh } = await page.evaluate(
	async (text) => {
		const ask = async (client) => {
			client.change(text);
			return [await client.diagnostics(), await client.at('hover', { line: 8, character: 18 })];
		};
		const other = await harness.startWorker();
		await other.client.initialize();
		other.client.open('');
		return {
			events: session.events.filter(({ type }) => type !== 'progress'),
			errors: session.client.notifications
				.filter(({ method, params }) => method === 'window/logMessage' && params.type === 1)
				.map(({ params }) => params.message.slice(0, 1000)),
			used: await ask(session.client),
			fresh: await ask(other.client)
		};
	},
	programs.heapq.replace('|', '')
);
console.log('errors logged by the server:', errors);
assert.deepEqual(events, [{ type: 'ready' }]);
assert.deepEqual(used, fresh);
await close();
