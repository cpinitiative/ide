package org.eclipse.jdt.core.search;

import org.eclipse.jdt.core.IType;

public class SearchMatch {
	private final IType element;

	SearchMatch(IType element) {
		this.element = element;
	}

	public Object getElement() {
		return this.element;
	}
}
