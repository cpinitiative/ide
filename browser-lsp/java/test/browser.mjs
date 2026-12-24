/** Runs code against the built worker in headless Chromium. */
import { readFileSync } from 'node:fs';
import { readFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { extname, join } from 'node:path';

const { chromium } = createRequire(import.meta.url)('playwright');
const roots = {
	lsp: join(import.meta.dirname, '../../../static'),
	'version.json': join(import.meta.dirname, '..')
};
const types = { '.js': 'text/javascript', '.mjs': 'text/javascript', '.json': 'application/json' };

/** Opens a page that has `harness.mjs` loaded as `window.harness`. */
export async function openPage() {
	// Set CHROMIUM_PATH to use a browser other than the one `npx playwright install` provides.
	const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH });
	const server = createServer(async (request, response) => {
		const { pathname } = new URL(request.url, 'http://localhost');
		try {
			const file = join(roots[pathname.split('/')[1]] ?? import.meta.dirname, pathname);
			const isPage = pathname === '/';
			const body = isPage ? '<!doctype html><link rel="icon" href="data:,">' : await readFile(file);
			const type = isPage ? 'text/html' : (types[extname(file)] ?? 'application/octet-stream');
			response.setHeader('Content-Type', type);
			response.end(body);
		} catch {
			response.writeHead(404).end();
		}
	});
	await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
	const page = await browser.newPage();
	page.on('console', (message) => console.log(`[browser] ${message.text()}`));
	page.on('pageerror', (error) => console.log(`[browser] ${error}`));
	await page.goto(`http://127.0.0.1:${server.address().port}/`);
	await page.evaluate(async () => {
		window.harness = await import('/harness.mjs');
	});
	return {
		page,
		browser,
		async close() {
			await browser.close();
			server.close();
		}
	};
}

/** CPU seconds used by the page and its worker, garbage collector included. Linux only. */
export async function cpuSeconds(browser) {
	const session = await browser.newBrowserCDPSession();
	const { processInfo } = await session.send('SystemInfo.getProcessInfo');
	let ticks = 0;
	for (const { id, type } of processInfo) {
		if (type !== 'renderer') continue;
		const stat = readFileSync(`/proc/${id}/stat`, 'utf8');
		const fields = stat.slice(stat.lastIndexOf(')') + 2).split(' ');
		ticks += Number(fields[11]) + Number(fields[12]);
	}
	await session.detach();
	return ticks / 100;
}

/** Live heap of the page's worker, after a garbage collection. Includes the objects of WebAssembly GC. */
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
	let lastId = 0;
	const send = (method) => {
		const id = ++lastId;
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
