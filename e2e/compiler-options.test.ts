import { expect } from '@playwright/test';
import {
	createFile,
	getFileKey,
	openSettings,
	readDatabase,
	switchLanguage,
	test,
	waitForIDE
} from './helpers';
import type { Page } from '@playwright/test';

const DEFAULT_CPP_OPTIONS =
	'-std=c++23 -O2 -Wall -Wextra -Wshadow -Wconversion -Wfloat-equal -Wduplicated-cond -Wlogical-op';

/**
 * Answers requests to the online judge with a successful run, and records what was sent.
 * Running real code would make the test depend on the hosted judge.
 */
async function mockJudge(page: Page) {
	const compileRequests: { language: string; compiler_options: string }[] = [];
	await page.route('**/compile-and-execute', async (route) => {
		compileRequests.push(route.request().postDataJSON().compile);
		await route.fulfill({
			json: {
				compile: {
					stdout: '',
					stderr: '',
					wall_time: '0:00.10',
					memory_usage: '1000',
					exit_code: 0,
					exit_signal: null
				},
				execute: {
					stdout: 'output from the judge',
					file_output: null,
					stderr: '',
					wall_time: '0:00.01',
					memory_usage: '1000',
					exit_code: 0,
					exit_signal: null,
					verdict: 'accepted',
					full_output_url: null
				}
			}
		});
	});
	return compileRequests;
}

async function runCode(page: Page) {
	const output = page.getByText('output from the judge');
	await expect(output).toHaveCount(0);
	await page.getByRole('button', { name: 'Run Code' }).click();
	await expect(output).toBeVisible();
}

test.describe('compiler options', () => {
	test('are saved per language and used when running code', async ({ page }) => {
		const compileRequests = await mockJudge(page);
		const fileKey = await createFile(page);
		await waitForIDE(page);

		await openSettings(page);
		await expect(page.getByLabel('C++ Compiler Options')).toHaveValue(DEFAULT_CPP_OPTIONS);
		await page.getByLabel('C++ Compiler Options').fill('-O3 -DE2E');
		await page.getByRole('button', { name: 'Save' }).click();
		await expect(page.getByRole('heading', { name: 'Settings' })).toBeHidden();

		// Saved for C++ only
		await expect
			.poll(async () => (await readDatabase(`files/${fileKey}/settings`)) as object)
			.toMatchObject({ language: 'cpp', compilerOptions: { cpp: '-O3 -DE2E', java: '', py: '' } });
		await openSettings(page);
		await expect(page.getByLabel('C++ Compiler Options')).toHaveValue('-O3 -DE2E');
		await page.getByRole('button', { name: 'Cancel' }).click();

		await runCode(page);
		expect(compileRequests.at(-1)).toMatchObject({
			language: 'cpp',
			compiler_options: '-O3 -DE2E'
		});

		// Java has its own options
		await switchLanguage(page, 'Java');
		await waitForIDE(page);
		await page.reload();
		await waitForIDE(page);
		await openSettings(page);
		await expect(page.getByLabel('Java Compiler Options')).toHaveValue('');
		await page.getByLabel('Java Compiler Options').fill('-Xss64m');
		await page.getByRole('button', { name: 'Save' }).click();
		await expect(page.getByRole('heading', { name: 'Settings' })).toBeHidden();
		await waitForIDE(page);
		await runCode(page);
		expect(compileRequests.at(-1)).toMatchObject({
			language: 'java21',
			compiler_options: '-Xss64m'
		});

		// ... and the C++ options are still there when switching back
		await switchLanguage(page, 'C++');
		await waitForIDE(page);
		await page.reload();
		await waitForIDE(page);
		expect(getFileKey(page)).toBe(fileKey);
		await openSettings(page);
		await expect(page.getByLabel('C++ Compiler Options')).toHaveValue('-O3 -DE2E');
		await page.getByRole('button', { name: 'Cancel' }).click();
		await runCode(page);
		expect(compileRequests.at(-1)).toMatchObject({
			language: 'cpp',
			compiler_options: '-O3 -DE2E'
		});
	});
});
