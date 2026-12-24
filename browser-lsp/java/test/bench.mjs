/** Prints cold start, typing latencies, CPU time and memory. Usage: node test/bench.mjs [seconds] */

/* global harness, typing, session -- set on the page's window */
import { readFileSync } from 'node:fs';
import { cpuSeconds, heapMiB, openPage } from './browser.mjs';

const seconds = Number(process.argv[2] ?? 40);
const { browser, page, close } = await openPage();

/** Memory of the page's process. Linux only. */
async function pssMiB() {
	const session = await browser.newBrowserCDPSession();
	const { processInfo } = await session.send('SystemInfo.getProcessInfo');
	const pss = processInfo
		.filter(({ type }) => type === 'renderer')
		.map(({ id }) =>
			Number(/^Pss:\s+(\d+)/m.exec(readFileSync(`/proc/${id}/smaps_rollup`, 'utf8'))[1])
		);
	return Math.round(Math.max(...pss) / 1024);
}

const idleCpu = await cpuSeconds(browser);
const idlePss = await pssMiB();
const start = await page.evaluate(async () => {
	window.typing = await import('/typing.mjs');
	const start = performance.now();
	const elapsed = () => Math.round(performance.now() - start);
	window.session = await harness.startWorker();
	const ready = elapsed();
	const { client } = session;
	const diagnostics = client.diagnostics();
	const offset = typing.program.indexOf('new BufferedReader');
	client.open(typing.program);
	await client.at('completion', harness.positionAt(typing.program, offset + 8));
	const firstCompletion = elapsed();
	await diagnostics;
	return { ready, firstCompletion, firstDiagnostics: elapsed() };
});
console.log('cold start (ms):', start);
const openCpu = await cpuSeconds(browser);
const report = async () =>
	`heap ${(await heapMiB(page)).toFixed(0)} MiB, process ${await pssMiB()} MiB (${idlePss} before)`;
console.log(`open: ${(openCpu - idleCpu).toFixed(2)} CPU-s`);

const latencies = await page.evaluate((seconds) => typing.type(session.client, seconds), seconds);
const typingCpu = (((await cpuSeconds(browser)) - openCpu) / seconds) * 60;
console.log(`typing: ${typingCpu.toFixed(1)} CPU-s/min, ${await report()}`);
for (const [method, values] of Object.entries(latencies)) {
	values.sort((a, b) => a - b);
	const [p50, p95, max] = [0.5, 0.95, 1].map((p) =>
		values[Math.min(values.length - 1, Math.floor(values.length * p))].toFixed(1)
	);
	console.log(`  ${method}: n=${values.length} p50=${p50} p95=${p95} max=${max} ms`);
}
await close();
