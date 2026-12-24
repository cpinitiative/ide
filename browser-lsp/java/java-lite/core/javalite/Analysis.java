package javalite;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration;
import org.eclipse.jdt.internal.compiler.ast.Initializer;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;

/**
 * What is kept of a compilation until the text changes. The syntax tree and its bindings are a few
 * megabytes, far more than these.
 *
 * @param outline LSP DocumentSymbols
 */
record Analysis(List<Object> diagnostics, List<Symbols.Use> uses, List<Object> outline) {
	static Analysis of(CompilationUnitDeclaration unit, TextDocument document) {
		List<Object> outline = new ArrayList<>();
		if (unit.types != null)
			for (TypeDeclaration type : unit.types) outline.add(outline(type, document));
		return new Analysis(diagnostics(unit, document), Symbols.of(unit).uses(), outline);
	}

	private static List<Object> diagnostics(CompilationUnitDeclaration unit, TextDocument document) {
		List<Object> diagnostics = new ArrayList<>();
		CategorizedProblem[] problems = unit.compilationResult.getProblems();
		if (problems == null) return diagnostics;
		for (CategorizedProblem problem : problems) {
			int severity = problem.isError() ? 1 : problem.isWarning() ? 2 : 3;
			Map<String, Object> json = Json.object("range", document.range(problem.getSourceStart(), problem.getSourceEnd() + 1),
					"severity", severity, "code", Integer.toString(problem.getID()), "source", "Java", "message", problem.getMessage());
			Integer tag = tag(problem.getID());
			if (tag != null) json.put("tags", List.of(tag));
			diagnostics.add(json);
		}
		return diagnostics;
	}

	/** 1: shown faded as unnecessary. 2: shown struck through as deprecated. */
	private static Integer tag(int problem) {
		return switch (problem) {
			case IProblem.LocalVariableIsNeverUsed, IProblem.ArgumentIsNeverUsed, IProblem.LambdaParameterIsNeverUsed, IProblem.UnusedImport,
					IProblem.UnusedPrivateField, IProblem.UnusedPrivateMethod, IProblem.UnusedPrivateConstructor, IProblem.UnusedPrivateType,
					IProblem.DeadCode -> 1;
			case IProblem.UsingDeprecatedType, IProblem.UsingDeprecatedMethod, IProblem.UsingDeprecatedField, IProblem.UsingDeprecatedConstructor,
					IProblem.UsingDeprecatedSinceVersionType, IProblem.UsingDeprecatedSinceVersionMethod,
					IProblem.UsingDeprecatedSinceVersionField, IProblem.UsingDeprecatedSinceVersionConstructor -> 2;
			default -> null;
		};
	}

	private static Map<String, Object> outline(TypeDeclaration type, TextDocument document) {
		List<Object> children = new ArrayList<>();
		if (type.fields != null) {
			for (FieldDeclaration field : type.fields) {
				if (field instanceof Initializer) continue;
				boolean isConstant = field.type == null; // of an enum
				children.add(symbol(new String(field.name), isConstant ? 22 : 8, isConstant ? "" : field.type.toString(), field.declarationSourceStart,
						field.declarationSourceEnd, field.sourceStart, field.sourceEnd, List.of(), document));
			}
		}
		if (type.methods != null) {
			for (AbstractMethodDeclaration method : type.methods) {
				if (method.isDefaultConstructor() || method.isClinit()) continue;
				StringBuilder name = new StringBuilder().append(method.selector).append('(');
				if (method.arguments != null)
					for (int i = 0; i < method.arguments.length; i++)
						name.append(i > 0 ? ", " : "").append(method.arguments[i].type);
				children.add(symbol(name.append(')').toString(), method.isConstructor() ? 9 : 6, "", method.declarationSourceStart,
						method.declarationSourceEnd, method.sourceStart, method.sourceStart + method.selector.length - 1, List.of(), document));
			}
		}
		if (type.memberTypes != null)
			for (TypeDeclaration member : type.memberTypes) children.add(outline(member, document));
		int kind = switch (TypeDeclaration.kind(type.modifiers)) {
			case TypeDeclaration.INTERFACE_DECL, TypeDeclaration.ANNOTATION_TYPE_DECL -> 11;
			case TypeDeclaration.ENUM_DECL -> 10;
			case TypeDeclaration.RECORD_DECL -> 23;
			default -> 5;
		};
		return symbol(new String(type.name), kind, "", type.declarationSourceStart, type.declarationSourceEnd, type.sourceStart, type.sourceEnd, children, document);
	}

	private static Map<String, Object> symbol(String name, int kind, String detail, int start, int end, int nameStart, int nameEnd,
			List<Object> children, TextDocument document) {
		// Recovered nodes can have an end before their name; clients reject a name outside the range.
		return Json.object("name", name.isEmpty() ? "?" : name, "kind", kind, "detail", detail,
				"range", document.range(Math.min(start, nameStart), Math.max(end, nameEnd) + 1),
				"selectionRange", document.range(nameStart, nameEnd + 1), "children", children);
	}
}
