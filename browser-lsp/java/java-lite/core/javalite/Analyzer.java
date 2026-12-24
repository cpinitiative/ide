package javalite;

import java.util.Locale;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.internal.compiler.Compiler;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;
import org.eclipse.jdt.internal.core.BasicCompilationUnit;

/** Compiles the open file. */
final class Analyzer {
	private Analyzer() {
	}

	static BasicCompilationUnit unit(String text) {
		return new BasicCompilationUnit(text.toCharArray(), null, "/Main.java", null);
	}

	/** The result has all types resolved; problems are in its compilationResult. */
	static CompilationUnitDeclaration analyze(ApiArchive api, String text, IProgressMonitor monitor) {
		CompilerOptions options = new CompilerOptions(Environment.OPTIONS);
		options.performMethodsFullRecovery = true;
		options.performStatementsRecovery = true;
		options.processAnnotations = false;
		Compiler compiler = new Compiler(new Environment(api, monitor), DefaultErrorHandlingPolicies.proceedWithAllProblems(),
				options, result -> { }, new DefaultProblemFactory(Locale.ENGLISH));
		compiler.useSingleThread = true;
		// Unused variables only come to light when code is generated; the code itself is dropped.
		return compiler.resolve(unit(text), true, true, true);
	}
}
