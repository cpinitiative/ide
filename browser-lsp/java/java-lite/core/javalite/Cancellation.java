package javalite;

import java.util.function.BooleanSupplier;
import org.eclipse.core.runtime.OperationCanceledException;

/**
 * Stops the compiler or the formatter when a request takes too long. Type inference is exponential in
 * the nesting of lambdas, so a few lines can keep it busy for hours. tools/Link.java inserts calls of
 * {@link #check} into the methods that all their work passes through.
 */
public final class Cancellation {
	private static final ThreadLocal<Cancellation> CURRENT = new ThreadLocal<>();

	private final BooleanSupplier canceled;
	private int calls;

	private Cancellation(BooleanSupplier canceled) {
		this.canceled = canceled;
	}

	/** Runs the action; {@link #check} on this thread throws from the moment the supplier says true. */
	static void during(BooleanSupplier canceled, Runnable action) {
		CURRENT.set(new Cancellation(canceled));
		try {
			action.run();
		} finally {
			CURRENT.remove();
		}
	}

	public static void check() {
		Cancellation current = CURRENT.get();
		// Asking involves reading the clock.
		if (current != null && (++current.calls & 63) == 0 && current.canceled.getAsBoolean()) throw new OperationCanceledException();
	}
}
