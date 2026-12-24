import type { Dirent, ReadStream, WriteStream } from 'fs';
import { type FileSystem, type Stats, VirtualDirent } from 'pyright-internal/common/fileSystem';
import type { FileWatcher } from 'pyright-internal/common/fileWatcher';
import { Uri } from 'pyright-internal/common/uri/uri';
import { UriEx } from 'pyright-internal/common/uri/uriUtils';

/** Where the archive's `typeshed-fallback/` and `python/` directories appear to live. */
export const ROOT = '/pyright';

function readOnly(): never {
	throw new Error('EROFS: read-only file system');
}

function notFound(uri: Uri): never {
	throw Object.assign(new Error(`ENOENT: no such file or directory, '${uri}'`), { code: 'ENOENT' });
}

/**
 * Read-only file system over the archive written by build.mjs: a little-endian u32 giving the
 * length of a JSON index `[path, byteLength][]`, the index itself, then the file contents back to
 * back. Files stay as undecoded bytes until pyright asks for them, which for a typical program is
 * a few dozen of the several hundred stubs.
 */
export class ArchiveFileSystem implements FileSystem {
	private readonly _files = new Map<string, Uint8Array>();
	private readonly _directories = new Map<string, Map<string, Dirent>>();
	private readonly _decoder = new TextDecoder();

	constructor(archive: Uint8Array) {
		const indexLength = new DataView(archive.buffer, archive.byteOffset).getUint32(0, true);
		let offset = 4 + indexLength;
		const index = JSON.parse(this._decoder.decode(archive.subarray(4, offset)));
		for (const [path, length] of index as [string, number][]) {
			this._addFile(`${ROOT}/${path}`, archive.subarray(offset, (offset += length)));
		}
	}

	existsSync(uri: Uri) {
		const path = uri.getFilePath();
		return this._files.has(path) || this._directories.has(path);
	}

	statSync(uri: Uri): Stats {
		const path = uri.getFilePath();
		const file = this._files.get(path);
		if (!file && !this._directories.has(path)) notFound(uri);
		return {
			size: file?.length ?? 0,
			mtimeMs: 0,
			ctimeMs: 0,
			isFile: () => !!file,
			isDirectory: () => !file,
			isBlockDevice: () => false,
			isCharacterDevice: () => false,
			isSymbolicLink: () => false,
			isFIFO: () => false,
			isSocket: () => false
		};
	}

	readdirEntriesSync(uri: Uri): Dirent[] {
		return [...(this._directories.get(uri.getFilePath()) ?? notFound(uri)).values()];
	}

	readdirSync(uri: Uri) {
		return this.readdirEntriesSync(uri).map((entry) => entry.name);
	}

	readFileSync(uri: Uri, encoding?: null): Buffer;
	readFileSync(uri: Uri, encoding: BufferEncoding): string;
	readFileSync(uri: Uri, encoding?: BufferEncoding | null): string | Buffer {
		const bytes = this._files.get(uri.getFilePath()) ?? notFound(uri);
		return encoding ? this._decoder.decode(bytes) : (bytes as Buffer);
	}

	async readFile(uri: Uri) {
		return this.readFileSync(uri);
	}

	async readFileText(uri: Uri) {
		return this.readFileSync(uri, 'utf8');
	}

	getModulePath() {
		return UriEx.file(ROOT);
	}

	realpathSync(uri: Uri) {
		return uri;
	}

	realCasePath(uri: Uri) {
		return uri;
	}

	chdir() {}

	isMappedUri() {
		return false;
	}

	getOriginalUri(uri: Uri) {
		return uri;
	}

	getMappedUri(uri: Uri) {
		return uri;
	}

	isInZip() {
		return false;
	}

	createFileSystemWatcher(): FileWatcher {
		return { close() {} };
	}

	mapDirectory = readOnly;
	mkdirSync = readOnly;
	writeFileSync = readOnly;
	unlinkSync = readOnly;
	rmdirSync = readOnly;
	copyFileSync = readOnly;
	createReadStream: () => ReadStream = readOnly;
	createWriteStream: () => WriteStream = readOnly;

	private _addFile(path: string, contents: Uint8Array) {
		this._files.set(path, contents);
		this._addEntry(path, true);
	}

	private _addEntry(path: string, isFile: boolean) {
		const slash = path.lastIndexOf('/');
		const parent = path.slice(0, slash);
		const name = path.slice(slash + 1);
		let entries = this._directories.get(parent);
		if (!entries) {
			this._directories.set(parent, (entries = new Map()));
			if (parent) this._addEntry(parent, false);
		}
		if (!entries.has(name)) entries.set(name, new VirtualDirent(name, isFile, parent));
	}
}
