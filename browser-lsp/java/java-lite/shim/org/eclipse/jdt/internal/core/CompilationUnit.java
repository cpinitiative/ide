package org.eclipse.jdt.internal.core;

import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.WorkingCopyOwner;

/** This one, JavaProject and SourceModule are for formatting module-info.java, which doesn't happen. */
public abstract class CompilationUnit implements ICompilationUnit {
	public WorkingCopyOwner owner;

	protected CompilationUnit(PackageFragment parent, String name, WorkingCopyOwner owner) {
	}

	public abstract char[] getContents();

	public abstract CompilationUnit originalFromClone();
}
