/** Node globals that pyright-internal touches, reduced to what it reads. Injected by esbuild. */

export const process = {
	env: {} as Record<string, string | undefined>,
	execArgv: [] as string[],
	platform: 'linux',
	cwd: () => '/'
};

// pyright only uses Buffer to force V8 to copy a sliced string, so that a cached name does not
// retain the whole source text it was cut from. JSON does the same job here.
export const Buffer = {
	from: (value: string) => ({ toString: () => JSON.parse(JSON.stringify(value)) as string })
};

const global = globalThis;
export { global };
