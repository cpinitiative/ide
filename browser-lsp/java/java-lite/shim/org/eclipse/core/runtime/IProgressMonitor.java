package org.eclipse.core.runtime;

/** The part of the Eclipse interface that code completion calls; used here only for cancellation. */
public interface IProgressMonitor {
	int UNKNOWN = -1;

	default void beginTask(String name, int totalWork) {
	}

	default void done() {
	}

	boolean isCanceled();
}
