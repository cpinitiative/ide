import { expect } from '@playwright/test';
import { createFile, readDatabase, test, waitForIDE } from './helpers';

async function getOwnerId(fileKey: string) {
	const users = await readDatabase<Record<string, { permission: string }>>(
		`files/${fileKey}/users`
	);
	return Object.entries(users ?? {}).find(([, user]) => user.permission === 'OWNER')?.[0];
}

test.describe('dashboard', () => {
	test('files can be hidden and unhidden', async ({ page }) => {
		const fileKey = await createFile(page, { name: 'file to hide' });
		await waitForIDE(page);

		// Opening a file adds it to the dashboard
		await page.getByRole('link').first().click();
		await expect(page.getByRole('heading', { name: 'Your Workspaces' })).toBeVisible();
		const row = page.getByRole('row').filter({ hasText: 'file to hide' });
		await expect(row.getByRole('link', { name: 'file to hide' })).toBeVisible();

		await row.getByRole('button', { name: 'Hide' }).click();
		await expect(page.getByText('No files found. Create a new file above!')).toBeVisible();
		expect(await readDatabase(`users/${await getOwnerId(fileKey)}/files/${fileKey}/hidden`)).toBe(
			true
		);

		// Hidden files can be shown, but can't be opened from the dashboard
		await page.getByRole('radio', { name: 'Yes' }).click();
		await expect(row).toContainText('file to hide (Hidden)');
		await expect(row.getByRole('link')).toHaveCount(0);

		// They stay hidden after a reload
		await page.getByRole('radio', { name: 'No' }).click();
		await page.reload();
		await expect(page.getByRole('heading', { name: 'Your Workspaces' })).toBeVisible();
		await expect(page.getByText('No files found. Create a new file above!')).toBeVisible();

		await page.getByRole('radio', { name: 'Yes' }).click();
		await row.getByRole('button', { name: 'Unhide' }).click();
		await expect(row.getByRole('link', { name: 'file to hide' })).toBeVisible();
		await page.getByRole('radio', { name: 'No' }).click();
		await expect(row.getByRole('link', { name: 'file to hide' })).toBeVisible();
	});

	test('opening a hidden file shows it on the dashboard again', async ({ page }) => {
		await createFile(page, { name: 'file to reopen' });
		await waitForIDE(page);
		const fileUrl = page.url();

		await page.goto('/');
		const row = page.getByRole('row').filter({ hasText: 'file to reopen' });
		await row.getByRole('button', { name: 'Hide' }).click();
		await expect(page.getByText('No files found. Create a new file above!')).toBeVisible();

		await page.goto(fileUrl);
		await waitForIDE(page);
		await page.goto('/');
		await expect(row.getByRole('link', { name: 'file to reopen' })).toBeVisible();
	});
});
