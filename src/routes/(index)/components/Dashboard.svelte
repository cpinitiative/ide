<script lang="ts">
	import { ref, onValue, orderByChild, query, set } from 'firebase/database';
	import {
		authState,
		getUserData,
		signInWithGithub,
		signInWithGoogle,
		signOut
	} from '$lib/firebase/firebase.svelte';
	import { database } from '$lib/firebase/firebase.svelte';
	import type { UserFile } from '$lib/types';
	import { isFirebaseId } from '$lib/utils';
	import FilesList from './FilesList.svelte';
	import ConfirmOverrideAuthDialog from '$lib/components/ConfirmOverrideAuthDialog.svelte';
	import RadioGroup from '$lib/components/RadioGroup.svelte';

	const firebaseUser = $derived.by(() => {
		if (!authState.firebaseUser) {
			throw new Error(
				'Firebase user is null. The Dashboard component require that the firebase user is not null.'
			);
		}
		return authState.firebaseUser;
	});

	let files: UserFile[] | null = $state(null);
	const userData = getUserData();
	$effect(() => {
		const userFilesRef = ref(database, `users/${firebaseUser.uid}/files`);
		const unsubscribe = onValue(query(userFilesRef, orderByChild('lastAccessTime')), (snapshot) => {
			if (!snapshot.exists()) {
				files = [];
			} else {
				const newFiles: UserFile[] = [];

				snapshot.forEach((childSnapshot) => {
					const data = childSnapshot.val();
					const key = childSnapshot.key;
					if (key) {
						if (isFirebaseId(key)) {
							newFiles.push({
								id: key,
								...data
							});
						}
					}
				});

				files = newFiles.reverse();
			}
		});

		return unsubscribe;
	});

	let filesToShow = $derived.by(() => {
		if (userData.showHiddenFiles == 'yes') return files;
		return files?.filter((file) => !file.hidden);
	});

	let confirmOverrideAuthDialog: ConfirmOverrideAuthDialog | undefined = $state(undefined);
	const confirmDataOverride = async () => {
		let override = (await confirmOverrideAuthDialog?.open()) ?? false;
		return override;
	};
	const onSignInWithGoogle = () => {
		signInWithGoogle(confirmDataOverride);
	};
	const onSignInWithGithub = () => {
		signInWithGithub(confirmDataOverride);
	};
	const onUpdateShowHiddenFiles = (newValue: string) => {
		if (userData.showHiddenFiles === newValue) return;
		if (firebaseUser && firebaseUser.uid) {
			set(
				ref(database, `users/${firebaseUser.uid}/data/showHiddenFiles`),
				newValue as 'yes' | 'no'
			).catch((error) => {
				alert('Error updating Show Hidden Files preference: ' + error);
			});
		}
	};
</script>

<div>
	<div class="flex items-center space-x-4">
		<a
			href="/new"
			class="inline-flex items-center rounded-md border border-transparent bg-[var(--color-primary)] px-4 py-2 text-base font-medium text-white shadow-sm hover:bg-[var(--color-primary-hover)] focus:ring-2 focus:ring-[var(--color-primary-focus)] focus:ring-offset-2 focus:ring-offset-[var(--color-bg-primary)] focus:outline-none"
		>
			Create New File
		</a>
	</div>

	{#if authState.isAnonymous}
		<div
			class="mt-6 flex flex-wrap items-center gap-x-1 gap-y-1 text-[var(--color-text-secondary)]"
		>
			<span>Not signed in.</span>
			<button
				class="cursor-pointer p-1 leading-none text-[var(--color-text-primary)] underline transition hover:bg-[var(--color-bg-hover-primary)] focus:outline-none"
				onclick={onSignInWithGoogle}
			>
				Sign in with Google
			</button>
			<span>or</span>
			<button
				class="cursor-pointer p-1 leading-none text-[var(--color-text-primary)] underline transition hover:bg-[var(--color-bg-hover-primary)] focus:outline-none"
				onclick={onSignInWithGithub}
			>
				Sign in with GitHub
			</button>
		</div>
	{:else}
		<div
			class="mt-6 flex flex-wrap items-center gap-x-1 gap-y-1 text-[var(--color-text-secondary)]"
		>
			<span>Signed in as {authState.displayName}.</span>
			{#if !authState.providerIds.includes('google.com')}
				<button
					class="cursor-pointer p-1 leading-none text-[var(--color-text-primary)] underline transition hover:bg-[var(--color-bg-hover-primary)] focus:outline-none"
					onclick={onSignInWithGoogle}
				>
					Link Google
				</button>
			{/if}
			{#if !authState.providerIds.includes('github.com')}
				<button
					class="cursor-pointer p-1 leading-none text-[var(--color-text-primary)] underline transition hover:bg-[var(--color-bg-hover-primary)] focus:outline-none"
					onclick={onSignInWithGithub}
				>
					Link GitHub
				</button>
			{/if}
			<button
				class="cursor-pointer p-1 leading-none text-[var(--color-text-primary)] underline transition hover:bg-[var(--color-bg-hover-primary)] focus:outline-none"
				onclick={signOut}
			>
				Sign Out
			</button>
		</div>
	{/if}

	<div class="h-12"></div>

	<h2 class="text-2xl font-black text-[var(--color-text-primary)] md:text-4xl">Your Workspaces</h2>
	<div class="h-6"></div>

	<div class="mb-2 font-medium text-[var(--color-text-primary)]">Show Hidden Files?</div>
	<RadioGroup
		value={userData.showHiddenFiles}
		options={{
			yes: 'Yes',
			no: 'No'
		}}
		onchange={(e) => onUpdateShowHiddenFiles(e)}
	/>
	<div class="h-6"></div>

	{#if filesToShow && filesToShow.length > 0}
		<FilesList files={filesToShow} />
	{:else if filesToShow && filesToShow.length === 0}
		<div class="text-[var(--color-text-primary)]">No files found. Create a new file above!</div>
	{:else}
		<div class="text-[var(--color-text-primary)]">Loading files...</div>
	{/if}
</div>

<ConfirmOverrideAuthDialog bind:this={confirmOverrideAuthDialog} />
