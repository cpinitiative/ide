import { expect } from '@playwright/test';
import { createFile, mainEditor, openSettings, test, waitForIDE } from './helpers';

const INPUT = '3\nMOMMOM\nMMO\nMOO\n';
const ANSWER = '4\n-1\n0\n';

test('a test of the judge can be opened next to the code', async ({ page, context }) => {
	await context.grantPermissions(['clipboard-read', 'clipboard-write']);
	await page.route('**/judge', (route) => {
		const result = {
			verdict: 'wrong_answer',
			message: "Line 1 should be '4', not 'debug'.",
			stdout: 'debug\n4 \n-1\n1\n',
			stderr: '',
			test_case: 0,
			total_test_cases: 1
		};
		return route.fulfill({
			contentType: 'text/event-stream',
			body: `event: compile\ndata: {"exit_code": 0}\n\nevent: execute\ndata: ${JSON.stringify(result)}\n\n`
		});
	});
	await page.route('**/tests/1277/1?full=*', (route) => {
		const end = route.request().url().endsWith('true') ? undefined : 8;
		return route.fulfill({
			json: {
				input: { text: INPUT.slice(0, end), length: INPUT.length },
				answer: { text: ANSWER.slice(0, end), length: ANSWER.length },
				compared_by: 'lines'
			}
		});
	});
	await createFile(page);
	await waitForIDE(page);
	await openSettings(page);
	await page.getByRole('button', { name: 'Judge' }).click();
	await page.getByLabel('USACO').fill('moo operations');
	await page.getByRole('button', { name: 'Moo Operations' }).click();
	await page.getByRole('button', { name: 'Save' }).click();

	await page.getByRole('button', { name: 'Submit', exact: true }).click();
	await page.getByRole('button', { name: 'Test 1: wrong answer' }).click();
	await expect(mainEditor(page)).toBeHidden();
	await expect(page.getByText("wrong answer Line 1 should be '4', not 'debug'.")).toBeVisible();
	await expect(page.locator('pre')).toHaveText(['3\nMOMMOM', ANSWER, 'debug\n4 \n-1\n1\n']);

	// Copies the whole input, not only the part that is shown
	await page.getByRole('button', { name: 'Copy all' }).click();
	await expect(page.getByRole('button', { name: 'Copied!' })).toBeVisible();
	expect(await page.evaluate(() => navigator.clipboard.readText())).toBe(INPUT);

	await page.getByRole('button', { name: 'Diff' }).click();
	await expect(page.locator('mark')).toHaveText(['debug', '0', '1']);

	await page.getByRole('button', { name: 'Close Test 1' }).click();
	await expect(mainEditor(page)).toBeVisible();
	await expect(page.locator('mark')).toHaveCount(0);
});
