package org.eclipse.jdt.core;

import java.util.Map;
import org.eclipse.jdt.internal.core.SearchableEnvironment;

/** Replaces the workspace project: just compiler options and the types that can be seen. */
public interface IJavaProject extends IJavaElement {
	String getOption(String name, boolean inherit);

	Map<String, String> getOptions(boolean inherit);

	SearchableEnvironment environment();

	default IPackageFragmentRoot[] getAllPackageFragmentRoots() {
		return new IPackageFragmentRoot[0];
	}
}
