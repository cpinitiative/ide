import { expect } from '@playwright/test';
import {
	createFile,
	FILE_URL,
	getFileKey,
	openSettings,
	readDatabase,
	test,
	waitForIDE
} from './helpers';

test.describe('CSES problems', () => {
	test('can be found in the settings and submitted to', async ({ page }) => {
		let submission: { problem_id: string } | undefined;
		await page.route('**/judge', (route) => {
			submission = route.request().postDataJSON();
			const result = { verdict: 'accepted', wall_time: '0.01', memory_usage: '3000' };
			const test = { ...result, test_case: 0, total_test_cases: 1 };
			return route.fulfill({
				contentType: 'text/event-stream',
				body: `event: compile\ndata: {"exit_code": 0}\n\nevent: execute\ndata: ${JSON.stringify(test)}\n\n`
			});
		});
		const fileKey = await createFile(page);
		await waitForIDE(page);

		await openSettings(page);
		await page.getByRole('button', { name: 'Judge' }).click();
		const search = page.getByLabel('USACO or CSES Problem');
		const results = page.getByTestId('problem-results').getByRole('button');
		for (const query of ['cses weird', 'CSES 1068', 'https://cses.fi/problemset/task/1068/']) {
			await search.fill(query);
			await expect(results).toHaveText(['CSES Problem Set: Weird Algorithm']);
		}
		await search.fill('prufer');
		await expect(results).toHaveText(['CSES Problem Set: Prüfer Code']);
		await search.fill('https://cses.fi/problemset/task/9999');
		await expect(page.getByText("We don't have tests for this CSES problem.")).toBeVisible();
		await search.fill('usaco 2022 january gold');
		await expect(results).toHaveCount(3);
		await search.fill('cses 1068');
		await results.click();
		await page.getByRole('button', { name: 'Save' }).click();

		await expect(page.getByRole('link', { name: 'Weird Algorithm' })).toHaveAttribute(
			'href',
			'https://cses.fi/problemset/task/1068'
		);
		await expect(page.getByRole('link', { name: 'CSES Problem Set' })).toHaveAttribute(
			'href',
			'https://cses.fi/problemset/'
		);
		expect(await readDatabase(`files/${fileKey}/settings/problem/id`)).toBe('cses-1068');

		await page.getByRole('button', { name: 'Submit', exact: true }).click();
		await expect(page.getByText('3000kb')).toBeVisible();
		expect(submission?.problem_id).toBe('cses-1068');
	});

	test('have a link that opens the same file every time', async ({ page }) => {
		await page.goto('/cses/1068');
		await page.waitForURL(FILE_URL);
		const fileKey = getFileKey(page);
		await expect(page.getByRole('link', { name: 'Weird Algorithm' })).toBeVisible();
		expect(await readDatabase(`files/${fileKey}/settings/workspaceName`)).toBe(
			'CSES Problem Set: Weird Algorithm'
		);

		await page.goto('/cses/1068');
		await page.waitForURL(FILE_URL);
		expect(getFileKey(page)).toBe(fileKey);

		await page.goto('/cses/9999');
		await expect(page.getByText('Could not identify problem ID.')).toBeVisible();
	});
});
