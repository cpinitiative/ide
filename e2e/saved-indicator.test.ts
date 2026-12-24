import { expect } from '@playwright/test';
import { createFile, mainEditor, setCode, test, waitForIDE } from './helpers';

test.describe('saved indicator', () => {
	test('shows Saving... while an edit is saved and Saved once it is', async ({ page }) => {
		await createFile(page);
		await waitForIDE(page);
		await expect(page.getByText('Saved').first()).toBeVisible();
		await expect(page.getByText('Saving...')).toHaveCount(0);

		await setCode(page, '// saved by the e2e test');
		await expect(mainEditor(page)).toContainText('// saved by the e2e test');
		// The server saves the document shortly after the last edit
		await expect(page.getByText('Saving...')).toBeVisible();
		await expect(page.getByText('Saving...')).toHaveCount(0, { timeout: 20_000 });
		await expect(page.getByText('Saved').first()).toBeVisible();

		// What was saved is there after a reload
		await page.reload();
		await waitForIDE(page);
		await expect(mainEditor(page)).toContainText('// saved by the e2e test');
	});

	test('shows Connecting... while the YJS server is unreachable', async ({ page }) => {
		await page.routeWebSocket(/\/-[A-Za-z0-9_-]{19}\./, (ws) => ws.close());
		await createFile(page);
		await expect(page.getByText('Connecting...').first()).toBeVisible();
		await expect(page.getByText('Saved')).toHaveCount(0);

		// Still the same after a few failed attempts to reconnect. The next one is after 3 seconds, and
		// Playwright fails the test if a routed connection opens while the page closes.
		await page.waitForTimeout(2000);
		await expect(page.getByText('Connecting...').first()).toBeVisible();
		await expect(page.getByText('Saved')).toHaveCount(0);
	});
});
