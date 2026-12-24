package org.eclipse.jdt.internal.core;

import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.internal.compiler.env.IBinaryType;

public abstract class BinaryType extends NamedMember {
	@Override
	public IBinaryType getElementInfo() throws JavaModelException {
		throw new JavaModelException();
	}
}
