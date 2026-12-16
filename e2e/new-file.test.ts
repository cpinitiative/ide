import { expect } from '@playwright/test';
import {
	FILE_URL,
	getFileKey,
	readDatabase,
	waitForIDE,
	waitForNewFileForm,
	test
} from './helpers';

const DEFAULT_CPP_OPTIONS =
	'-std=c++23 -O2 -Wall -Wextra -Wshadow -Wconversion -Wfloat-equal -Wduplicated-cond -Wlogical-op';

test.describe('create new file page', () => {
	test('has sensible defaults', async ({ page }) => {
		await page.goto('/new');
		await waitForNewFileForm(page);

		// The placeholder name is generated, e.g. "whispering-fog-754"
		await expect(page.getByLabel('File Name')).toHaveValue(/^[a-z]+-[a-z]+-\d+$/);
		await expect(page.getByRole('radio', { name: 'Public Read & Write' })).toBeChecked();
		await expect(page.getByRole('radio', { name: 'C++' })).toBeChecked();
		await expect(page.getByLabel('Compiler Options')).toHaveValue(DEFAULT_CPP_OPTIONS);
	});

	test('shows the default compiler options of the selected language', async ({ page }) => {
		await page.goto('/new');
		await waitForNewFileForm(page);
		const compilerOptions = page.getByLabel('Compiler Options');

		await page.getByText('Java', { exact: true }).click();
		await expect(compilerOptions).toHaveValue('');

		await page.getByText('Python 3.12.3', { exact: true }).click();
		await expect(compilerOptions).toHaveValue('');

		await page.getByText('C++', { exact: true }).click();
		await expect(compilerOptions).toHaveValue(DEFAULT_CPP_OPTIONS);
	});

	test('creates a file with the chosen settings', async ({ page }) => {
		await page.goto('/new');
		await waitForNewFileForm(page);

		await page.getByLabel('File Name').fill('my e2e workspace');
		await page.getByRole('radio', { name: 'Public View Only' }).click();
		await page.getByText('Java', { exact: true }).click();
		await page.getByLabel('Compiler Options').fill('-Xss64m');
		await page.getByRole('button', { name: 'Create File' }).click();

		await page.waitForURL(FILE_URL);
		await waitForIDE(page);
		await expect(page).toHaveTitle('my e2e workspace · Real-Time Collaborative Online IDE');

		const file = await readDatabase<{
			users: Record<string, { name: string; permission: string }>;
			settings: Record<string, unknown>;
		}>(`files/${getFileKey(page)}`);
		expect(file?.settings).toMatchObject({
			workspaceName: 'my e2e workspace',
			defaultPermission: 'READ',
			language: 'java',
			// Only the options of the selected language are changed
			compilerOptions: { cpp: DEFAULT_CPP_OPTIONS, java: '-Xss64m', py: '' }
		});
		expect(Object.values(file?.users ?? {})).toHaveLength(1);
		expect(Object.values(file?.users ?? {})[0].permission).toBe('OWNER');
	});

	test("can't create a file before signing in has finished", async ({ page }) => {
		// Signing in happens in the background when the page loads. Until it's done the form doesn't
		// know who the owner of the file is.
		let finishSigningIn!: () => void;
		const signingIn = new Promise<void>((resolve) => (finishSigningIn = resolve));
		await page.route('**/accounts:signUp*', async (route) => {
			await signingIn;
			await route.continue();
		});
		await page.goto('/new');
		await expect(page.getByRole('button', { name: 'Signing in...' })).toBeDisabled();

		finishSigningIn();
		await expect(page.getByRole('button', { name: 'Create File' })).toBeEnabled();
		await page.getByRole('button', { name: 'Create File' }).click();
		await page.waitForURL(FILE_URL);
	});

	test('cancel goes back to the dashboard', async ({ page }) => {
		await page.goto('/new');
		await waitForNewFileForm(page);
		await page.getByRole('link', { name: 'Cancel' }).click();
		await expect(page).toHaveURL('/');
		await expect(page.getByRole('heading', { name: 'Your Workspaces' })).toBeVisible();
	});
});
