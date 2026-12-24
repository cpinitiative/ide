import {
	AbstractMessageReader,
	AbstractMessageWriter,
	type DataCallback,
	type Message,
	type NotificationMessage,
	type RequestMessage
} from 'vscode-jsonrpc/browser';
import type { DidChangeTextDocumentParams } from 'vscode-languageserver-protocol';

const REQUEST_CANCELLED = -32800;

const isRequest = (message: Message): message is RequestMessage =>
	'method' in message && 'id' in message;

/**
 * Hands messages to the server one at a time, returning to the event loop in between.
 *
 * While pyright computes, everything the editor sent piles up in the worker's event queue. Pulling
 * all of it into our own queue before acting on any of it is what makes it possible to skip
 * requests that were cancelled in the meantime and to merge runs of edits. (vscode-jsonrpc's own
 * reader runs each message to completion as it arrives, so a cancellation is never seen in time.)
 */
export class QueueingReader extends AbstractMessageReader {
	private readonly _queue: Message[] = [];
	private readonly _tick = new MessageChannel();
	private _ticking = false;
	private _callback: DataCallback | undefined;
	private _idleCallbacks: (() => void)[] = [];

	constructor(
		port: DedicatedWorkerGlobalScope,
		private readonly _writer: PortWriter
	) {
		super();
		port.onmessage = ({ data }: MessageEvent<Message>) => this._enqueue(data);
		this._tick.port1.onmessage = () => this._dispatchNext();
	}

	listen(callback: DataCallback) {
		this._callback = callback;
		return { dispose: () => (this._callback = undefined) };
	}

	/** Calls back once every message received so far has been handled. */
	whenIdle(callback: () => void) {
		this._idleCallbacks.push(callback);
		this._scheduleTick();
	}

	private _enqueue(message: Message) {
		const { method, params } = message as NotificationMessage;
		if (method === '$/cancelRequest') {
			const { id } = params as { id: number | string };
			const index = this._queue.findIndex((queued) => isRequest(queued) && queued.id === id);
			if (index >= 0) {
				this._queue.splice(index, 1);
				this._writer.write({
					jsonrpc: '2.0',
					id,
					error: { code: REQUEST_CANCELLED, message: 'request cancelled' }
				} as Message);
				return;
			}
		} else if (method === 'textDocument/didChange' && this._mergeChange(params)) {
			return;
		}
		this._queue.push(message);
		this._scheduleTick();
	}

	/** Appends an edit to the edit queued just before it, if nothing else came in between. */
	private _mergeChange(params: unknown) {
		const last = this._queue.at(-1) as NotificationMessage | undefined;
		if (last?.method !== 'textDocument/didChange') return false;
		const previous = last.params as DidChangeTextDocumentParams;
		const next = params as DidChangeTextDocumentParams;
		if (previous.textDocument.uri !== next.textDocument.uri) return false;
		previous.textDocument = next.textDocument;
		previous.contentChanges.push(...next.contentChanges);
		return true;
	}

	private _scheduleTick() {
		if (this._ticking) return;
		this._ticking = true;
		this._tick.port2.postMessage(null);
	}

	private _dispatchNext() {
		this._ticking = false;
		const message = this._queue.shift();
		if (message) {
			if (this._queue.length > 0 || this._idleCallbacks.length > 0) this._scheduleTick();
			this._callback?.(message);
		} else {
			for (const callback of this._idleCallbacks.splice(0)) callback();
		}
	}
}

export class PortWriter extends AbstractMessageWriter {
	constructor(private readonly _port: DedicatedWorkerGlobalScope) {
		super();
	}

	async write(message: Message) {
		// Drops the many properties pyright sets to undefined, as going over a wire would.
		// Structured cloning keeps them, and "property in object" checks would then see them.
		this._port.postMessage(JSON.parse(JSON.stringify(message)));
	}

	end() {}
}
