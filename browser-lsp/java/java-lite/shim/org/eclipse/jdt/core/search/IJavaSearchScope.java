package org.eclipse.jdt.core.search;

import java.util.List;

public interface IJavaSearchScope {
	/** Dotted names of classes that implement the interface, directly or not. */
	List<String> findImplementations(String interfaceName);
}
