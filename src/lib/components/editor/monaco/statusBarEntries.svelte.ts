import { Event } from '@codingame/monaco-vscode-api/vscode/vs/base/common/event';
import { SyncDescriptor } from '@codingame/monaco-vscode-api/vscode/vs/platform/instantiation/common/descriptors';
import type { IStatusbarEntry } from '@codingame/monaco-vscode-api/vscode/vs/workbench/services/statusbar/browser/statusbar';
import { IStatusbarService } from '@codingame/monaco-vscode-api/vscode/vs/workbench/services/statusbar/browser/statusbar.service';

/** What VSCodeVim and LanguageSession show with vscode.window.createStatusBarItem(). */
export const statusBarEntries: { entry: IStatusbarEntry }[] = $state([]);

/**
 * Replaces VS Code's status bar, which would need its whole layout of views. StatusBar.svelte draws
 * the entries.
 */
class StatusbarService {
	readonly _serviceBrand = undefined;
	readonly onDidChangeEntryVisibility = Event.None;
	addEntry(entry: IStatusbarEntry) {
		const item = $state({ entry });
		statusBarEntries.push(item);
		return {
			update: (entry: IStatusbarEntry) => {
				item.entry = entry;
			},
			dispose: () => {
				const index = statusBarEntries.indexOf(item);
				if (index >= 0) statusBarEntries.splice(index, 1);
			}
		};
	}
	isEntryVisible = () => true;
	updateEntryVisibility = () => {};
	focus = () => {};
	focusNextEntry = () => {};
	focusPreviousEntry = () => {};
	isEntryFocused = () => false;
	overrideStyle = () => ({ dispose: () => {} });
	overrideEntry = () => ({ dispose: () => {} });
}

export const getStatusBarServiceOverride = () => ({
	[IStatusbarService.toString()]: new SyncDescriptor(StatusbarService, [], true)
});
