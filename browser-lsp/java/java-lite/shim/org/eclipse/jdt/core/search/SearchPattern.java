package org.eclipse.jdt.core.search;

import java.util.ArrayList;
import java.util.List;

/** Only searches for implementations of interfaces are supported, which is all the engine makes. */
public final class SearchPattern {
	public static final int R_EXACT_MATCH = 0;
	public static final int R_PREFIX_MATCH = 0x0001;
	public static final int R_CAMELCASE_MATCH = 0x0080;

	final List<String> interfaces = new ArrayList<>();

	public static SearchPattern createPattern(String name, int searchFor, int limitTo, int matchRule) {
		SearchPattern pattern = new SearchPattern();
		pattern.interfaces.add(name);
		return pattern;
	}

	public static SearchPattern createOrPattern(SearchPattern left, SearchPattern right) {
		SearchPattern pattern = new SearchPattern();
		pattern.interfaces.addAll(left.interfaces);
		pattern.interfaces.addAll(right.interfaces);
		return pattern;
	}
}
