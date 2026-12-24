package org.eclipse.jdt.internal.core;

import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.internal.compiler.env.ISourceType;

public abstract class SourceTypeElementInfo implements ISourceType {
	public abstract IType getHandle();
}
