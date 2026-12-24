/** A minimal LSP client that works in the page and in Node. */
export const uri = 'file:///workspace/main.java';
const textDocument = { uri };

export class Client {
	#send;
	#lastId = 0;
	#version = 0;
	#pending = new Map();
	#onDiagnostics = () => {};
	/** All notifications received so far. */
	notifications = [];

	/** @param send posts a message to the server; answers must be passed to `receive` */
	constructor(send) {
		this.#send = send;
	}

	receive(message) {
		if (message.method) {
			this.notifications.push(message);
			this.#onDiagnostics(message.params.diagnostics);
		} else {
			this.#pending.get(message.id)(message);
			this.#pending.delete(message.id);
		}
	}

	notify(method, params) {
		this.#send({ jsonrpc: '2.0', method, params });
	}

	/** Resolves to the whole response, whether it is a result or an error. */
	request(method, params) {
		const id = ++this.#lastId;
		const response = new Promise((resolve) => this.#pending.set(id, resolve));
		this.#send({ jsonrpc: '2.0', id, method, params });
		return Object.assign(response, { id });
	}

	/** A request about a position in the open file. */
	at(method, position, params) {
		return this.request(`textDocument/${method}`, { textDocument, position, ...params });
	}

	open(text) {
		const version = ++this.#version;
		this.notify('textDocument/didOpen', {
			textDocument: { uri, languageId: 'java', version, text }
		});
	}

	change(...contentChanges) {
		const version = ++this.#version;
		this.notify('textDocument/didChange', { textDocument: { uri, version }, contentChanges });
	}

	/** The next diagnostics that arrive. */
	diagnostics() {
		return new Promise((resolve) => (this.#onDiagnostics = resolve));
	}
}

export function positionAt(text, offset) {
	const lines = text.slice(0, offset).split('\n');
	return { line: lines.length - 1, character: lines.at(-1).length };
}

/** Deterministic, so that failures can be reproduced. */
export function randomizer(seed) {
	return (limit) => (seed = (seed * 48271) % 2147483647) % limit;
}
