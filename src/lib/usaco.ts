import type { ProblemData } from '$lib/types';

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

/**
 * Fetches every USACO problem, as the shape stored in a file's settings.
 */
export async function fetchUSACOProblems(): Promise<ProblemData[]> {
	const response = await fetch(USACO_PROBLEMS_URL);
	if (!response.ok) {
		throw new Error(`Could not load the USACO problem list (status ${response.status}).`);
	}
	const data: { [id: string]: RawProblem } = await response.json();
	return Object.values(data).map(toProblemData);
}

/**
 * Returns the problems that match what the user typed. Accepts a USACO problem URL
 * (matched by its cpid) or words that must all appear in the problem's source,
 * title, or ID.
 */
export function searchUSACOProblems(
	problems: ProblemData[],
	query: string,
	limit = 20
): ProblemData[] {
	query = query.trim().toLowerCase();
	if (!query) return [];

	const cpid = query.match(/[?&]cpid=(\d+)/)?.[1];
	if (cpid) {
		return problems.filter((problem) => problem.id === Number(cpid));
	}

	const words = query.split(/\s+/);
	return problems
		.filter((problem) => {
			const haystack = `${problem.source} ${problem.title} ${problem.id}`.toLowerCase();
			return words.every((word) => haystack.includes(word));
		})
		.slice(0, limit);
}
