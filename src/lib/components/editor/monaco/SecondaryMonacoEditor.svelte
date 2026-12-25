<!-- A plain text editor for the program's input, its output and scribbles. -->
<script lang="ts">
	import { untrack } from 'svelte';
	import * as monaco from 'monaco-editor';
	import { MonacoBinding } from 'y-monaco';
	import type { EditorProps } from '../RealtimeEditor.svelte';
	import { initMonaco } from './setup';
	import { useYjsUndo } from './undo';

	let {
		readOnly = false,
		value,
		theme = 'dark',
		yjsInfo,
		onShortcut
	}: Pick<
		EditorProps,
		'language' | 'readOnly' | 'editorMode' | 'theme' | 'yjsInfo' | 'onShortcut'
	> & {
		value?: string;
	} = $props();

	let editorElement: HTMLElement;
	let editor: monaco.editor.IStandaloneCodeEditor | undefined = $state.raw();

	// Before the next effect, so that it also ends before the editor disposes its model.
	$effect(() => {
		if (!editor || !yjsInfo) return;
		const binding = new MonacoBinding(
			yjsInfo.text,
			editor.getModel()!,
			new Set([editor]),
			yjsInfo.awareness
		);
		const disposeUndo = useYjsUndo(editor, yjsInfo.text, binding);
		return () => {
			disposeUndo();
			binding.destroy();
		};
	});

	$effect(() => {
		let isDestroyed = false;
		initMonaco(untrack(() => ({ theme, tabSize: 4 }))).then(() => {
			if (isDestroyed) return;
			editor = monaco.editor.create(editorElement, {
				value: untrack(() => value) ?? '',
				language: 'plaintext',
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
		editor?.updateOptions({ readOnly });
	});

	$effect(() => {
		if (value !== undefined && editor && editor.getValue() !== value) editor.setValue(value);
	});

	const { CtrlCmd } = monaco.KeyMod;
	const { Digit1, Digit2, Digit3, Numpad1, Numpad2, Numpad3 } = monaco.KeyCode;
	const shortcuts = [
		['focus-main', 'Focus Main Editor', CtrlCmd | Digit1, CtrlCmd | Numpad1],
		['focus-input', 'Focus Input Editor', CtrlCmd | Digit2, CtrlCmd | Numpad2],
		['focus-output', 'Focus Output Editor', CtrlCmd | Digit3, CtrlCmd | Numpad3]
	] as const;
	$effect(() => {
		for (const [id, label, ...keybindings] of shortcuts) {
			editor?.addAction({ id, label, keybindings, run: () => onShortcut?.(id) });
		}
	});

	export const getValue = () => editor?.getValue();
	export const focus = () => editor?.focus();
</script>

<div
	bind:this={editorElement}
	class="dark:bg-monaco-editor-bg h-full min-h-0 w-full bg-white"
></div>
