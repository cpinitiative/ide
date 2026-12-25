import { isCut, type Excerpt, type JudgeTest } from '$lib/judge/usaco';

/** Two lines that belong together. If the other output doesn't have such a line, one is undefined. */
export type Row = { left?: Line; right?: Line; isSame: boolean };

type Line = { number: number; text: string; isCut: boolean };

/**
 * Puts the lines of two outputs side by side. Ignores the same whitespace as the judge: at the end
 * of lines, and empty lines before and after the output. If the judge compares words, every word
 * gets a line of its own.
 *
 * This isn't done with VS Code's diff editor, because phones don't load VS Code.
 */
export function diff(
	expected: Excerpt,
	actual: Excerpt,
	comparedBy: JudgeTest['compared_by']
): Row[] {
	const separator = comparedBy === 'words' ? /\s+/ : '\n';
	const a = getLines(expected, separator);
	const b = getLines(actual, separator);

	// Compare the lines one by one, like the judge. What comes after a cut is unknown.
	const pairs: Row[] = [];
	for (let i = 0; i < a.length || i < b.length; i++) {
		if ((a[i] || !isCut(expected)) && (b[i] || !isCut(actual))) {
			pairs.push({ left: a[i], right: b[i], isSame: isSame(a[i], b[i]) });
		}
	}
	if (a.length === b.length && !isCut(expected) && !isCut(actual)) return pairs;

	// Lines can be missing, or the program printed more, for example to debug it. So move the lines to
	// where as few rows as possible are different.
	const rows: Row[] = [];
	// Only to save time: long outputs often begin with thousands of equal lines.
	while (isSame(a[0], b[0])) {
		rows.push({ left: a.shift(), right: b.shift(), isSame: true });
	}

	// costs[i][j] is the number of different rows from the lines a[i] and b[j] on.
	const costs = Array.from({ length: a.length + 1 }, () => new Uint16Array(b.length + 1));
	for (let i = a.length; i >= 0; i--) {
		for (let j = b.length; j >= 0; j--) {
			if (i === a.length) costs[i][j] = isCut(expected) ? 0 : b.length - j;
			else if (j === b.length) costs[i][j] = isCut(actual) ? 0 : a.length - i;
			else if (isSame(a[i], b[j])) costs[i][j] = costs[i + 1][j + 1];
			else costs[i][j] = 1 + Math.min(costs[i + 1][j + 1], costs[i + 1][j], costs[i][j + 1]);
		}
	}

	let i = 0;
	let j = 0;
	while ((i < a.length && j < b.length) || costs[i][j]) {
		const same = isSame(a[i], b[j]);
		if (same || costs[i][j] > costs[i + 1]?.[j + 1]) {
			rows.push({ left: a[i++], right: b[j++], isSame: same });
		} else if (costs[i][j] > costs[i + 1]?.[j]) {
			rows.push({ left: a[i++], isSame: false });
		} else {
			rows.push({ right: b[j++], isSame: false });
		}
	}

	// If that doesn't help at least half of the expected lines, the program printed wrong lines instead.
	const countWrong = (rows: Row[]) => rows.filter((row) => row.left && !row.isSame).length;
	return countWrong(rows) <= countWrong(pairs) / 2 ? rows : pairs;
}

function getLines(output: Excerpt, separator: string | RegExp): Line[] {
	const text = output.text.trim();
	const lines = text ? text.split(separator) : [];
	return lines.map((line, i) => ({
		number: i + 1,
		text: line.trimEnd(),
		isCut: isCut(output) && i === lines.length - 1
	}));
}

function isSame(a?: Line, b?: Line): boolean {
	if (!a || !b) return false;
	return (
		a.text === b.text ||
		(a.isCut && b.text.startsWith(a.text)) ||
		(b.isCut && a.text.startsWith(b.text))
	);
}

/** Splits a text into the parts before, in and after the difference to another text. */
export function split(text: string, other: string): [string, string, string] {
	const length = Math.min(text.length, other.length);
	let start = 0;
	while (start < length && text[start] === other[start]) start++;
	let end = 0;
	while (end < length - start && text.at(-1 - end) === other.at(-1 - end)) end++;
	return [
		text.slice(0, start),
		text.slice(start, text.length - end),
		text.slice(text.length - end)
	];
}
