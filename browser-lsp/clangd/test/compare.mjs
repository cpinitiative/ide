// Compares the answers of two servers on a set of small programs.
//
//   node compare.mjs                              # the worker with parsed and with kept headers
//   node compare.mjs <native clangd> <sysroot>    # the worker with a native clangd
//
// The sysroot must hold the packages listed in pack_headers.py, unpacked, so
// that both servers parse the same headers. Differences are printed, not
// asserted, because the two may be different clangd releases.
/* global kept -- inside page.evaluate() */
import { DEFAULT_FLAGS, marked, NativeClient, URI, WorkerClient } from './client.mjs';

const [clangd, sysroot] = process.argv.slice(2);

const SEGMENT_TREE = `#include <bits/stdc++.h>
using namespace std;
using ll = long long;
template <class T> struct Seg {
	const T ID{};
	T comb(T a, T b) { return a + b; }
	int n;
	vector<T> seg;
	/// Resizes the tree to hold _n leaves.
	void init(int _n) { for (n = 1; n < _n;) n *= 2; seg.assign(2 * n, ID); }
	void upd(int p, T val) { seg[p += n] = val; for (p /= 2; p; p /= 2) seg[p] = comb(seg[2 * p], seg[2 * p + 1]); }
};
int main() {
	int n;
	cin >> n;
	Seg<ll> st;
	st.init(n);
	map<int, vector<int>> adj;
	for (auto &[k, v] : adj) v.push_back(k);
	@@
}
`;
const inMain = (code, head = '') =>
	`#include <bits/stdc++.h>\nusing namespace std;\n${head}\nint main() {\n${code}\n}\n`;
const typing = (code) => SEGMENT_TREE.replace('@@', code);

const CASES = [
	['diagnostics', 'clean program', SEGMENT_TREE],
	['diagnostics', 'type error', inMain('\tint x = "hello";\n\tvector<int> v = 3;')],
	['diagnostics', 'missing semicolon', inMain('\tint x = 3\n\tint y = 4;')],
	['diagnostics', 'undeclared name', inMain('\tvectr<int> v;\n\tcout << undefined_name;')],
	[
		'diagnostics',
		'warnings',
		inMain(
			'\tint n = 5; long long m = n; int k = m;\n\tdouble d = 1 / n;\n\tif (d == 0.5) return 0;\n\tfor (int n = 0; n < 3; n++) if (n = k) k++;'
		)
	],
	[
		'diagnostics',
		'template error',
		inMain('\tstruct P { int a; };\n\tset<P> s;\n\ts.insert(P{1});\n\tsort(s.begin(), s.end());')
	],
	[
		'diagnostics',
		'pb_ds and pragmas',
		`#pragma GCC optimize("O3")\n#pragma GCC target("avx2,bmi,popcnt")\n#include <ext/pb_ds/assoc_container.hpp>\n#include <immintrin.h>\n${inMain('\tTree<int> t; t.insert(3);\n\tcout << *t.find_by_order(0) << _mm256_extract_epi32(_mm256_set1_epi32(1), 0);', 'using namespace __gnu_pbds;\ntemplate <class T> using Tree = tree<T, null_type, less<T>, rb_tree_tag, tree_order_statistics_node_update>;')}`
	],
	[
		'diagnostics',
		'clang-tidy defaults',
		inMain('\tint a = 3; double x = a / 2;\n\tif (a)\n\t\ta++;\n\t\tcout << a << x;')
	],
	['completion', 'member of template', typing('st.@@')],
	['completion', 'std container member', typing('adj.@@')],
	['completion', 'global prefix', typing('pri@@')],
	['completion', 'local prefix', typing('ad@@')],
	['completion', 'std:: scope', typing('std::low@@')],
	['completion', 'auto deduced', typing('for (auto &e : adj) e.second.pu@@')],
	['completion', 'include path', '#include <uno@@\nint main() {}\n'],
	[
		'completion',
		'not included',
		'#include <iostream>\nusing namespace std;\nint main() { vect@@ }\n'
	],
	[
		'hover',
		'documented method',
		SEGMENT_TREE.replace('st.init', 'st.in@@it').replace('\t@@\n', '')
	],
	['hover', 'auto', SEGMENT_TREE.replace('for (auto', 'for (au@@to').replace('\t@@\n', '')],
	['hover', 'std function', inMain('\tvector<int> v; so@@rt(v.begin(), v.end());')],
	['signatureHelp', 'user method', typing('st.upd(1, @@')],
	['signatureHelp', 'overloaded std function', typing('max(@@')],
	['definition', 'user method', SEGMENT_TREE.replace('st.init', 'st.in@@it').replace('\t@@\n', '')],
	['definition', 'std header', inMain('\tvec@@tor<int> v;')],
	['definition', 'include', '#include <bits/std@@c++.h>\nint main() {}\n'],
	['references', 'local', inMain('\tint val@@ue = 1;\n\tvalue++;\n\tcout << value;')],
	[
		'inlayHint',
		'types and parameters',
		inMain(
			'\tauto x = 3.5;\n\tauto it = add(1, 2);\n\tfor (auto [a, b] : map<int, string>{}) cout << a << b << it << x;',
			'int add(int lhs, int rhs) { return lhs + rhs; }'
		)
	],
	['formatting', 'whole file', 'int   main( ){int x=1;\nif(x){return   0;}\n}\n'],
	['documentSymbol', 'segment tree', SEGMENT_TREE.replace('\t@@\n', '')],
	['codeAction', 'missing include fix', '#include <iostream>\nint main() { std::cout << 1 }\n'],
	// Last, because a native clangd uses the previous #include block for a while.
	[
		'diagnostics',
		'missing header',
		'#include <iostream>\n#include "nope.h"\nint main() { std::vector<int> v; }\n'
	]
];

const text = (value) => (typeof value === 'string' ? value : (value?.value ?? ''));
const range = ({ start, end }) => `${start.line}:${start.character}-${end.line}:${end.character}`;
const clean = (path) => path.replace(`file://${sysroot}`, 'file://');

/** Runs one case and reduces the answer to comparable lines. */
async function run(client, method, name, source) {
	const { text: code, position } = source.includes('@@') ? marked(source) : { text: source };
	// The comment makes each text unique: clangd stays silent if nothing changed.
	const diagnostics = await client.replace(`${code}// ${method} ${name}\n`);
	const lines = (await answer()) ?? [];
	return lines.map((line) => clean(line).replaceAll('\n', ' ').trimEnd());

	async function answer() {
		switch (method) {
			case 'diagnostics':
				return diagnostics.map((d) => `${range(d.range)} ${d.source} ${d.code ?? ''} ${d.message}`);
			case 'completion': {
				const { items } = await client.query('completion', position, {
					context: { triggerKind: 1 }
				});
				return items.slice(0, 12).map((i) => i.label + (i.labelDetails?.detail ?? ''));
			}
			case 'hover':
				return text((await client.query('hover', position))?.contents).split('\n');
			case 'signatureHelp':
				return (await client.query('signatureHelp', position)).signatures.map((s) => s.label);
			case 'definition':
				return (await client.query('definition', position)).map(
					(l) => `${l.uri} ${range(l.range)}`
				);
			case 'references':
				return (
					await client.query('references', position, { context: { includeDeclaration: true } })
				).map((l) => range(l.range));
			case 'inlayHint': {
				const end = { line: code.split('\n').length - 1, character: 0 };
				const hints = await client.query('inlayHint', undefined, {
					range: { start: { line: 0, character: 0 }, end }
				});
				return hints.map(
					(h) =>
						`${h.position.line}:${h.position.character} ${[h.label]
							.flat()
							.map((p) => p.value ?? p)
							.join('')}`
				);
			}
			case 'formatting':
				return (
					await client.query('formatting', undefined, {
						options: { tabSize: 4, insertSpaces: false }
					})
				).map((e) => `${range(e.range)} ${JSON.stringify(e.newText)}`);
			case 'documentSymbol': {
				const flatten = (symbols) =>
					symbols.flatMap((s) => [`${s.kind} ${s.name}`, ...flatten(s.children ?? [])]);
				return flatten(await client.query('documentSymbol'));
			}
			case 'codeAction':
				return (
					await client.query('codeAction', undefined, {
						range: diagnostics[0].range,
						context: { diagnostics }
					})
				).map(
					(a) =>
						`${a.title} ${JSON.stringify(a.edit?.changes?.[URI] ?? a.edit?.documentChanges?.[0]?.edits)}`
				);
		}
	}
}

const startWorker = async () => {
	const worker = await WorkerClient.launch();
	await worker.initialize();
	await worker.open('int main() {}\n');
	return worker;
};
const startWithKeptHeaders = async () => {
	const worker = await startWorker();
	await worker.replace(SEGMENT_TREE);
	await worker.page.evaluate(async () => {
		while (!(globalThis.kept = await caches.match('/preamble'))) {
			await new Promise((resolve) => setTimeout(resolve, 500));
		}
	});
	return worker;
};
/** Starts a worker that finds <bits/stdc++.h> in the browser's storage instead of parsing it. */
const visitAgain = async (worker) => {
	await worker.page.evaluate(async () => {
		const cache = await caches.open((await caches.keys())[0]);
		await cache.put('/preamble', kept.clone());
	});
	await worker.start();
	await worker.initialize();
	await worker.open(SEGMENT_TREE);
};
const startNative = async () => {
	const native = new NativeClient(clangd, ['--log=error', '--background-index=false']);
	await native.initialize({ fallbackFlags: [...DEFAULT_FLAGS.split(' '), `--sysroot=${sysroot}`] });
	await native.open('int main() {}\n');
	return native;
};
const names = clangd ? ['worker', 'native'] : ['fresh', 'kept'];
const clients = await Promise.all([startWorker(), clangd ? startNative() : startWithKeptHeaders()]);

let same = 0;
for (const [method, name, source] of CASES) {
	if (!clangd) await visitAgain(clients[1]);
	const [mine, theirs] = await Promise.all(
		clients.map((client) => run(client, method, name, source).catch((e) => [`ERROR ${e.message}`]))
	);
	if (theirs[0]?.startsWith('ERROR exited')) clients[1] = await startNative();
	const onlyMine = mine.filter((line) => !theirs.includes(line));
	const onlyTheirs = theirs.filter((line) => !mine.includes(line));
	const equal = !onlyMine.length && !onlyTheirs.length;
	same += equal;
	console.log(`${equal ? 'same' : 'DIFF'}  ${method}: ${name} (${mine.length} lines)`);
	for (const line of onlyMine) console.log(`        ${names[0]}: ${line.slice(0, 220)}`);
	for (const line of onlyTheirs) console.log(`        ${names[1]}: ${line.slice(0, 220)}`);
}
console.log(`${same}/${CASES.length} identical`);
await Promise.all(clients.map((client) => client.close()));
