<script lang="ts">
	import { isExecuteResponse, Verdict, type FileData, type JudgeTestCaseResponse } from '$lib/types';
	import USACOJudgeInterface from '$lib/components/USACOJudgeInterface.svelte';
	import { SSE } from 'sse.js';
	import RealtimeEditor from '$lib/components/editor/RealtimeEditor.svelte';
	import type { JudgeState } from './IDE.svelte';

	let {
		fileData,
		mainEditor,
		// TODO: rethink whether it's a good idea to bind the entire judge state here.
		judgeState = $bindable()
	}: { fileData: FileData; mainEditor?: RealtimeEditor; judgeState: JudgeState } = $props();

	let problem = $derived(fileData.settings.problem!);
	let errorMessage = $state<string | null>(null);
	// The problem can be changed in the settings. Only show results for the current one.
	const isSubmitted = $derived(judgeState.problemId === problem.id);

	function onSubmit() {
		judgeState.compileResult = null;
		judgeState.executeResult = null;
		judgeState.problemId = problem.id;
		const code = mainEditor?.getValue();
		if (code === undefined) {
			errorMessage = "The editor hasn't loaded yet. Wait a moment or reload the page.";
			return;
		}

		errorMessage = null;
		judgeState.isRunning = true;
		let source = new SSE('https://cpinitiative-claude--usaco-judge-fastapi-app.modal.run/judge', {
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
				errorMessage = `Status code ${e.responseCode}: ${getDetail(e.data)}`;
			} else {
				errorMessage = `Internal error: ${e.data}`;
			}
		};
		source.addEventListener('compile', (e: any) => {
			const data = JSON.parse(e.data);
			// TODO: figure out how to auto-select compile output tab
			judgeState.compileResult = data;
		});
		source.addEventListener('execute', (e: any) => {
			const data = JSON.parse(e.data) as JudgeTestCaseResponse;

			if (!judgeState.executeResult || isExecuteResponse(judgeState.executeResult)) {
				judgeState.executeResult = {
					test_cases: [],
					verdict: undefined
				};
			}

			while (judgeState.executeResult.test_cases.length < data.total_test_cases) {
				judgeState.executeResult.test_cases.push(null);
			}
			judgeState.executeResult.test_cases[data.test_case] = data;
		});
	}

	// The judge says in JSON why it refuses a submission. Errors from Modal itself are plain text.
	function getDetail(body: string): string {
		try {
			return JSON.parse(body).detail;
		} catch {
			return body;
		}
	}

	function onRunSamples() {
		console.log('run samples');
	}
</script>

<!-- isLoading={(statusData?.statusCode ?? 0) <= -8}
		isDisabled={!problem.submittable || true} -->

<USACOJudgeInterface
	{problem}
	results={isSubmitted && judgeState.executeResult && !isExecuteResponse(judgeState.executeResult)
		? judgeState.executeResult.test_cases
		: undefined}
	isLoading={judgeState.isRunning}
	isDisabled={false}
	{onSubmit}
	{onRunSamples}
	errorMessage={isSubmitted ? errorMessage : null}
/>
