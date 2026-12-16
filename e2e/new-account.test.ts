import { expect } from '@playwright/test';
import { createFile, openSettings, readDatabase, test, waitForIDE } from './helpers';

type FileUsers = Record<string, { name: string; permission: string }>;

test.describe('creating a file on a new account', () => {
	test('uses the name of the account as the owner name', async ({ page }) => {
		// A brand new browser context has never signed in, so the account is created, and given
		// its name, while the new file page loads.
		const fileKey = await createFile(page);
		await waitForIDE(page);

		const users = await readDatabase<FileUsers>(`files/${fileKey}/users`);
		expect(Object.values(users ?? {})).toHaveLength(1);
		const [owner] = Object.values(users ?? {});
		expect(owner.permission).toBe('OWNER');
		expect(owner.name).toMatch(/^Anonymous \w+/);

		// This is the name that the user sees for their own account
		await openSettings(page);
		await page.getByRole('button', { name: 'User', exact: true }).click();
		await expect(page.getByLabel('User Name')).toHaveValue(owner.name);
	});
});
