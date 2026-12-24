package javalite;

import java.util.Locale;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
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
		try {
			// Unused variables only come to light when code is generated; the code itself is dropped.
			return analyze(api, text, monitor, true);
		} catch (OperationCanceledException e) {
			throw e;
		} catch (AssertionError | RuntimeException e) {
			// A bug in the code generator, for example if a static method has the name of a record's component, or if a
			// record that is matched by a pattern has a component of an unknown type.
			return analyze(api, text, monitor, false);
		}
	}

	private static CompilationUnitDeclaration analyze(ApiArchive api, String text, IProgressMonitor monitor, boolean generateCode) {
		CompilerOptions options = new CompilerOptions(Environment.OPTIONS);
		options.performMethodsFullRecovery = true;
		options.performStatementsRecovery = true;
		options.processAnnotations = false;
		Compiler compiler = new Compiler(new Environment(api, monitor), DefaultErrorHandlingPolicies.proceedWithAllProblems(),
				options, result -> { }, new DefaultProblemFactory(Locale.ENGLISH));
		compiler.useSingleThread = true;
		return compiler.resolve(unit(text), true, true, generateCode);
	}
}
