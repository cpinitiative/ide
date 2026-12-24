/** Simulates someone typing the body of a program, with the requests VS Code sends meanwhile. */

const before = `import sys
import heapq
from collections import defaultdict, deque

input = sys.stdin.readline


def bfs(adj: dict[int, list[int]], src: int) -> dict[int, int]:
    dist = {src: 0}
    q = deque([src])
    while q:
        u = q.popleft()
        for v in adj[u]:
            if v not in dist:
                dist[v] = dist[u] + 1
                q.append(v)
    return dist


def main() -> None:
`;
const typed = `    n, m = map(int, input().split())
    adj = defaultdict(list)
    for _ in range(m):
        a, b = map(int, input().split())
        adj[a].append(b)
        adj[b].append(a)
    dist = bfs(adj, 1)
    heap = []
    for node, d in dist.items():
        heapq.heappush(heap, (d, node))
    while heap:
        d, node = heapq.heappop(heap)
        print(d, node, sep=" ")
    print(max(dist.values()))
`;
const after = `

main()
`;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/** Types the whole body once, taking `seconds`; returns latencies in milliseconds by request. */
export async function type(client, seconds) {
	const latencies = {};
	const pending = new Set();
	const ask = (method, position, extra) => {
		const start = performance.now();
		const { id, response } = client.rawRequest(`textDocument/${method}`, {
			textDocument: { uri: 'file:///workspace/main.py' },
			position,
			...extra
		});
		const done = response.then(({ error, result }) => {
			(latencies[error ? `${method} (cancelled)` : method] ??= []).push(performance.now() - start);
			return result;
		});
		pending.add(done);
		done.then(() => pending.delete(done));
		return { cancel: () => client.notify('$/cancelRequest', { id }), done };
	};

	client.change(before + after);
	const start = performance.now();
	let completion;
	for (let i = 0; i < typed.length; i++) {
		const text = before + typed.slice(0, i + 1);
		const from = position(before + typed.slice(0, i));
		const to = position(text);
		client.change(typed[i], { start: from, end: from });

		// The suggest widget asks at the start of each word, and again while the list it got is
		// marked incomplete; a newer request cancels the one before.
		const startsWord = /\w/.test(typed[i]) && !/\w/.test(typed[i - 1] ?? ' ');
		if (typed[i] === '.' || startsWord || (/\w/.test(typed[i]) && completion?.incomplete)) {
			completion?.cancel();
			const request = ask('completion', to, { context: { triggerKind: 1 } });
			completion = request;
			request.done.then((list) => (request.incomplete = !!list?.isIncomplete));
		} else if (!/\w/.test(typed[i])) {
			completion?.cancel();
			completion = undefined;
		}
		if ('(,'.includes(typed[i])) ask('signatureHelp', to);
		if (typed[i] === '\n') {
			ask('documentSymbol');
			ask('documentHighlight', to);
			ask('codeAction', undefined, {
				range: { start: to, end: to },
				context: { diagnostics: [] }
			});
		}
		await sleep(start + ((i + 1) / typed.length) * seconds * 1000 - performance.now());
	}
	await Promise.all(pending);
	return latencies;
}

function position(text) {
	const line = text.split('\n').length - 1;
	return { line, character: text.length - text.lastIndexOf('\n') - 1 };
}

export const percentile = (values, p) =>
	[...values].sort((a, b) => a - b)[Math.min(values.length - 1, Math.floor(values.length * p))];
