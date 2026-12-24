package org.eclipse.jdt.internal.core;

import org.eclipse.jdt.core.IModuleDescription;

public class JavaElementRequestor implements IJavaElementRequestor {
	public IModuleDescription[] getModules() {
		return new IModuleDescription[0];
	}
}
