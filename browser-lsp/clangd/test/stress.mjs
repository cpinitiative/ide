// Abuses the worker and records memory: node stress.mjs [seconds]
import { marked, URI, WorkerClient } from './client.mjs';

const [seconds = '180'] = process.argv.slice(2);
const client = await WorkerClient.launch();
await client.initialize();

const HEAD = '#include <bits/stdc++.h>\nusing namespace std;\n';
const PROGRAM = `${HEAD}
template <class T> struct Seg {
	int n; vector<T> seg;
	void init(int _n) { for (n = 1; n < _n;) n *= 2; seg.assign(2 * n, T{}); }
	T query(int l, int r) { T ans{}; for (l += n, r += n + 1; l < r; l /= 2, r /= 2) { if (l & 1) ans += seg[l++]; if (r & 1) ans += seg[--r]; } return ans; }
};
int main() {
	int n, q; cin >> n >> q;
@@
}
`;
const TYPED = `	Seg<long long> st;
	st.init(n);
	map<int, vector<int>> adj;
	for (int i = 0; i < n; ++i) {
		int x; cin >> x;
		adj[x].push_back(i);
	}
	sort(all.begin(), all.end());
	auto best = max_element(adj.begin(), adj.end());
	cout << best->second.size() << "\\n";
`;

const percentile = (values, p) => values.sort((a, b) => a - b)[Math.floor(values.length * p)] ?? 0;
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

const heap = async () => `${((await client.heapSize()) / 2 ** 20).toFixed(0)} MiB`;

async function typing() {
	const { text, position } = marked(PROGRAM);
	await client.open(text);
	const start = Date.now();
	const latencies = [];
	let line = position.line;
	let character = position.character;
	let round = 0;
	while (Date.now() - start < Number(seconds) * 1000) {
		for (const char of TYPED) {
			client.change([
				{ range: { start: { line, character }, end: { line, character } }, text: char }
			]);
			if (char === '\n') {
				line++;
				character = 0;
			} else character++;
			if (/[a-z.]/.test(char)) {
				const sent = performance.now();
				client
					.request('textDocument/completion', {
						textDocument: { uri: URI },
						position: { line, character },
						context: { triggerKind: 1 }
					})
					.then(() => latencies.push(performance.now() - sent));
			}
			await sleep(140 + (char === '\n' ? 600 : 0));
		}
		client.change([{ text }]);
		({ line, character } = position);
		const count = latencies.length;
		console.log(
			`typing round ${++round}, ${Math.round((Date.now() - start) / 1000)}s: heap ${await heap()}, ` +
				`${count} completions p50 ${percentile(latencies, 0.5).toFixed(0)} ms p95 ${percentile(latencies, 0.95).toFixed(0)} ms`
		);
	}
}

const repeat = (count, f) => Array.from({ length: count }, (_, i) => f(i)).join('');
const noise = (length) => {
	const tokens =
		'{ } ( ) < > :: ; , template class struct int auto [ ] = + - * && "x \' # @ \\ /* */ // \n for if vector return 0x1p 1e'.split(
			' '
		);
	let seed = 42;
	return repeat(
		length,
		() => tokens[(seed = (seed * 1103515245 + 12345) % 2147483648) % tokens.length] + ' '
	);
};

const INPUTS = {
	garbage: HEAD + noise(3000),
	'unclosed braces': HEAD + 'int main() {' + '{'.repeat(5000),
	'nested parentheses (200)': `${HEAD}int x = ${'('.repeat(200)}1${')'.repeat(200)};\n`,
	'nested parentheses (20000)': `${HEAD}int x = ${'('.repeat(20000)}1${')'.repeat(20000)};\n`,
	'nested blocks (250)': `${HEAD}int main() { int x = 0; ${'if (x) { '.repeat(250)}${'}'.repeat(250)} }\n`,
	'else-if chain (400)': `${HEAD}int main() { int x; cin >> x; ${repeat(400, (i) => `if (x == ${i}) x++; else `)} x--; }\n`,
	'sum of 2000 terms': `${HEAD}int main() { int x = 1; return ${'x + '.repeat(2000)}x; }\n`,
	'cout chain of 1000': `${HEAD}int main() { cout ${'<< 1 '.repeat(1000)}; }\n`,
	'table of 20000 numbers': `${HEAD}int t[] = {${repeat(20000, (i) => i + ',')}};\n`,
	'3000 lines':
		HEAD +
		repeat(
			600,
			(i) =>
				`int f${i}(vector<int> &a, int b) {\n\tint c = (int)a.size() + b;\n\tfor (auto &e : a) e += c;\n\treturn c;\n}\n`
		),
	'template recursion (800)': `${HEAD}template <int N> struct F { static constexpr long long v = F<N - 1>::v + N; };\ntemplate <> struct F<0> { static constexpr long long v = 0; };\nint main() { cout << F<800>::v; }\n`,
	'infinite template recursion': `${HEAD}template <int N> struct F { static constexpr int v = F<N + 1>::v; };\nint main() { return F<0>::v; }\n`,
	'function template recursion': `${HEAD}template <int N> auto f() { if constexpr (N == 0) return 0; else return f<N - 1>() + 1; }\nint main() { return f<500>(); }\n`,
	'constexpr recursion (400)': `${HEAD}constexpr int f(int n) { return n == 0 ? 0 : f(n - 1) + 1; }\nstatic_assert(f(400) == 400);\n`,
	'infinite constexpr recursion': `${HEAD}constexpr int f(int n) { return f(n + 1) + 1; }\nstatic_assert(f(0));\n`,
	'nested lambdas (30)': `${HEAD}int main() { ${'[&] { '.repeat(30)}${'}();'.repeat(30)} }\n`,
	'variadic (300)': `${HEAD}template <class... T> auto sum(T... t) { return (t + ...); }\nint main() { return sum(${'1,'.repeat(300)}1); }\n`,
	'nested containers': `${HEAD}${repeat(12, (i) => `using V${i + 1} = map<${i ? `V${i}` : 'int'}, vector<${i ? `V${i}` : 'int'}>>;\n`)}int main() { V12 v; v.begin(); }\n`
};

async function inputs() {
	for (const [name, text] of Object.entries(INPUTS)) {
		const start = performance.now();
		const fatal = client.nextControl();
		const outcome = await Promise.race([
			client
				.replace(text)
				.then((d) => `${d.length} diagnostics${d[0] ? ` (${d[0].message.slice(0, 60)})` : ''}`),
			fatal.then((data) => `${data.type}: ${data.message}`)
		]);
		const elapsed = performance.now() - start;
		console.log(`${name}: ${elapsed.toFixed(0)} ms, ${outcome}`);
		if (outcome.startsWith('fatal')) {
			// What a host does after a crash: start over.
			await client.start();
			await client.initialize();
			await client.open('int main() {}\n');
		} else {
			console.log(`    heap ${await heap()}`);
		}
	}
}

if (Number(seconds)) await typing();
else await client.open('int main() {}\n');
await inputs();
await client.close();
