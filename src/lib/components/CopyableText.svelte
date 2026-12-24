<script module lang="ts">
	// Stops the last copy when another one starts. Otherwise it could replace the newer text later.
	let lastCopy = new AbortController();
</script>

<script lang="ts">
	import type { Snippet } from 'svelte';
	import { isCut, type Excerpt } from '$lib/judge/usaco';

	const {
		title,
		value,
		loadFull,
		isTextShown = true,
		children
	}: {
		title: string;
		value: Excerpt;
		/** Loads the whole text, which is copied instead of an excerpt. */
		loadFull?: (signal: AbortSignal) => Promise<Excerpt>;
		isTextShown?: boolean;
		/** More buttons */
		children?: Snippet;
	} = $props();

	let copyStatus: '' | 'Copying...' | 'Copied!' = $state('');
	let timer: ReturnType<typeof setTimeout>;

	function copy() {
		lastCopy.abort();
		lastCopy = new AbortController();
		const { signal } = lastCopy;
		clearTimeout(timer);
		copyStatus = 'Copying...';
		// In Safari, VS Code writes to the clipboard after every click, which cancels earlier writes.
		setTimeout(async () => {
			try {
				const full = isCut(value) && loadFull ? loadFull(signal) : Promise.resolve(value);
				const blob = full.then(({ text }) => new Blob([text], { type: 'text/plain' }));
				// Browsers allow this only right after the click, so it can't wait for the whole text.
				const copied = navigator.clipboard.write([new ClipboardItem({ 'text/plain': blob })]);
				await Promise.all([full, copied]); // If loading fails, its error comes first and says more.
				copyStatus = 'Copied!';
				timer = setTimeout(() => (copyStatus = ''), 3000);
			} catch (e) {
				copyStatus = '';
				if (!signal.aborted) alert(`Couldn't copy: ${e}`);
			}
		});
	}

	const formatSize = (length: number) =>
		length < 1e6 ? `${Math.ceil(length / 1e3)} KB` : `${(length / 1e6).toFixed(1)} MB`;
</script>

<section class="min-w-0">
	<div class="flex flex-wrap content-start items-baseline gap-x-3 pb-1">
		<h2 class="font-bold @max-lg:w-full">{title}</h2>
		{@render children?.()}
		<button
			type="button"
			class="text-[var(--color-link)] hover:underline"
			disabled={copyStatus === 'Copying...'}
			onclick={copy}
		>
			{copyStatus || (isCut(value) && loadFull ? 'Copy all' : 'Copy')}
		</button>
	</div>
	{#if isTextShown}
		<pre
			class="max-h-[30vh] overflow-auto border border-[var(--color-bg-border-primary)] p-2">{value.text ||
				'(empty)'}</pre>
	{/if}
	{#if isCut(value)}
		<p class="pt-1 text-[var(--color-text-secondary)]">
			First {formatSize(value.text.length)}{value.length ? ` of ${formatSize(value.length)}` : ''}
		</p>
	{/if}
</section>
