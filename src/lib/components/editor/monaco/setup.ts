import { initialize, LogLevel } from '@codingame/monaco-vscode-api';
import { SyncDescriptor } from '@codingame/monaco-vscode-api/vscode/vs/platform/instantiation/common/descriptors';
import { ConsoleLogger } from '@codingame/monaco-vscode-api/vscode/vs/platform/log/common/log';
import { ILogService } from '@codingame/monaco-vscode-api/vscode/vs/platform/log/common/log.service';
import { LogService } from '@codingame/monaco-vscode-api/vscode/vs/platform/log/common/logService';
import { ColorScheme } from '@codingame/monaco-vscode-api/vscode/vs/platform/theme/common/theme';
import getBulkEditServiceOverride from '@codingame/monaco-vscode-bulk-edit-service-override/common';
import getConfigurationServiceOverride, {
	initUserConfiguration,
	updateUserConfiguration
} from '@codingame/monaco-vscode-configuration-service-override';
import getKeybindingsServiceOverride from '@codingame/monaco-vscode-keybindings-service-override';
import getLanguagesServiceOverride from '@codingame/monaco-vscode-languages-service-override';
import getStorageServiceOverride from '@codingame/monaco-vscode-storage-service-override';
import getTextmateServiceOverride from '@codingame/monaco-vscode-textmate-service-override';
import getThemeServiceOverride from '@codingame/monaco-vscode-theme-service-override';
import '@codingame/monaco-vscode-cpp-default-extension';
import '@codingame/monaco-vscode-java-default-extension';
import '@codingame/monaco-vscode-python-default-extension';
import '@codingame/monaco-vscode-theme-defaults-default-extension';
import 'vscode/localExtensionHost';
import editorWorkerUrl from 'monaco-editor/esm/vs/editor/editor.worker.js?worker&url';
import { registerHuacatPink } from './extensions';
import { getStatusBarServiceOverride } from './statusBarEntries.svelte';

const THEMES = {
	dark: { name: 'Dark Modern', type: ColorScheme.DARK, statusBar: '#181818' },
	light: { name: 'Light Modern', type: ColorScheme.LIGHT, statusBar: '#f8f8f8' },
	'huacat-pink': { name: 'Huacat Pink Theme', type: ColorScheme.LIGHT, statusBar: '#f5eaf5' }
};

/** Settings that apply to all editors on the page. */
export type GlobalSettings = {
	theme: keyof typeof THEMES;
	tabSize: number;
};

const toConfiguration = ({ theme, tabSize }: GlobalSettings) =>
	JSON.stringify({
		'workbench.colorTheme': THEMES[theme].name,
		'editor.tabSize': tabSize,
		'editor.detectIndentation': false,
		'editor.guides.bracketPairsHorizontal': 'active',
		'editor.lightbulb.enabled': 'on',
		'editor.wordBasedSuggestions': 'off',
		// Highlighting in a worker needs 80 MB more and sometimes leaves the code without colors.
		'editor.experimental.asyncTokenization': false,
		'editor.minimap.enabled': false,
		// y-monaco counts characters, so lines must end the same way for everyone.
		'files.eol': '\n',
		// All documents have the same path, so one could get the undo history of another.
		'files.restoreUndoStack': false,
		// VSCodeVim's own undo would take back the edits of collaborators too. See undo.ts.
		// Escape makes it forget the count, or the next `.` would use it.
		'vim.normalModeKeyBindingsNonRecursive': [
			{ before: ['u'], commands: ['undo', 'extension.vim_escape'], silent: true },
			{ before: ['U'], commands: ['undo', 'extension.vim_escape'], silent: true },
			{ before: ['<C-r>'], commands: ['redo', 'extension.vim_escape'], silent: true }
		]
	});

self.MonacoEnvironment = {
	getWorkerUrl: () => new URL(editorWorkerUrl, location.href).href,
	getWorkerOptions: () => ({ type: 'module' })
};

registerHuacatPink();

class Logger extends ConsoleLogger {
	override error(message: string | Error, ...args: unknown[]) {
		// Version 41 logs this on every start: a part of VS Code that we don't use misses a service.
		if (String(message).includes('workbench.contrib.folderLocationWorkingSets')) return;
		super.error(message, ...args);
	}
}

let initialized: Promise<void> | undefined;

/** Starts VS Code's services, which is only possible once per page. The first caller's settings win. */
export const initMonaco = (settings: GlobalSettings) =>
	(initialized ??= (async () => {
		await initUserConfiguration(toConfiguration(settings));
		await initialize(
			{
				// Otherwise text that is dragged into an editor gets a "$0" at its end
				...getBulkEditServiceOverride(),
				...getConfigurationServiceOverride(),
				...getKeybindingsServiceOverride(),
				...getLanguagesServiceOverride(),
				...getStatusBarServiceOverride(),
				// VSCodeVim saves its command and search history
				...getStorageServiceOverride(),
				...getTextmateServiceOverride(),
				...getThemeServiceOverride(),
				[ILogService.toString()]: new SyncDescriptor(
					LogService,
					[new Logger(LogLevel.Warning)],
					true
				)
			},
			undefined,
			// Until the theme is loaded. Otherwise a dark editor is white at first and the status bar blue.
			{
				initialColorTheme: {
					themeType: THEMES[settings.theme].type,
					colors: { 'statusBar.background': THEMES[settings.theme].statusBar }
				}
			}
		);
	})());

export const updateSettings = async (settings: GlobalSettings) => {
	await initMonaco(settings);
	await updateUserConfiguration(toConfiguration(settings));
};
