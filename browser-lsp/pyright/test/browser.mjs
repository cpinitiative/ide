/** Runs code against the built worker in headless Chromium. */

import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { extname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const { chromium } = createRequire(import.meta.url)('playwright');
const here = fileURLToPath(new URL('.', import.meta.url));
const staticFiles = join(here, '../../../static');
const types = { '.js': 'text/javascript', '.mjs': 'text/javascript', '.json': 'application/json' };

async function serve() {
	const server = createServer(async (request, response) => {
		const { pathname } = new URL(request.url, 'http://localhost');
		const root = pathname.startsWith('/lsp/')
			? staticFiles
			: join(here, pathname === '/version.json' ? '..' : '');
		const file = join(root, pathname);
		try {
			const body =
				pathname === '/' ? '<!doctype html><link rel="icon" href="data:,">' : await readFile(file);
			response.setHeader('Content-Type', types[extname(file)] ?? 'text/html');
			response.end(body);
		} catch {
			response.writeHead(404).end();
		}
	});
	await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
	return server;
}

/** Opens a page that has `harness.mjs` loaded as `window.harness`. */
export async function openPage({ args = [] } = {}) {
	// Set CHROMIUM_PATH to use a browser other than the one `npx playwright install` provides.
	const browser = await chromium.launch({ args, executablePath: process.env.CHROMIUM_PATH });
	const server = await serve();
	const page = await browser.newPage();
	page.on('console', (message) => console.log(`[browser] ${message.text()}`));
	page.on('pageerror', (error) => console.log(`[browser] ${error}`));
	await page.goto(`http://127.0.0.1:${server.address().port}/`);
	await page.evaluate(async () => {
		window.harness = await import('/harness.mjs');
	});
	return {
		browser,
		page,
		async close() {
			await browser.close();
			server.close();
		}
	};
}

/** Live heap of the page's worker, after a garbage collection. */
export async function heapMiB(page) {
	const session = await page.context().newCDPSession(page);
	const target = new Promise((resolve) =>
		session.on('Target.attachedToTarget', ({ sessionId }) => resolve(sessionId))
	);
	await session.send('Target.setAutoAttach', {
		autoAttach: true,
		waitForDebuggerOnStart: false,
		flatten: false
	});
	const sessionId = await target;
	let nextId = 1;
	const send = (method) => {
		const id = nextId++;
		const response = new Promise((resolve) =>
			session.on('Target.receivedMessageFromTarget', ({ message }) => {
				const data = JSON.parse(message);
				if (data.id === id) resolve(data.result);
			})
		);
		session.send('Target.sendMessageToTarget', {
			sessionId,
			message: JSON.stringify({ id, method })
		});
		return response;
	};
	await send('HeapProfiler.enable');
	await send('HeapProfiler.collectGarbage');
	const { usedSize, backingStorageSize } = await send('Runtime.getHeapUsage');
	await session.detach();
	return (usedSize + (backingStorageSize ?? 0)) / 2 ** 20;
}
