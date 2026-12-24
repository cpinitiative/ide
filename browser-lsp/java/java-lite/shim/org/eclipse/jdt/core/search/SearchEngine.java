package org.eclipse.jdt.core.search;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;

/** Finds what "new" can offer where an interface is expected. */
public class SearchEngine {
	public SearchEngine() {
	}

	public SearchEngine(ICompilationUnit[] workingCopies) {
	}

	public static IJavaSearchScope createJavaSearchScope(IJavaElement[] elements) {
		return ((IJavaProject) elements[0]).environment();
	}

	public static SearchParticipant getDefaultSearchParticipant() {
		return null;
	}

	public void search(SearchPattern pattern, SearchParticipant[] participants, IJavaSearchScope scope,
			SearchRequestor requestor, IProgressMonitor monitor) throws CoreException {
		for (String name : pattern.interfaces)
			for (String implementation : scope.findImplementations(name))
				requestor.acceptSearchMatch(new SearchMatch(() -> implementation));
	}
}
