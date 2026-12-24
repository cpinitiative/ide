package org.eclipse.jdt.core.dom;

import java.util.Map;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.IClassFile;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;
import org.eclipse.jdt.internal.compiler.problem.ProblemReporter;
import org.eclipse.jdt.internal.core.BasicCompilationUnit;
import org.eclipse.jdt.internal.core.util.CommentRecorderParser;

/** The syntax tree that the formatter works on. Only whole files, and no name resolution. */
public final class ASTParser {
	private final int apiLevel;
	private char[] source;
	private Map<String, String> options;

	private ASTParser(int apiLevel) {
		this.apiLevel = apiLevel;
	}

	public static ASTParser newParser(int apiLevel) {
		return new ASTParser(apiLevel);
	}

	public void setSource(char[] source) {
		this.source = source;
	}

	public void setKind(int kind) {
	}

	public void setCompilerOptions(Map<String, String> options) {
		this.options = options;
	}

	/** Only formats module-info.java, or examples in Javadoc that are nothing else. A syntax error makes it leave them alone. */
	public void setSource(ICompilationUnit moduleInfo) {
		this.source = new char[] { '(' };
	}

	// Called by unused methods.

	public void setSource(IClassFile file) {
		throw new UnsupportedOperationException();
	}

	public void setProject(IJavaProject project) {
	}

	public void setResolveBindings(boolean resolve) {
	}

	public void setUnitName(String name) {
	}

	/** As in CompilationUnitResolver.parse and convert. */
	public ASTNode createAST(IProgressMonitor monitor) {
		CompilerOptions compilerOptions = new CompilerOptions(this.options);
		compilerOptions.performMethodsFullRecovery = false;
		compilerOptions.performStatementsRecovery = false;
		CommentRecorderParser parser = new CommentRecorderParser(new ProblemReporter(DefaultErrorHandlingPolicies.proceedWithAllProblems(),
				compilerOptions, new DefaultProblemFactory()), false);
		BasicCompilationUnit file = new BasicCompilationUnit(this.source, null, "", null);
		CompilationUnitDeclaration unit = parser.dietParse(file, new CompilationResult(file, 0, 0, compilerOptions.maxProblemsPerUnit));
		if (unit.types != null) for (TypeDeclaration type : unit.types) type.parseMethods(parser, unit);

		AST ast = AST.newAST(this.apiLevel, true);
		ast.scanner.sourceLevel = compilerOptions.sourceLevel;
		ast.scanner.complianceLevel = compilerOptions.sourceLevel;
		ast.setDefaultNodeFlag(ASTNode.ORIGINAL);
		ast.setBindingResolver(new BindingResolver());
		ASTConverter converter = new ASTConverter(this.options, false, monitor);
		converter.setAST(ast);
		CompilationUnit result = converter.convert(unit, this.source);
		result.setLineEndTable(unit.compilationResult.getLineSeparatorPositions());
		return result;
	}
}
