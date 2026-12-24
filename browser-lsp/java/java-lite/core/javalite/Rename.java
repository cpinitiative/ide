package javalite;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration;
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding;
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.MethodScope;
import org.eclipse.jdt.internal.compiler.lookup.MethodVerifier;
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding;
import org.eclipse.jdt.internal.compiler.parser.Scanner;
import org.eclipse.jdt.internal.compiler.parser.TerminalToken;

/**
 * Renames something that is declared in the file. To be sure that the program still means the same,
 * it is compiled again with the new name, and all names have to refer to the same things as before.
 */
final class Rename {
	/** The message is for the user. */
	static final class Refusal extends RuntimeException {
		private static final long serialVersionUID = 1;

		Refusal(String message) {
			super(message);
		}
	}

	private final TextDocument document;
	private final Function<String, CompilationUnitDeclaration> compiler;
	private final CompilationUnitDeclaration unit;
	private final Symbols symbols;
	private final Symbols.Use target;
	private final String name;
	private final Set<Object> family;

	/** @throws Refusal if what is at the offset cannot be renamed, whatever the new name */
	Rename(TextDocument document, int offset, Function<String, CompilationUnitDeclaration> compiler) {
		this.document = document;
		this.compiler = compiler;
		this.unit = compiler.apply(document.text());
		this.symbols = Symbols.of(this.unit);
		this.target = Symbols.at(this.symbols.uses(), offset);
		if (this.target == null) throw new Refusal("There is no name here that is declared in this file");
		this.name = text(this.target);
		this.family = family(this.symbols, this.unit, this.target);
		if (this.family.stream().anyMatch(Rename::isFromJdk))
			throw new Refusal("'" + this.name + "' " + (isFromJdk(symbol(this.symbols, this.target)) ? "belongs to" : "overrides a method of")
					+ " the Java library and can't be renamed");
		if (this.family.stream().anyMatch(symbol -> symbol instanceof MethodBinding method && method.isMain()))
			throw new Refusal("'main' is where the program starts and can't be renamed");
		if (places(this.symbols, this.family).stream().noneMatch(i -> this.symbols.uses().get(i).isDeclaration()))
			throw new Refusal("'" + this.name + "' is not declared in this file and can't be renamed");
	}

	/** The answer to textDocument/prepareRename. */
	Map<String, Object> prepare() {
		return Json.object("range", this.document.range(this.target.start(), this.target.end()), "placeholder", this.name);
	}

	/** The answer to textDocument/rename. */
	Map<String, Object> edit(String newName) {
		if (!isIdentifier(newName)) throw new Refusal("'" + newName + "' is not a valid name");
		List<Object> edits = new ArrayList<>();
		if (!newName.equals(this.name)) {
			Set<Integer> places = places(this.symbols, this.family);
			checkForUnresolvedNames(places);
			StringBuilder text = new StringBuilder(this.document.text());
			for (int i : places.stream().sorted(Comparator.reverseOrder()).toList()) {
				Symbols.Use use = this.symbols.uses().get(i);
				text.replace(use.start(), use.end(), newName);
				edits.add(0, Json.object("range", this.document.range(use.start(), use.end()), "newText", newName));
			}
			check(text.toString(), places, newName);
		}
		return Json.object("changes", Json.object(this.document.uri, edits));
	}

	private static boolean isIdentifier(String name) {
		Scanner scanner = Imports.scanner(name);
		return Imports.next(scanner) == TerminalToken.TokenNameIdentifier && new String(scanner.getCurrentTokenSource()).equals(name);
	}

	private String text(Symbols.Use use) {
		return this.document.text().substring(use.start(), use.end());
	}

	private int line(int offset) {
		return this.document.offsetLine(offset) + 1;
	}

	// What has to be renamed together

	private static Object symbol(Symbols symbols, Symbols.Use use) {
		for (Map.Entry<Object, Integer> entry : symbols.ids().entrySet()) if (entry.getValue() == use.symbol()) return entry.getKey();
		throw new IllegalStateException();
	}

	private static boolean isFromJdk(Object symbol) {
		return symbol instanceof MethodBinding method && method.declaringClass.isBinaryBinding()
				// The field without a class is the length of arrays.
				|| symbol instanceof FieldBinding field && (field.declaringClass == null || field.declaringClass.isBinaryBinding())
				|| symbol instanceof ReferenceBinding type && type.isBinaryBinding();
	}

	/**
	 * The symbols that must have the same name: methods that override each other; and a record's
	 * component, its accessor and the parameters of its canonical constructor.
	 */
	private static Set<Object> family(Symbols symbols, CompilationUnitDeclaration unit, Symbols.Use use) {
		Object symbol = symbol(symbols, use);
		Set<Object> family = Collections.newSetFromMap(new IdentityHashMap<>());
		family.add(symbol);
		char[] name = symbol instanceof MethodBinding method ? method.selector : symbol instanceof FieldBinding field ? field.name
				: symbol instanceof LocalVariableBinding local ? local.name : null;
		if (name == null || symbol instanceof MethodBinding method && method.isConstructor()) return family;
		List<Object[]> pairs = new ArrayList<>();
		MethodVerifier verifier = unit.scope.environment().methodVerifier();
		for (ReferenceBinding type : symbols.types()) {
			List<MethodBinding> methods = methods(type, name);
			for (MethodBinding a : methods)
				for (MethodBinding b : methods)
					if (a != b && verifier.isMethodSubsignature(a, b)) pairs.add(new Object[] { Symbols.symbol(a), Symbols.symbol(b) });
			FieldBinding component = type.isRecord() ? type.getField(name, true) : null;
			if (component == null || component.isStatic()) continue;
			for (MethodBinding method : methods)
				if (method.parameters.length == 0) pairs.add(new Object[] { component, Symbols.symbol(method) });
			for (Object other : symbols.ids().keySet())
				if (other instanceof LocalVariableBinding local && new String(local.name).equals(new String(name))
						&& local.declaringScope instanceof MethodScope scope && scope.referenceContext instanceof ConstructorDeclaration constructor
						&& local.isParameter() && constructor.binding != null && constructor.binding.declaringClass == type
						&& constructor.binding.isCanonicalConstructor()) pairs.add(new Object[] { component, local });
		}
		for (int size = 0; size < family.size();) {
			size = family.size();
			for (Object[] pair : pairs) if (family.contains(pair[0]) || family.contains(pair[1])) Collections.addAll(family, pair);
		}
		return family;
	}

	/** All methods with that name that the type has or inherits and that can be overridden. */
	static List<MethodBinding> methods(ReferenceBinding type, char[] name) {
		List<MethodBinding> methods = new ArrayList<>();
		for (ReferenceBinding supertype : Symbols.supertypes(type))
			for (MethodBinding method : supertype.getMethods(name))
				if (!method.isStatic() && !method.isPrivate()) methods.add(method);
		return methods;
	}

	/** Indexes of the uses of these symbols. */
	private static Set<Integer> places(Symbols symbols, Set<Object> family) {
		Set<Integer> ids = new HashSet<>();
		for (Object symbol : family) if (symbols.ids().containsKey(symbol)) ids.add(symbols.ids().get(symbol));
		Set<Integer> places = new HashSet<>();
		for (int i = 0; i < symbols.uses().size(); i++) if (ids.contains(symbols.uses().get(i).symbol())) places.add(i);
		return places;
	}

	// Checks

	/** The compiler skips some of the code around errors, in which there may be uses that it does not know. */
	private void checkForUnresolvedNames(Set<Integer> places) {
		CategorizedProblem[] problems = errors(this.unit);
		if (problems.length == 0) return;
		Set<Integer> known = new HashSet<>();
		for (Symbols.Use use : this.symbols.uses()) known.add(use.start());
		// These are known not to be uses.
		for (CategorizedProblem problem : problems) known.add(problem.getSourceStart());
		int from = 0;
		int to = Integer.MAX_VALUE;
		if (symbol(this.symbols, this.target) instanceof LocalVariableBinding local) {
			AbstractMethodDeclaration method = local.declaringScope.outerMostMethodScope().referenceMethod();
			if (method != null) {
				from = method.declarationSourceStart;
				to = method.declarationSourceEnd;
			}
		}
		boolean isParsed = !this.unit.compilationResult.hasSyntaxError;
		Scanner scanner = Imports.scanner(this.document.text());
		TerminalToken previous = null;
		for (TerminalToken token; (token = Imports.next(scanner)) != TerminalToken.TokenNameEOF;) {
			int start = scanner.startPosition;
			// A member of something unknown is probably not this one.
			boolean isMember = previous == TerminalToken.TokenNameDOT && isParsed;
			previous = token;
			if (token != TerminalToken.TokenNameIdentifier || start < from || start > to || isMember || known.contains(start)) continue;
			if (new String(scanner.getCurrentTokenSource()).equals(this.name))
				throw new Refusal("Fix the errors first: it is unclear what '" + this.name + "' in line " + line(start) + " refers to");
		}
	}

	private static CategorizedProblem[] errors(CompilationUnitDeclaration unit) {
		CategorizedProblem[] errors = unit.compilationResult.getErrors();
		if (errors == null) return new CategorizedProblem[0];
		Arrays.sort(errors, Comparator.comparingInt(CategorizedProblem::getSourceStart).thenComparingInt(CategorizedProblem::getID));
		return errors;
	}

	/** Compares the program with the renamed one, whose lines are the same. */
	private void check(String text, Set<Integer> places, String newName) {
		CompilationUnitDeclaration newUnit = this.compiler.apply(text);
		TextDocument newDocument = new TextDocument(this.document.uri, text);
		String title = "Renaming '" + this.name + "' to '" + newName + "' would ";
		Map<List<Integer>, Integer> errors = new HashMap<>();
		for (CategorizedProblem error : errors(this.unit))
			errors.merge(List.of(error.getID(), this.document.offsetLine(error.getSourceStart())), 1, Integer::sum);
		for (CategorizedProblem error : errors(newUnit)) {
			int line = newDocument.offsetLine(error.getSourceStart());
			if (errors.merge(List.of(error.getID(), line), -1, Integer::sum) < 0)
				throw new Refusal(title + "cause an error in line " + (line + 1) + ": " + error.getMessage());
		}
		errors.values().removeIf(count -> count == 0);
		if (!errors.isEmpty()) throw changed(title, errors.keySet().stream().mapToInt(error -> error.get(1)).min().getAsInt() + 1);

		Symbols newSymbols = Symbols.of(newUnit);
		List<Symbols.Use> oldUses = this.symbols.uses();
		List<Symbols.Use> newUses = newSymbols.uses();
		Map<Integer, Integer> newIds = new HashMap<>();
		Map<Integer, Integer> oldIds = new HashMap<>();
		for (int i = 0; i < Math.max(oldUses.size(), newUses.size()); i++) {
			if (i == oldUses.size()) throw changed(title, newDocument.offsetLine(newUses.get(i).start()) + 1);
			Symbols.Use oldUse = oldUses.get(i);
			boolean same = i < newUses.size() && newUses.get(i).kind() == oldUse.kind()
					&& text.substring(newUses.get(i).start(), newUses.get(i).end()).equals(places.contains(i) ? newName : text(oldUse));
			if (same) {
				Integer newId = newIds.putIfAbsent(oldUse.symbol(), newUses.get(i).symbol());
				Integer oldId = oldIds.putIfAbsent(newUses.get(i).symbol(), oldUse.symbol());
				same = (newId == null || newId == newUses.get(i).symbol()) && (oldId == null || oldId == oldUse.symbol());
			}
			if (!same) throw changed(title, line(oldUse.start()));
		}
		Set<Object> newFamily = family(newSymbols, newUnit, newUses.get(oldUses.indexOf(this.target)));
		if (newFamily.stream().anyMatch(Rename::isFromJdk)) throw new Refusal(title + "override a method of the Java library");
		if (!places(newSymbols, newFamily).equals(places)) throw new Refusal(title + "make it override another method");
	}

	private static Refusal changed(String title, int line) {
		return new Refusal(title + "change what the program means in line " + line);
	}
}
