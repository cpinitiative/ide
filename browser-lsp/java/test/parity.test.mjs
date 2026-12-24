/* global harness -- set on the page's window */
/** The worker has to give the same answers as the same server on the JVM, on working and broken code. */
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { isDeepStrictEqual } from 'node:util';
import { openPage } from './browser.mjs';
import { Client, randomizer } from './client.mjs';
import { ask } from './requests.mjs';

const POSITIONS = 6;
const BROKEN_PROGRAMS = 100;

// Left there by build.sh.
const javaLite = join(import.meta.dirname, '../.cache/java-lite/java-lite');
const sources = join(import.meta.dirname, '../java-lite/test/completion.txt');
const unformatted = join(import.meta.dirname, '../java-lite/test/formatting.txt');

function connectToJvm() {
	const jvm = spawn(javaLite, ['--stdio'], { stdio: ['pipe', 'pipe', 'inherit'] });
	const client = new Client((message) => {
		const body = Buffer.from(JSON.stringify(message));
		jvm.stdin.write(`Content-Length: ${body.length}\r\n\r\n`);
		jvm.stdin.write(body);
	});
	let buffer = Buffer.alloc(0);
	jvm.stdout.on('data', (chunk) => {
		buffer = Buffer.concat([buffer, chunk]);
		while (true) {
			const start = buffer.indexOf('\r\n\r\n') + 4;
			const end = start + Number(/Content-Length: (\d+)/.exec(buffer.subarray(0, start))?.[1]);
			if (start < 4 || buffer.length < end) return;
			const message = JSON.parse(buffer.subarray(start, end));
			buffer = buffer.subarray(end);
			client.receive(message);
		}
	});
	return { client, close: () => jvm.kill() };
}

function programs() {
	const working = readFileSync(sources, 'utf8')
		.split('\n=== ')
		.slice(1)
		.map((block) => {
			const [header, code] = [
				block.slice(0, block.indexOf('\n')),
				block.slice(block.indexOf('\n') + 1)
			];
			return {
				name: header.split('|')[0].trim(),
				text: code.replace('@@', ''),
				offset: code.indexOf('@@')
			};
		});
	for (const block of readFileSync(unformatted, 'utf8').split('\n=== ').slice(1)) {
		const [name, text] = block.split(/\n([^]*?)\n---\n/);
		working.push({ name, text, offset: text.length >> 1 });
	}
	// The compiler's code generator throws an exception, which the server has to catch.
	const pattern = 'class A { boolean f(Object o) { return o instanceof P(int a, String b); } }';
	working.push({ name: 'record', text: `record P(int x, Strin y) {} ${pattern}`, offset: 8 });
	const random = randomizer(2);
	const junk = [
		'(',
		')',
		'{',
		'}',
		'.',
		'<',
		'>',
		';',
		',',
		'"',
		"'",
		'->',
		'::',
		'[',
		'@',
		'/*',
		'é'
	];
	const broken = Array.from({ length: BROKEN_PROGRAMS }, (_, i) => {
		let { name, text } = working[random(working.length)];
		const offset = 1 + random(text.length - 1);
		const kind = random(3);
		if (kind === 0) text = text.slice(0, offset);
		else if (kind === 1) text = text.slice(0, offset) + text.slice(offset + 1 + random(20));
		else text = text.slice(0, offset) + junk[random(junk.length)] + text.slice(offset);
		return { name: `${name} #${i}`, text, offset };
	});
	return [...working, ...broken];
}

/** Compilers report some problems in the order of a hash table with identity hashes. */
const normalize = ({ answer, ...rest }) => ({
	...rest,
	answer: Array.isArray(answer) ? answer.map((d) => JSON.stringify(d)).sort() : answer
});

const excerpt = ({ answer }) => JSON.stringify(answer).slice(0, 2000);

test('answers are the same as on the JVM', { timeout: 600_000 }, async () => {
	const { page, close } = await openPage();
	const jvm = connectToJvm();
	try {
		const list = programs();
		const [actual, expected] = await Promise.all([
			page.evaluate(
				async ([list, positions]) => {
					const { client } = await harness.startWorker();
					await harness.waitForDocs(client);
					return harness.ask(client, list, positions);
				},
				[list, POSITIONS]
			),
			ask(jvm.client, list, POSITIONS)
		]);
		assert.equal(actual.length, expected.length);
		for (const [i, answer] of actual.entries()) {
			const [a, b] = [normalize(answer), normalize(expected[i])];
			// Request ids differ because the worker was asked about documentation first.
			delete a.answer.id;
			delete b.answer.id;
			// Not deepEqual: explaining the difference between two long lists would take it minutes.
			if (isDeepStrictEqual(a, b)) continue;
			assert.fail(`${a.name}, ${a.what}\nworker: ${excerpt(a)}\nJVM:    ${excerpt(b)}`);
		}
		console.log(`${list.length} programs, ${actual.length} identical answers`);
	} finally {
		jvm.close();
		await close();
	}
});
