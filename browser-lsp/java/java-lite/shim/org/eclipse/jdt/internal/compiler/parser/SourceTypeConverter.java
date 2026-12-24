package org.eclipse.jdt.internal.compiler.parser;

import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.env.ISourceType;
import org.eclipse.jdt.internal.compiler.problem.ProblemReporter;

/** Turns types of the workspace model into syntax trees; every type here is a class file or in the open file. */
public class SourceTypeConverter {
	public static CompilationUnitDeclaration buildCompilationUnit(ISourceType[] types, int flags,
			ProblemReporter reporter, CompilationResult result) {
		return null;
	}
}
