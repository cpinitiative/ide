<script lang="ts">
	import { diff, split, type Row } from '$lib/diff';
	import { isCut, type Excerpt, type JudgeTest } from '$lib/judge/usaco';

	const {
		expected,
		actual,
		comparedBy
	}: {
		expected: Excerpt;
		actual: Excerpt;
		comparedBy: JudgeTest['compared_by'];
	} = $props();

	const rows = $derived(diff(expected, actual, comparedBy));

	/** Equal lines are only shown next to a difference. */
	const isShown = (index: number) =>
		rows.slice(Math.max(0, index - 3), index + 4).some((row) => !row.isSame);

	// In a very long line, the first difference can be far down.
	const showFirstMark = (grid: HTMLElement) =>
		grid.querySelector('mark')?.scrollIntoView({ block: 'nearest' });
</script>

{#if rows.every((row) => row.isSame)}
	<p>No differences{isCut(expected) || isCut(actual) ? ' in the first 10 KB' : ''}</p>
{:else}
	<div class="grid grid-cols-[auto_minmax(0,1fr)_auto_minmax(0,1fr)] font-mono" use:showFirstMark>
		{#each rows as row, index}
			{#if isShown(index)}
				{@render side(row, 'left', 'bg-green-500/20', 'bg-green-500/40')}
				{@render side(row, 'right', 'bg-red-500/20', 'bg-red-500/40')}
			{:else if index === 0 || isShown(index - 1)}
				<div class="col-span-4 text-center text-[var(--color-text-secondary)]">⋯</div>
			{/if}
		{/each}
	</div>
{/if}

{#snippet side(row: Row, side: 'left' | 'right', color: string, markColor: string)}
	{@const line = row[side]}
	{@const other = row[side === 'left' ? 'right' : 'left']}
	<div class="px-2 text-right text-[var(--color-text-secondary)] select-none">{line?.number}</div>
	<div class={['break-words whitespace-pre-wrap', !row.isSame && line && color]}>
		{#if row.isSame}
			{line?.text}
		{:else if line}
			{@const [before, changed, after] = split(line.text, other?.text ?? '')}
			{before}{#if changed}<mark class="{markColor} scroll-my-28 text-inherit">{changed}</mark
				>{/if}{after}
		{/if}
	</div>
{/snippet}
