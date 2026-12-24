/** The language server proper. Loaded by worker.ts once its (compressed) code has arrived. */

import { createConnection } from 'vscode-languageserver/browser';

import { PortWriter, QueueingReader } from './connection';
import { ArchiveFileSystem } from './files';
import { BrowserPyrightServer } from './server';

declare const PYRIGHT_VERSION: string;

export function start(port: DedicatedWorkerGlobalScope, archive: Uint8Array) {
	const writer = new PortWriter(port);
	const reader = new QueueingReader(port, writer);
	new BrowserPyrightServer(
		createConnection(reader, writer),
		PYRIGHT_VERSION,
		new ArchiveFileSystem(archive),
		(callback) => reader.whenIdle(callback)
	);
}
