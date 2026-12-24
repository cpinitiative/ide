import {
	AbstractMessageReader,
	AbstractMessageWriter,
	Emitter,
	type DataCallback,
	type Message,
	type MessageReader,
	type MessageWriter
} from 'vscode-languageclient/browser.js';

/**
 * A live connection to a language server, wherever that server runs.
 */
export type LspConnection = {
	reader: MessageReader;
	writer: MessageWriter;
	/**
	 * Called at most once, and only if the server goes away by itself (crash, socket closed).
	 */
	onLost: (callback: (reason: string) => void) => void;
	/** Tear down the transport (which stops the server) without notifying anyone. */
	close: () => void;
	/** Tell the language client that the server is gone, failing its pending requests. */
	endClient: () => void;
};

export type LoadProgress = { loaded: number; total: number };

class Reader extends AbstractMessageReader {
	private emitter = new Emitter<Message>();
	listen(callback: DataCallback) {
		return this.emitter.event(callback);
	}
	receive(message: Message) {
		this.emitter.fire(message);
	}
	close() {
		this.fireClose();
	}
}

class Writer extends AbstractMessageWriter {
	constructor(private send: (message: Message) => void) {
		super();
	}
	async write(message: Message) {
		this.send(message);
	}
	end() {}
}

const createConnection = (send: (message: Message) => void, closeTransport: () => void) => {
	const reader = new Reader();
	let isOpen = true;
	let lostCallback: ((reason: string) => void) | undefined;
	let lostReason: string | undefined;

	const connection: LspConnection = {
		reader,
		writer: new Writer((message) => {
			// The language client may still flush notifications after the server is gone.
			if (isOpen) send(message);
		}),
		onLost: (callback) => {
			if (lostReason !== undefined) callback(lostReason);
			else lostCallback = callback;
		},
		close: () => {
			if (!isOpen) return;
			isOpen = false;
			closeTransport();
		},
		endClient: () => reader.close()
	};

	return {
		connection,
		receive: (message: Message) => {
			if (isOpen) reader.receive(message);
		},
		lose: (reason: string) => {
			if (!isOpen) return;
			connection.close();
			lostReason = reason;
			connection.endClient();
			lostCallback?.(reason);
		}
	};
};

const WATCHDOG_INTERVAL_MS = 5 * 1000;
/** A server that says nothing for this long while we are waiting for it is stuck. */
const MAX_SILENCE_MS = 30 * 1000;
/**
 * The same until the first diagnostics. Compiling the server and its first parse happen in this time,
 * which a slow machine may need a while for.
 */
const MAX_INITIAL_SILENCE_MS = 90 * 1000;

/**
 * Connect to a language server that runs in a web worker.
 *
 * Protocol: we post `{type: 'init'}`, the worker posts any number of `{type: 'progress'}` messages
 * followed by `{type: 'ready'}` or `{type: 'error'}`. From then on both sides exchange plain
 * JSON-RPC message objects. The worker posts `{type: 'fatal'}` if the server crashes.
 *
 * Some programs keep a server busy practically forever, and it can't be interrupted. The connection
 * is therefore also lost if the server is silent for too long.
 */
export const connectToWorker = (
	workerUrl: string,
	init: { compilerOptions: string },
	signal: AbortSignal,
	onProgress: (progress: LoadProgress) => void
): Promise<LspConnection> =>
	new Promise((resolve, reject) => {
		const url = new URL(workerUrl, location.href);
		const worker = new Worker(url, { type: 'module' });
		const { connection, receive, lose } = createConnection(
			(message) => {
				if ('id' in message && 'method' in message) awaited.add(message.id);
				worker.postMessage(message);
			},
			() => {
				clearInterval(watchdog);
				worker.terminate();
			}
		);

		/** What the server owes us: to get ready, then the answers to these requests. */
		const awaited = new Set<unknown>(['ready']);
		let maxSilenceMs = MAX_INITIAL_SILENCE_MS;
		let silenceMs = 0;
		// Adding up intervals instead of comparing times ignores the time that a laptop is asleep.
		const watchdog = setInterval(() => {
			// Browsers slow down hidden tabs.
			if (document.hidden) return;
			silenceMs = awaited.size > 0 ? silenceMs + WATCHDOG_INTERVAL_MS : 0;
			if (silenceMs >= maxSilenceMs) fail('Language server is stuck');
		}, WATCHDOG_INTERVAL_MS);

		// Rejecting after the promise is settled is a no-op, so this covers both the startup
		// phase (reject) and the running phase (lose).
		const fail = (reason: string) => {
			lose(reason);
			reject(new Error(reason));
		};

		signal.addEventListener('abort', () => {
			connection.close();
			reject(signal.reason);
		});
		worker.onerror = (event) => fail(event.message || 'Worker failed to load');
		worker.onmessage = ({ data }) => {
			silenceMs = 0;
			if ('jsonrpc' in data) {
				if (!('method' in data)) awaited.delete(data.id);
				if (data.method === 'textDocument/publishDiagnostics') maxSilenceMs = MAX_SILENCE_MS;
				receive(data);
			} else if (data.type === 'progress') onProgress(data);
			else if (data.type === 'ready') {
				awaited.delete('ready');
				resolve(connection);
			} else if (data.type === 'error' || data.type === 'fatal') fail(data.message);
		};
		worker.postMessage({ type: 'init', baseUrl: new URL('.', url).href, ...init });
	});

/**
 * Connect to a language server over a websocket. Each frame is one JSON-RPC message.
 */
export const connectToWebSocket = (url: string, signal: AbortSignal): Promise<LspConnection> =>
	new Promise((resolve, reject) => {
		const socket = new WebSocket(url);
		const { connection, receive, lose } = createConnection(
			(message) => socket.send(JSON.stringify(message)),
			() => socket.close()
		);

		signal.addEventListener('abort', () => {
			connection.close();
			reject(signal.reason);
		});
		socket.onopen = () => resolve(connection);
		socket.onmessage = ({ data }) => receive(JSON.parse(data));
		socket.onclose = ({ code, reason }) => {
			const message = `Websocket closed (${code}${reason ? `: ${reason}` : ''})`;
			lose(message);
			reject(new Error(message));
		};
	});
