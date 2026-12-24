/** Edits programs at random, at full speed, and checks that the worker survives and does not leak.
 *  Usage: node test/stress.mjs [minutes] */

/* global harness, typing, session, edit -- set on the page's window */
import { heapMiB, openPage } from './browser.mjs';

const minutes = Number(process.argv[2] ?? 4);
const { page, close } = await openPage();
await page.evaluate(async () => {
	window.typing = await import('/typing.mjs');
	window.session = await harness.startWorker();
	const { client, events } = session;
	const random = harness.randomizer(3);
	const junk = [
		...'(){}.<>;,"\'[]@=é\n',
		'->',
		'::',
		'new ',
		'case ',
		'/*',
		'"""',
		'\u{1F600}',
		'\\u0041'
	];
	const methods = [
		'completion',
		'signatureHelp',
		'hover',
		'definition',
		'semanticTokens/full',
		'documentSymbol',
		'formatting',
		'rename'
	];

	/** Returns how many requests were answered and how many of them with an error. */
	window.edit = async (milliseconds) => {
		const counts = { edits: 0, answers: 0, errors: {} };
		const end = performance.now() + milliseconds;
		let text = '';
		while (performance.now() < end) {
			if (counts.edits % 40 === 0) client.open((text = typing.program));
			const from = random(text.length);
			const to = Math.min(text.length, from + (random(3) === 0 ? random(30) : 0));
			const inserted = junk[random(junk.length)];
			const range = { start: harness.positionAt(text, from), end: harness.positionAt(text, to) };
			client.change({ range, text: inserted });
			counts.edits++;
			text = text.slice(0, from) + inserted + text.slice(to);
			const position = harness.positionAt(text, from + inserted.length);
			const requests = methods.map((method) => client.at(method, position, { newName: 'x' }));
			if (random(4) === 0)
				client.notify('$/cancelRequest', { id: requests[random(methods.length)].id });
			for (const { error } of await Promise.all(requests)) {
				counts.answers++;
				// Not that the name can't be changed.
				if (error && error.code !== -32803)
					counts.errors[error.message] = (counts.errors[error.message] ?? 0) + 1;
			}
			if (events.some(({ type }) => type === 'fatal')) throw new Error(JSON.stringify(events));
		}
		return counts;
	};
});
for (let i = 1; i <= minutes; i++) {
	const counts = await page.evaluate(() => edit(60_000));
	console.log(`minute ${i}:`, counts, `heap ${(await heapMiB(page)).toFixed(1)} MiB`);
}
await close();
