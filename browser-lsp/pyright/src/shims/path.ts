/** The subset of Node's `path` (POSIX flavour) that pyright-internal imports. */

export const sep = '/';

export const isAbsolute = (path: string) => path.startsWith('/');

export const basename = (path: string) => path.replace(/\/+$/, '').replace(/^.*\//, '');

export function extname(path: string) {
	const name = basename(path);
	const dot = name.lastIndexOf('.');
	return dot <= 0 ? '' : name.slice(dot);
}

export function normalize(path: string) {
	const absolute = isAbsolute(path);
	const parts: string[] = [];
	for (const part of path.split('/')) {
		if (part === '' || part === '.') continue;
		if (part === '..' && parts.length > 0 && parts[parts.length - 1] !== '..') parts.pop();
		else if (part !== '..' || !absolute) parts.push(part);
	}
	const joined = parts.join('/') + (parts.length > 0 && path.endsWith('/') ? '/' : '');
	return absolute ? '/' + joined : joined || '.';
}
