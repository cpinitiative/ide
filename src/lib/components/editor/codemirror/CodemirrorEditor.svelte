<script lang="ts">
	import { basicSetup } from 'codemirror';
	import { EditorView, keymap } from '@codemirror/view';
	import { python } from '@codemirror/lang-python';
	import { cpp } from '@codemirror/lang-cpp';
	import { java } from '@codemirror/lang-java';
	import { vscodeDark } from '@uiw/codemirror-theme-vscode';
	import { githubLight } from '@uiw/codemirror-theme-github';
	import { huacatPink } from './huacat-theme';
	import type { EditorProps } from '../RealtimeEditor.svelte';
	import { vim } from '@replit/codemirror-vim';
	import { yCollab } from 'y-codemirror.next';
	import { EditorState, Transaction, type Extension } from '@codemirror/state';
	import { indentUnit } from '@codemirror/language';
	import { indentWithTab } from '@codemirror/commands';

	let editorElement: HTMLElement;

	let {
		language,
		readOnly = false,
		editorMode,
		tabSize = 4,
		theme = 'dark',
		value, // note: yjsInfo overrides this

		yjsInfo
	}: EditorProps & { value?: string } = $props();

	let editorView: EditorView | undefined = $state(undefined);

	$effect(() => {
		let extensions = [basicSetup, keymap.of([indentWithTab])];
		if (editorMode === 'vim') {
			extensions.push(vim());
		}

		switch (language) {
			case 'py':
				extensions.push(python());
				break;
			case 'cpp':
				extensions.push(cpp());
				break;
			case 'java':
				extensions.push(java());
				break;
		}

		switch (theme) {
			case 'dark':
				extensions.push(vscodeDark);
				break;
			case 'light':
				extensions.push(githubLight);
				break;
			case 'huacat-pink':
				extensions.push(huacatPink);
				break;
			default:
				throw new Error('Unsupported theme');
		}

		let yCollabPlugins: Extension[] = [];
    // TODO: this causes an unnecessary initial rerender, since yjsInfo
    // goes from undefined -> defined
		if (yjsInfo) {
			const { text, awareness } = yjsInfo;
			yCollabPlugins = yCollab(text, awareness, { undoManager: false }) as Extension[];
			// Undo is CodeMirror's own, from basicSetup. It keeps its hands off changes marked like this,
			// and those that Yjs has already are the ones of collaborators.
			yCollabPlugins.push(
				EditorState.transactionExtender.of(({ startState, newDoc }) =>
					startState.doc.toString() !== text.toString() && newDoc.toString() === text.toString()
						? { annotations: Transaction.addToHistory.of(false) }
						: null
				)
			);
		}
		extensions.push(...yCollabPlugins);

		extensions.push(indentUnit.of(' '.repeat(tabSize)));

		// TODO: this causes an unnecessary initial rerender, since readOnly
		// goes from true -> false
		if (readOnly) {
			extensions.push(EditorState.readOnly.of(true));
		}

		const view = new EditorView({
			doc: yjsInfo?.text.toString() ?? value ?? '',
			extensions,
			parent: editorElement
		});
		editorView = view;

		return () => {
			// some of the codemirror yjs plugins need to be destroyed
			// so that it stops listening to yjs updates; otherwise
			// we may end up with a bug where the codemirror editor
			// has a bunch of duplicated text.
			yCollabPlugins.forEach((plugin) => {
				if ((plugin as any).destroy) (plugin as any).destroy();
			});
			// Not editorView, which has an older value here if it changed together with the props.
			view.destroy();
		};
	});

	export const getValue = () => {
		return editorView?.state.doc.toString();
	};
</script>

<div
	bind:this={editorElement}
	class="cm-editor-container h-full min-h-0 w-full"
	style="font-size: 13px"
></div>

<style>
	.cm-editor-container > :global(.cm-editor) {
		height: 100%;
	}
</style>
