<script lang="ts" module>
	import * as monaco from 'monaco-editor';
</script>

<script lang="ts">
	import { untrack } from 'svelte';
	import type { YjsInfo } from '../RealtimeEditor.svelte';

	import { MonacoBinding } from 'y-monaco';

	import '@codingame/monaco-vscode-cpp-default-extension';
	import '@codingame/monaco-vscode-python-default-extension';
	import '@codingame/monaco-vscode-java-default-extension';

	import { baseEditorOptions } from './utils';
	import { useYjsUndo } from './undo';
	import type { Language } from '$lib/types';
	import { mainMonacoState } from './MainMonacoEditor.svelte';

	let editorElement: HTMLElement;

	let {
		language = 'plaintext',
		readOnly = false,
		value,
		yjsInfo,
		onShortcut,
	}: {
		language?: Language | 'plaintext';
		readOnly?: boolean;
		value?: string;
		yjsInfo?: YjsInfo;
		// Ignored: Only the main editor can configure the global editor mode
		editorMode?: 'normal' | 'vim';
		onShortcut?: (name: string) => void;
	} = $props();

	let editor: monaco.editor.IStandaloneCodeEditor | null = $state.raw(null);

	$effect(() => {
		if (!mainMonacoState.isMonacoInitialized) {
			// Main editor must be initialized before secondary editors
			return;
		}

		editor = monaco.editor.create(
			// the editor element changes when the main editor is initialized
			// we want to ignore this change
			untrack(() => editorElement),
			{
				...baseEditorOptions,
				language
			}
		);

		let yjsMonacoBinding: MonacoBinding | null = null;
		let disposeYjsUndo: (() => void) | null = null;
		if (yjsInfo) {
			// we set editor above, so we need to untrack it here.
			// no other effect other than this one should mutate editor.
			let tmpEditor = untrack(() => editor!);
			yjsMonacoBinding = new MonacoBinding(
				yjsInfo.text,
				tmpEditor.getModel()!,
				new Set([tmpEditor]),
				yjsInfo.awareness
			);
			disposeYjsUndo = useYjsUndo(tmpEditor, yjsInfo.text, yjsMonacoBinding);
		}

		return () => {
			if (!editor) {
				throw new Error('Editor should be initialized before disposing');
			}

			disposeYjsUndo?.();
			yjsMonacoBinding?.destroy();
			editor.dispose();
			editor = null;
		};
	});

	$effect(() => {
		if (!editor) return;

		editor.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.Digit1, () => onShortcut?.('focus-main'));
		editor.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.Digit2, () => onShortcut?.('focus-input'));
		editor.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.Digit3, () => onShortcut?.('focus-output'));

		editor.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.Numpad1, () => onShortcut?.('focus-main'));
		editor.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.Numpad2, () => onShortcut?.('focus-input'));
		editor.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.Numpad3, () => onShortcut?.('focus-output'));
	});

	$effect(() => {
		if (!editor) return;
		editor.updateOptions({
			readOnly
		});
	});

	$effect(() => {
		if (!editor || value === undefined) return;
		editor.setValue(value);
	});

	export const getValue = () => {
		return editor?.getValue();
	};

	export function focus() {
		editor?.focus();
	}
</script>

<div bind:this={editorElement} class="h-full min-h-0 w-full bg-white dark:bg-monaco-editor-bg"></div>
