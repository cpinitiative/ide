/** Simulates someone typing the body of a program, with the requests VS Code sends meanwhile. */
import { positionAt } from './client.mjs';

const before = `import java.io.*;
import java.util.*;

public class Main {
	static int[] parent;
	static int find(int x) { return parent[x] == x ? x : (parent[x] = find(parent[x])); }

	public static void main(String[] args) throws IOException {
		BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
`;
const typed = `		StringTokenizer st = new StringTokenizer(br.readLine());
		int n = Integer.parseInt(st.nextToken());
		Map<Integer, List<Integer>> adj = new HashMap<>();
		for (int i = 0; i < n; i++) {
			int x = Integer.parseInt(st.nextToken());
			adj.computeIfAbsent(x, k -> new ArrayList<>()).add(i);
		}
		PriorityQueue<int[]> pq = new PriorityQueue<>((a, b) -> a[0] - b[0]);
		for (var e : adj.entrySet()) pq.add(new int[] {e.getKey(), e.getValue().size()});
		while (!pq.isEmpty()) {
			int[] cur = pq.poll();
			System.out.println(cur[0] + " " + cur[1]);
		}
`;
const after = `
	}
}
`;
export const program = before + after;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/** Types the whole body once, taking `seconds`; returns latencies in milliseconds by request. */
export async function type(client, seconds) {
	const latencies = {};
	const pending = [];
	const ask = async (method, position, params) => {
		const start = performance.now();
		const { error } = await client.at(method, position, params);
		(latencies[error ? `${method} failed` : method] ??= []).push(performance.now() - start);
	};

	client.open(program);
	const start = performance.now();
	for (let i = 0; i < typed.length; i++) {
		const from = positionAt(before + typed, before.length + i);
		const to = positionAt(before + typed, before.length + i + 1);
		client.change({ range: { start: from, end: from }, text: typed[i] });

		const startsWord = /[A-Za-z_]/.test(typed[i]) && !/\w/.test(typed[i - 1]);
		if (typed[i] === '.' || startsWord) pending.push(ask('completion', to));
		if ('(,'.includes(typed[i])) pending.push(ask('signatureHelp', to));
		if (typed[i] === '\n') {
			pending.push(
				ask('semanticTokens/full'),
				ask('documentSymbol'),
				ask('documentHighlight', to),
				ask('codeAction', undefined, {
					range: { start: to, end: to },
					context: { diagnostics: [] }
				})
			);
		}
		await sleep(start + ((i + 1) / typed.length) * seconds * 1000 - performance.now());
	}
	await Promise.all(pending);
	return latencies;
}
