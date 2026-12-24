package org.eclipse.jdt.core;

import org.eclipse.core.runtime.IProgressMonitor;

/** A result of {@link org.eclipse.jdt.core.search.SearchEngine}, of which only the name is asked for. */
public interface IType extends IJavaElement {
	String getFullyQualifiedName();

	default int getFlags() {
		return 0;
	}

	default ICompilationUnit getCompilationUnit() {
		return null;
	}

	default IType getDeclaringType() {
		return null;
	}

	default IPackageFragment getPackageFragment() {
		return null;
	}

	default IType[] getTypes() {
		return new IType[0];
	}

	default IMethod getMethod(String name, String[] parameterTypeSignatures) {
		return null;
	}

	default IMethod[] findMethods(IMethod method) {
		return null;
	}

	default boolean isLocal() {
		return false;
	}

	default boolean isMember() {
		return false;
	}

	default ITypeHierarchy newTypeHierarchy(IJavaProject project, IProgressMonitor monitor) {
		return null;
	}
}
