<script lang="ts">
	import type { FileData, JudgeTestCaseResponse } from '$lib/types';
	import USACOJudgeInterface from '$lib/components/USACOJudgeInterface.svelte';
	import { getErrorDetail, USACO_JUDGE_URL } from '$lib/judge/usaco';
	import { SSE } from 'sse.js';
	import RealtimeEditor from '$lib/components/editor/RealtimeEditor.svelte';
	import type { JudgeState } from './IDE.svelte';

	let {
		fileData,
		mainEditor,
		// TODO: rethink whether it's a good idea to bind the entire judge state here.
		judgeState = $bindable(),
		outputPaneTab = $bindable(),
		results,
		onOpenTest
	}: {
		fileData: FileData;
		mainEditor?: RealtimeEditor;
		judgeState: JudgeState;
		outputPaneTab: string;
		/** Missing if the last submission wasn't to this problem. */
		results?: (JudgeTestCaseResponse | null)[];
		onOpenTest: (number: number) => void;
	} = $props();

	let problem = $derived(fileData.settings.problem!);
	let errorMessage = $state<string | null>(null);

	function onSubmit() {
		judgeState.compileResult = null;
		judgeState.executeResult = null;
		judgeState.submission = { problemId: problem.id, test_cases: [] };
		const code = mainEditor?.getValue();
		if (code === undefined) {
			errorMessage = "The editor hasn't loaded yet. Wait a moment or reload the page.";
			return;
		}

		errorMessage = null;
		judgeState.isRunning = true;
		let source = new SSE(`${USACO_JUDGE_URL}/judge`, {
			headers: {
				'Content-Type': 'application/json'
			},
			payload: JSON.stringify({
				problem_id: problem.id,
				source_code: code,
				compiler_options: fileData.settings.compilerOptions[fileData.settings.language],
				// TODO: de-duplicate this with `judge.ts`.
				language: fileData.settings.language === 'java' ? 'java21' : fileData.settings.language === 'py' ? 'py12' : 'cpp'
			})
		});
		source.onreadystatechange = (state) => {
			if (state.readyState === source.CLOSED) {
				judgeState.isRunning = false;
			}
		};
		source.onerror = (e: any) => {
			console.error(e);
			if (e.responseCode) {
				errorMessage = `Status code ${e.responseCode}: ${getErrorDetail(e.data)}`;
			} else {
				errorMessage = `Internal error: ${e.data}`;
			}
		};
		source.addEventListener('compile', (e: any) => {
			const data = JSON.parse(e.data);
			judgeState.compileResult = data;
			if (data.exit_code) outputPaneTab = 'compile_output';
			else if (outputPaneTab === 'compile_output') outputPaneTab = 'stdout';
		});
		source.addEventListener('execute', (e: any) => {
			const data = JSON.parse(e.data) as JudgeTestCaseResponse;
			const submission = judgeState.submission!;

			while (submission.test_cases.length < data.total_test_cases) {
				submission.test_cases.push(null);
			}
			submission.test_cases[data.test_case] = data;
			judgeState.executeResult = submission;
		});
	}

	function onRunSamples() {
		console.log('run samples');
	}
</script>

<!-- isLoading={(statusData?.statusCode ?? 0) <= -8}
		isDisabled={!problem.submittable || true} -->

<USACOJudgeInterface
	{problem}
	{results}
	isLoading={judgeState.isRunning}
	isDisabled={false}
	{onSubmit}
	{onRunSamples}
	{onOpenTest}
	errorMessage={results ? errorMessage : null}
/>
