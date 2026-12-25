<script lang="ts">
	import type { ProblemData } from '$lib/types';
	import { getProblemIdFromURL, loadProblems, searchProblems } from '$lib/problems';

	let {
		problem = $bindable(),
		readonly = false
	}: { problem: ProblemData | null; readonly?: boolean } = $props();

	let section: HTMLElement | undefined = $state(undefined);
	let query = $state('');
	let problems = $state.raw<ProblemData[] | null>(null);
	let loadFailed = $state(false);

	const results = $derived(problems ? searchProblems(problems, query) : []);
	const urlProblemId = $derived(getProblemIdFromURL(query));

	function load() {
		loadFailed = false;
		loadProblems().then(
			(loaded) => (problems = loaded),
			(e) => {
				console.error(e);
				loadFailed = true;
			}
		);
	}

	$effect(() => {
		if (!readonly) load();
	});

	function select(selected: ProblemData) {
		problem = selected;
		query = '';
	}
</script>

<!-- The buttons in here disappear when they're pressed. They move the focus here so it isn't lost. -->
<div bind:this={section} tabindex="-1" class="focus:outline-none">
	<label for="problem" class="block font-medium text-[var(--color-text-primary)]">
		USACO or CSES Problem
	</label>

	{#if problem}
		<div
			class="mt-2 flex items-center justify-between text-sm text-[var(--color-text-primary)]"
			data-testid="selected-problem"
		>
			<span>{problem.source}: {problem.title}</span>
			{#if !readonly}
				<button
					type="button"
					class="ml-4 cursor-pointer text-[var(--color-link)] hover:underline"
					onclick={() => {
						problem = null;
						section?.focus();
					}}
				>
					Clear
				</button>
			{/if}
		</div>
	{:else if readonly}
		<p class="mt-2 text-sm text-[var(--color-text-secondary)]">None</p>
	{/if}

	{#if !readonly}
		<input
			type="text"
			id="problem"
			placeholder="Search by name, contest or number, or paste a URL"
			autocomplete="off"
			class="mt-2 block w-full border-0 border-b-2 border-[var(--color-bg-border-primary)] bg-transparent px-0 pt-0 pb-1 text-sm text-[var(--color-text-primary)] placeholder:text-[var(--color-text-secondary)] focus:border-[var(--color-primary)] focus:ring-0"
			bind:value={query}
			onpaste={(e) => {
				// A pasted URL picks its problem right away.
				const id = getProblemIdFromURL(e.clipboardData?.getData('text') ?? '');
				const pasted = problems?.find((p) => p.id === id);
				if (pasted) {
					e.preventDefault();
					select(pasted);
				}
			}}
			onkeydown={(e) => {
				// While searching, Enter picks the first result instead of saving the settings.
				if (e.key === 'Enter' && query.trim()) {
					e.preventDefault();
					if (results.length > 0) select(results[0]);
				}
			}}
		/>

		<div class="text-sm text-[var(--color-text-secondary)]" role="status">
			{#if loadFailed}
				<p class="pt-2">
					Couldn't load the problems.
					<button
						type="button"
						class="cursor-pointer text-[var(--color-link)] hover:underline"
						onclick={() => {
							load();
							section?.focus();
						}}
					>
						Try again
					</button>
				</p>
			{:else if !problems}
				<p class="pt-2">Loading problems...</p>
			{:else if query.trim() && results.length === 0}
				<p class="pt-2">
					{#if typeof urlProblemId === 'string'}
						We don't have tests for this CSES problem.
					{:else if urlProblemId !== null}
						Problem {urlProblemId} isn't in our list yet. Recent contests may be missing.
					{:else}
						No problems found.
					{/if}
				</p>
			{/if}
		</div>

		{#if results.length > 0}
			<!-- Every search starts at the top of the list, since Enter picks the first result. -->
			{#key query}
				<ul
					class="mt-1 max-h-52 divide-y divide-[var(--color-bg-border-primary)] overflow-y-auto border border-[var(--color-bg-border-primary)]"
					data-testid="problem-results"
				>
					{#each results as result (result.id)}
						<li>
							<button
								type="button"
								class="w-full cursor-pointer px-3 py-2 text-left text-sm hover:bg-[var(--color-bg-hover-primary)]"
								onclick={() => {
									select(result);
									section?.focus();
								}}
							>
								{result.source}: {result.title}
							</button>
						</li>
					{/each}
				</ul>
			{/key}
		{/if}
	{/if}

	<p class="pt-2 text-sm text-[var(--color-text-secondary)]">
		This will allow you to submit to our judge directly from the IDE.
	</p>
</div>
