<script lang="ts">
	import CopyableText from '$lib/components/CopyableText.svelte';
	import OutputDiff from '$lib/components/OutputDiff.svelte';
	import { fromOutput, loadTest } from '$lib/judge/usaco';
	import type { JudgeTestCaseResponse, ProblemData } from '$lib/types';

	const {
		problemId,
		number,
		result
	}: {
		problemId: ProblemData['id'];
		number: number;
		/** Missing if the program hasn't run on this test. */
		result?: JudgeTestCaseResponse | null;
	} = $props();

	let attempt = $state(0);
	const test = $derived.by(() => {
		void attempt; // "Try again" changes this to load the test again.
		return loadTest(problemId, number);
	});

	const loadFull = async (part: 'input' | 'answer', signal: AbortSignal) =>
		(await loadTest(problemId, number, true, signal))[part];

	// If something breaks in the judge, the result has only a message.
	const output = $derived(
		result?.verdict ? fromOutput(result.file_output || result.stdout) : undefined
	);
	let isDiffShown = $state(false);
</script>

<div class="h-full space-y-4 overflow-y-auto p-4 text-sm dark:scheme-dark">
	<p>
		{#if result}
			<span class="font-bold capitalize">{result.verdict?.replaceAll('_', ' ')}</span>
			<span class="break-words whitespace-pre-wrap text-red-500">{result.message}</span>
		{:else}
			Your program hasn't run on this test yet.
		{/if}
	</p>
	{#if result?.stderr}
		{#key number}
			<CopyableText title="stderr" value={fromOutput(result.stderr)} />
		{/key}
	{/if}

	{#await test}
		<p>Loading...</p>
	{:then { input, answer, compared_by }}
		<CopyableText title="Input" value={input} loadFull={(signal) => loadFull('input', signal)} />
		<!-- The titles stay in view while scrolling through the diff. With the subgrids, both outputs start
			at the same height, even if only one title takes two lines. If there isn't much space, the buttons
			are below the titles, so that the outputs don't move when "Copy" becomes "Copied!". -->
		<div
			class="@container sticky -top-4 -mt-4 grid grid-cols-2 gap-x-4 bg-[var(--color-bg-primary)] pt-4 *:row-span-3 *:grid *:grid-rows-subgrid"
		>
			<CopyableText
				title="Expected output{compared_by === 'checker' ? ' (one of several)' : ''}"
				value={answer}
				loadFull={(signal) => loadFull('answer', signal)}
				isTextShown={!isDiffShown || !output}
			/>
			{#if output}
				<CopyableText title="Your output" value={output} isTextShown={!isDiffShown}>
					<button
						type="button"
						class="text-[var(--color-link)] hover:underline"
						onclick={() => (isDiffShown = !isDiffShown)}
					>
						{isDiffShown ? 'Hide diff' : 'Diff'}
					</button>
				</CopyableText>
			{/if}
		</div>
		{#if isDiffShown && output}
			<OutputDiff expected={answer} actual={output} comparedBy={compared_by} />
		{/if}
	{:catch error}
		<p class="text-red-500">
			Couldn't load this test: {error.message}
			<button
				type="button"
				class="text-[var(--color-link)] hover:underline"
				onclick={() => attempt++}
			>
				Try again
			</button>
		</p>
	{/await}
</div>
