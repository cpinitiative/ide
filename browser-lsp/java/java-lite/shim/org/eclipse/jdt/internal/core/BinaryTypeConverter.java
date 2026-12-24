package org.eclipse.jdt.internal.core;

import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.problem.ProblemReporter;
import org.eclipse.jdt.internal.core.util.HashSetOfCharArrayArray;

/** Used only to complete a snippet in the context of a class file. */
public class BinaryTypeConverter {
	public BinaryTypeConverter(ProblemReporter reporter, CompilationResult result, HashSetOfCharArrayArray typeNames) {
	}

	public TypeDeclaration buildTypeDeclaration(IType type, CompilationUnitDeclaration unit) {
		return null;
	}
}
