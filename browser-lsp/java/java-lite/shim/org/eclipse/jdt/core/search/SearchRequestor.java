package org.eclipse.jdt.core.search;

import org.eclipse.core.runtime.CoreException;

public abstract class SearchRequestor {
	public abstract void acceptSearchMatch(SearchMatch match) throws CoreException;
}
