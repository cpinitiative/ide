import { expect } from '@playwright/test';
import { createFile, mainEditor, setCode, switchLanguage, waitForIDE, test } from './helpers';

const JAVA_TEMPLATE = 'public class Main';

test.describe('switching languages', () => {
	test('keeps the code of every language', async ({ page }) => {
		await createFile(page);
		await waitForIDE(page);
		await setCode(page, '// my c++ code');
		await expect(mainEditor(page)).toContainText('// my c++ code');

		await switchLanguage(page, 'Java');
		await waitForIDE(page);
		// A language the file hasn't used before starts out with its template
		await expect(mainEditor(page)).toContainText(JAVA_TEMPLATE);
		await expect(mainEditor(page)).not.toContainText('// my c++ code');
		await setCode(page, '// my java code');
		await expect(mainEditor(page)).toContainText('// my java code');

		await switchLanguage(page, 'C++');
		await waitForIDE(page);
		await expect(mainEditor(page)).toContainText('// my c++ code');
		await expect(mainEditor(page)).not.toContainText('// my java code');

		await switchLanguage(page, 'Java');
		await waitForIDE(page);
		await expect(mainEditor(page)).toContainText('// my java code');

		// The saved language and code also survive a reload
		await page.reload();
		await waitForIDE(page);
		await expect(mainEditor(page)).toContainText('// my java code');
	});
});
