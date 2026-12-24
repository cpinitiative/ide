package org.eclipse.jdt.internal.compiler.lookup;

import org.eclipse.jdt.internal.compiler.ast.Argument;
import org.eclipse.jdt.internal.compiler.classfmt.ExternalAnnotationProvider;

/** The original reads nullness annotations from files next to the source. There are none, so nothing calls this. */
class ExternalAnnotationSuperimposer {
	static void apply(SourceTypeBinding type, String externalAnnotationPath) {
	}

	static void annotateComponentBinding(RecordComponentBinding component, ExternalAnnotationProvider provider, LookupEnvironment environment) {
	}

	static void annotateFieldBinding(FieldBinding field, ExternalAnnotationProvider provider, LookupEnvironment environment) {
	}

	static void annotateMethodBinding(MethodBinding method, Argument[] arguments, ExternalAnnotationProvider provider, LookupEnvironment environment) {
	}
}
