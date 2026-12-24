package org.eclipse.jdt.internal.compiler.tool;

/** The javax.tools front end is not needed, only these constants that the compiler core throws. */
public final class EclipseCompiler {
	public static final RuntimeException UNEXPECTED_CONTROL_FLOW = new RuntimeException("Unexpected control flow");
	public static final RuntimeException UNSUPPORTED_OPERATION = new UnsupportedOperationException();
}
