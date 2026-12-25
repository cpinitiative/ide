<script lang="ts">
	import type * as monaco from 'monaco-editor';
	import { statusBarEntries } from './statusBarEntries.svelte';

	let {
		editor,
		model,
		languageName
	}: {
		editor?: monaco.editor.ICodeEditor;
		model?: monaco.editor.ITextModel;
		languageName: string;
	} = $props();

	let cursor = $state('');
	$effect(() => {
		if (!editor || !model) return;
		const update = () => {
			const selections = editor.getSelections();
			if (!selections) return;
			const selected = selections.reduce(
				(sum, range) => sum + model.getValueLengthInRange(range),
				0
			);
			if (selections.length > 1) {
				cursor = `${selections.length} selections${selected ? ` (${selected} characters selected)` : ''}`;
			} else {
				const position = selections[0].getPosition();
				// Counts a tab as several columns
				const column = editor.getVisibleColumnFromPosition(position);
				cursor = `Ln ${position.lineNumber}, Col ${column}${selected ? ` (${selected} selected)` : ''}`;
			}
		};
		update();
		const listener = editor.onDidChangeCursorSelection(update);
		return () => listener.dispose();
	});

	let indentation = $state('');
	$effect(() => {
		if (!model) return;
		const update = () => {
			const { insertSpaces, tabSize } = model.getOptions();
			indentation = `${insertSpaces ? 'Spaces' : 'Tab Size'}: ${tabSize}`;
		};
		update();
		const listener = model.onDidChangeOptions(update);
		return () => listener.dispose();
	});

	/** Splits "$(loading~spin) Text" into its icons and texts. */
	const parse = (label: string) =>
		label.split(/(\$\([a-z0-9-]+(?:~[a-z]+)?\))/).map((text) => {
			const [, icon, modifier] = /^\$\(([a-z0-9-]+)(?:~([a-z]+))?\)$/.exec(text) ?? [];
			return { text, icon, modifier };
		});
</script>

<!-- Like in VS Code, screen readers don't read every change aloud. -->
<div class="monaco-status-bar" role="status" aria-live="off">
	{#each statusBarEntries.filter((item) => item.entry.text) as item (item)}
		<span class="statusbar-item {item.entry.kind}">
			{#each parse(item.entry.text) as { text, icon, modifier }, i (i)}
				{#if icon}
					<span class="codicon codicon-{icon} {modifier ? `codicon-modifier-${modifier}` : ''}"
					></span>
				{:else}
					{text}
				{/if}
			{/each}
		</span>
	{/each}
	<span class="statusbar-item ml-auto">{cursor}</span>
	<span class="statusbar-item">{indentation}</span>
	<span class="statusbar-item">{languageName}</span>
</div>

<!-- Like VS Code's status bar. The theme defines the variables. -->
<style>
	.monaco-status-bar {
		display: flex;
		gap: 4px;
		align-items: center;
		flex-shrink: 0;
		height: 22px;
		padding: 0 5px;
		overflow: hidden;
		white-space: nowrap;
		font-size: 12px;
		font-family:
			-apple-system,
			BlinkMacSystemFont,
			Segoe WPC,
			Segoe UI,
			system-ui,
			Ubuntu,
			Droid Sans,
			sans-serif;
		color: var(--vscode-statusBar-foreground);
		background-color: var(--vscode-statusBar-background);
		border-top: 1px solid var(--vscode-statusBar-border, transparent);
	}
	.statusbar-item {
		padding: 0 5px;
		line-height: 22px;
	}
	/* An extension can mark its entry as an error or a warning. */
	.error {
		color: var(--vscode-statusBarItem-errorForeground);
		background-color: var(--vscode-statusBarItem-errorBackground);
	}
	.warning {
		color: var(--vscode-statusBarItem-warningForeground);
		background-color: var(--vscode-statusBarItem-warningBackground);
	}
	.codicon {
		font-size: 14px;
		vertical-align: text-bottom;
	}
</style>
