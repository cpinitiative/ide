package javalite;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.internal.compiler.ast.ASTNode;
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.AbstractVariableDeclaration;
import org.eclipse.jdt.internal.compiler.ast.Argument;
import org.eclipse.jdt.internal.compiler.ast.ArrayInitializer;
import org.eclipse.jdt.internal.compiler.ast.ArrayReference;
import org.eclipse.jdt.internal.compiler.ast.Assignment;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.CompoundAssignment;
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ImportReference;
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration;
import org.eclipse.jdt.internal.compiler.ast.MessageSend;
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ReturnStatement;
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference;
import org.eclipse.jdt.internal.compiler.ast.Statement;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.ast.TypeReference;
import org.eclipse.jdt.internal.compiler.lookup.Binding;
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding;
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.ParameterizedTypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding;
import org.eclipse.jdt.internal.compiler.lookup.SourceTypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;
import org.eclipse.jdt.internal.compiler.parser.Scanner;
import org.eclipse.jdt.internal.compiler.parser.TerminalToken;

/** Changes that make an error go away, for the errors that are common in contest programs. */
final class QuickFixes {
	/** The problems that {@link #fix} knows. */
	private static final Set<Integer> FIXABLE = Set.of(IProblem.UndefinedType, IProblem.UndefinedName, IProblem.UnresolvedVariable,
			IProblem.UndefinedField, IProblem.UndefinedMethod, IProblem.NoMessageSendOnArrayType, IProblem.StaticMethodRequested,
			IProblem.NonStaticFieldFromStaticInvocation, IProblem.TypeMismatch, IProblem.ReturnTypeMismatch, IProblem.ParameterMismatch,
			IProblem.UnhandledException, IProblem.UnhandledExceptionOnAutoClose, IProblem.UninitializedLocalVariable,
			IProblem.ShouldReturnValue, IProblem.ShouldReturnValueHintMissingDefault, IProblem.VoidMethodReturnsValue, IProblem.UnusedImport);

	static final String ORGANIZE_IMPORTS = "source.organizeImports";

	private static final List<String> NUMBERS = List.of("byte", "short", "char", "int", "long", "float", "double");
	private static final Map<String, String> BOXES = Map.of("java.lang.Byte", "byte", "java.lang.Short", "short", "java.lang.Character", "char",
			"java.lang.Integer", "int", "java.lang.Long", "long", "java.lang.Float", "float", "java.lang.Double", "double");

	private final ApiArchive api;
	private final TextDocument document;
	private final String text;
	private final String newline;
	private final Function<String, CompilationUnitDeclaration> compiler;
	private final CompilationUnitDeclaration unit;
	private final Imports imports;
	private final List<Object> actions = new ArrayList<>();
	private final Set<String> titles = new HashSet<>();
	private List<String> missingImports;
	/** The one that is being fixed. */
	private Object diagnostic;

	private QuickFixes(ApiArchive api, TextDocument document, Function<String, CompilationUnitDeclaration> compiler) {
		this.api = api;
		this.document = document;
		this.text = document.text();
		this.newline = document.newline();
		this.compiler = compiler;
		this.unit = compiler.apply(this.text);
		this.imports = new Imports(document);
	}

	/**
	 * The answer to textDocument/codeAction. Clients ask whenever the cursor moves, so nothing is
	 * compiled unless there is something to fix.
	 */
	static List<Object> find(ApiArchive api, TextDocument document, Object context, Function<String, CompilationUnitDeclaration> compiler) {
		if (Json.get(context, "only") instanceof List<?> only && !only.contains("quickfix") && !only.contains(""))
			// "source" includes all that start with it.
			return only.stream().anyMatch(kind -> (ORGANIZE_IMPORTS + ".").startsWith(kind + "."))
					? new QuickFixes(api, document, compiler).organizeImports() : List.of();
		if (!(Json.get(context, "diagnostics") instanceof List<?> diagnostics)) return List.of();
		List<?> fixable = diagnostics.stream().filter(diagnostic -> FIXABLE.contains(code(diagnostic))).toList();
		if (fixable.isEmpty()) return List.of();
		QuickFixes fixes = new QuickFixes(api, document, compiler);
		for (Object diagnostic : fixable) {
			fixes.diagnostic = diagnostic;
			// The client's diagnostics can be out of date.
			for (CategorizedProblem problem : fixes.problems())
				if (problem.getID() == code(diagnostic) && document.range(problem.getSourceStart(), problem.getSourceEnd() + 1).equals(Json.get(diagnostic, "range")))
					fixes.fix(problem);
		}
		return fixes.actions;
	}

	/** See Analysis.diagnostics. */
	private static int code(Object diagnostic) {
		try {
			return Integer.parseInt(String.valueOf(Json.get(diagnostic, "code")));
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	private CategorizedProblem[] problems() {
		return problems(this.unit);
	}

	private static CategorizedProblem[] problems(CompilationUnitDeclaration unit) {
		CategorizedProblem[] problems = unit.compilationResult.getProblems();
		return problems == null ? new CategorizedProblem[0] : problems;
	}

	private void fix(CategorizedProblem problem) {
		int start = problem.getSourceStart();
		int end = problem.getSourceEnd() + 1;
		String name = this.text.substring(start, end);
		Place place = Place.of(this.unit, start);
		switch (problem.getID()) {
			case IProblem.UndefinedType -> {
				// The error also shows up where a field of that type is used.
				String type = missingType(problem, this.text);
				importType(type);
				if (type.equals(name)) changeType(start, end, name);
			}
			case IProblem.UndefinedName, IProblem.UnresolvedVariable -> {
				boolean isType = Character.isUpperCase(name.charAt(0)) && missingType(problem, this.text) != null;
				List<String> variables = isType ? List.of() : Similar.variables(name, place);
				if (isType) importType(name);
				change(start, end, variables, true);
				if (isType || variables.isEmpty() && this.text.startsWith(".", end)) changeType(start, end, name);
				if (problem.getID() == IProblem.UnresolvedVariable) createVariable(name, place);
			}
			case IProblem.UndefinedField -> {
				Similar.Owner owner = place.name == null ? null : Similar.owner(place);
				if (owner == null) return;
				change(start, end, Similar.members(name, place, owner), true);
				if (owner.type() instanceof SourceTypeBinding type && type.scope != null)
					createField(type.scope.referenceContext, name, place, owner.isStatic());
			}
			case IProblem.UndefinedMethod -> {
				if (!(place.name instanceof MessageSend call)) return;
				change(start, end, Similar.methods(name, place, call), true);
				createMethod(name, place, call);
			}
			case IProblem.NoMessageSendOnArrayType -> {
				String method = problem.getArguments()[1];
				if (name.endsWith("." + method + "()") && (method.equals("length") || method.equals("size")))
					change(end - method.length() - 2, end, List.of("length"), true);
			}
			case IProblem.StaticMethodRequested, IProblem.NonStaticFieldFromStaticInvocation -> makeStatic(start);
			case IProblem.TypeMismatch, IProblem.ReturnTypeMismatch -> {
				widen(problem.getArguments()[0], problem.getArguments()[1], place);
				cast(problem.getArguments()[0], problem.getArguments()[1], start, end);
			}
			case IProblem.ParameterMismatch -> castArgument(place);
			case IProblem.UnhandledException, IProblem.UnhandledExceptionOnAutoClose -> {
				boolean canThrow = addThrows(problem.getArguments()[0], place);
				surroundWithTry(problem.getArguments()[0], place, !canThrow);
			}
			case IProblem.UninitializedLocalVariable -> initialize(start);
			case IProblem.ShouldReturnValue, IProblem.ShouldReturnValueHintMissingDefault -> addReturn(place);
			case IProblem.VoidMethodReturnsValue -> changeReturnType(place);
			case IProblem.UnusedImport -> removeImports(start);
			default -> throw new IllegalStateException();
		}
	}

	private void add(String title, boolean isPreferred, List<?> edits) {
		if (!this.titles.add(title)) return;
		Map<String, Object> action = action(title, "quickfix", edits);
		action.put("diagnostics", List.of(this.diagnostic));
		if (isPreferred) action.put("isPreferred", true);
		this.actions.add(action);
	}

	private Map<String, Object> action(String title, String kind, List<?> edits) {
		return Json.object("title", title, "kind", kind, "edit", Json.object("changes", Json.object(this.document.uri, edits)));
	}

	// Text

	private Map<String, Object> replace(int start, int end, String replacement) {
		return Json.object("range", this.document.range(start, end), "newText", replacement);
	}

	private Map<String, Object> insert(int offset, String inserted) {
		return replace(offset, offset, inserted);
	}

	/** Leaves the code itself alone, for the sake of other users who are editing it. */
	private List<Object> surround(int start, int end, String before, String after) {
		List<Object> edits = new ArrayList<>();
		if (!before.isEmpty()) edits.add(insert(start, before));
		if (!after.isEmpty()) edits.add(insert(end, after));
		return edits;
	}

	/** The white space at the start of the line. */
	private String indentation(int offset) {
		int start = this.document.lineStart(this.document.offsetLine(offset));
		int end = start;
		while (end < this.text.length() && (this.text.charAt(end) == ' ' || this.text.charAt(end) == '\t')) end++;
		return this.text.substring(start, end);
	}

	/** The same as {@link #indentation}, one level deeper: with a tab, or as many spaces as the file uses. */
	private String deeper(String indentation) {
		String smallest = null;
		for (String line : this.text.split("\n")) {
			if (line.startsWith("\t")) return indentation + "\t";
			String spaces = line.substring(0, line.length() - line.stripLeading().length());
			// One space is what the lines of a comment start with.
			if (spaces.length() > 1 && !line.isBlank() && (smallest == null || spaces.length() < smallest.length())) smallest = spaces;
		}
		return indentation + (smallest == null ? "\t" : smallest);
	}

	/** The name of the type for use in the program. What has to be imported for it is added to the set. */
	private String typeName(TypeBinding type, Place place, Set<String> needed) {
		if (type instanceof ReferenceBinding reference && reference.isAnonymousType())
			type = reference.superInterfaces().length > 0 ? reference.superInterfaces()[0] : reference.superclass();
		if (type.isWildcard() || type.isCapture() || type.isIntersectionType()) type = type.erasure();
		addImports(type, needed);
		String name = Labels.type(type);
		for (ReferenceBinding nested : Symbols.of(this.unit).types()) {
			if (!nested.isMemberType() || place.type.scope.getType(nested.sourceName()) != nested) continue;
			name = name.replace(new String(nested.shortReadableName()), new String(nested.sourceName()));
		}
		return name;
	}

	private void addImports(TypeBinding type, Set<String> needed) {
		type = type.leafComponentType();
		if (type instanceof ParameterizedTypeBinding generic && generic.arguments != null)
			for (TypeBinding argument : generic.arguments) addImports(argument, needed);
		if (!(type.erasure() instanceof ReferenceBinding reference) || !reference.isBinaryBinding()) return;
		while (reference.enclosingType() != null) reference = reference.enclosingType();
		String name = new String(reference.readableName()).replaceFirst("<.*", "");
		if (!isVisible(name) && !this.imports.conflicts(name)) needed.add(name);
	}

	private boolean isVisible(String qualifiedName) {
		return qualifiedName.lastIndexOf('.') == "java.lang".length() && qualifiedName.startsWith("java.lang") || this.imports.contains(qualifiedName);
	}

	private List<Object> withImports(Set<String> needed, List<?> edits) {
		List<Object> all = new ArrayList<>(this.imports.add(List.copyOf(needed)));
		all.addAll(edits);
		return all;
	}

	private static String defaultValue(TypeBinding type) {
		return !type.isBaseType() ? "null" : type == TypeBinding.BOOLEAN ? "false" : "0";
	}

	// Imports

	/** Types with that simple name that can be imported, those in java.util and java.io first. */
	private List<String> importable(String name) {
		List<String> names = new ArrayList<>();
		for (ApiArchive.Entry entry : this.api.entries()) {
			if (!entry.common || !name.contentEquals(new String(entry.simpleName))) continue;
			String qualified = entry.binaryName.replace('/', '.').replace('$', '.');
			if (!this.imports.conflicts(qualified) && !this.imports.contains(qualified)) names.add(qualified);
		}
		names.sort(Comparator.comparingInt(QuickFixes::rank));
		return names;
	}

	private static int rank(String qualifiedName) {
		String packageName = qualifiedName.substring(0, qualifiedName.lastIndexOf('.'));
		return packageName.equals("java.util") ? 0 : packageName.equals("java.io") ? 1 : 2;
	}

	/** The type that is meant for sure. */
	private String importableForSure(String name) {
		List<String> names = importable(name);
		return names.size() == 1 || !names.isEmpty() && rank(names.get(0)) < 2 ? names.get(0) : null;
	}

	private void importType(String name) {
		List<String> names = importable(name);
		if (names.isEmpty()) return;
		String best = importableForSure(name);
		for (String qualified : names)
			add("Import '" + name + "' (" + qualified.substring(0, qualified.lastIndexOf('.')) + ")", qualified.equals(best), List.of(this.imports.add(qualified)));
		List<String> missing = missingImports();
		if (missing.size() > 1) add("Import all missing types", false, this.imports.add(missing));
	}

	private List<String> missingImports() {
		if (this.missingImports != null) return this.missingImports;
		Set<String> missing = new TreeSet<>();
		addMissingImports(this.text, this.unit, missing);
		// Some types are only looked up when others are known, such as those in lambda expressions.
		for (int known = 0; known < missing.size();) {
			known = missing.size();
			String text = this.imports.with(missing);
			addMissingImports(text, this.compiler.apply(text), missing);
		}
		return this.missingImports = List.copyOf(missing);
	}

	private void addMissingImports(String text, CompilationUnitDeclaration unit, Set<String> missing) {
		for (CategorizedProblem problem : problems(unit)) {
			String type = missingType(problem, text);
			String name = type == null ? null : importableForSure(type);
			if (name != null) missing.add(name);
		}
	}

	/** The name of the type that the problem may be about, or null. */
	private static String missingType(CategorizedProblem problem, String text) {
		return switch (problem.getID()) {
			case IProblem.UndefinedType, IProblem.UndefinedName -> problem.getArguments()[0];
			// "BigInteger.ONE"
			case IProblem.UnresolvedVariable -> text.startsWith(".", problem.getSourceEnd() + 1) ? problem.getArguments()[0] : null;
			default -> null;
		};
	}

	private void removeImports(int start) {
		add("Remove unused import", true, removeUnusedImports(start));
		List<Object> all = removeUnusedImports(-1);
		if (all.size() > 1) add("Remove all unused imports", false, all);
	}

	/** @param only where the import to be removed starts, or -1 for all */
	private List<Object> removeUnusedImports(int only) {
		List<Object> edits = new ArrayList<>();
		Set<Integer> unused = new HashSet<>();
		for (CategorizedProblem problem : problems())
			if (problem.getID() == IProblem.UnusedImport && (only < 0 || problem.getSourceStart() == only)) unused.add(problem.getSourceStart());
		if (unused.isEmpty()) return edits;
		for (ImportReference reference : this.unit.imports) {
			if (!unused.contains(reference.sourceStart)) continue;
			int start = reference.declarationSourceStart;
			int end = reference.declarationEnd + 1;
			// The whole line if there is nothing else on it.
			int line = this.document.offsetLine(start);
			int lineStart = this.document.lineStart(line);
			int nextLine = this.document.offset(Json.object("line", line + 1, "character", 0));
			boolean isAlone = end <= nextLine && (this.text.substring(lineStart, start) + this.text.substring(end, nextLine)).isBlank();
			edits.add(isAlone ? replace(lineStart, nextLine, "") : replace(start, end, ""));
		}
		return edits;
	}

	private List<Object> organizeImports() {
		// No import is reported as unused while types are missing.
		List<String> missing = missingImports();
		List<?> edits = missing.isEmpty() ? removeUnusedImports(-1) : this.imports.add(missing);
		return edits.isEmpty() ? List.of() : List.of(action("Organize imports", ORGANIZE_IMPORTS, edits));
	}

	// Misspelled names

	private void change(int start, int end, List<String> names, boolean isLikely) {
		for (String name : names)
			add("Change to '" + name + "'", isLikely && names.size() == 1 && end - start > 3, List.of(replace(start, end, name)));
	}

	private void changeType(int start, int end, String name) {
		if (!importable(name).isEmpty()) return;
		Set<String> known = new HashSet<>();
		boolean isLowerCase = Character.isLowerCase(name.charAt(0));
		// "arrays.sort(a)", or else a variable that is not declared.
		boolean isUnlikely = isLowerCase && this.text.startsWith(".", end);
		if (isLowerCase && !isUnlikely) known.addAll(List.of("int", "long", "double", "boolean", "char", "void"));
		for (ReferenceBinding type : Symbols.of(this.unit).types()) if (!type.isAnonymousType()) known.add(new String(type.sourceName()));
		Set<String> needImport = new HashSet<>();
		for (ApiArchive.Entry entry : this.api.entries()) {
			if (!entry.common || entry.enclosingNames.length > 0) continue;
			String qualified = entry.binaryName.replace('/', '.');
			if (isVisible(qualified)) known.add(new String(entry.simpleName));
			else if (rank(qualified) < 2) needImport.add(new String(entry.simpleName));
		}
		List<String> names = Similar.best(name, known, candidate -> true);
		change(start, end, names, !isUnlikely);
		if (!names.isEmpty()) return;
		for (String other : Similar.best(name, needImport, candidate -> importableForSure(candidate) != null)) {
			String qualified = importableForSure(other);
			add("Change to '" + other + "' (" + qualified.substring(0, qualified.lastIndexOf('.')) + ")", false,
					List.of(this.imports.add(qualified), replace(start, end, other)));
		}
	}

	// Missing declarations

	private void createVariable(String name, Place place) {
		if (!(place.name instanceof SingleNameReference)) return;
		if (place.statement != null) createLocal(name, place);
		if (place.type != null) createField(place.type, name, place, place.scope.methodScope().isStatic);
	}

	private static Assignment assignment(Statement statement, String name) {
		return statement instanceof Assignment assignment && !(assignment instanceof CompoundAssignment)
				&& assignment.lhs instanceof SingleNameReference variable && new String(variable.token).equals(name) ? assignment : null;
	}

	private void createLocal(String name, Place place) {
		Set<String> needed = new TreeSet<>();
		// "x = 1;" and "for (i = 0; ...)" only lack the type.
		Assignment assignment = assignment(place.statement, name);
		if (assignment == null && place.loop != null && place.loop.initializations != null && place.loop.initializations.length == 1)
			assignment = assignment(place.loop.initializations[0], name);
		TypeBinding type = assignment == null ? place.expectedType(this.unit) : assignment.expression.resolvedType;
		if (type == TypeBinding.NULL) type = place.scope.getJavaLangObject();
		if (type == null || type == TypeBinding.VOID || !type.isValidBinding()) type = TypeBinding.INT;
		String declaration = typeName(type, place, needed) + " ";
		int start = assignment != null ? assignment.sourceStart : Place.start(place.statement);
		if (assignment == null) declaration += name + " = " + defaultValue(type) + ";" + this.newline + indentation(start);
		add("Create local variable '" + name + "'", false, withImports(needed, List.of(insert(start, declaration))));
	}

	private void createField(TypeDeclaration owner, String name, Place place, boolean isStatic) {
		int kind = TypeDeclaration.kind(owner.modifiers);
		if (kind != TypeDeclaration.CLASS_DECL && !(kind == TypeDeclaration.RECORD_DECL && isStatic)) return;
		Set<String> needed = new TreeSet<>();
		TypeBinding type = place.expectedType(this.unit);
		String declaration = (isStatic ? "static " : "") + typeName(type == null || type == TypeBinding.VOID ? TypeBinding.INT : type, place, needed) + " " + name + ";";
		// Before all others because their initializers can only use what comes before them.
		FieldDeclaration next = owner.fields == null || owner.fields.length == 0 ? null : owner.fields[0];
		add("Create field '" + name + "'", false, withImports(needed, List.of(next != null
				? insert(next.declarationSourceStart, declaration + this.newline + indentation(next.declarationSourceStart))
				: insert(owner.bodyStart, this.newline + deeper(indentation(owner.declarationSourceStart)) + declaration))));
	}

	private void createMethod(String name, Place place, MessageSend call) {
		TypeDeclaration owner = call.receiver.isImplicitThis() || call.receiver.isThis() ? place.type
				: call.actualReceiverType instanceof SourceTypeBinding type && type.scope != null ? type.scope.referenceContext : null;
		if (owner == null || TypeDeclaration.kind(owner.modifiers) != TypeDeclaration.CLASS_DECL) return;
		boolean isStatic = call.receiver.isImplicitThis() ? place.scope.methodScope().isStatic : call.receiver.isTypeReference();
		Set<String> needed = new TreeSet<>();
		List<String> names = new ArrayList<>();
		List<String> parameters = new ArrayList<>();
		for (int i = 0; call.arguments != null && i < call.arguments.length; i++) {
			TypeBinding type = call.arguments[i].resolvedType;
			if (type == null || type == TypeBinding.VOID || !type.isValidBinding() || type.isPolyType()) return;
			String parameter = call.arguments[i] instanceof SingleNameReference variable ? new String(variable.token) : "";
			for (char letter = 'a'; parameter.isEmpty() || names.contains(parameter); letter++) parameter = String.valueOf(letter);
			names.add(parameter);
			parameters.add(typeName(type == TypeBinding.NULL ? place.scope.getJavaLangObject() : type, place, needed) + " " + parameter);
		}
		TypeBinding type = place.expectedType(this.unit);
		if (type == null) type = TypeBinding.INT;

		// After the current method, or after everything else in another class.
		AbstractMethodDeclaration previous = owner == place.type ? place.method : null;
		if (previous == null && owner.methods != null)
			for (AbstractMethodDeclaration method : owner.methods) if (!method.isDefaultConstructor() && !method.isClinit()) previous = method;
		FieldDeclaration lastField = owner.fields == null || owner.fields.length == 0 ? null : owner.fields[owner.fields.length - 1];
		int offset = previous != null ? previous.declarationSourceEnd + 1 : lastField != null ? lastField.declarationSourceEnd + 1 : owner.bodyStart;
		String indentation = previous != null ? indentation(previous.declarationSourceStart) : deeper(indentation(owner.declarationSourceStart));
		String body = type == TypeBinding.VOID ? "" : deeper(indentation) + "return " + defaultValue(type) + ";" + this.newline;
		add("Create method '" + name + "'", false, withImports(needed, List.of(insert(offset, (previous == null && lastField == null ? "" : this.newline) + this.newline + indentation
				+ (isStatic ? "static " : "") + typeName(type, place, needed) + " " + name + "(" + String.join(", ", parameters) + ") {" + this.newline + body
				+ indentation + "}"))));
	}

	private static ASTNode declaration(Binding binding) {
		if (binding instanceof LocalVariableBinding local) return local.declaration;
		if (binding instanceof FieldBinding field && field.original().declaringClass instanceof SourceTypeBinding) return field.original().sourceField();
		if (binding instanceof MethodBinding method && method.original().declaringClass instanceof SourceTypeBinding) return method.original().sourceMethod();
		return null;
	}

	/** Whether the method may override another one, which restricts what can be done to it. */
	private static boolean overrides(AbstractMethodDeclaration method) {
		return method.binding == null || Rename.methods(method.binding.declaringClass, method.selector).stream()
				.anyMatch(other -> other != method.binding && other.parameters.length == method.binding.parameters.length);
	}

	private void makeStatic(int offset) {
		ASTNode declaration = declaration(Symbols.at(this.unit, offset));
		int start;
		String name;
		if (declaration instanceof MethodDeclaration method && !method.isAbstract() && !overrides(method)) {
			start = method.typeParameters == null ? method.returnType.sourceStart : this.text.lastIndexOf('<', method.typeParameters[0].sourceStart);
			name = new String(method.selector) + "()";
		} else if (declaration instanceof FieldDeclaration field && field.type != null) {
			start = field.type.sourceStart;
			name = new String(field.name);
		} else {
			return;
		}
		add("Change '" + name + "' to 'static'", false, List.of(insert(start, "static ")));
	}

	// Types

	/** Whether numbers that are common in contests may not fit. Those for a char or a byte usually do. */
	private static boolean canOverflow(String from, String to) {
		int target = NUMBERS.indexOf(BOXES.getOrDefault(to, to));
		return target >= NUMBERS.indexOf("int") && NUMBERS.indexOf(BOXES.getOrDefault(from, from)) > target;
	}

	/** Gives the variable or method that the value is for a type that is large enough. */
	private void widen(String from, String to, Place place) {
		if (!canOverflow(from, to)) return;
		TypeReference type;
		String title;
		if (place.destination instanceof ReturnStatement) {
			if (place.lambda != null || !(place.method instanceof MethodDeclaration method) || overrides(method)) return;
			type = method.returnType;
			title = "Change method return type";
		} else {
			ASTNode declaration = place.destination;
			if (declaration instanceof Assignment assignment)
				declaration = assignment.lhs instanceof ArrayReference ? null : declaration(Symbols.at(this.unit, assignment.lhs.sourceEnd));
			if (!(declaration instanceof AbstractVariableDeclaration variable) || variable.type == null) return;
			// "int a = 1, b;"
			int end = (variable.initialization == null ? variable : variable.initialization).sourceEnd + 1;
			boolean isAlone = variable instanceof Argument || this.text.substring(variable.type.sourceEnd + 1, variable.sourceStart).isBlank()
					&& !this.text.substring(end).stripLeading().startsWith(",");
			if (!isAlone) return;
			type = variable.type;
			title = "Change type of '" + new String(variable.name) + "'";
		}
		if (!this.text.substring(type.sourceStart, type.sourceEnd + 1).equals(to)) return;
		String wide = BOXES.getOrDefault(from, from);
		add(title + " to '" + wide + "'", true, List.of(replace(type.sourceStart, type.sourceEnd + 1, wide)));
	}

	/** For a method that returns a value although it is void. */
	private void changeReturnType(Place place) {
		if (!(place.destination instanceof ReturnStatement statement) || !(place.method instanceof MethodDeclaration method)) return;
		TypeBinding type = statement.expression.resolvedType;
		if (place.lambda != null || overrides(method) || type == null || type == TypeBinding.NULL || type == TypeBinding.VOID || !type.isValidBinding()) return;
		// The program has to start with a method that is void.
		if (new String(method.selector).equals("main")) return;
		Set<String> needed = new TreeSet<>();
		String name = typeName(type, place, needed);
		add("Change method return type to '" + name + "'", false,
				withImports(needed, List.of(replace(method.returnType.sourceStart, method.returnType.sourceEnd + 1, name))));
	}

	private void cast(String from, String to, int start, int end) {
		String number = BOXES.getOrDefault(to, to);
		String expression = this.text.substring(start, end);
		if (NUMBERS.contains(number) && BOXES.containsKey(from) && !from.endsWith("Character") && !number.equals("char")) {
			String method = number + "Value()";
			// A cast or an operator in front would apply to the converted value, and "x++.intValue()" is not possible.
			boolean needsParentheses = needsParentheses(expression) || !Character.isJavaIdentifierStart(expression.charAt(0))
					|| expression.endsWith("++") || expression.endsWith("--");
			add("Convert with '" + method + "'", !canOverflow(from, to), surround(start, end, needsParentheses ? "(" : "", (needsParentheses ? ")." : ".") + method));
			return;
		}
		boolean isNumber = NUMBERS.contains(number) && NUMBERS.contains(from);
		if (!isNumber && (!from.equals("java.lang.Object") || to.contains("<"))) return;
		String type = isNumber ? number : to.substring(to.lastIndexOf('.') + 1);
		boolean needsParentheses = needsParentheses(expression);
		add("Add cast to '" + type + "'", !canOverflow(from, to), surround(start, end, "(" + type + ") " + (needsParentheses ? "(" : ""), needsParentheses ? ")" : ""));
	}

	/** Whether the expression has an operator that binds less tightly than a cast. */
	private static boolean needsParentheses(String expression) {
		Scanner scanner = Imports.scanner(expression);
		int depth = 0;
		boolean isFirst = true;
		for (TerminalToken token; (token = Imports.next(scanner)) != TerminalToken.TokenNameEOF; isFirst = false) {
			switch (token) {
				case TokenNameLPAREN, TokenNameLBRACKET, TokenNameLBRACE -> depth++;
				case TokenNameRPAREN, TokenNameRBRACKET, TokenNameRBRACE -> depth--;
				case TokenNameIdentifier, TokenNameDOT, TokenNameCOLON_COLON, TokenNamenew, TokenNamethis, TokenNamesuper, TokenNamenull,
						TokenNameIntegerLiteral, TokenNameLongLiteral, TokenNameFloatingPointLiteral, TokenNameDoubleLiteral,
						TokenNameCharacterLiteral, TokenNameStringLiteral, TokenNameint, TokenNamelong, TokenNamedouble, TokenNamechar,
						TokenNamePLUS_PLUS, TokenNameMINUS_MINUS -> { }
				default -> {
					if (depth == 0 && !isFirst) return true;
				}
			}
		}
		return false;
	}

	private void castArgument(Place place) {
		if (!(place.name instanceof MessageSend call) || call.binding == null || call.arguments == null) return;
		TypeBinding[] parameters = call.binding.parameters;
		int wrong = -1;
		for (int i = 0; i < call.arguments.length; i++) {
			TypeBinding type = call.arguments[i].resolvedType;
			if (call.arguments.length != parameters.length || type == null || !type.isValidBinding()) return;
			if (type.isCompatibleWith(parameters[i], place.scope) || place.scope.isBoxingCompatibleWith(type, parameters[i])) continue;
			if (wrong >= 0) return;
			wrong = i;
		}
		if (wrong < 0) return;
		cast(new String(call.arguments[wrong].resolvedType.readableName()), new String(parameters[wrong].readableName()),
				call.arguments[wrong].sourceStart, call.arguments[wrong].sourceEnd + 1);
	}

	// Exceptions

	/** How the exception can be called in the program. */
	private String exceptionName(String exception, Set<String> needed) {
		// Those of the program have no package.
		if (this.api.find(exception.replace('.', '/')) == null) return exception;
		if (this.imports.conflicts(exception)) return exception;
		if (!isVisible(exception)) needed.add(exception);
		return exception.substring(exception.lastIndexOf('.') + 1);
	}

	private boolean addThrows(String exception, Place place) {
		AbstractMethodDeclaration method = place.method;
		if (method == null || place.lambda != null || method.binding == null || method.isCompactConstructor() || method.isCanonicalConstructor()) return false;
		for (MethodBinding other : Rename.methods(method.binding.declaringClass, method.selector))
			if (other != method.binding && other.parameters.length == method.binding.parameters.length && !allows(other, exception)) return false;
		Set<String> needed = new TreeSet<>();
		String name = exceptionName(exception, needed);
		Map<String, Object> edit = method.thrownExceptions == null || method.thrownExceptions.length == 0
				? insert(method.sourceEnd + 1, " throws " + name)
				: insert(method.thrownExceptions[method.thrownExceptions.length - 1].sourceEnd + 1, ", " + name);
		add("Add 'throws " + name + "'", true, withImports(needed, List.of(edit)));
		return true;
	}

	/** Whether an overriding method can throw the exception. */
	private static boolean allows(MethodBinding method, String exception) {
		for (ReferenceBinding thrown : method.thrownExceptions) {
			String name = new String(thrown.readableName());
			if (name.equals(exception) || name.equals("java.lang.Exception") || name.equals("java.lang.Throwable")) return true;
		}
		return false;
	}

	private void surroundWithTry(String exception, Place place, boolean isPreferred) {
		if (place.statement == null) return;
		int start = Place.start(place.statement);
		int end = Place.end(place.statement);
		String outer = indentation(start);
		String inner = deeper(outer);
		String opening = "try {" + this.newline + inner;
		Map<String, Object> first = insert(start, opening);
		int body = start;
		Set<String> needed = new TreeSet<>();
		List<LocalDeclaration> declared = new ArrayList<>();
		for (Statement other : place.block) if (other instanceof LocalDeclaration local && Place.end(local) == end) declared.add(local);
		if (declared.stream().anyMatch(local -> isUsedAfter(local, end))) {
			// The declaration has to stay outside: "int x = 1;" becomes "int x; try { x = 1; }".
			LocalDeclaration local = declared.get(0);
			if (declared.size() > 1 || local.initialization == null) return;
			body = local.sourceEnd + 1;
			if (local.initialization instanceof ArrayInitializer || !this.text.substring(body).stripLeading().startsWith("=")) return;
			String name = new String(local.name);
			boolean isVar = local.type == null || local.type.isTypeNameVar(null);
			String declaration = isVar ? typeName(local.binding.type, place, needed) + " " + name : "";
			first = replace(isVar ? start : body, body, declaration + ";" + this.newline + outer + opening + name);
		}
		String name = exceptionName(exception, needed);
		String variable = isLocal("e", place) ? "exception" : "e";
		List<Object> edits = new ArrayList<>(List.of(first));
		for (int line = this.text.indexOf('\n', body) + 1; line > 0 && line < end; line = this.text.indexOf('\n', line) + 1)
			if ("\r\n".indexOf(this.text.charAt(line)) < 0) edits.add(insert(line, deeper("")));
		edits.add(insert(end, this.newline + outer + "} catch (" + name + " " + variable + ") {" + this.newline
				+ inner + "throw new RuntimeException(" + variable + ");" + this.newline
				+ outer + "}"));
		add("Surround with try/catch (" + name + ")", isPreferred, withImports(needed, edits));
	}

	private boolean isUsedAfter(LocalDeclaration local, int offset) {
		Symbols symbols = Symbols.of(this.unit);
		Integer id = symbols.ids().get(local.binding);
		return symbols.uses().stream().anyMatch(use -> id != null && use.symbol() == id && use.start() >= offset);
	}

	/** Whether the method has a local variable of that name before this place. */
	private boolean isLocal(String name, Place place) {
		int start = place.method == null ? 0 : place.method.declarationSourceStart;
		return Symbols.of(this.unit).uses().stream().anyMatch(use -> use.isDeclaration() && start < use.start() && use.start() < place.offset
				&& this.text.substring(use.start(), use.end()).equals(name));
	}

	// Values

	private void initialize(int offset) {
		Binding binding = Symbols.at(this.unit, offset);
		if (!(binding instanceof LocalVariableBinding local) || local.declaration == null || local.declaration.initialization != null || local.isFinal()) return;
		int end = local.declaration.sourceEnd + 1;
		// int a[];
		while (end < this.text.length() && "[] ".indexOf(this.text.charAt(end)) >= 0) end++;
		add("Initialize variable '" + new String(local.name) + "'", true, List.of(insert(end, " = " + defaultValue(local.type))));
	}

	private void addReturn(Place place) {
		AbstractMethodDeclaration method = place.method;
		if (method == null || place.lambda != null || method.binding == null) return;
		String value = defaultValue(method.binding.returnType);
		if (place.destination instanceof ReturnStatement statement) {
			add("Change to 'return " + value + ";'", true, List.of(insert(statement.sourceStart + "return".length(), " " + value)));
			return;
		}
		int brace = method.bodyEnd + 1;
		if (!this.text.startsWith("}", brace)) return;
		int lineStart = this.document.lineStart(this.document.offsetLine(brace));
		String statement = "return " + value + ";";
		add("Add return statement", true, List.of(this.text.substring(lineStart, brace).isBlank()
				? insert(lineStart, deeper(indentation(brace)) + statement + this.newline)
				: insert(brace, (this.text.charAt(brace - 1) == ' ' ? "" : " ") + statement + " ")));
	}
}
