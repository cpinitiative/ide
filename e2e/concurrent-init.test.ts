import { expect } from '@playwright/test';
import type { Page } from '@playwright/test';
import {
	createFile,
	mainEditor,
	switchLanguage,
	test,
	waitForIDE,
	waitForNewFileForm
} from './helpers';

const MARKER = 'The sum of these three numbers is';

/** How many times the template appears in the code editor. */
async function countTemplates(page: Page, marker: string) {
	// Monaco renders spaces as non-breaking spaces
	const code = (await mainEditor(page).locator('.view-lines').innerText()).replaceAll(
		'\u00a0',
		' '
	);
	return code.split(marker).length - 1;
}

test.describe('initializing a file', () => {
	test('happens once when several people open a new file at the same time', async ({
		page,
		context,
		baseURL
	}) => {
		// Create the file without opening it, so that nobody has connected to it yet.
		await page.goto('/new');
		await waitForNewFileForm(page);
		const userId = await page.locator('input[name="firebaseUserID"]').inputValue();
		const response = await page.request.post('/new', {
			headers: { origin: baseURL! },
			form: {
				username: 'e2e',
				firebaseUserID: userId,
				defaultPermission: 'READ_WRITE',
				language: 'cpp',
				compilerOptions: '',
				filename: 'concurrent'
			}
		});
		// Called like this, SvelteKit answers with the redirect as JSON instead of following it
		const { type, location } = await response.json();
		expect(type).toBe('redirect');
		const fileUrl = new URL(location, baseURL!).toString();

		// Everyone connects at once, which has the YJS server initialize the file for the first time
		// while other connections are already waiting for it.
		const pages = await Promise.all(Array.from({ length: 4 }, () => context.newPage()));
		await Promise.all(pages.map((tab) => tab.goto(fileUrl)));
		for (const tab of pages) {
			await waitForIDE(tab);
		}

		// Give any duplicate template time to sync
		await page.waitForTimeout(2000);
		for (const tab of pages) {
			expect(await countTemplates(tab, MARKER)).toBe(1);
		}
	});

	test('happens once when several tabs switch to a new language', async ({ page, context }) => {
		await createFile(page);
		await waitForIDE(page);
		const tabs = [page, ...(await Promise.all([context.newPage(), context.newPage()]))];
		await Promise.all(tabs.slice(1).map((tab) => tab.goto(page.url())));
		for (const tab of tabs) {
			await waitForIDE(tab);
		}

		// Every tab switches to Java, so they all connect to the (uninitialized) Java file together
		await switchLanguage(page, 'Java');
		for (const tab of tabs) {
			await waitForIDE(tab);
		}

		await page.waitForTimeout(2000);
		for (const tab of tabs) {
			expect(await countTemplates(tab, 'public class Main')).toBe(1);
			expect(await countTemplates(tab, MARKER)).toBe(1);
		}
	});
});
