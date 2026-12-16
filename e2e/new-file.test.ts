import { expect } from '@playwright/test';
import {
	createFile,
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

	test('keeps the compiler options that were typed for each language', async ({ page }) => {
		await page.goto('/new');
		await waitForNewFileForm(page);
		const compilerOptions = page.getByLabel('Compiler Options');

		await compilerOptions.fill('-O3');
		await page.getByText('Java', { exact: true }).click();
		await expect(compilerOptions).toHaveValue('');
		await compilerOptions.fill('-Xss64m');

		// Going back to a language doesn't throw away what was typed for it
		await page.getByText('C++', { exact: true }).click();
		await expect(compilerOptions).toHaveValue('-O3');
		await page.getByText('Java', { exact: true }).click();
		await expect(compilerOptions).toHaveValue('-Xss64m');

		// All of them are saved with the file, not just the options of the selected language
		await page.getByRole('button', { name: 'Create File' }).click();
		await page.waitForURL(FILE_URL);
		const settings = await readDatabase<{ compilerOptions: Record<string, string> }>(
			`files/${getFileKey(page)}/settings`
		);
		expect(settings?.compilerOptions).toEqual({ cpp: '-O3', java: '-Xss64m', py: '' });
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

	test('remembers the language and permissions of the last file', async ({ page }) => {
		await createFile(page, { language: 'Java', permission: 'Private' });
		await waitForIDE(page);

		await page.goto('/new');
		await waitForNewFileForm(page);
		await expect(page.getByRole('radio', { name: 'Private' })).toBeChecked();
		await expect(page.getByRole('radio', { name: 'Java' })).toBeChecked();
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
