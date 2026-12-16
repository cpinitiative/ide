import { expect } from '@playwright/test';
import { createFile, mainEditor, openSettings, switchLanguage, waitForIDE, test } from './helpers';

const CPP_TEMPLATE = '#include <bits/stdc++.h>';
const JAVA_TEMPLATE = 'public class Main';
const PYTHON_TEMPLATE = 'a, b, c = map(int, input().split())';

test.describe('switching languages', () => {
	test('syncs across tabs', async ({ page, context }) => {
		await createFile(page);
		await waitForIDE(page);

		const otherTab = await context.newPage();
		await otherTab.goto(page.url());
		await waitForIDE(otherTab);
		await expect(mainEditor(otherTab)).toContainText(CPP_TEMPLATE);

		await switchLanguage(page, 'Java');
		await waitForIDE(page);
		await expect(mainEditor(page)).toContainText(JAVA_TEMPLATE);

		// The other tab was not touched, but should switch to Java on its own
		await waitForIDE(otherTab);
		await expect(mainEditor(otherTab)).toContainText(JAVA_TEMPLATE);
		await openSettings(otherTab);
		await expect(otherTab.getByRole('radio', { name: 'Java' })).toBeChecked();
		await otherTab.getByRole('button', { name: 'Cancel' }).click();

		// ... and switching in the other direction works as well
		await switchLanguage(otherTab, 'Python 3.12.3');
		await waitForIDE(otherTab);
		await waitForIDE(page);
		await expect(mainEditor(page)).toContainText(PYTHON_TEMPLATE);
		await expect(mainEditor(otherTab)).toContainText(PYTHON_TEMPLATE);
	});
});
