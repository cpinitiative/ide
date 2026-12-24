/** The requests whose answers parity.test.mjs compares. Runs in the page and in Node. */
import { positionAt, randomizer } from './client.mjs';

/** Makes every kind of request at `positions` places in each program and returns all the answers. */
export async function ask(client, programs, positions) {
	const answers = [];
	const random = randomizer(1);
	for (const { name, text, offset } of programs) {
		const record = (what, answer) => answers.push({ name, what, answer });
		const diagnostics = client.diagnostics();
		client.open(text);
		for (const method of ['documentSymbol', 'semanticTokens/full']) {
			record(method, await client.at(method));
		}
		const options = { tabSize: 4, insertSpaces: true };
		record('formatting', await client.at('formatting', undefined, { options }));
		const offsets = [offset, ...Array.from({ length: positions - 1 }, () => random(text.length))];
		for (const position of offsets.map((o) => positionAt(text, o))) {
			const place = `${position.line + 1}:${position.character}`;
			for (const method of [
				'completion',
				'signatureHelp',
				'hover',
				'definition',
				'references',
				'documentHighlight',
				'prepareRename',
				'rename'
			]) {
				const answer = await client.at(method, position, { newName: 'args' });
				record(`${method} at ${place}`, answer);
				const items = method === 'completion' ? (answer.result?.items ?? []) : [];
				for (const item of items.slice(0, 3)) {
					record(`resolve ${item.label}`, await client.request('completionItem/resolve', item));
				}
			}
		}
		const [start, end] = offsets
			.slice(0, 2)
			.sort((a, b) => a - b)
			.map((o) => positionAt(text, o));
		record(
			'rangeFormatting',
			await client.at('rangeFormatting', undefined, { options, range: { start, end } })
		);
		record('diagnostics', await diagnostics);
		// Compilers report some problems in the order of a hash table with identity hashes.
		const sorted = (await diagnostics).toSorted((a, b) =>
			JSON.stringify(a) < JSON.stringify(b) ? -1 : 1
		);
		for (const context of [
			{ diagnostics: sorted },
			{ diagnostics: [], only: ['source.organizeImports'] }
		]) {
			record('codeAction', await client.at('codeAction', undefined, { range: {}, context }));
		}
	}
	return answers;
}
