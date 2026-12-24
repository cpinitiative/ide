// Latencies of the worker: node bench.mjs [<native clangd> <sysroot>]
// With arguments, also of a native clangd (see compare.mjs), called directly.
import { DEFAULT_FLAGS, marked, NativeClient, WorkerClient } from './client.mjs';

const [clangd, sysroot] = process.argv.slice(2);
const HEAD = '#include <bits/stdc++.h>\nusing namespace std;\n';
const BODY = `int main() {
	int n; cin >> n;
	map<int, vector<int>> adj;
	for (int i = 0; i < n; ++i) { int x; cin >> x; adj[x].push_back(i); }
	for (auto &[a, b] : adj) sort(b.begin(), b.end());
	@@
}
`;
const { text, position } = marked(HEAD + BODY);
const end = { ...position, character: position.character + 4 };

const percentile = (values, p) => values.sort((a, b) => a - b)[Math.floor(values.length * p)];
const summary = (values) =>
	`p50 ${percentile(values, 0.5).toFixed(0)} ms, p95 ${percentile(values, 0.95).toFixed(0)} ms`;

async function timed(action) {
	const start = performance.now();
	await action();
	return performance.now() - start;
}

async function measure(name, client, start) {
	const report = (what, value) => console.log(`${name} ${what}: ${value}`);
	report('start', `${(await timed(start)).toFixed(0)} ms`);
	report('first diagnostics', `${(await timed(() => client.open(text))).toFixed(0)} ms`);
	// Let the engine finish optimizing the code, and clangd its index.
	await new Promise((resolve) => setTimeout(resolve, 5000));

	const latencies = { completion: [], hover: [], signatureHelp: [], 'edit to diagnostics': [] };
	for (let i = 0; i < 40; i++) {
		client.change([{ range: { start: position, end: position }, text: 'adj.' }]);
		latencies.completion.push(await timed(() => client.query('completion', end)));
		latencies.hover.push(await timed(() => client.query('hover', { line: 4, character: 6 })));
		client.change([{ range: { start: position, end }, text: 'max(' }]);
		latencies.signatureHelp.push(await timed(() => client.query('signatureHelp', end)));
		client.change([{ range: { start: position, end }, text: '' }]);
		await client.nextDiagnostics();
		client.change([{ range: { start: position, end: position }, text: `n = ${i};` }]);
		latencies['edit to diagnostics'].push(await timed(() => client.nextDiagnostics()));
		await client.replace(text);
	}
	for (const [what, values] of Object.entries(latencies)) report(what, summary(values));
	const preamble = [];
	for (let i = 0; i < 8; i++) {
		preamble.push(await timed(() => client.replace(`#define A${i}\n${text}`)));
	}
	report('edit of the includes to diagnostics', summary(preamble));
	if (client.heapSize)
		report('wasm heap', `${((await client.heapSize()) / 2 ** 20).toFixed(0)} MiB`);
	await client.close();
}

// Launching starts the worker once. What is measured is a second start, with
// the files in the browser's cache.
const worker = await WorkerClient.launch();
await measure('worker', worker, async () => {
	await worker.start();
	await worker.initialize();
});
if (clangd) {
	const native = new NativeClient(clangd, ['--log=error', '--background-index=false']);
	await measure('native', native, () =>
		native.initialize({ fallbackFlags: [...DEFAULT_FLAGS.split(' '), `--sysroot=${sysroot}`] })
	);
}
