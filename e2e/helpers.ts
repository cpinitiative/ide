import { expect, test as base, type Locator, type Page } from '@playwright/test';

/**
 * Like Playwright's `test`, but replaces the language server (LSP) that the editor connects to
 * with a stub. The editor opens a websocket to a hosted language server, which would make the
 * tests depend on (and send code to) a service we don't control.
 */
export const test = base.extend({
	context: async ({ context }, use) => {
		await context.routeWebSocket(/lsp-server.*\.modal\.run/, (ws) => {
			ws.onMessage((message) => {
				const request = JSON.parse(message.toString());
				// Requests have an id and need a response (for example, shutdown when switching
				// languages). Notifications don't.
				if (request.id !== undefined && request.method) {
					const result = request.method === 'initialize' ? { capabilities: {} } : null;
					ws.send(JSON.stringify({ jsonrpc: '2.0', id: request.id, result }));
				}
			});
		});
		await use(context);
	}
});

export type LanguageLabel = 'C++' | 'Java' | 'Python 3.12.3';
export type PermissionLabel = 'Public Read & Write' | 'Public View Only' | 'Private';

const DATABASE_URL = 'http://127.0.0.1:9000';
const DATABASE_NAMESPACE = 'cp-ide-2-default-rtdb';

/**
 * Reads a value from the Firebase Realtime Database emulator. The "owner" token bypasses the
 * security rules, so this sees everything, just like the server does.
 */
export async function readDatabase<T = unknown>(path: string): Promise<T | null> {
	const response = await fetch(`${DATABASE_URL}/${path}.json?ns=${DATABASE_NAMESPACE}`, {
		headers: { Authorization: 'Bearer owner' }
	});
	expect(response.ok).toBe(true);
	return (await response.json()) as T | null;
}

/** Matches the URL of a file, ie. /{19 characters}. */
export const FILE_URL = /\/[A-Za-z0-9_-]{19}$/;

/** The Firebase key of the file that's open in the page. The URL omits the leading dash. */
export function getFileKey(page: Page): string {
	return `-${new URL(page.url()).pathname.slice(1)}`;
}

/**
 * Creates a file through the /new page and waits until the file has been opened.
 *
 * Returns the Firebase key of the new file.
 */
export async function createFile(
	page: Page,
	options: { name?: string; language?: LanguageLabel; permission?: PermissionLabel } = {}
): Promise<string> {
	await page.goto('/new');
	await waitForNewFileForm(page);
	if (options.name !== undefined) {
		await page.getByLabel('File Name').fill(options.name);
	}
	if (options.language) {
		await page.getByText(options.language, { exact: true }).click();
	}
	if (options.permission) {
		await page.getByRole('radio', { name: options.permission }).click();
	}
	await page.getByRole('button', { name: 'Create File' }).click();
	await page.waitForURL(FILE_URL);
	return getFileKey(page);
}

/**
 * The form needs the signed in user's id, which is filled in once anonymous sign in has finished.
 * Submitting before that point fails.
 */
export async function waitForNewFileForm(page: Page) {
	await expect(page.getByRole('heading', { name: 'Create New File' })).toBeVisible();
	await expect(page.locator('input[name="firebaseUserID"]')).not.toHaveValue('');
}

/**
 * Waits until the editors have loaded and connected to the YJS server, and the code has been
 * received. The editor accepts input before that, but edits made in the meantime are lost.
 */
export async function waitForIDE(page: Page) {
	await expect(page.getByRole('button', { name: 'Run Code' })).toBeVisible();
	await expect(mainEditor(page)).toBeVisible();
	await expect(page.getByText('Connecting...')).toHaveCount(0);
	await expect(page.getByText('Saved').first()).toBeVisible();
	await expect(mainEditor(page).locator('.view-line').first()).toHaveText(/\S/);
}

/** The code editor. Monaco names its model after the file, e.g. file:///workspace/main.cpp. */
export function mainEditor(page: Page): Locator {
	return page.locator('.monaco-editor[data-uri^="file:///workspace/main."]');
}

/** Opens the settings dialog from the File menu. */
export async function openSettings(page: Page) {
	await page.getByRole('button', { name: 'File' }).click();
	await page.getByRole('menuitem', { name: 'Settings' }).click();
	await expect(page.getByRole('heading', { name: 'Settings' })).toBeVisible();
}

/** Changes the language of the open file through the settings dialog. */
export async function switchLanguage(page: Page, language: LanguageLabel) {
	await openSettings(page);
	await page.getByRole('radio', { name: language }).click();
	await page.getByRole('button', { name: 'Save' }).click();
	await expect(page.getByRole('heading', { name: 'Settings' })).toBeHidden();
}

/** Replaces the contents of the code editor with `text`. */
export async function setCode(page: Page, text: string) {
	await mainEditor(page).locator('.view-lines').click();
	await page.keyboard.press('ControlOrMeta+a');
	await page.keyboard.type(text);
}
