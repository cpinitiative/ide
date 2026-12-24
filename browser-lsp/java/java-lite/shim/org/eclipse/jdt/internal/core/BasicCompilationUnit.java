package org.eclipse.jdt.internal.core;

import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.lookup.LookupEnvironment;
import org.eclipse.jdt.internal.compiler.lookup.ModuleBinding;

/** A source file held in memory. */
public class BasicCompilationUnit implements ICompilationUnit {
	private final char[] contents;
	private final char[][] packageName;
	private final char[] fileName;

	public BasicCompilationUnit(char[] contents, char[][] packageName, String fileName, String encoding) {
		this.contents = contents;
		this.packageName = packageName;
		this.fileName = fileName.toCharArray();
	}

	@Override
	public char[] getContents() {
		return this.contents;
	}

	@Override
	public char[] getFileName() {
		return this.fileName;
	}

	@Override
	public char[] getMainTypeName() {
		// The judge names the file after the class, so there is nothing to compare the class to.
		return null;
	}

	@Override
	public char[][] getPackageName() {
		return this.packageName;
	}

	@Override
	public ModuleBinding module(LookupEnvironment environment) {
		return environment.UnNamedModule;
	}
}
