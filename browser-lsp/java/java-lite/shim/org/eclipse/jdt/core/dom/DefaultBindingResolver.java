package org.eclipse.jdt.core.dom;

import org.eclipse.jdt.core.WorkingCopyOwner;
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope;

/** Syntax trees have no bindings here. */
class DefaultBindingResolver extends BindingResolver {
	static class BindingTables {
	}

	boolean isRecoveringBindings;

	DefaultBindingResolver(CompilationUnitScope scope, WorkingCopyOwner owner, BindingTables tables, boolean isRecovering, boolean fromJavaProject) {
		throw new UnsupportedOperationException();
	}
}
