<script lang="ts">
	import type { ProblemData } from '$lib/types';
	import { fetchUSACOProblems, searchUSACOProblems } from '$lib/usaco';
	import { onMount } from 'svelte';

	let {
		problem = $bindable(),
		readonly = false
	}: { problem: ProblemData | null; readonly?: boolean } = $props();

	let query = $state('');
	let problems = $state<ProblemData[] | null>(null);
	let loadError = $state<string | null>(null);

	const results = $derived(problems ? searchUSACOProblems(problems, query) : []);

	onMount(() => {
		fetchUSACOProblems().then(
			(loaded) => (problems = loaded),
			(e) => (loadError = e instanceof Error ? e.message : String(e))
		);
	});

	function select(selected: ProblemData) {
		problem = selected;
		query = '';
	}
</script>

<div>
	<div class="font-medium text-[var(--color-text-primary)]">USACO Problem</div>

	{#if problem}
		<div
			class="mt-2 flex items-center justify-between text-sm text-[var(--color-text-primary)]"
			data-testid="selected-usaco-problem"
		>
			<span>{problem.source}: {problem.title}</span>
			{#if !readonly}
				<button
					type="button"
					class="ml-4 cursor-pointer text-[var(--color-primary)] hover:text-[var(--color-primary-hover)]"
					onclick={() => (problem = null)}
				>
					Clear
				</button>
			{/if}
		</div>
	{/if}

	{#if !readonly}
		<input
			type="text"
			id="usacoProblemSearch"
			aria-label="Search for a USACO problem"
			placeholder="Paste the problem URL or search for it"
			autocomplete="off"
			class="mt-2 block w-full border-0 border-b-2 border-[var(--color-bg-border-primary)] bg-transparent px-0 pt-0 pb-1 text-sm text-[var(--color-text-primary)] focus:border-[var(--color-primary)] focus:ring-0"
			bind:value={query}
			onkeydown={(e) => {
				// Don't submit the settings form while searching.
				if (e.key === 'Enter') {
					e.preventDefault();
					if (results.length === 1) select(results[0]);
				}
			}}
		/>

		{#if loadError}
			<p class="pt-2 text-sm text-red-500">{loadError}</p>
		{:else if query.trim() && problems && results.length === 0}
			<p class="pt-2 text-sm text-[var(--color-text-secondary)]">No problems found.</p>
		{:else if results.length > 0}
			<ul
				class="mt-1 max-h-48 divide-y divide-[var(--color-bg-border-primary)] overflow-y-auto border border-[var(--color-bg-border-primary)]"
				data-testid="usaco-problem-results"
			>
				{#each results as result (result.id)}
					<li>
						<button
							type="button"
							class="w-full cursor-pointer px-3 py-2 text-left text-sm hover:bg-[var(--color-bg-hover-primary)]"
							onclick={() => select(result)}
						>
							{result.source}: {result.title}
						</button>
					</li>
				{/each}
			</ul>
		{/if}
	{/if}

	<p class="pt-2 text-sm text-gray-500">
		This will allow you to submit to the USACO judge directly from the IDE.
	</p>
</div>
