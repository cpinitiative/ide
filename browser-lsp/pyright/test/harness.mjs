/** Page-side half of the tests: starts the worker the way the IDE does. */

import { LspClient } from './client.mjs';

export * from './client.mjs';

const { version } = await (await fetch('/version.json')).json();
const directory = new URL(`/lsp/pyright/${version}/`, location.href).href;

export async function startWorker(baseUrl = directory) {
	const worker = new Worker(directory + 'worker.js', { type: 'module' });
	const events = [];
	const client = new LspClient((message) => worker.postMessage(message));
	await new Promise((resolve, reject) => {
		worker.onerror = (event) => reject(new Error(event.message));
		worker.onmessage = ({ data }) => {
			events.push(data);
			if (data.type === 'error') reject(new Error(data.message));
			if (data.type === 'ready') resolve();
		};
		worker.postMessage({ type: 'init', baseUrl });
	});
	worker.onmessage = ({ data }) => (data.type ? events.push(data) : client.receive(data));
	return { worker, client, events };
}
