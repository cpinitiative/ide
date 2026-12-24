package javalite;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression;
import org.eclipse.jdt.internal.compiler.ast.Argument;
import org.eclipse.jdt.internal.compiler.ast.ArrayQualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.ArrayTypeReference;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration;
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration;
import org.eclipse.jdt.internal.compiler.ast.FieldReference;
import org.eclipse.jdt.internal.compiler.ast.Javadoc;
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration;
import org.eclipse.jdt.internal.compiler.ast.MessageSend;
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.ParameterizedSingleTypeReference;
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference;
import org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.RecordComponent;
import org.eclipse.jdt.internal.compiler.ast.ReferenceExpression;
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference;
import org.eclipse.jdt.internal.compiler.ast.SingleTypeReference;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.ast.TypeParameter;
import org.eclipse.jdt.internal.compiler.ast.TypeReference;
import org.eclipse.jdt.internal.compiler.lookup.Binding;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.ClassScope;
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope;
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding;
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.MethodScope;
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding;
import org.eclipse.jdt.internal.compiler.lookup.SyntheticMethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;

/** Finds which name in a resolved file refers to what. */
final class Symbols extends ASTVisitor {
	/** Indexes are the values of {@link Use#kind}. */
	static final List<String> KINDS = List.of("class", "interface", "enum", "typeParameter", "parameter", "variable", "property", "enumMember", "method");
	/** Indexes are the bits of {@link Use#modifiers}. */
	static final List<String> MODIFIERS = List.of("declaration", "static", "readonly", "deprecated");

	/** @param symbol equal for all names that refer to the same declaration */
	record Use(int start, int end, int symbol, int kind, int modifiers) {
		boolean isDeclaration() {
			return (this.modifiers & 1) != 0;
		}
	}

	private final Map<Binding, Integer> ids = new IdentityHashMap<>();
	private final List<Use> uses = new ArrayList<>();
	private final int target;
	private Binding found;

	private Symbols(int target) {
		this.target = target;
	}

	/** All names in the order of the text. */
	static List<Use> all(CompilationUnitDeclaration unit) {
		Symbols symbols = new Symbols(-1);
		unit.traverse(symbols, unit.scope);
		symbols.uses.sort(Comparator.comparingInt(Use::start));
		List<Use> result = new ArrayList<>();
		for (Use use : symbols.uses)
			// The compiler adds nodes of its own, on top of those that caused them.
			if (result.isEmpty() || result.get(result.size() - 1).end <= use.start) result.add(use);
		return result;
	}

	/** What the name at the offset refers to, or null. */
	static Binding at(CompilationUnitDeclaration unit, int offset) {
		Symbols symbols = new Symbols(offset);
		unit.traverse(symbols, unit.scope);
		return symbols.found;
	}

	/** @param last inclusive, as everywhere in the compiler */
	private void add(int start, int last, Binding binding, boolean declaration) {
		if (binding == null || !binding.isValidBinding() || start < 0 || last < start) return;
		if (this.target >= start && this.target <= last + 1 && this.found == null) this.found = binding;
		Binding symbol = binding;
		int kind;
		int modifiers = declaration ? 1 : 0;
		if (binding instanceof MethodBinding method) {
			MethodBinding original = method.original();
			symbol = original;
			kind = 8;
			if (method.isStatic()) modifiers |= 2;
			// The accessor of a record component is the same thing as the component.
			if (original instanceof SyntheticMethodBinding && original.parameters.length == 0 && original.declaringClass.isRecord()) {
				FieldBinding component = original.declaringClass.getField(original.selector, true);
				if (component != null) symbol = component;
			}
			if (method.isDeprecated()) modifiers |= 8;
		} else if (binding instanceof FieldBinding field) {
			symbol = field.original();
			kind = field.declaringClass != null && field.declaringClass.isEnum() && field.isStatic() && field.isFinal() && field.type == field.declaringClass ? 7 : 6;
			if (field.isStatic()) modifiers |= 2;
			if (field.isFinal()) modifiers |= 4;
			if (field.isDeprecated()) modifiers |= 8;
		} else if (binding instanceof LocalVariableBinding local) {
			kind = local.isParameter() ? 4 : 5;
			if (local.isFinal()) modifiers |= 4;
		} else if (binding instanceof ReferenceBinding type) {
			symbol = type.erasure() instanceof ReferenceBinding && !type.isTypeVariable() ? type.erasure() : type;
			kind = type.isTypeVariable() ? 3 : type.isInterface() ? 1 : type.isEnum() ? 2 : 0;
			if (type.isDeprecated()) modifiers |= 8;
		} else {
			return;
		}
		Integer id = this.ids.get(symbol);
		if (id == null) this.ids.put(symbol, id = this.ids.size());
		this.uses.add(new Use(start, last + 1, id, kind, modifiers));
	}

	private void add(long position, Binding binding) {
		add((int) (position >>> 32), (int) position, binding, false);
	}

	private void add(TypeReference reference, Binding binding) {
		if (!(binding instanceof TypeBinding type)) return;
		Binding leaf = type.leafComponentType();
		if (reference instanceof QualifiedTypeReference qualified) {
			// java.util.Map.Entry: the last names are types, the first ones packages.
			for (int i = qualified.sourcePositions.length - 1; i >= 0 && leaf instanceof ReferenceBinding; i--) {
				add(qualified.sourcePositions[i], leaf);
				leaf = ((ReferenceBinding) leaf).enclosingType();
			}
		} else if (reference instanceof SingleTypeReference single && single.isTypeNameVar(null)) {
			// Not a use of a name, but hovering tells what was inferred.
			if (this.found == null && this.target >= single.sourceStart && this.target <= single.sourceEnd + 1) this.found = type;
		} else if (reference instanceof SingleTypeReference single) {
			add(single.sourceStart, single.sourceStart + single.token.length - 1, leaf, false);
		}
	}

	// Declarations

	private void declare(TypeDeclaration type) {
		if ((type.bits & org.eclipse.jdt.internal.compiler.ast.ASTNode.IsAnonymousType) == 0) add(type.sourceStart, type.sourceEnd, type.binding, true);
	}

	@Override
	public boolean visit(TypeDeclaration type, BlockScope scope) {
		declare(type);
		return true;
	}

	@Override
	public boolean visit(TypeDeclaration type, ClassScope scope) {
		declare(type);
		return true;
	}

	@Override
	public boolean visit(TypeDeclaration type, CompilationUnitScope scope) {
		declare(type);
		return true;
	}

	@Override
	public boolean visit(MethodDeclaration method, ClassScope scope) {
		add(method.sourceStart, method.sourceStart + method.selector.length - 1, method.binding, true);
		return true;
	}

	@Override
	public boolean visit(ConstructorDeclaration constructor, ClassScope scope) {
		if (constructor.isDefaultConstructor()) return false;
		if (constructor.binding != null)
			add(constructor.sourceStart, constructor.sourceStart + constructor.selector.length - 1, constructor.binding.declaringClass, false);
		return true;
	}

	@Override
	public boolean visit(FieldDeclaration field, MethodScope scope) {
		add(field.sourceStart, field.sourceEnd, field.binding, true);
		return true;
	}

	@Override
	public boolean visit(RecordComponent component, BlockScope scope) {
		if (component.binding != null) add(component.sourceStart, component.sourceEnd, component.binding.declaringRecord.getField(component.name, true), true);
		return true;
	}

	@Override
	public boolean visit(LocalDeclaration local, BlockScope scope) {
		add(local.sourceStart, local.sourceEnd, local.binding, true);
		return true;
	}

	@Override
	public boolean visit(Argument argument, BlockScope scope) {
		add(argument.sourceStart, argument.sourceEnd, argument.binding, true);
		return true;
	}

	@Override
	public boolean visit(Argument argument, ClassScope scope) {
		add(argument.sourceStart, argument.sourceEnd, argument.binding, true);
		return true;
	}

	private void declare(TypeParameter parameter) {
		add(parameter.sourceStart, parameter.sourceStart + parameter.name.length - 1, parameter.binding, true);
	}

	@Override
	public boolean visit(TypeParameter parameter, BlockScope scope) {
		declare(parameter);
		return true;
	}

	@Override
	public boolean visit(TypeParameter parameter, ClassScope scope) {
		declare(parameter);
		return true;
	}

	// Uses

	@Override
	public boolean visit(SingleNameReference name, BlockScope scope) {
		add(name.sourceStart, name.sourceEnd, name.binding, false);
		return true;
	}

	@Override
	public boolean visit(QualifiedNameReference name, BlockScope scope) {
		int first = name.indexOfFirstFieldBinding - 1;
		if (first >= 0 && first < name.sourcePositions.length) {
			add(name.sourcePositions[first], name.binding);
			// The type before a static field, as in Main.count
			if (first > 0 && name.binding instanceof FieldBinding field && field.isStatic()) add(name.sourcePositions[first - 1], field.declaringClass);
		}
		for (int i = 0; name.otherBindings != null && i < name.otherBindings.length; i++) {
			int index = name.indexOfFirstFieldBinding + i;
			if (index >= 0 && index < name.sourcePositions.length) add(name.sourcePositions[index], name.otherBindings[i]);
		}
		return true;
	}

	@Override
	public boolean visit(FieldReference field, BlockScope scope) {
		add(field.nameSourcePosition, field.binding);
		return true;
	}

	@Override
	public boolean visit(MessageSend call, BlockScope scope) {
		add(call.nameSourcePosition, call.binding);
		return true;
	}

	@Override
	public boolean visit(ReferenceExpression reference, BlockScope scope) {
		if (!reference.isConstructorReference()) add(reference.nameSourceStart, reference.sourceEnd, reference.binding, false);
		return true;
	}

	@Override
	public boolean visit(AllocationExpression creation, BlockScope scope) {
		// The name stands for the class, but hovering should tell which constructor is called.
		if (creation.type != null && creation.binding != null && creation.binding.isValidBinding() && this.found == null) {
			int start = creation.type.sourceStart;
			int length = creation.type.getLastToken().length;
			if (creation.type instanceof SingleTypeReference && this.target >= start && this.target <= start + length) this.found = creation.binding;
		}
		return true;
	}

	@Override
	public boolean visit(SingleTypeReference type, BlockScope scope) {
		add(type, type.resolvedType);
		return true;
	}

	@Override
	public boolean visit(SingleTypeReference type, ClassScope scope) {
		add(type, type.resolvedType);
		return true;
	}

	@Override
	public boolean visit(ArrayTypeReference type, BlockScope scope) {
		add(type, type.resolvedType);
		return true;
	}

	@Override
	public boolean visit(ArrayTypeReference type, ClassScope scope) {
		add(type, type.resolvedType);
		return true;
	}

	@Override
	public boolean visit(ParameterizedSingleTypeReference type, BlockScope scope) {
		add(type, type.resolvedType);
		return true;
	}

	@Override
	public boolean visit(ParameterizedSingleTypeReference type, ClassScope scope) {
		add(type, type.resolvedType);
		return true;
	}

	@Override
	public boolean visit(QualifiedTypeReference type, BlockScope scope) {
		add(type, type.resolvedType);
		return true;
	}

	@Override
	public boolean visit(QualifiedTypeReference type, ClassScope scope) {
		add(type, type.resolvedType);
		return true;
	}

	@Override
	public boolean visit(ArrayQualifiedTypeReference type, BlockScope scope) {
		add(type, type.resolvedType);
		return true;
	}

	@Override
	public boolean visit(ArrayQualifiedTypeReference type, ClassScope scope) {
		add(type, type.resolvedType);
		return true;
	}

	@Override
	public boolean visit(ParameterizedQualifiedTypeReference type, BlockScope scope) {
		add(type, type.resolvedType);
		return true;
	}

	@Override
	public boolean visit(ParameterizedQualifiedTypeReference type, ClassScope scope) {
		add(type, type.resolvedType);
		return true;
	}

	@Override
	public boolean visit(Javadoc javadoc, BlockScope scope) {
		return false;
	}

	@Override
	public boolean visit(Javadoc javadoc, ClassScope scope) {
		return false;
	}
}
