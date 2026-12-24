import type { ProblemData } from '$lib/types';
// The titles of the CSES problems that the judge has tests for.
import csesTitles from './cses-problems.json';
// A copy of the file at USACO_PROBLEMS_URL. To add new contests, download it again.
import usacoProblemsURL from './usaco-problems.json?url';

const USACO_PROBLEMS_URL =
	'https://raw.githubusercontent.com/cpinitiative/usaco-problems/main/problems.json';

/** A problem as stored in cpinitiative/usaco-problems. */
type RawUSACOProblem = Omit<ProblemData, 'id' | 'source' | 'title'> & {
	id: number;
	source: { sourceString: string };
	title: { titleString: string };
};

function toProblemData(problem: RawUSACOProblem): ProblemData {
	return {
		...problem,
		source: problem.source.sourceString,
		title: problem.title.titleString
	};
}

const CSES_PROBLEMS: ProblemData[] = Object.entries(csesTitles).map(([number, title]) => ({
	id: `cses-${number}`,
	submittable: true,
	url: `https://cses.fi/problemset/task/${number}`,
	source: 'CSES Problem Set',
	title,
	input: 'stdin',
	output: 'stdout',
	samples: []
}));

export function isCSES(problem: ProblemData): boolean {
	return String(problem.id).startsWith('cses-');
}

/** Finds a problem by its ID, like "84" for USACO or "cses-1068". Gets the latest USACO problems. */
export async function fetchProblem(id: string): Promise<ProblemData | null> {
	if (id.startsWith('cses-')) {
		return CSES_PROBLEMS.find((problem) => problem.id === id) ?? null;
	}
	const response = await fetch(USACO_PROBLEMS_URL);
	const data: { [id: string]: RawUSACOProblem } = await response.json();
	return data[id] ? toProblemData(data[id]) : null;
}

let problems: Promise<ProblemData[]> | undefined;

/** Downloads the problems once per page. After a failure, the next call tries again. */
export function loadProblems(): Promise<ProblemData[]> {
	problems ??= downloadProblems().catch((e) => {
		problems = undefined;
		throw e;
	});
	return problems;
}

async function downloadProblems(): Promise<ProblemData[]> {
	const response = await fetch(usacoProblemsURL);
	if (!response.ok) {
		throw new Error(`Could not load the USACO problems (status ${response.status}).`);
	}
	const data: { [id: string]: RawUSACOProblem } = await response.json();
	// Newest contest first (IDs only go up), with the problems of a contest in their usual order.
	const usacoProblems = Object.values(data).sort((a, b) =>
		a.source.sourceString === b.source.sourceString ? a.id - b.id : b.id - a.id
	);
	return [...usacoProblems.map(toProblemData), ...CSES_PROBLEMS];
}

/** Returns the problem ID in the URL of a USACO or CSES problem, or null if the text isn't one. */
export function getProblemIdFromURL(text: string): ProblemData['id'] | null {
	const number = text.match(/\bcses\.fi\/problemset\/(?:task|view|submit|stats)\/(\d+)/i)?.[1];
	if (number) return `cses-${number}`;
	const cpid = text.match(/\bcpid=(\d+)/i)?.[1];
	return cpid ? Number(cpid) : null;
}

/**
 * Returns the problems that match what the user typed: a problem URL, or words that must all appear
 * in the problem's contest, title, or ID. Punctuation and accents are ignored.
 */
export function searchProblems(
	problems: ProblemData[],
	query: string,
	limit = 60 // enough for every contest of a year
): ProblemData[] {
	const id = getProblemIdFromURL(query);
	if (id !== null) return problems.filter((problem) => problem.id === id);

	const words = simplify(query)
		.replace(/['’]/g, '')
		.match(/[a-z0-9]+/g);
	if (!words) return [];

	return problems
		.filter((problem) => {
			const judge = isCSES(problem) ? 'CSES' : 'USACO';
			const text = simplify(`${judge} ${problem.source} ${problem.title} ${problem.id}`).replace(
				/[^a-z0-9 ]/g,
				''
			);
			return words.every((word) => text.includes(word));
		})
		.slice(0, limit);
}

/** Returns the text in lower case and without accents. */
function simplify(text: string): string {
	return text.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase();
}
