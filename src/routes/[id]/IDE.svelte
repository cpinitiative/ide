<script module lang="ts">
	import { isExecuteResponse, type CommandOutput, type ExecuteResponse, type FileData, type FileSettings, type JudgeResponse, type ProblemData, type USACOJudgeSubmissionResult, type UserData } from '$lib/types';

	export type JudgeState = {
		isRunning: boolean;
		compileResult: CommandOutput | null;
		executeResult: ExecuteResponse | USACOJudgeSubmissionResult | null;
		// The last submission to a problem. It stays when the code is run.
		submission?: USACOJudgeSubmissionResult & { problemId: ProblemData['id'] };
	};
</script>
<script lang="ts">
	import Layout from '$lib/components/IDELayout.svelte';
	import RealtimeEditor from '$lib/components/editor/RealtimeEditor.svelte';
	import { authState, database } from '$lib/firebase/firebase.svelte';
	import IDENavbar from '$lib/components/IDENavbar.svelte';
	import RunButton from '$lib/components/RunButton.svelte';
	import { submitToJudge } from '$lib/judge/judge';
	import TabbedPane from '$lib/components/TabbedPane.svelte';
	import FileMenu from '$lib/components/FileMenu.svelte';
	import SettingsDialog from '$lib/components/SettingsDialog/SettingsDialog.svelte';
	import { downloadFile } from './utils';
	import { ref, update } from 'firebase/database';
	import OutputStatusBar from '$lib/components/OutputStatusBar.svelte';
	import EditorLoadingPlaceholder from '$lib/components/editor/EditorLoadingPlaceholder.svelte';
	import { computePermission } from '$lib/utils';
	import { updateProfile } from 'firebase/auth';
	import { type Component, onMount, tick } from 'svelte';
	import { MediaQuery } from 'svelte/reactivity';
	import USACOJudgePane from './USACOJudgePane.svelte';
	import TestPane from './TestPane.svelte';
	const { fileData, userData }: { fileData: FileData; userData: UserData } = $props();

	let mainEditor: RealtimeEditor | undefined = $state(undefined);
	let inputEditor: RealtimeEditor | undefined = $state(undefined);
  let outputEditor: any = $state(undefined);
  let scribbleEditor: RealtimeEditor | undefined = $state(undefined);

	let inputPaneTab: 'input' | 'judge' = $state(fileData.settings.problem ? 'judge' : 'input');
	let outputPaneTab = $state('stdout');
	let mainPaneTab: 'code' | 'test' = $state('code');
	let mobileActiveTab: 'main' | 'inputOutput' = $state('main');

	// Leave the judge if the problem is removed, which another user can do too.
	$effect(() => {
		if (!fileData.settings.problem && inputPaneTab === 'judge') inputPaneTab = 'input';
	});

	let settingsDialog: SettingsDialog | undefined = $state(undefined);

	let judgeState: JudgeState = $state({
		isRunning: false,
		compileResult: null,
		executeResult: null
	});

	const problemId = $derived(fileData.settings.problem?.id);
	// The problem can be changed in the settings. Only show results for the current one.
	const submission = $derived(
		judgeState.submission?.problemId === problemId ? judgeState.submission : undefined
	);

	// The test that is open in a tab next to the code.
	let openTestNumber: number | null = $state(null);

	const onOpenTest = (number: number) => {
		openTestNumber = number;
		mainPaneTab = 'test';
		mobileActiveTab = 'main';
	};

	const closeTest = () => {
		openTestNumber = null;
		mainPaneTab = 'code';
	};

	// Close the test if the problem is changed or removed, which another user can do too.
	$effect(() => {
		if (!submission) closeTest();
	});

	const firebaseUser = $derived.by(() => {
		if (!authState.firebaseUser) {
			throw new Error(
				'Firebase user is null. The IDE component require that the firebase user is not null.'
			);
		}
		return authState.firebaseUser;
	});

	const firebaseUserId = $derived(firebaseUser.uid);
	const fileId = $derived(fileData.id);
	const userPermission = $derived(computePermission(fileData, firebaseUserId));
	const isReadOnly = $derived(userPermission === 'READ');
	const canRunCode = $derived(!isReadOnly && !judgeState.isRunning && inputPaneTab !== 'judge');

	const runCode = async () => {
		const code = mainEditor?.getValue();
		const input = inputEditor?.getValue();

		if (code === undefined || input === undefined) {
			console.warn('Code or input is undefined when trying to run code, cancelling', code, input);
			return;
		}

		judgeState.isRunning = true;
		judgeState.compileResult = null;
		judgeState.executeResult = null;

		let resp: JudgeResponse;
		try {
			resp = await submitToJudge(
				fileData.settings.language,
				code,
				input,
				fileData.settings.compilerOptions[fileData.settings.language],
				fileData.settings.fileIOName
			);
		} catch (e) {
			judgeState.isRunning = false;
			judgeState.compileResult = null;
			judgeState.executeResult = null;
			alert('Error running code: ' + e);
			return;
		}

		judgeState.isRunning = false;
		judgeState.compileResult = resp.compile;
		judgeState.executeResult = resp.execute;

		// Auto-select the next tab
		if (resp.compile.exit_code !== 0) {
			// Compilation error: show compile output
			outputPaneTab = 'compile_output';
		} else if (resp.execute?.exit_code !== 0 && resp.execute?.stderr !== '') {
			// Runtime error: show stderr
			outputPaneTab = 'stderr';
		} else {
			// Otherwise, show stdout
			outputPaneTab = 'stdout';
		}
	};

	const onDownloadFile = () => {
		if (!mainEditor?.getValue()) {
			alert("Editor hasn't loaded yet. Please wait.");
			return;
		}

		const code = mainEditor.getValue();

		downloadFile(code, fileData.settings.language, fileData.settings.workspaceName ?? 'main');
	};

	const onCloneFile = () => {
		window.open(`${window.location.origin}${window.location.pathname}/copy`, '_blank');
	};

	const onNewFile = () => {
		window.open('/new', '_blank');
	};

	const onUpdateUserSettings = (
		newUserData: Partial<UserData>,
		newFileSettings: FileSettings,
		newUsername: string
	) => {
		update(ref(database, `users/${firebaseUserId}/data`), newUserData).catch((error) => {
			alert('Error updating user data: ' + error);
		});
		if (!isReadOnly) {
			// Show the judge as soon as a problem is picked.
			// (This has to be read before the update below, which changes fileData right away.)
			if (newFileSettings.problem && newFileSettings.problem.id !== fileData.settings.problem?.id) {
				inputPaneTab = 'judge';
			}
			// The database rejects the whole update if it includes a setting that this user isn't
			// allowed to write, even if the value is unchanged. creationTime can only be written when
			// the file is created, and defaultPermission can only be written by the owner.
			const fileSettingsUpdate: Partial<FileSettings> = { ...newFileSettings };
			delete fileSettingsUpdate.creationTime;
			if (fileSettingsUpdate.defaultPermission === fileData.settings.defaultPermission) {
				delete fileSettingsUpdate.defaultPermission;
			}
			update(ref(database, `files/${fileId}/settings`), fileSettingsUpdate).catch((error) => {
				alert('Error updating file settings: ' + error);
			});
		}
		updateProfile(firebaseUser, { displayName: newUsername });
	};

	let outputPaneValue = $derived.by(() => {
		if (outputPaneTab === 'compile_output') {
			return judgeState.compileResult?.stderr ?? '';
		} else if (judgeState.executeResult && isExecuteResponse(judgeState.executeResult)) {
			if (outputPaneTab === 'stdout') {
				if (judgeState.executeResult.file_output) {
					return judgeState.executeResult.file_output;
				}
				return judgeState.executeResult.stdout ?? '';
			} else if (outputPaneTab === 'stderr') {
				return judgeState.executeResult.stderr ?? '';
			} else {
				return 'Error';
			}
		} else if (judgeState.executeResult) {
			const result = judgeState.executeResult.test_cases[(openTestNumber ?? 1) - 1];
			if (outputPaneTab === 'stdout') {
				return result?.stdout ?? '';
			} else if (outputPaneTab === 'stderr') {
				return result?.stderr ?? '';
			} else {
				return 'Error';
			}
		} else {
			return '';
		}
	});

	let PrimaryEditor = $state<Component>(EditorLoadingPlaceholder);
	let SecondaryEditor = $state<Component>(EditorLoadingPlaceholder);

	// Keyboard shortcut handler for Monaco editor
	const handleShortcut = (shortcutName: string) => {
		if (shortcutName === 'run-code') {
			if (canRunCode) runCode();
		} else if (shortcutName === 'download-file') {
			onDownloadFile();
		} else if (shortcutName === 'clone-file') {
			onCloneFile();
		} else if (shortcutName === 'new-file') {
			onNewFile();
		} else if (shortcutName === 'focus-main') {
			mainPaneTab = 'code';
			tick().then(() => mainEditor?.focus?.());
		} else if (shortcutName === 'focus-input') {
			if (inputPaneTab === 'input') inputEditor?.focus?.();
		} else if (shortcutName === 'focus-output') {
			if (outputPaneTab === 'scribble') scribbleEditor?.focus?.();
			else outputEditor?.focus?.();
		}
	};

	onMount(() => {
		const isMobile = /iPhone|iPad|iPod|Android/i.test(navigator.userAgent);
		(async () => {
			PrimaryEditor = isMobile
				? (await import('$lib/components/editor/codemirror/CodemirrorEditor.svelte')).default
				: (await import('$lib/components/editor/monaco/MainMonacoEditor.svelte')).default;
			SecondaryEditor = isMobile
				? (await import('$lib/components/editor/codemirror/CodemirrorEditor.svelte')).default
				: (await import('$lib/components/editor/monaco/SecondaryMonacoEditor.svelte')).default;
		})();
	});

	const useMobileLayout = new MediaQuery('(max-width: 1023px)');

	// All of these need to be derived to prevent unnecessary re-renders when
	// fileData's reference changes but the values do not.
	const language = $derived(fileData.settings.language);
	const editorMode = $derived(userData.editorMode);
	const mainDocumentId = $derived(`${fileData.id}.${fileData.settings.language}`);
	const inputDocumentId = $derived(`${fileData.id}.input`);
	const scribbleDocumentId = $derived(`${fileData.id}.scribble`);
	const userId = $derived(firebaseUser.uid);
	const compilerOptions = $derived(fileData.settings.compilerOptions[fileData.settings.language]);
	const theme = $derived(userData.theme);
	const tabSize = $derived(userData.tabSize);
	const inlayHints = $derived(userData.inlayHints);
</script>

<Layout
	layout={useMobileLayout.current ? 'mobile' : 'desktop'}
	bind:mobileActiveTab={
		() => mobileActiveTab,
		(tab) => {
			mobileActiveTab = tab;
			mainPaneTab = 'code'; // The button is called "Code", so it leaves an open test.
		}
	}
	theme={userData.theme}
>
	{#snippet navbar()}
		<IDENavbar showViewOnlyMessage={isReadOnly} theme={userData.theme}>
			{#snippet fileMenu()}
				<FileMenu
					{onDownloadFile}
					onOpenSettings={() => settingsDialog?.open()}
					theme={userData.theme}
				/>
			{/snippet}
			{#snippet runButton()}
				<RunButton
					showLoadingIndicator={judgeState.isRunning}
					onclick={runCode}
					disabled={!canRunCode}
					title={isReadOnly
						? "You can't run code in a view-only document."
						: inputPaneTab === 'judge'
							? 'Switch to the input tab to run code.'
							: 'Ctrl+Alt+Enter (Cmd+Alt+Enter on Mac)'}
				/>
			{/snippet}
		</IDENavbar>
	{/snippet}

	{#snippet mainPane()}
		<TabbedPane
			tabs={openTestNumber ? { code: 'Code', test: `Test ${openTestNumber}` } : {}}
			bind:activeTab={mainPaneTab}
			onClose={closeTest}
			theme={userData.theme}
		>
			<!-- The editor is only hidden, so that it keeps its cursor and undo history. -->
			<div class="h-full" class:hidden={mainPaneTab !== 'code'}>
				<RealtimeEditor
					documentId={mainDocumentId}
					{userId}
					{language}
					{compilerOptions}
					{editorMode}
					{theme}
					{tabSize}
					{inlayHints}
					Editor={PrimaryEditor}
					bind:this={mainEditor}
					readOnly={isReadOnly}
					onShortcut={handleShortcut}
				/>
			</div>
			{#if openTestNumber && problemId && submission}
				<div class="h-full" class:hidden={mainPaneTab !== 'test'}>
					<TestPane
						{problemId}
						number={openTestNumber}
						result={submission.test_cases[openTestNumber - 1]}
					/>
				</div>
			{/if}
		</TabbedPane>
	{/snippet}

	{#snippet inputPane()}
		<TabbedPane
			tabs={{
				input: 'Input',
				...(fileData.settings.problem ? { judge: 'USACO Judge' } : {})
			}}
			bind:activeTab={inputPaneTab}
			theme={userData.theme}
		>
			{#if inputPaneTab === 'input'}
				<RealtimeEditor
					documentId={inputDocumentId}
					{userId}
					language="plaintext"
					{editorMode}
					{theme}
					Editor={SecondaryEditor}
					bind:this={inputEditor}
					readOnly={isReadOnly}
          onShortcut={handleShortcut}
				/>
			{:else if fileData.settings.problem}
				<USACOJudgePane
					{fileData}
					{mainEditor}
					bind:judgeState
					bind:outputPaneTab
					results={submission?.test_cases}
					{onOpenTest}
				/>
			{/if}
		</TabbedPane>
	{/snippet}

	{#snippet outputPane()}
		<TabbedPane
			tabs={{
				stdout: 'stdout',
				stderr: 'stderr',
				compile_output: 'compile output',
				scribble: 'scribble'
			}}
			bind:activeTab={outputPaneTab}
			theme={userData.theme}
		>
			{#if outputPaneTab === 'scribble'}
				<RealtimeEditor
					documentId={scribbleDocumentId}
					{userId}
					language="plaintext"
					{editorMode}
					{theme}
					Editor={SecondaryEditor}
					readOnly={isReadOnly}
          bind:this={scribbleEditor}
					onShortcut={handleShortcut}
				/>
			{:else}
				<div class="flex h-full min-h-0 flex-col">
					<SecondaryEditor
						readOnly={true}
						language="plaintext"
						value={outputPaneValue}
						{editorMode}
						{theme}
            bind:this={outputEditor}
						onShortcut={handleShortcut}
					/>
					<OutputStatusBar {judgeState} theme={userData.theme} />
				</div>
			{/if}
		</TabbedPane>
	{/snippet}
</Layout>

<SettingsDialog
	bind:this={settingsDialog}
	{userPermission}
	{userData}
	{firebaseUser}
	fileSettings={fileData.settings}
	onSave={onUpdateUserSettings}
/>
