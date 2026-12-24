package org.eclipse.jdt.internal.core;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.search.IJavaSearchScope;
import org.eclipse.jdt.internal.codeassist.ISearchRequestor;
import org.eclipse.jdt.internal.compiler.env.INameEnvironment;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;
import org.eclipse.jdt.internal.compiler.lookup.ModuleBinding;

/**
 * What the completion engine asks of its surroundings. The original answers from the workspace
 * model and search index; subclasses here answer from a fixed set of class files.
 */
public abstract class SearchableEnvironment implements INameEnvironment, IJavaSearchScope {
	/** Passed by the engine to its proposals, which look for parameter names there. */
	public final NameLookup nameLookup = new NameLookup();

	public abstract void findTypes(char[] prefix, boolean findMembers, int matchRule, int searchFor,
			boolean resolveDocumentName, ISearchRequestor requestor, IProgressMonitor monitor);

	public abstract void findExactTypes(char[] name, boolean findMembers, int searchFor, ISearchRequestor requestor);

	public abstract void findConstructorDeclarations(char[] prefix, int matchRule, boolean resolveDocumentName,
			ISearchRequestor requestor, IProgressMonitor monitor);

	public abstract void findPackages(char[] prefix, ISearchRequestor requestor);

	public void findPackages(char[] prefix, ISearchRequestor requestor, IPackageFragmentRoot[] roots, boolean followRequires) {
		findPackages(prefix, requestor);
	}

	public void findModules(char[] prefix, ISearchRequestor requestor, IJavaProject project) {
	}

	public NameEnvironmentAnswer findTypeInModules(char[][] compoundName, ModuleBinding module) {
		return findType(compoundName);
	}

	public static IPackageFragmentRoot[] getOwnedPackageFragmentRoots(IJavaProject project) {
		return new IPackageFragmentRoot[0];
	}
}
