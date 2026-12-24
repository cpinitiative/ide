import type * as monaco from 'monaco-editor';
import * as vscode from 'vscode';
import { MonacoLanguageClient } from 'monaco-languageclient';
import {
	CloseAction,
	ErrorAction,
	ResponseError,
	type Middleware
} from 'vscode-languageclient/browser.js';
import type { Language } from '$lib/types';
import { connectToWorker, type LspConnection } from './connection';
import { findObstacle, SERVERS } from './servers';

const CHECK_INTERVAL_MS = 10 * 1000;
/** Stop the server after this long in a background tab, to give memory back to the user's other tabs. */
const HIDDEN_IDLE_MS = 15 * 60 * 1000;
/** A crash this long after startup is not held against the server. */
const STABLE_AFTER_MS = 5 * 60 * 1000;
/** After the first failure we just try again. After this many we wait. */
const FAILURES_BEFORE_WAITING = 2;
const MAX_RETRY_DELAY_MS = 5 * 60 * 1000;
/** Shorter, because the user may have fixed the program that caused it. */
const MAX_CRASH_DELAY_MS = 30 * 1000;

// Shared by all clients. By default each client creates its own while shutting down, which logs errors.
let outputChannel: vscode.OutputChannel | undefined;

type RunningServer = {
	abort: AbortController;
	connection?: LspConnection;
	client?: MonacoLanguageClient;
};

/**
 * Drops locations in other files. Those are library headers and the like, which only the server has,
 * so the editor would fail to open them.
 */
const inDocument = async (
	document: vscode.TextDocument,
	result: vscode.ProviderResult<vscode.Definition | vscode.LocationLink[]>
) =>
	[(await result) ?? []].flat().filter((location) => {
		const uri = 'targetUri' in location ? location.targetUri : location.uri;
		return uri.toString() === document.uri.toString();
	}) as vscode.Location[];

const middleware: Middleware = {
	provideDefinition: (document, position, token, next) =>
		inDocument(document, next(document, position, token)),
	provideDeclaration: (document, position, token, next) =>
		inDocument(document, next(document, position, token)),
	provideTypeDefinition: (document, position, token, next) =>
		inDocument(document, next(document, position, token)),
	provideImplementation: (document, position, token, next) =>
		inDocument(document, next(document, position, token)),
	provideReferences: (document, position, options, token, next) =>
		inDocument(document, next(document, position, options, token)),
	// These are clangd's links to included headers.
	provideDocumentLinks: () => []
};

/**
 * Provides code intelligence for an editor by keeping a language server running in a web worker.
 *
 * - The server is stopped when the tab has been in the background for a while, and started again when
 *   the user comes back. Edits by other collaborators don't count as activity.
 * - If a server fails, it is started again, from the second time on with increasing delays.
 * - If a server that has worked before crashes repeatedly, the program is probably what crashes it. The
 *   same program would crash it again, so once that has happened right from the start, the server is
 *   not started until the program has been edited.
 *
 * The language client is recreated on every start.
 */
export class LanguageSession {
	private failures = 0;
	/** Whether the server has published diagnostics, so there is no general problem. */
	private hasWorked = false;
	private startedAt = 0;
	/** The version of the document at that time. Unlike crashedVersion it is never repeated. */
	private startedVersion: number | undefined;
	private retryAt = 0;
	/** The version of the document that crashed the server. */
	private crashedVersion: number | undefined;
	private lastActivity = Date.now();
	private isActive = false;
	private isDisposed = false;
	private running: RunningServer | undefined;
	private status = vscode.window.createStatusBarItem(vscode.StatusBarAlignment.Left);
	private disposables: { dispose: () => void }[] = [this.status];

	constructor(
		private editor: monaco.editor.IStandaloneCodeEditor,
		private language: Language,
		private compilerOptions: string
	) {
		const obstacle = findObstacle(language);
		if (obstacle) {
			this.showStatus(obstacle);
			return;
		}

		const onActivity = () => this.onActivity();
		const timer = setInterval(() => this.stopOrRestart(), CHECK_INTERVAL_MS);
		this.disposables.push(
			editor.onKeyDown(onActivity),
			editor.onMouseMove(onActivity),
			editor.onMouseDown(onActivity),
			editor.onDidPaste(onActivity),
			editor.onDidFocusEditorText(onActivity),
			{ dispose: () => clearInterval(timer) }
		);

		// Don't wait for the user, because the server takes a while to start.
		onActivity();
	}

	dispose() {
		this.isDisposed = true;
		this.stop();
		this.disposables.forEach((disposable) => disposable.dispose());
	}

	private onActivity() {
		this.lastActivity = Date.now();
		this.isActive = true;
		this.start();
	}

	private stopOrRestart() {
		if (document.hidden && Date.now() - this.lastActivity > HIDDEN_IDLE_MS) {
			this.isActive = false;
			this.stop();
		} else if (this.isActive) {
			this.start();
		}
	}

	private async start() {
		if (this.running || this.isDisposed || Date.now() < this.retryAt) return;
		if (this.crashedVersion === this.documentVersion()) return;

		const abort = new AbortController();
		const running: RunningServer = { abort };
		this.running = running;
		this.startedAt = Date.now();
		this.startedVersion = this.editor.getModel()?.getVersionId();
		this.showStatus('$(loading~spin) Starting IntelliSense');

		try {
			const connection = await connectToWorker(
				SERVERS[this.language].workerUrl,
				{ compilerOptions: this.compilerOptions },
				abort.signal,
				({ loaded, total }) => {
					if (!total) return;
					const percent = Math.floor((loaded / total) * 100);
					this.showStatus(`$(loading~spin) Downloading IntelliSense (${percent}%)`);
				}
			);
			running.connection = connection;
			connection.onLost((reason) => this.onFailure(running, reason));

			running.client = new MonacoLanguageClient({
				name: `${this.language} language client`,
				clientOptions: {
					outputChannel: (outputChannel ??= vscode.window.createOutputChannel('Language Server')),
					documentSelector: [this.language === 'py' ? 'python' : this.language],
					errorHandler: {
						error: () => ({ action: ErrorAction.Continue }),
						// We handle restarts ourselves.
						closed: () => ({ action: CloseAction.DoNotRestart, handled: true })
					},
					middleware: {
						...middleware,
						handleDiagnostics: (uri, diagnostics, next) => {
							this.hasWorked = true;
							this.showStatus('');
							next(uri, diagnostics);
						},
						// The editor only logs why a new name was refused.
						provideRenameEdits: async (document, position, newName, token, next) => {
							try {
								return await next(document, position, newName, token);
							} catch (error) {
								if (error instanceof ResponseError) this.showMessage(error.message);
								throw error;
							}
						}
					}
				},
				messageTransports: { reader: connection.reader, writer: connection.writer }
			});
			this.showStatus('$(loading~spin) Starting IntelliSense');
			// The first analysis takes a moment. Its diagnostics hide the status.
			await running.client.start();
			console.log('Connected to LSP.');
		} catch (error) {
			this.onFailure(running, error);
		}
	}

	private onFailure(failed: RunningServer, reason: unknown) {
		// Ignore failures of servers that we have already stopped.
		if (this.running !== failed) return;
		console.warn('LSP stopped unexpectedly.', reason);
		this.stop();

		if (Date.now() - this.startedAt > STABLE_AFTER_MS) this.failures = 0;
		this.failures++;
		if (this.failures >= FAILURES_BEFORE_WAITING) {
			const isCrash = this.hasWorked && failed.connection !== undefined;
			const maxDelay = isCrash ? MAX_CRASH_DELAY_MS : MAX_RETRY_DELAY_MS;
			this.retryAt = Date.now() + Math.min(1000 * 2 ** this.failures, maxDelay);
			// If the text has changed since the start, an older version may be the one that crashed the
			// server, and the user may have fixed it meanwhile. So that deserves another try.
			const isUnchanged = this.editor.getModel()?.getVersionId() === this.startedVersion;
			this.crashedVersion = isCrash && isUnchanged ? this.documentVersion() : undefined;
			this.showStatus(
				this.crashedVersion !== undefined
					? 'IntelliSense crashed. It starts again after you edit the code.'
					: 'IntelliSense is not available at the moment'
			);
		}
		if (this.isActive) this.start();
	}

	private stop() {
		if (!this.running) return;
		this.showStatus('');
		const { abort, connection, client } = this.running;
		this.running = undefined;
		abort.abort();
		// Ending the connection is enough to stop the server, so there is no need to wait for a
		// graceful shutdown. Disposing a running client removes its diagnostics and providers. A
		// client that is still starting can't be disposed, so make its start() fail instead.
		if (client?.isRunning()) client.dispose().catch(() => {});
		else connection?.endClient();
		connection?.close();
	}

	private documentVersion() {
		// Undoing an edit brings the old version back.
		return this.editor.getModel()?.getAlternativeVersionId();
	}

	/** Next to the cursor, like the editor's own messages. */
	private showMessage(text: string) {
		type MessageController = monaco.editor.IEditorContribution & {
			showMessage: (message: string, position: monaco.IPosition) => void;
		};
		const controller = this.editor.getContribution<MessageController>(
			'editor.contrib.messageController'
		);
		const position = this.editor.getPosition();
		if (position) controller?.showMessage(text, position);
	}

	private showStatus(text: string) {
		this.status.text = text;
		if (text) this.status.show();
		else this.status.hide();
	}
}
