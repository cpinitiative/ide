<script lang="ts" module>
	import { initializeApp, type FirebaseError } from 'firebase/app';
	import { getAnalytics } from 'firebase/analytics';
	import { connectDatabaseEmulator, getDatabase } from 'firebase/database';
	import {
		connectAuthEmulator,
		getAdditionalUserInfo,
		getAuth,
		GithubAuthProvider,
		GoogleAuthProvider,
		linkWithPopup,
		signInAnonymously,
		signInWithCredential,
		signInWithPopup,
		updateProfile,
		type AuthCredential,
		type AuthProvider,
		type User,
		type UserCredential
	} from 'firebase/auth';
	import animals from './animals';
	import { getContext, onMount } from 'svelte';
	import { PUBLIC_USE_FIREBASE_EMULATORS } from '$env/static/public';
	import { type UserData } from '$lib/types';
	let firebaseConfig = {
		apiKey: 'AIzaSyC2C7XWrCKcmM0RDAVZZHDQSxOlo6g3JTU',
		authDomain: 'cp-ide-2.firebaseapp.com',
		databaseURL: 'https://cp-ide-2-default-rtdb.firebaseio.com',
		projectId: 'cp-ide-2',
		storageBucket: 'cp-ide-2.firebasestorage.app',
		messagingSenderId: '1010490112765',
		appId: '1:1010490112765:web:bd1ba8b522169c1eb45c94',
		measurementId: 'G-9C903QL4KZ'
	};
	if (PUBLIC_USE_FIREBASE_EMULATORS === 'true') {
		firebaseConfig = {
			...firebaseConfig,
			authDomain: 'localhost:9099',
			databaseURL: 'http://localhost:9000/?ns=cp-ide-2-default-rtdb'
		};
	}

	export const app = initializeApp(firebaseConfig);
	export const auth = getAuth(app);
	export const analytics = getAnalytics(app);
	export const database = getDatabase(app);

	if (PUBLIC_USE_FIREBASE_EMULATORS === 'true') {
		connectAuthEmulator(auth, 'http://127.0.0.1:9099');
		connectDatabaseEmulator(database, 'localhost', 9000);
	}

	export let authState: {
		firebaseUser: User | null;
		isAnonymous: boolean;
		displayName: string | null;
		providerIds: string[];
	} = $state({
		firebaseUser: null,
		isAnonymous: true,
		displayName: null,
		providerIds: []
	});

	const syncAuthState = (user: User | null) => {
		authState.firebaseUser = user;
		authState.isAnonymous = user ? user.isAnonymous : true;
		authState.displayName = user?.displayName ?? null;
		authState.providerIds = user ? user.providerData.map((p) => p.providerId) : [];
	};

	const isAnonymousPlaceholderName = (name: string | null | undefined) =>
		!!name && name.startsWith('Anonymous ') && animals.includes(name.slice('Anonymous '.length));

	const getProviderDisplayName = (result: UserCredential, providerId: string): string | null => {
		if (providerId === GithubAuthProvider.PROVIDER_ID) {
			const additionalInfo = getAdditionalUserInfo(result);
			const profileLogin =
				typeof additionalInfo?.profile?.login === 'string'
					? additionalInfo.profile.login.trim()
					: '';
			const username = additionalInfo?.username?.trim() || profileLogin;
			if (username) return username;
		}
		const providerDisplayName =
			result.user.providerData.find((p) => p.providerId === providerId)?.displayName ||
			result.user.providerData[0]?.displayName ||
			null;
		return providerDisplayName?.trim() || null;
	};

	const applyProviderDisplayName = async (
		result: UserCredential,
		providerId: string,
		force: boolean
	) => {
		if (!force && result.user.displayName && !isAnonymousPlaceholderName(result.user.displayName)) {
			return;
		}
		const newName = getProviderDisplayName(result, providerId);
		if (newName && newName !== result.user.displayName) {
			await updateProfile(result.user, { displayName: newName });
		}
	};

	/**
	 * Opens a popup to sign in with an OAuth provider, linking the anonymous user
	 * or switching accounts after user confirmation if already in use.
	 */
	const signInWithProvider = (
		provider: AuthProvider,
		credentialFromError: (error: FirebaseError) => AuthCredential | null,
		confirmDataOverride: () => Promise<boolean>
	) => {
		if (!authState.firebaseUser) {
			throw new Error(
				'Firebase user is null. Make sure authState.isLoading() is false before calling signIn().'
			);
		}

		const handleSignInError = (error: FirebaseError) => {
			if (
				error.code === 'auth/popup-closed-by-user' ||
				error.code === 'auth/cancelled-popup-request'
			) {
				return;
			}
			if (
				error.code === 'auth/account-exists-with-different-credential' ||
				error.code === 'auth/email-already-in-use'
			) {
				alert(
					'An account already exists with this email address using a different sign-in provider (such as Google or GitHub). Please sign in with that provider first, then link this sign-in method from your dashboard.'
				);
				return;
			}
			alert('Error signing in: ' + error.code + ' ' + error.message);
		};

		if (PUBLIC_USE_FIREBASE_EMULATORS === 'true') {
			// Note: for some reason firebase emulator does not work with `linkWithPopup`
			// so we're just going to always sign up with popup instead.
			signInWithPopup(auth, provider)
				.then(async (result) => {
					await applyProviderDisplayName(result, provider.providerId, false);
					syncAuthState(result.user);
				})
				.catch(handleSignInError);
		} else {
			const wasAnonymous = authState.firebaseUser.isAnonymous;
			linkWithPopup(authState.firebaseUser, provider)
				.then(async (result) => {
					// linked successfully
					await applyProviderDisplayName(result, provider.providerId, wasAnonymous);
					syncAuthState(result.user);
				})
				.catch((error) => {
					if (error.code === 'auth/credential-already-in-use') {
						// User already has an account. Sign in to that account and override our data.
						confirmDataOverride().then((override) => {
							if (override) {
								const credential = credentialFromError(error);
								if (!credential) {
									throw new Error('No credential found in error');
								}
								signInWithCredential(auth, credential)
									.then(async (result) => {
										await applyProviderDisplayName(result, provider.providerId, false);
										syncAuthState(result.user);
									})
									.catch(handleSignInError);
							}
						});
					} else {
						handleSignInError(error);
					}
				});
		}
	};

	/**
	 * Opens a popup to sign in with Google.
	 */
	export const signInWithGoogle = (confirmDataOverride: () => Promise<boolean>) => {
		signInWithProvider(
			new GoogleAuthProvider(),
			GoogleAuthProvider.credentialFromError,
			confirmDataOverride
		);
	};

	/**
	 * Opens a popup to sign in with GitHub.
	 */
	export const signInWithGithub = (confirmDataOverride: () => Promise<boolean>) => {
		signInWithProvider(
			new GithubAuthProvider(),
			GithubAuthProvider.credentialFromError,
			confirmDataOverride
		);
	};

	/**
	 * Signs out the current user.
	 */
	export const signOut = () => {
		return auth.signOut();
	};

	const USER_DATA_KEY = Symbol('userData');
	export const getUserData: () => UserData = () => getContext(USER_DATA_KEY);
</script>

<script lang="ts">
	import { setContext } from 'svelte';
	import { onValue, ref } from 'firebase/database';
	const defaultData = {
		editorMode: 'normal',
		tabSize: 4,
		theme: localStorage.theme ?? 'dark',
		defaultPermission: 'READ_WRITE',
		defaultLanguage: 'cpp',
		inlayHints: 'off',
		showHiddenFiles: 'no'
	} as UserData;
	let userData: UserData = $state(defaultData);
	/*
	 * Listen for auth state changes, updating the `authState` store and signing in
	 * anonymously as needed.
	 */
	setContext(USER_DATA_KEY, userData);
	onMount(() => {
		let unsubscribeUserData: () => void = () => {};
		const unsubscribeIdToken = auth.onIdTokenChanged((user) => {
			if (user && authState.firebaseUser?.uid === user.uid) {
				syncAuthState(user);
			}
		});
		const unsubscribeAuth = auth.onAuthStateChanged((user) => {
			// clean up existing any listener
			unsubscribeUserData();
			unsubscribeUserData = () => {};
			if (!user) {
				syncAuthState(null);
				// a deep copy here is necessary so reference isn't changed
				// @ts-expect-error both userData and defaultData are the same type, so this is fine
				for (const key in defaultData) userData[key] = defaultData[key];

				signInAnonymously(auth).catch((error) => {
					const errorCode = error.code;
					const errorMessage = error.message;
					alert('Error signing in: ' + errorCode + ' ' + errorMessage);
				});
			} else {
				let displayName = user.displayName;
				if (!displayName) {
					displayName = 'Anonymous ' + animals[Math.floor(animals.length * Math.random())];
					updateProfile(user, { displayName })
						.catch((error) => {
							const errorCode = error.code;
							const errorMessage = error.message;
							alert('Error updating profile: ' + errorCode + ' ' + errorMessage);
						})
						.then(() => {
							syncAuthState(user);
						});
				} else {
					syncAuthState(user);
				}

				// Set up user data listener when authenticated
				const userDataRef = ref(database, `users/${user.uid}/data`);
				unsubscribeUserData = onValue(userDataRef, (snapshot) => {
					const data = snapshot.val();

					if (data) {
						if (data.editorMode === 'vim' || data.editorMode === 'normal') {
							userData.editorMode = data.editorMode;
						}
						if (data.tabSize === 2 || data.tabSize === 4 || data.tabSize === 8) {
							userData.tabSize = data.tabSize;
						}
						if (data.theme === 'light' || data.theme === 'dark' || data.theme === 'huacat-pink') {
							// write theme to localStorage to prevent flicker
							localStorage.theme = userData.theme = data.theme;
						}
						if (data.inlayHints === 'on' || data.inlayHints === 'off') {
							userData.inlayHints = data.inlayHints;
						}
						if (
							data.defaultPermission === 'READ_WRITE' ||
							data.defaultPermission === 'READ' ||
							data.defaultPermission === 'PRIVATE'
						) {
							userData.defaultPermission = data.defaultPermission;
						}
						if (
							data.defaultLanguage === 'cpp' ||
							data.defaultLanguage === 'java' ||
							data.defaultLanguage === 'py'
						) {
							userData.defaultLanguage = data.defaultLanguage;
						}
						if (data.showHiddenFiles === 'yes' || data.showHiddenFiles === 'no') {
							userData.showHiddenFiles = data.showHiddenFiles;
						}
					}
				});
			}
		});

		return () => {
			unsubscribeUserData();
			unsubscribeIdToken();
			unsubscribeAuth();
		};
	});
	$effect(() => {
		document.documentElement.setAttribute('data-theme', userData.theme);
	});
	const { children } = $props();
</script>

{@render children()}
