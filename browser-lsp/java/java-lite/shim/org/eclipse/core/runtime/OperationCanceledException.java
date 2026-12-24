package org.eclipse.core.runtime;

public final class OperationCanceledException extends RuntimeException {
	private static final long serialVersionUID = 1L;

	public OperationCanceledException() {
		super(null, null, false, false);
	}
}
