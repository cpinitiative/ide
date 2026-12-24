package org.eclipse.jdt.internal.compiler;

import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;

/** The original reads files ahead on a thread pool. */
public class ReadManager {
	public ReadManager(ICompilationUnit[] files, int length) {
	}

	public char[] getContents(ICompilationUnit unit) {
		return unit.getContents();
	}

	public void shutdown() {
	}
}
