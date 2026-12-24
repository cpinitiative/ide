package javalite;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.CompletionContext;
import org.eclipse.jdt.core.CompletionProposal;
import org.eclipse.jdt.core.CompletionRequestor;
import org.eclipse.jdt.core.Signature;
import org.eclipse.jdt.core.compiler.CharOperation;
import org.eclipse.jdt.internal.codeassist.CompletionEngine;
import org.eclipse.jdt.internal.codeassist.InternalCompletionProposal;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.env.IBinaryMethod;
import org.eclipse.jdt.internal.compiler.lookup.Binding;
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding;
import org.eclipse.jdt.internal.compiler.lookup.TypeIds;

/** Runs the Eclipse completion engine and turns its proposals into LSP completion items. */
final class Completion extends CompletionRequestor {
	/** Longer lists are cut and marked incomplete, which makes the client ask again as the user types on. */
	private static final int MAX_ITEMS = 120;

	/** Expansions for names people type, offered where a statement can start. */
	private static final String[][] TEMPLATES = {
			{"sysout", "System.out.println(${0});", "print to standard out"},
			{"fori", "for (int ${1:i} = 0; ${1:i} < ${2:n}; ${1:i}++) {\n\t${0}\n}", "count from 0"},
			{"foreach", "for (${1:int} ${2:x} : ${3:xs}) {\n\t${0}\n}", "iterate over an array or collection"},
			{"ifelse", "if (${1:condition}) {\n\t${2}\n} else {\n\t${0}\n}", "if-else statement"},
			{"while", "while (${1:condition}) {\n\t${0}\n}", "while loop"},
	};
	private static final String[][] MEMBER_TEMPLATES = {
			{"main", "public static void main(String[] args) {\n\t${0}\n}", "main method"},
	};

	/** @param rank orders items of the same relevance, lowest first */
	private record Item(int relevance, int rank, Map<String, Object> json) {
		int argumentCount() {
			String arguments = (String) Json.get(this.json, "labelDetails", "detail");
			return arguments == null || arguments.equals("()") ? 0 : arguments.split(" \\w+[,)]").length;
		}
	}

	private final ApiArchive api;
	private final TextDocument document;
	private final int offset;
	private final Imports imports;
	private final List<CompletionProposal> proposals = new ArrayList<>();
	private CompletionContext context = new CompletionContext();

	private Completion(ApiArchive api, TextDocument document, int offset) {
		this.api = api;
		this.document = document;
		this.offset = offset;
		this.imports = new Imports(document);
		setIgnored(CompletionProposal.POTENTIAL_METHOD_DECLARATION, true);
		for (int kind : new int[] {CompletionProposal.CONSTRUCTOR_INVOCATION, CompletionProposal.ANONYMOUS_CLASS_CONSTRUCTOR_INVOCATION})
			setAllowsRequiredProposals(kind, CompletionProposal.TYPE_REF, true);
	}

	static Map<String, Object> complete(ApiArchive api, TextDocument document, int offset, IProgressMonitor monitor) {
		Completion completion = new Completion(api, document, offset);
		completion.run(monitor);
		return completion.result();
	}

	/** The methods or constructors callable at the offset, which is just after an opening parenthesis. */
	static List<CompletionProposal> callables(ApiArchive api, TextDocument document, int offset, IProgressMonitor monitor) {
		Completion completion = new Completion(api, document, offset);
		completion.run(monitor);
		completion.proposals.removeIf(p -> p.getKind() != CompletionProposal.METHOD_REF && p.getKind() != CompletionProposal.CONSTRUCTOR_INVOCATION
				&& p.getKind() != CompletionProposal.ANONYMOUS_CLASS_CONSTRUCTOR_INVOCATION
				// Inside empty parentheses the engine offers the arguments too; those have a non-empty completion.
				|| p.getCompletion().length > 0 && !CharOperation.equals(p.getCompletion(), new char[] {')'}));
		return completion.proposals;
	}

	private void run(IProgressMonitor monitor) {
		Environment environment = new Environment(this.api, monitor);
		CompletionEngine engine = new CompletionEngine(environment, this, Environment.OPTIONS, environment, null, monitor);
		// Otherwise "Lis" also offers everything with "lis" somewhere inside. Only a system property controls this.
		engine.options.substringMatch = false;
		engine.complete(Analyzer.unit(this.document.text()), this.offset, 0, null);
	}

	@Override
	public void acceptContext(CompletionContext value) {
		this.context = value;
	}

	@Override
	public void accept(CompletionProposal proposal) {
		this.proposals.add(proposal);
	}

	private Map<String, Object> result() {
		List<Item> items = new ArrayList<>();
		for (CompletionProposal proposal : this.proposals) {
			Item item = item((InternalCompletionProposal) proposal);
			if (item != null) items.add(item);
		}
		addTemplates(items);
		items.sort(Comparator.comparingInt((Item i) -> -i.relevance).thenComparingInt(i -> i.rank)
				.thenComparing(i -> (String) i.json.get("label"))
				// Simple overloads first
				.thenComparingInt(Item::argumentCount));
		List<Object> json = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		for (Item item : items) {
			// The same member can be reached twice, for example through two interfaces.
			if (!seen.add(item.json.get("label") + " " + item.json.get("labelDetails") + item.json.get("kind"))) continue;
			if (json.size() == MAX_ITEMS) break;
			String index = Integer.toString(1000 + json.size());
			item.json.put("sortText", index);
			json.add(item.json);
		}
		return Json.object("isIncomplete", json.size() == MAX_ITEMS, "items", json);
	}

	private void addTemplates(List<Item> items) {
		int location = this.context.getTokenLocation();
		String[][] templates = (location & CompletionContext.TL_STATEMENT_START) != 0 ? TEMPLATES
				: (location & CompletionContext.TL_MEMBER_START) != 0 ? MEMBER_TEMPLATES : new String[0][];
		String token = this.context.getToken() == null ? "" : new String(this.context.getToken());
		if (token.isEmpty()) return;
		for (String[] template : templates) {
			if (!template[0].startsWith(token)) continue;
			items.add(new Item(45, 0, Json.object("label", template[0], "labelDetails", Json.object("description", template[2]), "kind", 15,
					"insertTextFormat", 2, "textEdit", edit(this.context.getTokenStart(), this.context.getTokenEnd() + 1, template[1]))));
		}
	}

	// Kinds from the LSP specification.
	private static final int METHOD = 2;
	private static final int CONSTRUCTOR = 4;
	private static final int FIELD = 5;
	private static final int VARIABLE = 6;
	private static final int CLASS = 7;
	private static final int INTERFACE = 8;
	private static final int MODULE = 9;
	private static final int ENUM = 13;
	private static final int KEYWORD = 14;
	private static final int REFERENCE = 18;
	private static final int ENUM_MEMBER = 20;

	private Item item(InternalCompletionProposal p) {
		String text = new String(p.getCompletion());
		switch (p.getKind()) {
			case CompletionProposal.METHOD_REF:
			case CompletionProposal.METHOD_NAME_REFERENCE:
				return method(p, text);
			case CompletionProposal.CONSTRUCTOR_INVOCATION:
			case CompletionProposal.ANONYMOUS_CLASS_CONSTRUCTOR_INVOCATION:
				return constructor(p);
			case CompletionProposal.METHOD_DECLARATION:
				return override(p);
			case CompletionProposal.TYPE_REF:
				return type(p, text);
			case CompletionProposal.LAMBDA_EXPRESSION:
				return lambda(p);
			case CompletionProposal.FIELD_REF: {
				int kind = (p.getFlags() & ClassFileConstants.AccEnum) != 0 ? ENUM_MEMBER : FIELD;
				Item item = simple(p, kind, new String(p.getName()), Labels.type(p.getSignature()), text);
				if (p.getBinding() instanceof FieldBinding field && field.declaringClass != null) document(item, field.declaringClass, field);
				return item;
			}
			case CompletionProposal.LOCAL_VARIABLE_REF:
			case CompletionProposal.VARIABLE_DECLARATION:
				return simple(p, VARIABLE, text, p.getSignature() == null ? "" : Labels.type(p.getSignature()), text);
			case CompletionProposal.KEYWORD:
				return simple(p, KEYWORD, text, "", text);
			case CompletionProposal.LABEL_REF:
				return simple(p, REFERENCE, text, "", text);
			case CompletionProposal.PACKAGE_REF: {
				// In an import the engine appends ".*;".
				String name = new String(p.getDeclarationSignature());
				return simple(p, MODULE, name, "", text.endsWith(".*;") ? name + ".${0:*};" : text);
			}
			default:
				return null;
		}
	}

	private Map<String, Object> edit(int start, int end, String text) {
		return Json.object("range", this.document.range(start, end), "newText", text);
	}

	private Item simple(CompletionProposal p, int kind, String label, String description, String text) {
		Map<String, Object> json = Json.object("label", label, "kind", kind);
		if (!description.isEmpty()) json.put("labelDetails", Json.object("description", description));
		if (text.contains("${")) json.put("insertTextFormat", 2);
		json.put("textEdit", edit(p.getReplaceStart(), p.getReplaceEnd(), text));
		return new Item(p.getRelevance(), 0, json);
	}

	/** Lets the client ask for the item's Javadoc, see {@link Session}. */
	private static void document(Item item, String binaryName, String member) {
		item.json.put("data", Json.object("type", binaryName, "member", member));
	}

	private static void document(Item item, ReferenceBinding type, Binding member) {
		if (type.isBinaryBinding()) document(item, Labels.binaryName(type), Labels.docKey(member));
	}

	private Item method(InternalCompletionProposal p, String text) {
		char[] signature = p.getSignature();
		char[][] names = p.getBinding() instanceof MethodBinding method ? Labels.parameterNames(method) : null;
		boolean isVoid = Signature.getReturnType(signature).length == 1 && Signature.getReturnType(signature)[0] == Signature.C_VOID;
		boolean hasArguments = Signature.getParameterCount(signature) > 0;
		if (text.endsWith(")")) {
			text = text.substring(0, text.lastIndexOf('(')) + arguments(signature, names);
			// Kept out of expressions: "x -> list.clear()" inside a call must not get a semicolon.
			if (isVoid && restOfLine().isEmpty() && CallSite.find(this.document.text(), this.offset) == null) text += ";";
		} else {
			hasArguments = false;
		}
		Item item = simple(p, METHOD, new String(p.getName()), "", text);
		item.json.put("labelDetails", Json.object("detail", Labels.parameters(signature, names, Labels.isVarargs(p.getFlags())),
				"description", Labels.type(Signature.getReturnType(signature))));
		if (hasArguments) {
			item.json.put("insertTextFormat", 2);
			item.json.put("command", PARAMETER_HINTS);
		}
		if (p.getBinding() instanceof MethodBinding method) {
			document(item, method.original().declaringClass, method);
			// Everything has a wait() and a hashCode(), hardly anyone wants them.
			if (method.declaringClass.id == TypeIds.T_JavaLangObject) return new Item(item.relevance, 1, item.json);
		}
		return item;
	}

	private static final Map<String, Object> PARAMETER_HINTS = Json.object("title", "", "command", "editor.action.triggerParameterHints");

	private String restOfLine() {
		String text = this.document.text();
		int end = this.offset;
		while (end < text.length() && text.charAt(end) != '\n') end++;
		return text.substring(this.offset, end).strip();
	}

	private static String arguments(char[] signature, char[][] names) {
		StringBuilder out = new StringBuilder("(");
		for (int i = 0; i < Signature.getParameterCount(signature); i++)
			out.append(i > 0 ? ", ${" : "${").append(i + 1).append(':').append(Labels.name(names, i)).append('}');
		return out.append(')').toString();
	}

	private Item constructor(InternalCompletionProposal p) {
		boolean anonymous = p.getKind() == CompletionProposal.ANONYMOUS_CLASS_CONSTRUCTOR_INVOCATION;
		CompletionProposal type = p.getRequiredProposals() == null ? null : p.getRequiredProposals()[0];
		if (type == null) return null;
		String qualified = qualifiedName(p.getDeclarationSignature());
		String label = new String(p.getName());
		char[] signature = p.getSignature();
		ApiArchive.Entry entry = this.api.find(qualified.replace('.', '/'));
		IBinaryMethod declaration = entry == null ? null : Labels.constructor(entry.read(), signature);
		char[][] names = declaration == null ? p.findParameterNames(null) : declaration.getArgumentNames();

		StringBuilder text = new StringBuilder();
		Map<String, Object> importEdit = reference(type, new String(type.getCompletion()), qualified, text);
		boolean followedByArguments = new String(p.getCompletion()).isEmpty();
		if (isGeneric(p, qualified) && !this.document.text().startsWith("<", p.getReplaceEnd())) text.append("<>");
		if (!followedByArguments) {
			text.append(arguments(signature, names));
			if (anonymous) text.append(" {\n\t${0}\n}");
		}
		Item item = simple(type, CONSTRUCTOR, label, anonymous ? "anonymous class" : packageOf(qualified), text.toString());
		Object description = Json.get(item.json, "labelDetails", "description");
		item.json.put("labelDetails", Json.object("detail", Labels.parameters(signature, names, Labels.isVarargs(p.getFlags())), "description", description));
		item.json.put("insertTextFormat", 2);
		if (importEdit != null) item.json.put("additionalTextEdits", List.of(importEdit));
		if (entry != null) document(item, entry.binaryName, declaration == null ? "" : Labels.docKey(declaration));
		if (!anonymous && !followedByArguments && Signature.getParameterCount(signature) > 0) item.json.put("command", PARAMETER_HINTS);
		// People rarely write "new List() {...}": put that after all classes that fit.
		return new Item(p.getRelevance() - (anonymous ? 40 : 0), rank(qualified), item.json);
	}

	private boolean isGeneric(InternalCompletionProposal p, String qualified) {
		if (p.getBinding() instanceof MethodBinding method && method.declaringClass.original() instanceof ReferenceBinding type)
			return type.typeVariables().length > 0;
		ApiArchive.Entry entry = this.api.find(qualified.replace('.', '/'));
		if (entry == null) return false;
		char[] signature = entry.read().getGenericSignature();
		return signature != null && signature[0] == Signature.C_GENERIC_START;
	}

	/** Dotted name of the generic type in the signature. */
	private static String qualifiedName(char[] signature) {
		return new String(Signature.toCharArray(Signature.getTypeErasure(signature))).replace('$', '.');
	}

	private static String packageOf(String qualified) {
		return qualified.substring(0, Math.max(qualified.lastIndexOf('.'), 0));
	}

	/** Orders equally relevant types, after variables and methods: people mean java.util.List, not java.lang.ModuleLayer. */
	private static int rank(String qualified) {
		return switch (packageOf(qualified)) {
			case "java.util", "java.io", "" -> 2;
			case "java.lang", "java.math", "java.util.stream", "java.util.function" -> 3;
			default -> 4;
		};
	}

	/**
	 * Appends the text that refers to a type, preferring the simple name.
	 *
	 * @param completion the engine's suggestion, qualified if the type is neither imported nor nested here
	 * @return the import this needs, or null
	 */
	private Map<String, Object> reference(CompletionProposal type, String completion, String qualified, StringBuilder text) {
		boolean typedQualifier = this.document.text().substring(type.getReplaceStart(), type.getReplaceEnd()).contains(".");
		if (typedQualifier || !completion.equals(qualified) || !completion.contains(".")
				|| (this.context.getTokenLocation() & CompletionContext.TL_IN_IMPORT) != 0 || this.imports.conflicts(qualified)) {
			text.append(completion);
			return null;
		}
		text.append(completion, completion.lastIndexOf('.') + 1, completion.length());
		return this.imports.contains(qualified) ? null : this.imports.add(qualified);
	}

	private Item type(InternalCompletionProposal p, String completion) {
		int flags = p.getFlags();
		int kind = (flags & ClassFileConstants.AccInterface) != 0 ? INTERFACE : (flags & ClassFileConstants.AccEnum) != 0 ? ENUM : CLASS;
		if (Signature.getTypeSignatureKind(p.getSignature()) == Signature.TYPE_VARIABLE_SIGNATURE)
			return simple(p, 25, completion, "", completion);
		String qualified = qualifiedName(p.getSignature());
		StringBuilder text = new StringBuilder();
		Map<String, Object> importEdit = reference(p, completion, qualified, text);
		Item item = simple(p, kind, qualified.substring(qualified.lastIndexOf('.') + 1), packageOf(qualified), text.toString());
		if (importEdit != null) item.json.put("additionalTextEdits", List.of(importEdit));
		String binaryName = new String(Signature.toCharArray(Signature.getTypeErasure(p.getSignature()))).replace('.', '/');
		if (this.api.find(binaryName) != null) document(item, binaryName, "");
		return new Item(item.relevance, rank(qualified), item.json);
	}

	private Item override(InternalCompletionProposal p) {
		if (!(p.getBinding() instanceof MethodBinding method)) return null;
		char[][] names = Labels.parameterNames(method);
		StringBuilder body = new StringBuilder("${0}");
		if (!method.isAbstract()) {
			body = new StringBuilder(method.returnType.id == TypeIds.T_void ? "super." : "return super.");
			body.append(method.selector).append('(');
			for (int i = 0; names != null && i < names.length; i++) body.append(i > 0 ? ", " : "").append(names[i]);
			body.append(");${0}");
		}
		String declaration = new String(p.getCompletion());
		// The engine has already written its own names into the text.
		for (int i = 0; names != null && i < names.length; i++)
			declaration = declaration.replaceFirst("\\barg" + i + "\\b", java.util.regex.Matcher.quoteReplacement(new String(names[i])));
		String text = (lineHasOverride() ? "" : "@Override\n") + declaration.replace("$", "\\$") + " {\n\t" + body + "\n}";
		Item item = simple(p, METHOD, new String(p.getName()), "", text);
		item.json.put("labelDetails", Json.object("detail", Labels.parameters(p.getSignature(), names, Labels.isVarargs(p.getFlags())),
				"description", "override in " + Labels.type(method.declaringClass)));
		document(item, method.original().declaringClass, method);
		return item;
	}

	private boolean lineHasOverride() {
		String before = this.document.text().substring(0, this.context.getTokenStart() < 0 ? this.offset : this.context.getTokenStart());
		int annotation = before.lastIndexOf("@Override");
		return annotation >= 0 && before.substring(annotation + 9).matches("[\\s\\w]*");
	}

	private Item lambda(InternalCompletionProposal p) {
		char[][] names = p.getBinding() instanceof MethodBinding method ? Labels.parameterNames(method) : null;
		char[] signature = p.getSignature();
		int count = Signature.getParameterCount(signature);
		String parameters = arguments(signature, names);
		if (count == 1) parameters = parameters.substring(1, parameters.length() - 1);
		Item item = simple(p, METHOD, parameters.replaceAll("\\$\\{\\d+:(\\w+)}", "$1") + " ->", Labels.type(Signature.getReturnType(signature)),
				parameters + " -> ${0}");
		item.json.put("filterText", names == null || names.length == 0 ? "()" : new String(names[0]));
		return item;
	}
}
