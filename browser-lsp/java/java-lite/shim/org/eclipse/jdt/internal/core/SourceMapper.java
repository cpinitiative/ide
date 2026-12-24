package org.eclipse.jdt.internal.core;

import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.internal.compiler.env.IBinaryType;

public abstract class SourceMapper {
	public abstract char[] findSource(IType type, IBinaryType info);

	public abstract char[][] getMethodParameterNames(IMethod method);

	public abstract void mapSource(NamedMember typeOrModule, char[] contents, IBinaryType info);
}
