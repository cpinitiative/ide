package org.eclipse.jdt.internal.core;

import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.internal.compiler.env.IElementInfo;

/**
 * Java model elements never exist here. This class and its neighbours (BinaryType, SourceType, ...)
 * only satisfy references from code paths that {@link NameLookup} finding nothing keeps closed.
 */
public abstract class JavaElement {
	public IElementInfo getElementInfo() throws JavaModelException {
		throw new JavaModelException();
	}

	public SourceMapper getSourceMapper() {
		return null;
	}
}
