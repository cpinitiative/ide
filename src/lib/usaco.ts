import type { ProblemData } from '$lib/types';
// A copy of the file at USACO_PROBLEMS_URL. To add new contests, download it again.
import problemsURL from './usaco-problems.json?url';

export const USACO_PROBLEMS_URL =
	'https://raw.githubusercontent.com/cpinitiative/usaco-problems/main/problems.json';

/** A problem as stored in cpinitiative/usaco-problems. */
export type RawProblem = Omit<ProblemData, 'source' | 'title'> & {
	source: { sourceString: string };
	title: { titleString: string };
};

export function toProblemData(problem: RawProblem): ProblemData {
	return {
		...problem,
		source: problem.source.sourceString,
		title: problem.title.titleString
	};
}

let problems: Promise<ProblemData[]> | undefined;

/** Downloads the USACO problems once per page. After a failure, the next call tries again. */
export function loadUSACOProblems(): Promise<ProblemData[]> {
	problems ??= downloadUSACOProblems().catch((e) => {
		problems = undefined;
		throw e;
	});
	return problems;
}

async function downloadUSACOProblems(): Promise<ProblemData[]> {
	const response = await fetch(problemsURL);
	if (!response.ok) {
		throw new Error(`Could not load the USACO problems (status ${response.status}).`);
	}
	const data: { [id: string]: RawProblem } = await response.json();
	// Newest contest first (IDs only go up), with the problems of a contest in their usual order.
	return Object.values(data)
		.map(toProblemData)
		.sort((a, b) => (a.source === b.source ? a.id - b.id : b.id - a.id));
}

/** Returns the problem ID in a USACO problem URL, or null if the text isn't one. */
export function getProblemIdFromURL(text: string): number | null {
	const cpid = text.match(/\bcpid=(\d+)/i)?.[1];
	return cpid ? Number(cpid) : null;
}

/**
 * Returns the problems that match what the user typed: a USACO problem URL, or words that must all
 * appear in the problem's contest, title, or ID. Punctuation is ignored.
 */
export function searchUSACOProblems(
	problems: ProblemData[],
	query: string,
	limit = 60 // enough for every contest of a year
): ProblemData[] {
	const id = getProblemIdFromURL(query);
	if (id !== null) return problems.filter((problem) => problem.id === id);

	const words = query
		.toLowerCase()
		.replace(/['’]/g, '')
		.match(/[a-z0-9]+/g);
	if (!words) return [];

	return problems
		.filter((problem) => {
			const text = `USACO ${problem.source} ${problem.title} ${problem.id}`
				.toLowerCase()
				.replace(/[^a-z0-9 ]/g, '');
			return words.every((word) => text.includes(word));
		})
		.slice(0, limit);
}
