package javalite;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import org.eclipse.jdt.internal.compiler.ast.FieldReference;
import org.eclipse.jdt.internal.compiler.ast.MessageSend;
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference;
import org.eclipse.jdt.internal.compiler.lookup.Binding;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.ClassScope;
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding;
import org.eclipse.jdt.internal.compiler.lookup.InvocationSite;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding;
import org.eclipse.jdt.internal.compiler.lookup.Scope;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.VariableBinding;

/** Finds what could have been meant by a misspelled name. */
final class Similar {
	private static final int MAX_SUGGESTIONS = 3;

	private Similar() {
	}

	/** The most similar names, all equally similar. */
	static List<String> best(String name, Collection<String> candidates, Predicate<String> isValid) {
		int limit = name.length() < 3 ? 1 : 3 + 2 * (name.length() / 6);
		List<String> similar = candidates.stream().distinct().filter(candidate -> !candidate.equals(name) && difference(name, candidate) <= limit)
				.sorted(Comparator.comparingInt((String candidate) -> difference(name, candidate)).thenComparing(Comparator.naturalOrder()))
				.filter(isValid).toList();
		return similar.stream().filter(candidate -> difference(name, candidate) == difference(name, similar.get(0))).limit(MAX_SUGGESTIONS).toList();
	}

	/** Two for each wrong letter, and one if only the case of the first one is wrong. */
	private static int difference(String a, String b) {
		return 2 * distance(a, b) + (Character.isUpperCase(a.charAt(0)) == Character.isUpperCase(b.charAt(0)) ? 0 : 1);
	}

	/** How many characters have to be inserted, deleted, replaced or swapped with the next one, ignoring case. */
	private static int distance(String a, String b) {
		if (Math.abs(a.length() - b.length()) > 3) return 100;
		a = a.toLowerCase();
		b = b.toLowerCase();
		int[][] distance = new int[a.length() + 1][b.length() + 1];
		for (int i = 0; i <= a.length(); i++) {
			for (int j = 0; j <= b.length(); j++) {
				if (i == 0 || j == 0) {
					distance[i][j] = i + j;
					continue;
				}
				int replaced = distance[i - 1][j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
				distance[i][j] = Math.min(replaced, 1 + Math.min(distance[i - 1][j], distance[i][j - 1]));
				if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1))
					distance[i][j] = Math.min(distance[i][j], 1 + distance[i - 2][j - 2]);
			}
		}
		return distance[a.length()][b.length()];
	}

	/** Local variables and fields that can be used instead of the name at that place. */
	static List<String> variables(String name, Place place) {
		if (place.scope == null) return List.of();
		Set<String> names = new LinkedHashSet<>();
		for (Scope scope = place.scope; scope != null; scope = scope.parent) {
			if (scope instanceof BlockScope block) {
				for (int i = 0; i < block.localIndex; i++)
					// Not the variable whose initializer this is, or later ones.
					if (block.locals[i].declaration != null && block.locals[i].declaration.declarationSourceEnd < place.name.sourceStart)
						names.add(new String(block.locals[i].name));
			} else if (scope instanceof ClassScope type) {
				names.addAll(fields(type.referenceContext.binding));
			}
		}
		return best(name, names, candidate -> {
			Binding binding = place.scope.getBinding(candidate.toCharArray(), Binding.VARIABLE, (InvocationSite) place.name, true);
			return binding != null && binding.isValidBinding();
		});
	}

	private static List<String> fields(ReferenceBinding type) {
		List<String> names = new ArrayList<>();
		if (type != null)
			for (ReferenceBinding supertype : Symbols.supertypes(type))
				for (FieldBinding field : supertype.fields()) if (!field.isSynthetic()) names.add(new String(field.name));
		return names;
	}

	/** Whether what is before the dot is a type rather than a value. */
	record Owner(TypeBinding type, boolean isStatic) {
	}

	/** What is before the dot and the field at that place, or null if that is unknown. */
	static Owner owner(Place place) {
		if (place.name instanceof FieldReference field) return owner(field.receiver.resolvedType, field.receiver.isTypeReference());
		if (!(place.name instanceof QualifiedNameReference name)) return null;
		Binding binding = place.scope.getBinding(name.tokens[0], Binding.VARIABLE | Binding.TYPE, name, true);
		for (int i = 1; i < name.tokens.length; i++) {
			TypeBinding type = binding instanceof VariableBinding variable ? variable.type : binding instanceof TypeBinding t ? t : null;
			Owner owner = binding == null || !binding.isValidBinding() ? null : owner(type, binding instanceof TypeBinding);
			if (owner == null || (int) (name.sourcePositions[i] >>> 32) == place.offset) return owner;
			binding = place.scope.getField(type, name.tokens[i], name);
		}
		return null;
	}

	private static Owner owner(TypeBinding type, boolean isStatic) {
		return type == null || !type.isValidBinding() ? null : new Owner(type, isStatic);
	}

	/** Fields that can be used instead of the name at that place, or the method of that name. */
	static List<String> members(String name, Place place, Owner owner) {
		if (owner.type.isArrayType()) return best(name, List.of("length"), candidate -> true);
		if (!(owner.type instanceof ReferenceBinding type)) return List.of();
		MethodBinding method = place.scope.getMethod(type, name.toCharArray(), Binding.NO_PARAMETERS, (InvocationSite) place.name);
		if (method != null && method.isValidBinding() && (method.isStatic() || !owner.isStatic)) return List.of(name + "()");
		return best(name, fields(type), candidate -> {
			FieldBinding field = place.scope.getField(type, candidate.toCharArray(), (InvocationSite) place.name);
			return field != null && field.isValidBinding() && (field.isStatic() || !owner.isStatic);
		});
	}

	/** Methods that accept the arguments of the call. */
	static List<String> methods(String name, Place place, MessageSend call) {
		List<ReferenceBinding> types = new ArrayList<>();
		boolean isImplicit = call.receiver.isImplicitThis();
		if (isImplicit) {
			for (Scope scope = place.scope; scope != null; scope = scope.parent)
				if (scope instanceof ClassScope type && type.referenceContext.binding != null) types.add(type.referenceContext.binding);
		} else if (call.actualReceiverType instanceof ReferenceBinding type) {
			types.add(type);
		}
		List<String> names = new ArrayList<>();
		for (ReferenceBinding type : types)
			for (ReferenceBinding supertype : Symbols.supertypes(type))
				for (MethodBinding method : supertype.methods()) if (!method.isConstructor() && !method.isSynthetic()) names.add(new String(method.selector));
		return best(name, names, candidate -> {
			char[] selector = candidate.toCharArray();
			MethodBinding method = isImplicit ? place.scope.getImplicitMethod(selector, call.argumentTypes, call)
					: place.scope.getMethod(call.actualReceiverType, selector, call.argumentTypes, call);
			return method != null && method.isValidBinding() && (method.isStatic() || !call.receiver.isTypeReference());
		});
	}
}
