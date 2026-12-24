<!--
The code editor on desktops: CodinGame's build of Monaco, which has VS Code's services and extension API.

- setup.ts starts VS Code's services, once per page. Theme, tab size and vim mode are global.
- One editor lives as long as this component. Changing the language only gives it another model.
- Once VSCodeVim is loaded, it can't be unloaded without reloading the page.
-->
<script lang="ts">
	import { untrack } from 'svelte';
	import * as monaco from 'monaco-editor';
	import { MonacoBinding } from 'y-monaco';
	import type { EditorProps } from '../RealtimeEditor.svelte';
	import { LanguageSession } from '$lib/lsp/LanguageSession';
	import { setEditorMode } from './extensions';
	import { initMonaco, updateSettings } from './setup';
	import StatusBar from './StatusBar.svelte';
	import { useYjsUndo } from './undo';

	let {
		language,
		readOnly = false,
		compilerOptions,
		editorMode,
		tabSize = 4,
		theme = 'dark',
		yjsInfo,
		inlayHints = 'off',
		onShortcut
	}: EditorProps = $props();

	const LANGUAGES = {
		cpp: { id: 'cpp', name: 'C++' },
		java: { id: 'java', name: 'Java' },
		py: { id: 'python', name: 'Python' }
	};

	let editorElement: HTMLElement;
	let editor: monaco.editor.IStandaloneCodeEditor | undefined = $state.raw();
	let model: monaco.editor.ITextModel | undefined = $state.raw();

	const settings = $derived({ theme, tabSize });

	$effect(() => {
		let isDestroyed = false;
		initMonaco(untrack(() => settings)).then(() => {
			if (isDestroyed) return;
			editor = monaco.editor.create(editorElement, {
				model: null,
				glyphMargin: false,
				automaticLayout: true
			});
		});
		return () => {
			isDestroyed = true;
			editor?.dispose();
			editor = undefined;
		};
	});

	$effect(() => {
		updateSettings(settings);
	});

	$effect(() => {
		// If undefined, the editor mode is still being loaded from Firebase.
		if (editor && editorMode) setEditorMode(editorMode);
	});

	// Code intelligence. The user can start typing before the language server is up. This is before the
	// next effect, so that it also ends before its model.
	$effect(() => {
		if (!editor || !language || language === 'plaintext') return;
		const session = new LanguageSession(editor, language, compilerOptions ?? '');
		return () => session.dispose();
	});

	$effect(() => {
		if (!editor || !yjsInfo) return;
		// Each language has its own document, which changes after the language.
		const newLanguage = untrack(() => language);
		if (!newLanguage || newLanguage === 'plaintext') {
			throw new Error('The main editor needs a programming language');
		}
		// A new model for every document, so that VSCodeVim can't undo changes of another one.
		const newModel = monaco.editor.createModel(
			yjsInfo.text.toString(),
			LANGUAGES[newLanguage].id,
			monaco.Uri.file(`/workspace/main.${newLanguage}`)
		);
		editor.setModel(newModel);
		const binding = new MonacoBinding(yjsInfo.text, newModel, new Set([editor]), yjsInfo.awareness);
		const disposeUndo = useYjsUndo(editor, yjsInfo.text, binding);
		model = newModel;
		return () => {
			model = undefined;
			disposeUndo();
			binding.destroy();
			newModel.dispose();
		};
	});

	$effect(() => {
		editor?.updateOptions({ readOnly, inlayHints: { enabled: inlayHints } });
	});

	const { CtrlCmd, Alt } = monaco.KeyMod;
	const { Enter, KeyS, KeyC, KeyN, Digit1, Digit2, Digit3, Numpad1, Numpad2, Numpad3 } =
		monaco.KeyCode;
	const shortcuts = [
		['run-code', 'Run Code', CtrlCmd | Alt | Enter],
		['download-file', 'Download File', CtrlCmd | KeyS],
		['clone-file', 'Clone File', CtrlCmd | Alt | KeyC],
		['new-file', 'New File', CtrlCmd | Alt | KeyN],
		['focus-main', 'Focus Main Editor', CtrlCmd | Digit1, CtrlCmd | Numpad1],
		['focus-input', 'Focus Input Editor', CtrlCmd | Digit2, CtrlCmd | Numpad2],
		['focus-output', 'Focus Output Editor', CtrlCmd | Digit3, CtrlCmd | Numpad3]
	] as const;
	$effect(() => {
		for (const [id, label, ...keybindings] of shortcuts) {
			editor?.addAction({ id, label, keybindings, run: () => onShortcut?.(id) });
		}
	});

	// Every 10 seconds, save the editor's value to localStorage.
	// Temporary measure to protect against accidental loss of data.
	$effect(() => {
		if (!editor) return;

		const interval = setInterval(() => {
			const value = editor?.getValue();
			if (!value) return;

			// Only save files < 15kb in size
			if (value.length < 15000) {
				let data = localStorage.getItem('editorHistory') ?? '[]';
				let parsedData = JSON.parse(data);
				if (parsedData.length > 0 && parsedData[parsedData.length - 1] === value) {
					// Don't save duplicate values
					return;
				}
				parsedData.push(value);

				if (data.length > 4 * 1024 * 1024) {
					// save at most 4MB of data
					// Remove oldest 1/3 of entries to stay under storage limit
					parsedData = parsedData.slice(Math.floor(parsedData.length / 3));
				}

				localStorage.setItem('editorHistory', JSON.stringify(parsedData));
			}
		}, 10000);

		return () => clearInterval(interval);
	});

	export const getValue = () => editor?.getValue();
	export const focus = () => editor?.focus();
</script>

<div class="dark:bg-monaco-editor-bg flex h-full min-h-0 flex-col bg-white">
	<div bind:this={editorElement} class="min-h-0 w-full flex-1"></div>
	<StatusBar
		{editor}
		{model}
		languageName={language && language !== 'plaintext' ? LANGUAGES[language].name : ''}
	/>
</div>
