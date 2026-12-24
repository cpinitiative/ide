package javalite;

import org.eclipse.jdt.core.Signature;
import org.eclipse.jdt.core.compiler.CharOperation;
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.env.IBinaryMethod;
import org.eclipse.jdt.internal.compiler.env.IBinaryType;
import org.eclipse.jdt.internal.compiler.impl.Constant;
import org.eclipse.jdt.internal.compiler.lookup.Binding;
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.PackageBinding;
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.TypeVariableBinding;
import org.eclipse.jdt.internal.compiler.lookup.VariableBinding;

/** Turns signatures and bindings into text for people, and into keys for {@link Docs}. */
final class Labels {
	private Labels() {
	}

	/** The type without packages, such as {@code Map.Entry<String,Integer>}. */
	static String type(char[] signature) {
		String name = new String(Signature.getSignatureSimpleName(Signature.removeCapture(signature)));
		// JDT leaves the packages on the bounds of wildcards.
		StringBuilder out = new StringBuilder();
		int start = 0;
		for (int i = 0; i <= name.length(); i++) {
			char c = i < name.length() ? name.charAt(i) : ' ';
			if (Character.isJavaIdentifierPart(c)) continue;
			boolean isPackage = c == '.' && Character.isLowerCase(name.charAt(start)) && i + 1 < name.length() && name.charAt(i + 1) != '.' && i > start;
			if (!isPackage) out.append(name, start, Math.min(i + 1, name.length()));
			start = i + 1;
			if (start >= name.length()) break;
		}
		return out.toString();
	}

	static String type(TypeBinding type) {
		String name = new String(type.shortReadableName());
		for (int capture = name.indexOf("capture#"); capture >= 0; capture = name.indexOf("capture#", capture))
			name = name.substring(0, capture) + name.substring(name.indexOf("-of ", capture) + 4);
		return name;
	}

	/** Such as {@code (int index, E element)}. Names may be null. */
	static String parameters(char[] methodSignature, char[][] names, boolean varargs) {
		char[][] types = Signature.getParameterTypes(methodSignature);
		String[] labels = new String[types.length];
		for (int i = 0; i < types.length; i++) labels[i] = type(types[i]);
		return parameters(labels, names, varargs);
	}

	static String parameters(String[] types, char[][] names, boolean varargs) {
		StringBuilder out = new StringBuilder("(");
		for (int i = 0; i < types.length; i++) {
			if (i > 0) out.append(", ");
			String type = types[i];
			if (varargs && i == types.length - 1 && type.endsWith("[]")) type = type.substring(0, type.length() - 2) + "...";
			out.append(type).append(' ').append(name(names, i));
		}
		return out.append(')').toString();
	}

	/** The name of a parameter; not all are known, notably not those of constructors of inner classes. */
	static String name(char[][] names, int index) {
		return names != null && index < names.length ? new String(names[index]) : "arg" + index;
	}

	/** Declared parameter names, or null if unknown. */
	static char[][] parameterNames(MethodBinding method) {
		MethodBinding original = method.original();
		int count = original.parameters.length;
		if (original.parameterNames != null && original.parameterNames.length == count) return original.parameterNames;
		AbstractMethodDeclaration declaration = original.declaringClass instanceof org.eclipse.jdt.internal.compiler.lookup.SourceTypeBinding
				? original.sourceMethod() : null;
		if (declaration == null || declaration.arguments(true) == null || declaration.arguments(true).length != count) return null;
		char[][] names = new char[count][];
		for (int i = 0; i < count; i++) names[i] = declaration.arguments(true)[i].name;
		return names;
	}

	static String parameters(MethodBinding method) {
		String[] types = new String[method.parameters.length];
		for (int i = 0; i < types.length; i++) types[i] = type(method.parameters[i]);
		return parameters(types, parameterNames(method), method.isVarargs());
	}

	/** The declaration shown when hovering over a use of the binding. */
	static String declaration(Binding binding) {
		if (binding instanceof MethodBinding method) {
			String parameters = parameters(method);
			if (method.isConstructor()) return type(method.declaringClass) + parameters;
			return type(method.returnType) + " " + type(method.declaringClass) + "." + new String(method.selector) + parameters;
		}
		if (binding instanceof VariableBinding variable) {
			String owner = variable instanceof FieldBinding field && field.declaringClass != null ? type(field.declaringClass) + "." : "";
			Constant constant = variable.constant();
			String value = constant == null || constant == Constant.NotAConstant || !variable.isFinal() ? ""
					: " = " + (constant.typeID() == org.eclipse.jdt.internal.compiler.lookup.TypeIds.T_JavaLangString
							? Json.write(constant.stringValue()) : constant.stringValue());
			return (variable.type == null ? "?" : type(variable.type)) + " " + owner + new String(variable.name) + value;
		}
		if (binding instanceof TypeVariableBinding) return new String(((TypeVariableBinding) binding).sourceName);
		if (binding instanceof ReferenceBinding type) {
			String kind = type.isAnnotationType() ? "@interface " : type.isInterface() ? "interface " : type.isEnum() ? "enum "
					: type.isRecord() ? "record " : "class ";
			String packageName = new String(type.qualifiedPackageName());
			return kind + (packageName.isEmpty() ? "" : packageName + ".") + type(type);
		}
		if (binding instanceof PackageBinding) return "package " + new String(binding.readableName());
		return binding instanceof TypeBinding type ? type(type) : new String(binding.readableName());
	}

	// Keys for documentation

	/** Such as {@code java/util/Map$Entry}. */
	static String binaryName(ReferenceBinding type) {
		return new String(((ReferenceBinding) type.erasure()).constantPoolName());
	}

	static String docKey(Binding binding) {
		if (binding instanceof MethodBinding method) {
			MethodBinding original = method.original();
			StringBuilder out = new StringBuilder().append(original.selector).append('(');
			for (int i = 0; i < original.parameters.length; i++) {
				if (i > 0) out.append(',');
				TypeBinding erasure = original.parameters[i].erasure();
				out.append(simpleName(new String(erasure.sourceName() == null ? erasure.readableName() : erasure.sourceName())));
			}
			return out.append(')').toString();
		}
		return binding instanceof FieldBinding field ? new String(field.name) : "";
	}

	/** The constructor that is only known by its generic signature, or null. */
	static IBinaryMethod constructor(IBinaryType type, char[] signature) {
		if (type.getMethods() == null) return null;
		for (IBinaryMethod method : type.getMethods()) {
			char[] candidate = method.getGenericSignature() != null ? method.getGenericSignature() : method.getMethodDescriptor();
			if (method.isConstructor() && CharOperation.equals(CharOperation.replaceOnCopy(candidate, '/', '.'), signature)) return method;
		}
		return null;
	}

	static String docKey(IBinaryMethod constructor) {
		StringBuilder out = new StringBuilder("<init>(");
		for (char[] parameter : Signature.getParameterTypes(CharOperation.replaceOnCopy(constructor.getMethodDescriptor(), '/', '.'))) {
			if (out.charAt(out.length() - 1) != '(') out.append(',');
			out.append(simpleName(new String(Signature.toCharArray(parameter))));
		}
		return out.append(')').toString();
	}

	private static String simpleName(String name) {
		return name.substring(Math.max(name.lastIndexOf('.'), name.lastIndexOf('$')) + 1);
	}

	static boolean isVarargs(int flags) {
		return (flags & ClassFileConstants.AccVarargs) != 0;
	}
}
