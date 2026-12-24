import type { ProblemData } from '$lib/types';

// https://github.com/cpinitiative/online-judge-modal
export const USACO_JUDGE_URL = 'https://cpinitiative-claude--usaco-judge-fastapi-app.modal.run';

/** An input or output, or only its beginning, because some have millions of characters. */
export type Excerpt = {
	text: string;
	/** The length of the whole text, or undefined if it's unknown. */
	length?: number;
};

export const isCut = ({ text, length }: Excerpt) => length === undefined || text.length < length;

/** The judge cuts the outputs of a program after 10,000 characters, but doesn't say so. */
export const fromOutput = (text: string): Excerpt => ({
	text,
	length: text.length < 10_000 ? text.length : undefined
});

export type JudgeTest = {
	input: Excerpt;
	answer: Excerpt;
	/** How the judge compares an output with the answer. Only a checker accepts other answers. */
	compared_by: 'lines' | 'words' | 'checker';
};

/** Loads a test. Its input and answer are cut after 10,000 characters, unless `full` is set. */
export async function loadTest(
	problemId: ProblemData['id'],
	number: number,
	full = false,
	signal?: AbortSignal
): Promise<JudgeTest> {
	const url = `${USACO_JUDGE_URL}/tests/${problemId}/${number}?full=${full}`;
	const response = await fetch(url, { signal });
	if (!response.ok) throw new Error(getErrorDetail(await response.text()));
	return response.json();
}

/** The judge says in JSON why it refuses a request. Errors from Modal itself are plain text. */
export function getErrorDetail(body: string): string {
	try {
		return JSON.parse(body).detail;
	} catch {
		return body;
	}
}
