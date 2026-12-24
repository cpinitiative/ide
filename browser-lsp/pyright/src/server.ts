import type {
	CancellationToken,
	CodeAction,
	CodeActionParams,
	Command,
	Connection,
	InitializeParams
} from 'vscode-languageserver';
import { CodeActionKind } from 'vscode-languageserver';

import { CacheManager } from 'pyright-internal/analyzer/cacheManager';
import { ImportResolver } from 'pyright-internal/analyzer/importResolver';
import type { PythonPathResult } from 'pyright-internal/analyzer/pythonPathUtils';
import {
	ConfigOptions,
	PythonPlatform,
	SignatureDisplayType
} from 'pyright-internal/common/configOptions';
import { ConsoleWithLogLevel, LogLevel } from 'pyright-internal/common/console';
import { type Host, NoAccessHost } from 'pyright-internal/common/host';
import type { ServerSettings } from 'pyright-internal/common/languageServerInterface';
import type { ProgressReporter } from 'pyright-internal/common/progressReporter';
import { pythonVersion3_12 } from 'pyright-internal/common/pythonVersion';
import type { ServiceProvider } from 'pyright-internal/common/serviceProvider';
import { createServiceProvider } from 'pyright-internal/common/serviceProviderExtensions';
import { Uri } from 'pyright-internal/common/uri/uri';
import { UriEx } from 'pyright-internal/common/uri/uriUtils';
import { LanguageServerBase } from 'pyright-internal/languageServerBase';
import { CodeActionProvider } from 'pyright-internal/languageService/codeActionProvider';

import { SlicedAnalyzerService } from './analysis';
import { type ArchiveFileSystem, ROOT } from './files';

/** Answers the questions pyright would otherwise ask a Python interpreter. */
class JudgeHost extends NoAccessHost {
	override getPythonSearchPaths(): PythonPathResult {
		return { paths: [UriEx.file(`${ROOT}/python`)], prefix: undefined };
	}

	override getPythonVersion() {
		return pythonVersion3_12;
	}

	override getPythonPlatform() {
		return PythonPlatform.Linux;
	}
}

/** Same behaviour as upstream's PyrightServer, minus everything that needs an operating system. */
export class BrowserPyrightServer extends LanguageServerBase {
	constructor(
		connection: Connection,
		version: string,
		files: ArchiveFileSystem,
		private readonly _whenIdle: SlicedAnalyzerService['whenIdle']
	) {
		const console = new ConsoleWithLogLevel(connection.console);
		// Otherwise pyright greets the client before it has initialized the connection.
		console.level = LogLevel.Warn;
		super(
			{
				productName: 'Pyright',
				rootDirectory: files.getModulePath(),
				version,
				serviceProvider: createServiceProvider(
					files,
					{ isCaseSensitive: () => true },
					console,
					new CacheManager()
				),
				fileWatcherHandler: { onFileChange() {} },
				// A single open file is checked in one go; this only decides when the pass that
				// follows it runs, so the exact value does not matter.
				maxAnalysisTimeInForeground: { openFilesTimeInMs: 50, noOpenFilesTimeInMs: 200 },
				supportedCodeActions: [CodeActionKind.QuickFix, CodeActionKind.SourceOrganizeImports]
			},
			connection
		);
	}

	/** Upstream's defaults, which are what production runs with: the IDE has no pyright settings. */
	async getSettings(): Promise<ServerSettings> {
		return {
			openFilesOnly: true,
			useLibraryCodeForTypes: true,
			typeCheckingMode: 'standard',
			diagnosticSeverityOverrides: {},
			logLevel: LogLevel.Warn,
			autoSearchPaths: true,
			autoImportCompletions: true,
			functionSignatureDisplay: SignatureDisplayType.formatted
		};
	}

	createBackgroundAnalysis() {
		return undefined;
	}

	override createAnalyzerService(name: string) {
		const service = new SlicedAnalyzerService(name, this.serviceProvider, {
			console: this.console,
			hostFactory: () => this.createHost(),
			importResolverFactory: (...args) => this.createImportResolver(...args),
			maxAnalysisTime: this.serverOptions.maxAnalysisTimeInForeground,
			shouldRunAnalysis: () => true
		});
		service.whenIdle = this._whenIdle;
		service.setCompletionCallback((results) =>
			this.onAnalysisCompletedHandler(service.fs, results)
		);
		return service;
	}

	protected override async initialize(
		params: InitializeParams,
		supportedCommands: string[],
		supportedCodeActions: string[]
	) {
		// Pulled diagnostics are computed inside the request, on every keystroke and in one
		// uninterruptible go. Upstream has a background thread for that; here it would hold up
		// completions, so diagnostics are pushed when the user pauses.
		const initializationOptions = {
			...(params.initializationOptions as object | undefined),
			disablePullDiagnostics: true
		};
		return super.initialize(
			{ ...params, initializationOptions },
			supportedCommands,
			supportedCodeActions
		);
	}

	protected override createHost(): Host {
		return new JudgeHost();
	}

	protected override createImportResolver(
		serviceProvider: ServiceProvider,
		options: ConfigOptions,
		host: Host
	) {
		return new ImportResolver(serviceProvider, options, host);
	}

	protected override async executeCodeAction(
		params: CodeActionParams,
		token: CancellationToken
	): Promise<(Command | CodeAction)[] | undefined | null> {
		this.recordUserInteractionTime();
		const uri = Uri.parse(params.textDocument.uri, this.serviceProvider);
		const workspace = await this.getWorkspaceForFile(uri);
		return CodeActionProvider.getCodeActionsForPosition(
			workspace,
			uri,
			params.range,
			params.context.only,
			token
		);
	}

	// No commands are advertised, so none should arrive.
	protected override async executeCommand() {}

	protected override isLongRunningCommand() {
		return false;
	}

	protected override isRefactoringCommand() {
		return false;
	}

	/** Checking one file is too short to be worth a progress indicator. */
	protected override createProgressReporter(): ProgressReporter {
		return {
			isEnabled: () => false,
			isDisplayingProgress: () => false,
			begin() {},
			report() {},
			end() {}
		};
	}
}
