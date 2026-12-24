/** Minimal LSP client that behaves like the IDE's. Runs both in Node and in the browser. */

export const URI = 'file:///workspace/main.py';

/** What vscode-languageclient 9 announces, as far as pyright looks at it. */
const capabilities = {
	workspace: {
		applyEdit: true,
		workspaceEdit: {
			documentChanges: true,
			resourceOperations: ['create', 'rename', 'delete'],
			changeAnnotationSupport: { groupsOnLabel: true }
		},
		configuration: true,
		workspaceFolders: true,
		didChangeWatchedFiles: { dynamicRegistration: true, relativePatternSupport: true },
		diagnostics: { refreshSupport: true }
	},
	textDocument: {
		publishDiagnostics: { relatedInformation: true, tagSupport: { valueSet: [1, 2] } },
		diagnostic: { dynamicRegistration: true },
		completion: {
			completionItem: {
				snippetSupport: true,
				commitCharactersSupport: true,
				documentationFormat: ['markdown', 'plaintext'],
				insertReplaceSupport: true,
				resolveSupport: { properties: ['documentation', 'detail', 'additionalTextEdits'] },
				labelDetailsSupport: true
			},
			completionList: {
				itemDefaults: [
					'commitCharacters',
					'editRange',
					'insertTextFormat',
					'insertTextMode',
					'data'
				]
			}
		},
		hover: { contentFormat: ['markdown', 'plaintext'] },
		signatureHelp: {
			signatureInformation: {
				documentationFormat: ['markdown', 'plaintext'],
				parameterInformation: { labelOffsetSupport: true },
				activeParameterSupport: true
			}
		},
		declaration: { linkSupport: true },
		definition: { linkSupport: true },
		documentSymbol: { hierarchicalDocumentSymbolSupport: true },
		rename: { prepareSupport: true }
	},
	window: { workDoneProgress: true }
};

export class LspClient {
	#send;
	#nextId = 1;
	#pending = new Map();
	#version = 0;
	#onDiagnostics = () => {};
	#pullsDiagnostics = false;
	/** The most recent textDocument/publishDiagnostics parameters. */
	published;
	/** All notifications the server sent, e.g. for checking what was (not) published. */
	notifications = [];

	constructor(send) {
		this.#send = (message) => send({ jsonrpc: '2.0', ...message });
	}

	/** Feed every message from the server into this. */
	receive(message) {
		if (message.method && message.id !== undefined) {
			if (message.method === 'client/registerCapability') {
				this.#pullsDiagnostics ||= message.params.registrations.some(
					({ method }) => method === 'textDocument/diagnostic'
				);
			}
			const { items } = message.params ?? {};
			const result = message.method === 'workspace/configuration' ? items.map(() => null) : null;
			this.#send({ id: message.id, result });
		} else if (message.method) {
			this.notifications.push(message);
			if (message.method === 'textDocument/publishDiagnostics') {
				this.published = message.params;
				this.#onDiagnostics();
			}
		} else {
			this.#pending.get(message.id)?.(message);
			this.#pending.delete(message.id);
		}
	}

	notify(method, params) {
		this.#send({ method, params });
	}

	/** Resolves with the whole response, which has either `result` or `error`. */
	rawRequest(method, params) {
		const id = this.#nextId++;
		const response = new Promise((resolve) => this.#pending.set(id, resolve));
		this.#send({ id, method, params });
		return { id, response };
	}

	async request(method, params) {
		const { result, error } = await this.rawRequest(method, params).response;
		if (error) throw Object.assign(new Error(`${method}: ${error.message}`), error);
		return result;
	}

	async initialize(overrides = {}) {
		const result = await this.request('initialize', {
			processId: null,
			rootUri: null,
			workspaceFolders: null,
			locale: 'en',
			capabilities,
			...overrides
		});
		this.notify('initialized', {});
		return result;
	}

	open(text) {
		this.notify('textDocument/didOpen', {
			textDocument: { uri: URI, languageId: 'python', version: ++this.#version, text }
		});
	}

	/** Without a range, replaces the whole document. */
	change(text, range) {
		this.notify('textDocument/didChange', {
			textDocument: { uri: URI, version: ++this.#version },
			contentChanges: [range ? { range, text } : { text }]
		});
	}

	/** The diagnostics for the current text, by whichever protocol the server uses. */
	async diagnostics() {
		if (this.#pullsDiagnostics) {
			const report = await this.at('diagnostic');
			return report.items;
		}
		while (this.published?.version !== this.#version) {
			await new Promise((resolve) => (this.#onDiagnostics = resolve));
		}
		return this.published.diagnostics;
	}

	at(method, position, extra) {
		return this.request(`textDocument/${method}`, {
			textDocument: { uri: URI },
			position,
			...extra
		});
	}
}

/** Splits a program containing one `|` cursor mark into its text and the cursor position. */
export function parseCursor(marked) {
	const offset = marked.indexOf('|');
	if (offset < 0) return { text: marked, position: undefined };
	const before = marked.slice(0, offset);
	const line = before.split('\n').length - 1;
	return {
		text: before + marked.slice(offset + 1),
		position: { line, character: offset - (before.lastIndexOf('\n') + 1) }
	};
}
