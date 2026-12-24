/**
 * Builds the pyright web worker into static/lsp/pyright/<version>/ and records the version in
 * version.json.
 *
 * Everything comes from the pinned upstream commits below; they are cloned into .cache on first
 * use. With the same versions of Node and Python, the output and hence its version are reproducible.
 */

import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import {
	existsSync,
	mkdirSync,
	mkdtempSync,
	readdirSync,
	readFileSync,
	rmSync,
	writeFileSync
} from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gzipSync } from 'node:zlib';
import * as esbuild from 'esbuild';

const here = dirname(fileURLToPath(import.meta.url));
const cache = join(here, '.cache');
const outDir = join(here, '../../static/lsp/pyright');
const shim = (name) => join(here, 'src/shims', name);

// 1.1.414 is what the hosted language server runs.
const PYRIGHT = {
	url: 'https://github.com/microsoft/pyright',
	tag: '1.1.414',
	commit: 'a28cce4077d87b80bead12de809f79845e39c8ba'
};

// Source of the documentation shown for library functions; the version the judge runs.
const CPYTHON = {
	url: 'https://github.com/python/cpython',
	tag: 'v3.12.12',
	commit: '4a5632fbf9bf59477c540e3f53fa7cdbeea3e3f5'
};

function checkout({ url, tag, commit }) {
	const dir = join(cache, `${url.split('/').pop()}-${tag}`);
	if (!existsSync(dir)) {
		execFileSync('git', ['clone', '--quiet', '--depth=1', `--branch=${tag}`, url, dir], {
			stdio: ['ignore', 'inherit', 'inherit']
		});
	}
	const head = execFileSync('git', ['-C', dir, 'rev-parse', 'HEAD'], { encoding: 'utf8' }).trim();
	if (head !== commit) throw new Error(`${dir}: expected commit ${commit}, found ${head}`);
	return dir;
}

function* walk(dir) {
	const entries = readdirSync(dir, { withFileTypes: true });
	for (const entry of entries.sort((a, b) => (a.name < b.name ? -1 : 1))) {
		const path = join(dir, entry.name);
		if (entry.isDirectory()) yield* walk(path);
		else yield path;
	}
}

/** Packs `[path, contents][]` into the format ArchiveFileSystem reads. */
function pack(files) {
	const index = Buffer.from(JSON.stringify(files.map(([path, data]) => [path, data.length])));
	const header = Buffer.alloc(4);
	header.writeUInt32LE(index.length);
	return Buffer.concat([header, index, ...files.map(([, data]) => data)]);
}

const pyrightRoot = checkout(PYRIGHT);
const cpython = checkout(CPYTHON);
const pyright = join(pyrightRoot, 'packages/pyright-internal');
const version = JSON.parse(readFileSync(join(pyright, 'package.json'), 'utf8')).version;

/** Ships only the English messages, without the notes to translators that sit next to them. */
const englishOnly = {
	name: 'english-only',
	setup(build) {
		build.onLoad({ filter: /package\.nls\.[\w-]+\.json$/ }, ({ path }) => {
			if (!path.endsWith('.en-us.json')) return { contents: '{}', loader: 'json' };
			const strip = (_key, value) => value?.message ?? value;
			const contents = JSON.stringify(JSON.parse(readFileSync(path, 'utf8'), strip));
			return { contents, loader: 'json' };
		});
	}
};

/** @type {esbuild.BuildOptions} */
const common = {
	bundle: true,
	minify: true,
	format: 'esm',
	platform: 'browser',
	target: 'es2022',
	legalComments: 'none',
	write: false,
	logLevel: 'warning'
};

const server = await esbuild.build({
	...common,
	entryPoints: [join(here, 'src/main.ts')],
	// Upstream's bare imports resolve to the versions pinned in our package.json.
	nodePaths: [join(here, 'node_modules')],
	alias: {
		'pyright-internal': join(pyright, 'src'),
		path: shim('path.ts'),
		worker_threads: shim('worker_threads.ts'),
		// Only used for types, or probed for optional functions.
		child_process: shim('empty.ts'),
		crypto: shim('empty.ts'),
		fs: shim('empty.ts'),
		os: shim('empty.ts'),
		v8: shim('empty.ts'),
		// Parses pyproject.toml, which cannot exist here.
		'smol-toml': shim('empty.ts')
	},
	inject: [shim('globals.ts')],
	define: { PYRIGHT_VERSION: JSON.stringify(version) },
	metafile: true,
	plugins: [englishOnly],
	// Upstream probes for optional Node functions, which the empty shims do not have.
	logOverride: { 'import-is-undefined': 'silent' }
});

/** Lists the files below `dir` for `pack`, renaming the directory to `name`. */
const entries = (dir, name) =>
	[...walk(dir)].map((path) => [`${name}/${relative(dir, path)}`, readFileSync(path)]);

// Third-party stubs are left out: the judge has none of those packages installed.
const typeshed = entries(join(pyright, 'typeshed-fallback/stdlib'), 'typeshed-fallback/stdlib');

const stripped = mkdtempSync(join(tmpdir(), 'stdlib-'));
execFileSync('python3', [join(here, 'strip-stdlib.py'), join(cpython, 'Lib'), stripped]);
const documentation = entries(stripped, 'python');
rmSync(stripped, { recursive: true });

const archive = pack([...typeshed, ...documentation]);

// Not named .gz: some servers would announce that as Content-Encoding: gzip, and the worker would
// get data that is already decompressed.
const assets = {
	'server.js.gzip': gzipSync(server.outputFiles[0].contents, { level: 9 }),
	'library.bin.gzip': gzipSync(archive, { level: 9 })
};
const totalBytes = Object.values(assets).reduce((sum, { length }) => sum + length, 0);
const loader = await esbuild.build({
	...common,
	entryPoints: [join(here, 'src/worker.ts')],
	define: { TOTAL_BYTES: String(totalBytes) }
});
assets['worker.js'] = loader.outputFiles[0].contents;

/** The licenses of everything in the files above, which have to accompany every copy of them. */
function licenses() {
	const bundled = Object.keys(server.metafile.inputs)
		.map((path) => /.*node_modules\/((?:@[^/]+\/)?[^/]+)/.exec(path)?.[1])
		.filter(Boolean);
	const works = [
		['pyright, modified as described in browser-lsp/pyright/README.md', pyrightRoot],
		['typeshed (standard library stubs)', join(pyright, 'typeshed-fallback')],
		['CPython standard library, reduced to declarations and documentation', cpython],
		...[...new Set(bundled)].sort().map((name) => [name, join(here, 'node_modules', name)])
	];
	return works.map(([title, dir]) => {
		const file = readdirSync(dir).find((name) => /^licen[sc]e/i.test(name));
		if (!file) throw new Error(`${dir}: no license found`);
		const text = readFileSync(join(dir, file), 'utf8').replaceAll('\r\n', '\n').trim();
		return `${'='.repeat(80)}\n${title}\n${'='.repeat(80)}\n\n${text}\n`;
	});
}
assets['LICENSES.txt'] = Buffer.from(licenses().join('\n'));

// The directory name changes with the contents, so it can be cached forever.
const hash = createHash('sha256');
for (const data of Object.values(assets)) hash.update(data);
const assetVersion = hash.digest('hex').slice(0, 12);

rmSync(outDir, { recursive: true, force: true });
mkdirSync(join(outDir, assetVersion), { recursive: true });
for (const [name, data] of Object.entries(assets)) {
	writeFileSync(join(outDir, assetVersion, name), data);
	console.log(`${assetVersion}/${name}  ${Math.ceil(data.length / 1024)} KiB`);
}
writeFileSync(join(here, 'version.json'), `{ "version": "${assetVersion}" }\n`);
