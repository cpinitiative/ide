package javalite.server;

import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * The few threads that do all compiling. A job that does not come back is given up on: its session
 * is closed and another thread takes over, so that the other sessions only notice a delay.
 */
final class Workers {
	/** Longer than any job that checks for cancellation takes to stop. */
	private static final long STUCK_MILLIS = Long.getLong("javalite.stuckMillis", 15_000);
	/** Each stuck thread burns a core for good; past this many, start afresh and let clients reconnect. */
	private static final int MAX_STUCK = 2;
	/** The compiler recurses on nested code; this is address space, touched only when needed. */
	private static final long STACK_BYTES = 16 << 20;

	interface Job {
		void work();

		/** Called from another thread if the job seems to have hung. */
		void abandon();
	}

	private record Running(Job job, long since) {
	}

	private final BlockingQueue<Job> queue = new LinkedBlockingQueue<>();
	private final Map<Thread, Running> running = new ConcurrentHashMap<>();
	private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon().name("timer").factory());
	private int stuck;

	Workers(int count) {
		this.timer.setRemoveOnCancelPolicy(true);
		for (int i = 0; i < count; i++) startThread();
		this.timer.scheduleWithFixedDelay(this::replaceStuckThreads, 1, 1, TimeUnit.SECONDS);
	}

	void submit(Job job) {
		this.queue.add(job);
	}

	ScheduledFuture<?> schedule(Runnable task, long millis) {
		return this.timer.schedule(task, millis, TimeUnit.MILLISECONDS);
	}

	private void startThread() {
		Thread.ofPlatform().daemon().name("worker").stackSize(STACK_BYTES).start(() -> {
			Thread thread = Thread.currentThread();
			while (true) {
				Job job;
				try {
					job = this.queue.take();
				} catch (InterruptedException e) {
					return;
				}
				this.running.put(thread, new Running(job, System.nanoTime()));
				try {
					job.work();
				} catch (Throwable e) {
					// Running out of memory in one session must not end the thread.
					e.printStackTrace();
					job.abandon();
				}
				// No longer listed if it was given up on; its replacement is already at work.
				if (this.running.remove(thread) == null) return;
			}
		});
	}

	private void replaceStuckThreads() {
		try {
			findStuckThreads();
		} catch (OutOfMemoryError e) {
			// Would end the schedule. There may be memory again the next time.
		}
	}

	private void findStuckThreads() {
		long now = System.nanoTime();
		this.running.forEach((thread, state) -> {
			if (now - state.since < TimeUnit.MILLISECONDS.toNanos(STUCK_MILLIS) || !this.running.remove(thread, state)) return;
			Throwable where = new Throwable("Abandoning a stuck job");
			where.setStackTrace(thread.getStackTrace());
			where.printStackTrace();
			state.job.abandon();
			if (++this.stuck > MAX_STUCK) {
				System.err.println("Too many stuck threads, exiting");
				Runtime.getRuntime().halt(1);
			}
			thread.setPriority(Thread.MIN_PRIORITY);
			startThread();
		});
	}
}
