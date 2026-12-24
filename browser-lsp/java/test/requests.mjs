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
		const offsets = [offset, ...Array.from({ length: positions - 1 }, () => random(text.length))];
		for (const position of offsets.map((o) => positionAt(text, o))) {
			const place = `${position.line + 1}:${position.character}`;
			for (const method of [
				'completion',
				'signatureHelp',
				'hover',
				'definition',
				'references',
				'documentHighlight'
			]) {
				const answer = await client.at(method, position);
				record(`${method} at ${place}`, answer);
				const items = method === 'completion' ? (answer.result?.items ?? []) : [];
				for (const item of items.slice(0, 3)) {
					record(`resolve ${item.label}`, await client.request('completionItem/resolve', item));
				}
			}
		}
		record('diagnostics', await diagnostics);
		const context = { diagnostics: await diagnostics };
		record('codeAction', await client.at('codeAction', undefined, { range: {}, context }));
	}
	return answers;
}
