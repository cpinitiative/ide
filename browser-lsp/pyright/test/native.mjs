/** Starts the stock pyright-langserver over stdio, as the hosted backend does. */

import { spawn } from 'node:child_process';
import { chmodSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { LspClient } from './client.mjs';

const root = fileURLToPath(new URL('..', import.meta.url));

/** pyright asks `python` for its version and search path; this answers as the judge's would. */
function fakePython() {
	const dir = mkdtempSync(join(tmpdir(), 'python-'));
	const paths = JSON.stringify({ path: [join(root, '.cache/cpython-v3.12.12/Lib')], prefix: dir });
	const script = `#!/bin/sh
case "$*" in
	*version_info*) echo '[3, 12, 12, "final", 0]' ;;
	*) echo '${paths}' ;;
esac
`;
	for (const name of ['python', 'python3']) {
		writeFileSync(join(dir, name), script);
		chmodSync(join(dir, name), 0o755);
	}
	return dir;
}

export function startNative() {
	const python = fakePython();
	const child = spawn(join(root, 'node_modules/.bin/pyright-langserver'), ['--stdio'], {
		env: { ...process.env, PATH: `${python}:${process.env.PATH}` },
		stdio: ['pipe', 'pipe', 'inherit']
	});
	child.on('exit', () => rmSync(python, { recursive: true, force: true }));
	const client = new LspClient((message) => {
		const body = Buffer.from(JSON.stringify(message));
		child.stdin.write(`Content-Length: ${body.length}\r\n\r\n`);
		child.stdin.write(body);
	});
	let buffer = Buffer.alloc(0);
	child.stdout.on('data', (data) => {
		buffer = Buffer.concat([buffer, data]);
		for (;;) {
			const headerEnd = buffer.indexOf('\r\n\r\n');
			if (headerEnd < 0) return;
			const header = buffer.subarray(0, headerEnd).toString('latin1');
			const end = headerEnd + 4 + Number(/Content-Length: (\d+)/i.exec(header)[1]);
			if (buffer.length < end) return;
			client.receive(JSON.parse(buffer.subarray(headerEnd + 4, end).toString()));
			buffer = buffer.subarray(end);
		}
	});
	return { client, child, stop: () => child.kill() };
}
