package org.eclipse.jdt.internal.core.search.matching;

import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.internal.compiler.env.INameEnvironment;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;

/** The engine's second, uncached view of the project; the class files here are always cached. */
public class JavaSearchNameEnvironment implements INameEnvironment {
	private final INameEnvironment environment;

	public JavaSearchNameEnvironment(IJavaProject project, ICompilationUnit[] workingCopies) {
		this.environment = project.environment();
	}

	@Override
	public NameEnvironmentAnswer findType(char[][] compoundName) {
		return this.environment.findType(compoundName);
	}

	@Override
	public NameEnvironmentAnswer findType(char[] name, char[][] packageName) {
		return this.environment.findType(name, packageName);
	}

	@Override
	public boolean isPackage(char[][] parentPackageName, char[] packageName) {
		return this.environment.isPackage(parentPackageName, packageName);
	}

	@Override
	public void cleanup() {
	}
}
