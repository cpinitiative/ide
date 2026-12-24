import type * as monaco from 'monaco-editor';
import { useWorkerFactory } from 'monaco-editor-wrapper/workerFactory';
import type { WrapperConfig } from 'monaco-editor-wrapper';

import getKeybindingsServiceOverride from '@codingame/monaco-vscode-keybindings-service-override';
import getStatusBarServiceOverride from '@codingame/monaco-vscode-view-status-bar-service-override';
import getStorageServiceOverride from '@codingame/monaco-vscode-storage-service-override';
import type { Language } from '$lib/types';

export const getMonacoWrapperConfig = (
	language: Language,
	theme: 'light' | 'dark' | 'huacat-pink',
	editorOptions?: monaco.editor.IStandaloneEditorConstructionOptions
): WrapperConfig => {
	return {
		$type: 'extended',
		vscodeApiConfig: {
			viewsConfig: {
				viewServiceType: 'ViewsService'
			},
			serviceOverrides: {
				...getKeybindingsServiceOverride(),
				...getStatusBarServiceOverride(),
				...getStorageServiceOverride()
			},
			userConfiguration: {
				json: JSON.stringify({
					'workbench.colorTheme':
						theme === 'dark'
							? 'Default Dark Modern'
							: theme === 'huacat-pink'
								? 'Huacat Pink Theme'
								: 'Default Light Modern',
					'editor.guides.bracketPairsHorizontal': 'active',
					'editor.lightbulb.enabled': 'On',
					'editor.wordBasedSuggestions': 'off',
					'editor.experimental.asyncTokenization': true,
					'editor.minimap.enabled': false,
					// VSCodeVim's own undo would take back the edits of collaborators too. See undo.ts.
					// Escape makes it forget the count, or the next `.` would use it.
					'vim.normalModeKeyBindingsNonRecursive': [
						{ before: ['u'], commands: ['undo', 'extension.vim_escape'], silent: true },
						{ before: ['U'], commands: ['undo', 'extension.vim_escape'], silent: true },
						{ before: ['<C-r>'], commands: ['redo', 'extension.vim_escape'], silent: true }
					]
				})
			}
		},
		editorAppConfig: {
			monacoWorkerFactory: (logger) => {
				useWorkerFactory({
					workerOverrides: {
						ignoreMapping: true,
						workerLoaders: {
							TextEditorWorker: () =>
								new Worker(
									new URL('monaco-editor/esm/vs/editor/editor.worker.js', import.meta.url),
									{ type: 'module' }
								),
							TextMateWorker: () =>
								new Worker(
									new URL(
										'@codingame/monaco-vscode-textmate-service-override/worker',
										import.meta.url
									),
									{ type: 'module' }
								)
						}
					},
					logger
				});
			},
			editorOptions,
			codeResources: {
				modified: {
					uri: `/workspace/main.${language}`,
					text: ''
				}
			}
		}
	};
};

export const baseEditorOptions = {
	glyphMargin: false,
	automaticLayout: true,
	detectIndentation: false
};
