package javalite;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.compiler.CharOperation;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.internal.codeassist.ISearchRequestor;
import org.eclipse.jdt.internal.codeassist.impl.AssistOptions;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.env.IBinaryMethod;
import org.eclipse.jdt.internal.compiler.env.IBinaryType;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.core.SearchableEnvironment;

/** Lets the compiler and the completion engine see the JDK, during one request. */
final class Environment extends SearchableEnvironment implements IJavaProject {
	static final Map<String, String> OPTIONS = options();

	private final ApiArchive api;
	private final IProgressMonitor monitor;

	/** @param monitor checked on every lookup, the only point where a compilation can be interrupted */
	Environment(ApiArchive api, IProgressMonitor monitor) {
		this.api = api;
		this.monitor = monitor;
	}

	private static Map<String, String> options() {
		Map<String, String> options = new HashMap<>();
		options.put(CompilerOptions.OPTION_Source, CompilerOptions.VERSION_21);
		options.put(CompilerOptions.OPTION_Compliance, CompilerOptions.VERSION_21);
		options.put(CompilerOptions.OPTION_TargetPlatform, CompilerOptions.VERSION_21);
		options.put(CompilerOptions.OPTION_ReportPreviewFeatures, CompilerOptions.IGNORE);
		options.put(AssistOptions.OPTION_PerformVisibilityCheck, AssistOptions.ENABLED);
		options.put(AssistOptions.OPTION_CamelCaseMatch, AssistOptions.ENABLED);
		options.put(AssistOptions.OPTION_SubwordMatch, AssistOptions.DISABLED);
		return options;
	}

	private void checkCanceled() {
		if (this.monitor.isCanceled()) throw new OperationCanceledException();
	}

	// Compiler

	@Override
	public NameEnvironmentAnswer findType(char[][] compoundName) {
		return find(CharOperation.toString(compoundName).replace('.', '/'));
	}

	@Override
	public NameEnvironmentAnswer findType(char[] name, char[][] packageName) {
		return findType(CharOperation.arrayConcat(packageName, name));
	}

	private NameEnvironmentAnswer find(String name) {
		checkCanceled();
		ApiArchive.Entry entry = this.api.find(name);
		return entry == null ? null : new NameEnvironmentAnswer(entry.read(), null);
	}

	@Override
	public boolean isPackage(char[][] parent, char[] name) {
		return this.api.packages().contains(CharOperation.toString(CharOperation.arrayConcat(parent, name)).replace('.', '/'));
	}

	@Override
	public void cleanup() {
	}

	// Completion

	private interface TypeVisitor {
		void visit(ApiArchive.Entry entry, IBinaryType type);
	}

	private void findTypes(char[] prefix, boolean members, int matchRule, TypeVisitor visitor) {
		int dot = CharOperation.lastIndexOf('.', prefix);
		char[] qualifier = dot < 0 ? null : CharOperation.subarray(prefix, 0, dot);
		char[] name = CharOperation.subarray(prefix, dot + 1, prefix.length);
		for (ApiArchive.Entry entry : this.api.entries()) {
			if (entry.enclosingNames.length > 0 && !members) continue;
			if (qualifier == null ? !entry.common : !CharOperation.equals(qualifier, entry.packageName)) continue;
			boolean matches = matchRule == SearchPattern.R_EXACT_MATCH ? CharOperation.equals(name, entry.simpleName)
					: CharOperation.prefixEquals(name, entry.simpleName, false)
							|| (matchRule & SearchPattern.R_CAMELCASE_MATCH) != 0 && CharOperation.camelCaseMatch(name, entry.simpleName);
			if (matches) {
				checkCanceled();
				visitor.visit(entry, entry.read());
			}
		}
	}

	@Override
	public void findTypes(char[] prefix, boolean findMembers, int matchRule, int searchFor, boolean resolveDocumentName,
			ISearchRequestor requestor, IProgressMonitor progress) {
		findTypes(prefix, findMembers, matchRule, (entry, type) -> {
			if (matchesKind(type.getModifiers(), searchFor))
				requestor.acceptType(entry.packageName, entry.simpleName, entry.enclosingNames, type.getModifiers(), null);
		});
	}

	@Override
	public void findExactTypes(char[] name, boolean findMembers, int searchFor, ISearchRequestor requestor) {
		findTypes(name, findMembers, SearchPattern.R_EXACT_MATCH, searchFor, false, requestor, null);
	}

	private static boolean matchesKind(int modifiers, int searchFor) {
		boolean isAnnotation = (modifiers & ClassFileConstants.AccAnnotation) != 0;
		boolean isInterface = (modifiers & ClassFileConstants.AccInterface) != 0;
		boolean isEnum = (modifiers & ClassFileConstants.AccEnum) != 0;
		return switch (searchFor) {
			case IJavaSearchConstants.CLASS -> !isInterface && !isEnum;
			case IJavaSearchConstants.INTERFACE -> isInterface && !isAnnotation;
			case IJavaSearchConstants.INTERFACE_AND_ANNOTATION -> isInterface;
			case IJavaSearchConstants.ENUM -> isEnum;
			case IJavaSearchConstants.ANNOTATION_TYPE -> isAnnotation;
			default -> true;
		};
	}

	@Override
	public void findConstructorDeclarations(char[] prefix, int matchRule, boolean resolveDocumentName,
			ISearchRequestor requestor, IProgressMonitor progress) {
		findTypes(prefix, false, matchRule, (entry, type) -> {
			if ((type.getModifiers() & ClassFileConstants.AccInterface) != 0) {
				// -1 stands for the implicit constructor of an anonymous class.
				requestor.acceptConstructor(ClassFileConstants.AccPublic, entry.simpleName, -1, null, CharOperation.NO_CHAR_CHAR,
						CharOperation.NO_CHAR_CHAR, type.getModifiers(), entry.packageName, 0, null, null);
				return;
			}
			IBinaryMethod[] methods = type.getMethods();
			if (methods == null) return;
			for (IBinaryMethod method : methods) {
				if (!method.isConstructor()) continue;
				char[] signature = method.getGenericSignature() != null ? method.getGenericSignature() : method.getMethodDescriptor();
				int count = org.eclipse.jdt.core.Signature.getParameterCount(signature);
				requestor.acceptConstructor(method.getModifiers(), entry.simpleName, count, signature, null,
						method.getArgumentNames(), type.getModifiers(), entry.packageName, 0, null, null);
			}
		});
	}

	@Override
	public void findPackages(char[] prefix, ISearchRequestor requestor) {
		String start = new String(prefix).replace('.', '/');
		for (String name : this.api.packages())
			if (name.startsWith(start)) requestor.acceptPackage(name.replace('/', '.').toCharArray());
	}

	@Override
	public List<String> findImplementations(String interfaceName) {
		// The collections are what matters, and few enough to look through all of them.
		List<String> names = new ArrayList<>();
		for (ApiArchive.Entry entry : this.api.entries()) {
			if (entry.enclosingNames.length > 0 || !CharOperation.equals(entry.packageName, "java.util".toCharArray())) continue;
			int modifiers = entry.read().getModifiers();
			if ((modifiers & (ClassFileConstants.AccInterface | ClassFileConstants.AccAbstract)) != 0) continue;
			if (isSubtype(entry, interfaceName.replace('.', '/'))) names.add(entry.binaryName.replace('/', '.'));
		}
		return names;
	}

	private boolean isSubtype(ApiArchive.Entry entry, String interfaceName) {
		if (entry == null) return false;
		if (entry.binaryName.equals(interfaceName)) return true;
		IBinaryType type = entry.read();
		if (type.getInterfaceNames() != null)
			for (char[] name : type.getInterfaceNames())
				if (isSubtype(this.api.find(new String(name)), interfaceName)) return true;
		return type.getSuperclassName() != null && isSubtype(this.api.find(new String(type.getSuperclassName())), interfaceName);
	}

	// Project

	@Override
	public String getOption(String name, boolean inherit) {
		return OPTIONS.get(name);
	}

	@Override
	public Map<String, String> getOptions(boolean inherit) {
		return OPTIONS;
	}

	@Override
	public SearchableEnvironment environment() {
		return this;
	}
}
