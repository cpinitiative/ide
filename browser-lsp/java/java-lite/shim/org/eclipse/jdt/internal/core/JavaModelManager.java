package org.eclipse.jdt.internal.core;

import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.WorkingCopyOwner;

/** The workspace singleton, reduced to the no-ops completion calls. */
public class JavaModelManager {
	public static final boolean VERBOSE = false;
	private static final JavaModelManager INSTANCE = new JavaModelManager();

	public static JavaModelManager getJavaModelManager() {
		return INSTANCE;
	}

	public static ModuleSourcePathManager getModulePathManager() {
		return new ModuleSourcePathManager();
	}

	public static void trace(String message) {
	}

	public static void trace(String message, Exception exception) {
	}

	public void cacheZipFiles(Object owner) {
	}

	public void flushZipFiles(Object owner) {
	}

	public int getOpenableCacheSize() {
		return 0;
	}

	public ICompilationUnit[] getWorkingCopies(WorkingCopyOwner owner, boolean addPrimary) {
		return new ICompilationUnit[0];
	}
}
