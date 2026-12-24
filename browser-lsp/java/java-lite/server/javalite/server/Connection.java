package javalite.server;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicInteger;
import javalite.ApiArchive;
import javalite.Docs;
import javalite.Json;
import javalite.Session;

/** One client: reads its messages, runs its session on the shared workers one message at a time, and writes the answers. */
final class Connection implements Workers.Job {
	private static final int MAX_MESSAGE_BYTES = 4 << 20;
	private static final int MAX_QUEUED_MESSAGES = 2000;
	/** All sessions share the heap, so none may fill it with what it sends or does not read. */
	private static final int MAX_QUEUED_BYTES = 8 << 20;
	/** How long the user must pause before the file is compiled. */
	private static final long DIAGNOSTICS_DELAY_MILLIS = Long.getLong("javalite.diagnosticsDelay", 400);
	/** Far beyond what contest programs need, even on a cold JVM under load. */
	private static final long MAX_TIMEOUT_NANOS = Long.getLong("javalite.timeoutMillis", 4000) * 1_000_000;
	/** What is left to a session that has used up its time. */
	private static final long MIN_TIMEOUT_NANOS = MAX_TIMEOUT_NANOS / 32;
	/** The share of real time in which a session regains it: low enough for a dozen such sessions at once. */
	private static final int TIMEOUT_REFILL = 8;

	private static final Object PUBLISH_DIAGNOSTICS = new Object();
	private static final byte[] END = new byte[0];

	private final Workers workers;
	private final InputStream in;
	private final OutputStream out;
	private final Closeable transport;
	private final Session session;

	/** Guards itself, {@link #inboxBytes}, {@link #scheduled} and {@link #diagnosticsTimer}. */
	private final Deque<Object> inbox = new ArrayDeque<>();
	/** Received since the inbox was last empty. */
	private int inboxBytes;
	/** Whether this is waiting for or running on a worker, which it does at most once at a time. */
	private boolean scheduled;
	private ScheduledFuture<?> diagnosticsTimer;

	private final LinkedBlockingQueue<byte[]> outbox = new LinkedBlockingQueue<>();
	private final AtomicInteger outboxBytes = new AtomicInteger();
	private volatile boolean closed;
	private volatile long deadline;
	/** Used up by requests that time out, so that one program cannot hog a worker, and regained slowly. */
	private long timeoutNanos = MAX_TIMEOUT_NANOS;
	private long lastTimeout = System.nanoTime();

	Connection(ApiArchive api, Docs docs, Workers workers, InputStream in, OutputStream out, Closeable transport) {
		this.workers = workers;
		this.in = in;
		this.out = out;
		this.transport = transport;
		this.session = new Session(api, docs, this::send, () -> this.closed || System.nanoTime() - this.deadline > 0);
	}

	/** Reads until the client disconnects. */
	void serve() {
		Thread writer = Thread.ofVirtual().start(this::write);
		try {
			byte[] body;
			while (!this.closed && (body = read()) != null) {
				Object message = Json.parse(new String(body, StandardCharsets.UTF_8));
				Object method = Json.get(message, "method");
				if ("exit".equals(method)) break;
				if ("$/cancelRequest".equals(method)) cancel(Json.get(message, "params", "id"));
				else enqueue(message, body.length);
			}
		} catch (IOException | IllegalArgumentException e) {
			// The connection is gone or out of step; there is nobody to tell.
		} finally {
			close();
			try {
				writer.join(1000);
			} catch (InterruptedException e) {
				// Exiting anyway.
			}
			closeTransport();
		}
	}

	private byte[] read() throws IOException {
		int length = -1;
		StringBuilder line = new StringBuilder();
		while (true) {
			int c = this.in.read();
			if (c < 0) return null;
			if (c != '\n') {
				if (line.length() > 1000) throw new IOException("Header too long");
				line.append((char) c);
				continue;
			}
			String header = line.toString().strip();
			line.setLength(0);
			if (header.isEmpty()) break;
			if (header.regionMatches(true, 0, "Content-Length:", 0, 15)) length = Integer.parseInt(header.substring(15).strip());
		}
		if (length < 0 || length > MAX_MESSAGE_BYTES) throw new IOException("Bad Content-Length");
		byte[] body = this.in.readNBytes(length);
		return body.length == length ? body : null;
	}

	private void enqueue(Object message, int bytes) {
		synchronized (this.inbox) {
			this.inboxBytes = this.inbox.isEmpty() ? bytes : this.inboxBytes + bytes;
			if (this.inbox.size() >= MAX_QUEUED_MESSAGES || this.inboxBytes > MAX_QUEUED_BYTES) throw new IllegalArgumentException("Too many messages");
			this.inbox.add(message);
			schedule();
		}
	}

	private void schedule() {
		if (this.scheduled || this.inbox.isEmpty()) return;
		this.scheduled = true;
		this.workers.submit(this);
	}

	/** Drops a request that has not been started. One that has is nearly done. */
	private void cancel(Object id) {
		synchronized (this.inbox) {
			if (id == null || !this.inbox.removeIf(m -> id.equals(Json.get(m, "id")))) return;
		}
		send(Json.write(Json.object("jsonrpc", "2.0", "id", id, "error", Json.object("code", -32800, "message", "Canceled"))));
	}

	/** A single message, then back to the end of the queue: a busy session waits like everyone else. */
	@Override
	public void work() {
		Object message;
		synchronized (this.inbox) {
			message = this.inbox.poll();
		}
		if (message != null && !this.closed) {
			long start = System.nanoTime();
			long timeout = Math.min(MAX_TIMEOUT_NANOS, this.timeoutNanos + (start - this.lastTimeout) / TIMEOUT_REFILL);
			this.deadline = start + timeout;
			if (message == PUBLISH_DIAGNOSTICS) this.session.publishDiagnostics();
			else this.session.receive(message);
			long end = System.nanoTime();
			if (end - this.deadline > 0) {
				this.timeoutNanos = Math.max(timeout / 2, MIN_TIMEOUT_NANOS);
				this.lastTimeout = end;
			} else if (message == PUBLISH_DIAGNOSTICS) {
				this.timeoutNanos = MAX_TIMEOUT_NANOS;
			}
		}
		synchronized (this.inbox) {
			this.scheduled = false;
			if (this.closed) return;
			schedule();
			if (message == PUBLISH_DIAGNOSTICS || !this.session.hasUnpublishedChanges()) return;
			if (!isChange(message)) return;
			if (this.diagnosticsTimer != null) this.diagnosticsTimer.cancel(false);
			this.diagnosticsTimer = this.workers.schedule(this::requestDiagnostics, DIAGNOSTICS_DELAY_MILLIS);
		}
	}

	private static boolean isChange(Object message) {
		return Json.get(message, "method") instanceof String method && (method.equals("textDocument/didChange") || method.equals("textDocument/didOpen"));
	}

	private void requestDiagnostics() {
		synchronized (this.inbox) {
			if (this.closed) return;
			this.inbox.add(PUBLISH_DIAGNOSTICS);
			schedule();
		}
	}

	@Override
	public void abandon() {
		close();
	}

	private void send(String message) {
		byte[] body = message.getBytes(StandardCharsets.UTF_8);
		if (this.outboxBytes.addAndGet(body.length) > MAX_QUEUED_BYTES) {
			// The client does not read, so the writer is stuck until the transport is gone.
			this.outbox.clear();
			close();
			closeTransport();
			return;
		}
		this.outbox.add(body);
	}

	private void write() {
		try {
			while (true) {
				byte[] body = this.outbox.take();
				if (body == END) break;
				this.out.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
				this.out.write(body);
				if (this.outbox.isEmpty()) this.out.flush();
				this.outboxBytes.addAndGet(-body.length);
			}
		} catch (IOException | InterruptedException e) {
			// The reader notices as well.
		}
		closeTransport();
	}

	private void closeTransport() {
		try {
			this.transport.close();
		} catch (IOException e) {
			// Already closed.
		}
	}

	private void close() {
		this.closed = true;
		synchronized (this.inbox) {
			this.inbox.clear();
			if (this.diagnosticsTimer != null) this.diagnosticsTimer.cancel(false);
		}
		this.outbox.add(END);
	}
}
