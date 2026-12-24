package javalite;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.jdt.core.CompletionProposal;
import org.eclipse.jdt.core.Signature;
import org.eclipse.jdt.core.compiler.InvalidInputException;
import org.eclipse.jdt.internal.codeassist.InternalCompletionProposal;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.lookup.Binding;
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding;
import org.eclipse.jdt.internal.compiler.parser.Scanner;

/**
 * One client of the language server: LSP messages in, LSP messages out. Not thread-safe; the host
 * decides where and when it runs, and calls {@link #publishDiagnostics} when the user pauses.
 */
public final class Session {
	/** Contest programs are far smaller. Larger files are only synchronized. */
	private static final int MAX_LENGTH = 200_000;
	/** The compiler recurses on nested code, and the size of nested types is quadratic. */
	private static final int MAX_NESTING = 200;
	private static final int MAX_DOCUMENTS = 8;

	private static final class OpenFile {
		final TextDocument document;
		/** Null when the text has changed since. */
		Analysis analysis;
		boolean published;
		/** Signature help is asked for after every comma; the methods stay the same. */
		CallSite callSite;
		String callText;
		List<Object> callSignatures;

		OpenFile(TextDocument document) {
			this.document = document;
		}
	}

	private final ApiArchive api;
	private final Docs docs;
	private final Consumer<String> output;
	private final BooleanSupplier canceled;
	private final Map<String, OpenFile> files = new HashMap<>();

	/**
	 * @param docs may be null
	 * @param canceled asked often; when it says true the current message is abandoned
	 */
	public Session(ApiArchive api, Docs docs, Consumer<String> output, BooleanSupplier canceled) {
		this.api = api;
		this.docs = docs;
		this.output = output;
		this.canceled = canceled;
	}

	/** Handles one parsed message, see {@link Json#parse}. Never throws because of its content. */
	public void receive(Object message) {
		Cancellation.during(this.canceled, () -> dispatch(message));
	}

	private void dispatch(Object message) {
		String method = (String) Json.get(message, "method");
		Object id = Json.get(message, "id");
		if (method == null) return; // a response; nothing is ever requested
		try {
			Object result = handle(method, Json.get(message, "params"));
			if (id != null) send(Json.object("jsonrpc", "2.0", "id", id, "result", result));
		} catch (OperationCanceledException e) {
			fail(id, -32800, "Canceled");
		} catch (UnsupportedOperationException e) {
			fail(id, -32601, "Unsupported: " + method);
		} catch (RuntimeException | StackOverflowError e) {
			// Compiler bugs on odd input surface here; the next edit usually gets past them. Clients pop up a message for
			// all errors but "content modified", which means the same to them as no result.
			StackTraceElement[] trace = e.getStackTrace();
			fail(id, -32801, method + ": " + e + String.join("", Arrays.stream(trace).limit(5).map(frame -> " at " + frame).toList()));
		}
	}

	private void fail(Object id, int code, String message) {
		if (id != null) send(Json.object("jsonrpc", "2.0", "id", id, "error", Json.object("code", code, "message", message)));
	}

	private void send(Map<String, Object> message) {
		this.output.accept(Json.write(message));
	}

	/** Whether {@link #publishDiagnostics} has anything to do. */
	public boolean hasUnpublishedChanges() {
		for (OpenFile file : this.files.values()) if (!file.published) return true;
		return false;
	}

	public void publishDiagnostics() {
		Cancellation.during(this.canceled, this::analyzeAndPublish);
	}

	private void analyzeAndPublish() {
		for (OpenFile file : this.files.values()) {
			if (file.published) continue;
			file.published = true;
			List<Object> diagnostics = List.of();
			try {
				diagnostics = analysis(file).diagnostics();
			} catch (RuntimeException | StackOverflowError e) {
				// Better none than outdated ones.
			}
			send(Json.object("jsonrpc", "2.0", "method", "textDocument/publishDiagnostics", "params",
					Json.object("uri", file.document.uri, "diagnostics", diagnostics)));
		}
	}

	private Object handle(String method, Object params) {
		switch (method) {
			case "initialize":
				return Json.object("capabilities", capabilities(), "serverInfo", Json.object("name", "java-lite"));
			case "initialized", "exit", "$/cancelRequest", "$/setTrace", "workspace/didChangeConfiguration", "textDocument/didSave":
				return null;
			case "shutdown":
				this.files.clear();
				return null;
			case "textDocument/didOpen": {
				String uri = (String) Json.get(params, "textDocument", "uri");
				if (this.files.size() == MAX_DOCUMENTS) this.files.remove(this.files.keySet().iterator().next());
				this.files.put(uri, new OpenFile(new TextDocument(uri, (String) Json.get(params, "textDocument", "text"))));
				return null;
			}
			case "textDocument/didChange": {
				OpenFile file = file(params);
				file.document.apply((List<?>) Json.get(params, "contentChanges"));
				file.analysis = null;
				file.published = false;
				return null;
			}
			case "textDocument/didClose":
				this.files.remove(Json.get(params, "textDocument", "uri"));
				return null;
			case "completionItem/resolve":
				return resolve(params);
			default:
				if (!method.startsWith("textDocument/")) throw new UnsupportedOperationException();
		}
		OpenFile file = file(params);
		TextDocument document = file.document;
		if (isExcessive(document.text())) return null;
		int offset = Json.get(params, "position") == null ? 0 : document.offset(Json.get(params, "position"));
		return switch (method) {
			case "textDocument/completion" -> Completion.complete(this.api, document, offset, this.canceled::getAsBoolean);
			case "textDocument/signatureHelp" -> signatureHelp(file, offset);
			case "textDocument/hover" -> hover(document, offset);
			case "textDocument/documentSymbol" -> analysis(file).outline();
			case "textDocument/definition" -> locations(file, offset, true);
			case "textDocument/references" -> locations(file, offset, false);
			case "textDocument/documentHighlight" -> highlights(file, offset);
			case "textDocument/semanticTokens/full" -> semanticTokens(file);
			case "textDocument/codeAction" -> codeActions(document, params);
			default -> throw new UnsupportedOperationException();
		};
	}

	private static Map<String, Object> capabilities() {
		return Json.object(
				"textDocumentSync", Json.object("openClose", true, "change", 2),
				"completionProvider", Json.object("triggerCharacters", List.of(".", ":", "@"), "resolveProvider", true),
				"signatureHelpProvider", Json.object("triggerCharacters", List.of("(", ",")),
				"hoverProvider", true, "definitionProvider", true, "referencesProvider", true, "documentHighlightProvider", true,
				"documentSymbolProvider", true, "codeActionProvider", Json.object("codeActionKinds", List.of("quickfix")),
				"semanticTokensProvider", Json.object("full", true, "legend",
						Json.object("tokenTypes", Symbols.KINDS, "tokenModifiers", Symbols.MODIFIERS)));
	}

	private OpenFile file(Object params) {
		OpenFile file = this.files.get(Json.get(params, "textDocument", "uri"));
		if (file == null) throw new IllegalArgumentException("File is not open");
		return file;
	}

	private Analysis analysis(OpenFile file) {
		if (file.analysis == null) {
			file.analysis = isExcessive(file.document.text()) ? new Analysis(List.of(), List.of(), List.of())
					: Analysis.of(Analyzer.analyze(this.api, file.document.text(), this.canceled::getAsBoolean), file.document);
		}
		return file.analysis;
	}

	private static boolean isExcessive(String text) {
		if (text.length() > MAX_LENGTH) return true;
		// Tokens rather than characters: strings, comments and "1 << 3" nest nothing.
		Scanner scanner = Imports.scanner(text);
		int brackets = 0;
		int typeArguments = 0;
		int last = -1;
		while (scanner.currentPosition > last) {
			last = scanner.currentPosition;
			try {
				switch (scanner.getNextToken()) {
					case TokenNameLPAREN, TokenNameLBRACKET, TokenNameLBRACE -> {
						if (++brackets > MAX_NESTING) return true;
					}
					case TokenNameRPAREN, TokenNameRBRACKET, TokenNameRBRACE -> brackets = Math.max(brackets - 1, 0);
					case TokenNameLESS -> {
						if (++typeArguments > MAX_NESTING) return true;
					}
					// "i < n;" opens nothing.
					case TokenNameGREATER, TokenNameRIGHT_SHIFT, TokenNameUNSIGNED_RIGHT_SHIFT, TokenNameSEMICOLON -> typeArguments = 0;
					case TokenNameEOF -> {
						return false;
					}
					default -> { }
				}
			} catch (InvalidInputException e) {
				// An unterminated literal, for example. The scanner has moved past it.
			}
		}
		return false;
	}

	// Names

	private static Symbols.Use useAt(Analysis analysis, int offset) {
		for (Symbols.Use use : analysis.uses()) if (use.start() <= offset && offset <= use.end()) return use;
		return null;
	}

	private List<Object> locations(OpenFile file, int offset, boolean declarations) {
		List<Object> locations = new ArrayList<>();
		Analysis analysis = analysis(file);
		Symbols.Use target = useAt(analysis, offset);
		if (target == null) return locations;
		for (Symbols.Use use : analysis.uses())
			if (use.symbol() == target.symbol() && (use.isDeclaration() || !declarations))
				locations.add(Json.object("uri", file.document.uri, "range", file.document.range(use.start(), use.end())));
		return locations;
	}

	private List<Object> highlights(OpenFile file, int offset) {
		List<Object> highlights = new ArrayList<>();
		for (Object location : locations(file, offset, false)) highlights.add(Json.object("range", Json.get(location, "range"), "kind", 1));
		return highlights;
	}

	private Map<String, Object> semanticTokens(OpenFile file) {
		List<Object> data = new ArrayList<>();
		int line = 0;
		int column = 0;
		for (Symbols.Use use : analysis(file).uses()) {
			int useLine = file.document.offsetLine(use.start());
			int useColumn = use.start() - file.document.lineStart(useLine);
			data.add(useLine - line);
			data.add(useLine == line ? useColumn - column : useColumn);
			data.add(use.end() - use.start());
			data.add(use.kind());
			data.add(use.modifiers());
			line = useLine;
			column = useColumn;
		}
		return Json.object("data", data);
	}

	// Documentation

	private Object hover(TextDocument document, int offset) {
		Binding binding = Symbols.at(Analyzer.analyze(this.api, document.text(), this.canceled::getAsBoolean), offset);
		if (binding == null) return null;
		String text = "```java\n" + Labels.declaration(binding) + "\n```";
		ReferenceBinding type = binding instanceof MethodBinding method ? method.original().declaringClass
				: binding instanceof FieldBinding field ? field.original().declaringClass
				: binding instanceof ReferenceBinding reference ? reference : null;
		if (type != null && type.isBinaryBinding()) {
			String documentation = documentation(Labels.binaryName(type), Labels.docKey(binding));
			if (documentation != null) text += "\n\n" + documentation;
		}
		return Json.object("contents", Json.object("kind", "markdown", "value", text));
	}

	private Object resolve(Object item) {
		String type = (String) Json.get(item, "data", "type");
		if (type == null) return item;
		String documentation = documentation(type, (String) Json.get(item, "data", "member"));
		if (documentation == null) return item;
		Map<String, Object> result = new HashMap<>();
		((Map<?, ?>) item).forEach((key, value) -> result.put((String) key, value));
		result.put("documentation", Json.object("kind", "markdown", "value", documentation));
		return result;
	}

	/** The Javadoc of the member, or of the method it overrides. */
	private String documentation(String typeName, String member) {
		ApiArchive.Entry entry = this.docs == null ? null : this.api.find(typeName);
		if (entry == null) return null;
		String text = this.docs.find(typeName, member);
		if (text != null || !member.contains("(") || member.startsWith("<init>")) return text;
		ClassFileReader type = entry.read();
		if (type.getSuperclassName() != null) text = documentation(new String(type.getSuperclassName()), member);
		char[][] interfaces = type.getInterfaceNames();
		for (int i = 0; text == null && interfaces != null && i < interfaces.length; i++) text = documentation(new String(interfaces[i]), member);
		return text;
	}

	// Signature help

	private Object signatureHelp(OpenFile file, int offset) {
		String text = file.document.text();
		CallSite site = CallSite.find(text, offset);
		if (site == null) return null;
		String before = text.substring(0, site.open());
		if (file.callSite == null || file.callSite.open() != site.open() || !before.equals(file.callText)) {
			file.callSignatures = signatures(file.document, site.open());
			file.callSite = site;
			file.callText = before;
		}
		if (file.callSignatures.isEmpty()) return null;
		// The first one that takes this many arguments; the client keeps a choice the user makes.
		int active = 0;
		while (active < file.callSignatures.size() && !accepts(file.callSignatures.get(active), site.argument())) active++;
		return Json.object("signatures", file.callSignatures, "activeSignature", active == file.callSignatures.size() ? 0 : active,
				"activeParameter", site.argument());
	}

	private static boolean accepts(Object signature, int argument) {
		int count = ((List<?>) Json.get(signature, "parameters")).size();
		return argument < count || argument == 0 || ((String) Json.get(signature, "label")).contains("...");
	}

	private List<Object> signatures(TextDocument document, int open) {
		List<Object> signatures = new ArrayList<>();
		Set<String> seen = new java.util.HashSet<>();
		for (CompletionProposal proposal : Completion.callables(this.api, document, open, this.canceled::getAsBoolean)) {
			InternalCompletionProposal p = (InternalCompletionProposal) proposal;
			char[] signature = p.getSignature();
			char[][] names = p.getBinding() instanceof MethodBinding method ? Labels.parameterNames(method) : p.findParameterNames(null);
			String parameters = Labels.parameters(signature, names, Labels.isVarargs(p.getFlags()));
			String result = p.getKind() == CompletionProposal.METHOD_REF && !p.isConstructor() ? " : " + Labels.type(Signature.getReturnType(signature)) : "";
			String label = new String(p.getName()) + parameters + result;
			if (!seen.add(label)) continue;
			List<Object> ranges = new ArrayList<>();
			int start = p.getName().length + 1;
			int depth = 0;
			for (int i = start; Signature.getParameterCount(signature) > 0; i++) {
				char c = label.charAt(i);
				if (depth == 0 && (c == ',' || c == ')')) {
					ranges.add(Json.object("label", List.of(start, i)));
					start = i + 2;
					if (c == ')') break;
				}
				depth += c == '<' ? 1 : c == '>' ? -1 : 0;
			}
			Map<String, Object> json = Json.object("label", label, "parameters", ranges);
			if (p.getBinding() instanceof MethodBinding method && method.original().declaringClass.isBinaryBinding()) {
				String documentation = documentation(Labels.binaryName(method.original().declaringClass), Labels.docKey(method));
				if (documentation != null) json.put("documentation", Json.object("kind", "markdown", "value", documentation));
			}
			signatures.add(json);
		}
		signatures.sort(java.util.Comparator.comparingInt(s -> ((List<?>) Json.get(s, "parameters")).size()));
		return signatures;
	}

	// Quick fixes

	/** Offers imports for the unknown types among the given diagnostics. */
	private List<Object> codeActions(TextDocument document, Object params) {
		List<Object> actions = new ArrayList<>();
		if (!(Json.get(params, "context", "diagnostics") instanceof List<?> diagnostics)) return actions;
		for (Object diagnostic : diagnostics) {
			String message = (String) Json.get(diagnostic, "message");
			if (message == null || !message.contains(" cannot be resolved")) continue;
			Object range = Json.get(diagnostic, "range");
			char[] name = document.text().substring(document.offset(Json.get(range, "start")), document.offset(Json.get(range, "end"))).toCharArray();
			Imports imports = new Imports(document);
			for (ApiArchive.Entry entry : this.api.entries()) {
				if (!entry.common || !Arrays.equals(entry.simpleName, name)) continue;
				String qualified = entry.binaryName.replace('/', '.').replace('$', '.');
				if (imports.conflicts(qualified) || imports.contains(qualified)) continue;
				Map<String, Object> edit = Json.object("changes", Json.object(document.uri, List.of(imports.add(qualified))));
				Map<String, Object> action = Json.object("title", "Import '" + new String(name) + "' (" + new String(entry.packageName) + ")",
						"kind", "quickfix", "diagnostics", List.of(diagnostic), "edit", edit);
				// java.util.List before java.util.concurrent.anything
				if (new String(entry.packageName).equals("java.util")) actions.add(0, action);
				else actions.add(action);
			}
		}
		return actions;
	}
}
