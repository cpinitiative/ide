import {
	ExtensionHostKind,
	registerExtension,
	type IExtensionManifest
} from '@codingame/monaco-vscode-api/extensions';
import huacatPinkManifest from './extensions/huacat-pink/package.json';
import huacatPinkUrl from './extensions/huacat-pink/theme.json?url';

/** Registers an extension that has one file. VS Code downloads it when it needs it. */
const register = (manifest: unknown, path: string, url: string) => {
	const extension = registerExtension(
		manifest as IExtensionManifest,
		// Extensions run in the page. A worker would need VS Code's extension host.
		ExtensionHostKind.LocalProcess,
		{ system: true }
	);
	extension.registerFileUrl(path, new URL(url, location.href).href);
	return extension.whenReady();
};

export const registerHuacatPink = () =>
	register(huacatPinkManifest, 'themes/pink-theme-color-theme.json', huacatPinkUrl);

let isVimLoaded = false;

export const setEditorMode = async (editorMode: 'normal' | 'vim') => {
	if (editorMode === 'vim' && !isVimLoaded) {
		isVimLoaded = true;
		const [{ default: manifest }, { default: url }] = await Promise.all([
			import('./extensions/vim/package.json'),
			import('./extensions/vim/extensionWeb.js.txt?url')
		]);
		await register(manifest, 'dist/extensionWeb.js', url);
	} else if (editorMode !== 'vim' && isVimLoaded) {
		// VS Code can't unload an extension.
		alert('Please reload the page to disable vim.');
	}
};
