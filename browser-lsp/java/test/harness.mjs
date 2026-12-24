/** Page-side half of the tests: starts the worker the way the IDE does. */
import { Client } from './client.mjs';

export * from './client.mjs';
export * from './requests.mjs';

const { version } = await (await fetch('/version.json')).json();
const directory = new URL(`/lsp/java/${version}/`, location.href).href;

/** Resolves once the worker is ready, rejects if it reports an error. */
export async function startWorker(baseUrl = directory) {
	const worker = new Worker(directory + 'worker.js', { type: 'module' });
	const events = [];
	const client = new Client((message) => worker.postMessage(message));
	await new Promise((resolve, reject) => {
		worker.onerror = (event) => reject(new Error(event.message));
		worker.onmessage = ({ data }) => {
			if (!data.type) return client.receive(data);
			events.push(data);
			if (data.type === 'error') reject(new Error(data.message));
			if (data.type === 'ready') resolve();
		};
		worker.postMessage({ type: 'init', baseUrl });
	});
	return { worker, client, events };
}

/** Waits for the documentation, which is loaded after the worker is ready. */
export async function waitForDocs(client) {
	client.open('class A { String s; }');
	for (let i = 0; i < 100; i++) {
		const { result } = await client.at('hover', { line: 0, character: 12 });
		if (result.contents.value.length > 100) return;
		await new Promise((resolve) => setTimeout(resolve, 100));
	}
	throw new Error('No documentation');
}
