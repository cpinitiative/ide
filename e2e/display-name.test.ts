import { expect } from '@playwright/test';
import { createFile, getFileKey, openSettings, readDatabase, test, waitForIDE } from './helpers';
import type { Page } from '@playwright/test';

type FileUsers = Record<string, { name: string; permission: string }>;

/** Opens the "User" tab of the settings dialog. */
async function openUserSettings(page: Page) {
	await openSettings(page);
	await page.getByRole('button', { name: 'User', exact: true }).click();
}

test.describe('display name', () => {
	test('is updated when it is changed in the settings', async ({ page }) => {
		await createFile(page);
		await waitForIDE(page);

		// Accounts start out with a random animal name
		await openUserSettings(page);
		await expect(page.getByLabel('User Name')).toHaveValue(/^Anonymous \w+/);
		await page.getByLabel('User Name').fill('Ada Lovelace');
		await page.getByRole('button', { name: 'Save' }).click();
		await expect(page.getByRole('heading', { name: 'Settings' })).toBeHidden();

		// The name is updated asynchronously, so retry opening the dialog until it shows up
		await expect(async () => {
			await openUserSettings(page);
			await expect(page.getByLabel('User Name')).toHaveValue('Ada Lovelace', { timeout: 1000 });
		}).toPass();
		await page.getByRole('button', { name: 'Cancel' }).click();

		// It is saved to the account, so it's still there after a reload
		await page.reload();
		await waitForIDE(page);
		await openUserSettings(page);
		await expect(page.getByLabel('User Name')).toHaveValue('Ada Lovelace');
		await page.getByRole('button', { name: 'Cancel' }).click();

		// ... and used for files created from now on
		const fileKey = await createFile(page);
		const users = await readDatabase<FileUsers>(`files/${fileKey}/users`);
		expect(Object.values(users ?? {})).toEqual([{ name: 'Ada Lovelace', permission: 'OWNER' }]);
		expect(getFileKey(page)).toBe(fileKey);
	});
});
