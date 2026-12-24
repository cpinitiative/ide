// Minimal LSP clients for the tests: the web worker in Chromium, or a native
// language server over stdio.
/* global fromWorker, worker -- inside page.evaluate() */
import { spawn } from 'node:child_process';
import { createReadStream, existsSync, readFileSync, statSync } from 'node:fs';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { basename, extname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import versionFile from '../version.json' with { type: 'json' };

export const DEFAULT_FLAGS =
	'-std=c++23 -O2 -Wall -Wextra -Wshadow -Wconversion -Wfloat-equal -Wduplicated-cond -Wlogical-op';
/** The directory under test. */
export const ASSETS =
	process.env.ASSETS ??
	fileURLToPath(new URL(`../../../static/lsp/clangd/${versionFile.version}`, import.meta.url));
export const URI = 'file:///workspace/main.cpp';

export const CAPABILITIES = {
	workspace: { applyEdit: true, workspaceEdit: { documentChanges: true } },
	textDocument: {
		completion: {
			contextSupport: true,
			completionItem: {
				snippetSupport: true,
				documentationFormat: ['markdown', 'plaintext'],
				insertReplaceSupport: true,
				labelDetailsSupport: true
			}
		},
		hover: { contentFormat: ['markdown', 'plaintext'] },
		signatureHelp: {
			signatureInformation: {
				documentationFormat: ['markdown', 'plaintext'],
				parameterInformation: { labelOffsetSupport: true }
			}
		},
		documentSymbol: { hierarchicalDocumentSymbolSupport: true },
		codeAction: { codeActionLiteralSupport: { codeActionKind: { valueSet: ['quickfix'] } } },
		publishDiagnostics: { relatedInformation: true }
	}
};

/** Shared request bookkeeping; subclasses provide post(message) and close(). */
class Client {
	nextId = 1;
	version = 1;
	pending = new Map();
	diagnosticsWaiters = [];

	receive(message) {
		if (message.method === 'textDocument/publishDiagnostics') {
			// Diagnostics for an older version can still arrive after an edit.
			if (message.params.version !== this.version) return;
			for (const { resolve } of this.diagnosticsWaiters.splice(0)) {
				resolve(message.params.diagnostics);
			}
		} else if (message.method && message.id !== undefined) {
			this.post({ jsonrpc: '2.0', id: message.id, result: null });
		} else if (this.pending.has(message.id)) {
			this.pending.get(message.id).resolve(message);
			this.pending.delete(message.id);
		}
	}

	/** The server crashed: rejects everything that is outstanding. */
	fail(reason) {
		for (const { reject } of [...this.pending.values(), ...this.diagnosticsWaiters]) {
			reject(new Error(reason));
		}
		this.pending.clear();
		this.diagnosticsWaiters = [];
	}

	notify(method, params) {
		this.post({ jsonrpc: '2.0', method, params });
	}

	/** Resolves to the whole response message, so that callers can see errors. */
	request(method, params) {
		const id = this.nextId++;
		this.post({ jsonrpc: '2.0', id, method, params });
		const response = new Promise((resolve, reject) => this.pending.set(id, { resolve, reject }));
		response.id = id;
		return response;
	}

	/** textDocument/<name> at an optional position; resolves to the result. */
	async query(name, position, extra) {
		const params = { textDocument: { uri: URI }, ...(position && { position }), ...extra };
		const { result, error } = await this.request(`textDocument/${name}`, params);
		if (error) throw new Error(`${name}: ${error.message}`);
		return result;
	}

	nextDiagnostics() {
		return new Promise((resolve, reject) => this.diagnosticsWaiters.push({ resolve, reject }));
	}

	async initialize(initializationOptions) {
		await this.request('initialize', {
			processId: null,
			rootUri: null,
			capabilities: CAPABILITIES,
			initializationOptions
		});
		this.notify('initialized', {});
	}

	open(text) {
		this.notify('textDocument/didOpen', {
			textDocument: { uri: URI, languageId: 'cpp', version: ++this.version, text }
		});
		return this.nextDiagnostics();
	}

	change(contentChanges) {
		this.notify('textDocument/didChange', {
			textDocument: { uri: URI, version: ++this.version },
			contentChanges
		});
	}

	replace(text) {
		this.change([{ text }]);
		return this.nextDiagnostics();
	}
}

export class NativeClient extends Client {
	constructor(command, args) {
		super();
		this.process = spawn(command, args, { stdio: ['pipe', 'pipe', 'ignore'] });
		this.process.on('exit', (code, signal) => this.fail(`exited with ${signal ?? code}`));
		let buffer = Buffer.alloc(0);
		this.process.stdout.on('data', (chunk) => {
			buffer = Buffer.concat([buffer, chunk]);
			for (;;) {
				const header = buffer.indexOf('\r\n\r\n');
				if (header < 0) return;
				const end = header + 4 + Number(/\d+/.exec(buffer.toString('latin1', 0, header))[0]);
				if (buffer.length < end) return;
				this.receive(JSON.parse(buffer.toString('utf8', header + 4, end)));
				buffer = buffer.subarray(end);
			}
		});
	}
	post(message) {
		const body = Buffer.from(JSON.stringify(message));
		this.process.stdin.write(`Content-Length: ${body.length}\r\n\r\n`);
		this.process.stdin.write(body);
	}
	async close() {
		this.process.kill('SIGKILL');
	}
}

const MIME = { '.js': 'text/javascript', '.wasm': 'application/wasm' };

/**
 * Serves the built assets with the headers that the README asks for. They are also available below
 * /broken/, where the download of the headers breaks off.
 */
export function serve(directory) {
	const server = createServer((request, response) => {
		const { pathname } = new URL(request.url, 'http://localhost');
		const path = pathname.replace(/^\/broken\//, '/');
		if (path === '/favicon.ico') return response.writeHead(204).end();
		if (path === '/') return response.setHeader('content-type', 'text/html').end('<!doctype html>');
		const file = join(directory, path);
		if (!existsSync(file)) return response.writeHead(404).end();
		const isPacked = file.endsWith('.br');
		if (isPacked) response.setHeader('content-encoding', 'br');
		const type = MIME[extname(isPacked ? basename(file, '.br') : file)];
		response.setHeader('content-type', type ?? 'application/octet-stream');
		response.setHeader('cache-control', 'max-age=31536000, immutable');
		response.setHeader('content-length', statSync(file).size);
		if (pathname === '/broken/headers.bin.br') {
			return response.write(readFileSync(file).subarray(0, 1e6), () => response.destroy());
		}
		createReadStream(file).pipe(response);
	});
	return new Promise((resolve) =>
		server.listen(0, '127.0.0.1', () =>
			resolve({ url: `http://127.0.0.1:${server.address().port}/`, close: () => server.close() })
		)
	);
}

export class WorkerClient extends Client {
	/** Called with worker messages that are not JSON-RPC, e.g. ready or fatal. */
	onControl = () => {};

	static async launch(directory = ASSETS, compilerOptions = DEFAULT_FLAGS) {
		const { chromium } = createRequire(import.meta.url)('playwright');
		const client = new WorkerClient();
		client.server = await serve(directory);
		// CHROMIUM overrides the browser that the installed Playwright version expects.
		client.browser = await chromium.launch({ executablePath: process.env.CHROMIUM });
		client.page = await client.browser.newPage();
		client.page.on('console', (message) => console.error('console:', message.text()));
		await client.page.goto(client.server.url);
		await client.page.exposeFunction('fromWorker', (data) => {
			if (data.jsonrpc) return client.receive(data);
			client.onControl(data);
			if (data.type === 'fatal') client.fail(data.message);
		});
		await client.start(compilerOptions);
		return client;
	}

	/** Starts a (new) worker; resolves to its first message besides progress. */
	start(compilerOptions = DEFAULT_FLAGS, baseUrl = '/') {
		const started = new Promise((resolve) => {
			this.onControl = (data) => data.type !== 'progress' && resolve(data);
		});
		return this.page
			.evaluate(
				([compilerOptions, baseUrl]) => {
					globalThis.worker?.terminate();
					const worker = new Worker('/worker.js', { type: 'module' });
					worker.onmessage = ({ data }) => fromWorker(data);
					worker.postMessage({
						type: 'init',
						baseUrl: new URL(baseUrl, location.href).href,
						compilerOptions
					});
					globalThis.worker = worker;
				},
				[compilerOptions, baseUrl]
			)
			.then(() => started);
	}

	nextControl() {
		return new Promise((resolve) => (this.onControl = resolve));
	}
	/** Size of the wasm memory in bytes. */
	async heapSize() {
		const control = this.nextControl();
		this.post({ type: 'memory' });
		return (await control).bytes;
	}
	post(message) {
		this.page.evaluate((message) => worker.postMessage(message), message).catch(() => {});
	}
	async close() {
		await this.browser.close();
		this.server.close();
	}
}

/** The position of the @@ marker in text, and the text without it. */
export function marked(text) {
	const offset = text.indexOf('@@');
	const before = text.slice(0, offset).split('\n');
	return {
		text: text.replace('@@', ''),
		position: { line: before.length - 1, character: before.at(-1).length }
	};
}
