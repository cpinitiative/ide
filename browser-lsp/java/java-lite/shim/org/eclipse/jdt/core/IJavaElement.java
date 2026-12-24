package org.eclipse.jdt.core;

import org.eclipse.core.runtime.IAdaptable;

/** There is no Java model here: the only instances are {@link IJavaProject} and {@link IType}. */
public interface IJavaElement extends IAdaptable {
	int TYPE = 7;

	default String getElementName() {
		return "";
	}

	default int getElementType() {
		return 0;
	}

	default IJavaElement getAncestor(int type) {
		return null;
	}

	default IJavaElement getParent() {
		return null;
	}

	default IJavaProject getJavaProject() {
		return null;
	}
}
