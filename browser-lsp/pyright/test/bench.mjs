/** Prints cold start, typing latencies, CPU time and heap. Usage: node test/bench.mjs [seconds] */

/* global harness, session, type -- set on the page's window */
import { readFileSync } from 'node:fs';
import { heapMiB, openPage } from './browser.mjs';

const seconds = Number(process.argv[2] ?? 40);
const { browser, page, close } = await openPage();

/** CPU seconds used by the page and its worker, garbage collector included. Linux only. */
async function cpuSeconds() {
	const session = await browser.newBrowserCDPSession();
	const { processInfo } = await session.send('SystemInfo.getProcessInfo');
	let ticks = 0;
	for (const { id, type } of processInfo) {
		if (type !== 'renderer') continue;
		const stat = readFileSync(`/proc/${id}/stat`, 'utf8');
		const fields = stat.slice(stat.lastIndexOf(')') + 2).split(' ');
		ticks += Number(fields[11]) + Number(fields[12]);
	}
	return ticks / 100;
}

const idleCpu = await cpuSeconds();
const start = await page.evaluate(async () => {
	const { type } = await import('/typing.mjs');
	window.type = type;
	const start = performance.now();
	const elapsed = () => Math.round(performance.now() - start);
	window.session = await harness.startWorker();
	const ready = elapsed();
	await session.client.initialize();
	session.client.open('import heapq\nx = heapq.\n');
	await session.client.at('completion', { line: 1, character: 10 });
	const firstCompletion = elapsed();
	await session.client.diagnostics();
	return { ready, firstCompletion, firstDiagnostics: elapsed() };
});
console.log('cold start (ms):', start);
const openCpu = await cpuSeconds();
console.log(
	`open: ${(openCpu - idleCpu).toFixed(2)} CPU-s, heap ${(await heapMiB(page)).toFixed(0)} MiB`
);

const latencies = await page.evaluate((seconds) => type(session.client, seconds), seconds);
const typingCpu = (((await cpuSeconds()) - openCpu) / seconds) * 60;
console.log(
	`typing: ${typingCpu.toFixed(1)} CPU-s/min, heap ${(await heapMiB(page)).toFixed(0)} MiB`
);
const { percentile } = await import('./typing.mjs');
for (const [method, values] of Object.entries(latencies)) {
	const [p50, p95, max] = [0.5, 0.95, 1].map((p) => percentile(values, p).toFixed(0));
	console.log(`  ${method}: n=${values.length} p50=${p50} p95=${p95} max=${max} ms`);
}
await close();
