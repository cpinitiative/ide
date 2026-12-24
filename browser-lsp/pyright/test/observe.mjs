/** Asks a server everything the IDE can ask about one program, in a comparable form. */

import { URI, parseCursor } from './client.mjs';

const LIBRARY = /^file:.*\/(typeshed-fallback|Lib|python)\//;

/**
 * Makes results independent of where a server keeps its library files, and of what strip-stdlib.py
 * changes in the Python sources: line numbers.
 */
function normalize(value) {
	if (typeof value === 'string') return value.replace(LIBRARY, '$1/').replace(/^Lib/, 'python');
	if (Array.isArray(value)) {
		const inSource = (entry) => /\/(Lib|python)\//.test(entry?.uri);
		const sources = new Set(value.filter(inSource).map((entry) => normalize(entry.uri)));
		return [...value.filter((entry) => !inSource(entry)).map(normalize), ...sources];
	}
	if (value === null || typeof value !== 'object') return value ?? null;
	return Object.fromEntries(Object.entries(value).map(([key, entry]) => [key, normalize(entry)]));
}

const byPosition = (a, b) =>
	a.range.start.line - b.range.start.line ||
	a.range.start.character - b.range.start.character ||
	(a.message < b.message ? -1 : 1);

export async function observe(client, program) {
	const { text, position } = parseCursor(program);
	client.open(text);
	const results = {};
	const ask = async (method, extra) => {
		try {
			results[method] = normalize(await client.at(method, position, extra));
		} catch (error) {
			results[method] = `error: ${error.message}`;
		}
	};

	await ask('completion', { context: { triggerKind: 1 } });
	const items = results.completion?.items ?? [];
	results.resolved = [];
	for (const item of items.slice(0, 12)) {
		const resolved = await client.request('completionItem/resolve', item);
		results.resolved.push(normalize(resolved));
	}
	await ask('hover');
	await ask('signatureHelp', { context: { triggerKind: 1, isRetrigger: false } });
	await ask('definition');
	await ask('declaration');
	await ask('typeDefinition');
	await ask('documentHighlight');
	await ask('references', { context: { includeDeclaration: true } });
	// strip-stdlib.py removes function bodies, and with them any mention of the symbol there.
	results.references = results.references?.filter?.((entry) => typeof entry !== 'string') ?? null;
	await ask('prepareRename');
	await ask('rename', { newName: 'renamed' });
	await ask('documentSymbol');

	results.diagnostics = normalize(await client.diagnostics()).sort(byPosition);
	const range = { start: { line: 0, character: 0 }, end: { line: 999, character: 0 } };
	results.codeAction = normalize(
		await client.request('textDocument/codeAction', {
			textDocument: { uri: URI },
			range,
			context: { diagnostics: results.diagnostics }
		})
	);
	return results;
}
