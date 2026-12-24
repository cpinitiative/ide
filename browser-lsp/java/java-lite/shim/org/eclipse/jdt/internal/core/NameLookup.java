package org.eclipse.jdt.internal.core;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.IType;

/** Finds model elements by name; there are none. */
public class NameLookup {
	public static class Answer {
		public IType type;
	}

	public Answer findType(String typeName, String packageName, boolean partialMatch, int acceptFlags,
			boolean checkRestrictions) {
		return null;
	}

	public Answer findType(String typeName, String packageName, boolean partialMatch, int acceptFlags,
			boolean considerSecondaryTypes, boolean waitForIndexes, boolean checkRestrictions, IProgressMonitor monitor) {
		return null;
	}
}
