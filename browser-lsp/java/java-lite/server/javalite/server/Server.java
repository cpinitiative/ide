package javalite.server;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import javalite.ApiArchive;
import javalite.DocArchive;

/**
 * Serves the language server protocol over stdin and stdout for one client, or over a local socket
 * for many: each connection is an independent session, framed as on stdio.
 */
public final class Server {
	private static final int MAX_SESSIONS = Integer.getInteger("javalite.maxSessions", 200);

	private Server() {
	}

	public static void main(String[] args) throws IOException {
		String address = null;
		Path data = null;
		boolean stdio = false;
		for (int i = 0; i < args.length; i++) {
			switch (args[i]) {
				case "--stdio" -> stdio = true;
				case "--listen" -> address = ++i < args.length ? args[i] : null;
				case "--data" -> data = ++i < args.length ? Path.of(args[i]) : null;
				default -> data = null;
			}
		}
		if (data == null || stdio == (address != null)) {
			System.err.println("Usage: java -jar java-lite.jar (--stdio | --listen PORT | --listen /SOCKET) --data DIR");
			System.exit(2);
		}
		ApiArchive api = new ApiArchive(Files.readAllBytes(data.resolve("api.bin")));
		Path docsFile = data.resolve("docs.bin");
		DocArchive docs = new DocArchive(Files.readAllBytes(docsFile), (offset, length) -> read(docsFile, offset, length));
		Workers workers = new Workers(Integer.getInteger("javalite.workers", Math.clamp(Runtime.getRuntime().availableProcessors(), 1, 2)));

		if (stdio) {
			new Connection(api, docs, workers, System.in, new BufferedOutputStream(System.out), () -> { }).serve();
			System.exit(0);
		}

		AtomicInteger sessions = new AtomicInteger();
		try (ServerSocketChannel server = listen(address)) {
			System.err.println("java-lite listening on " + address);
			while (true) {
				SocketChannel client = server.accept();
				if (sessions.incrementAndGet() > MAX_SESSIONS) {
					sessions.decrementAndGet();
					client.close();
					continue;
				}
				InputStream in = new BufferedInputStream(Channels.newInputStream(client));
				OutputStream out = new BufferedOutputStream(Channels.newOutputStream(client));
				Thread.ofVirtual().start(() -> {
					try {
						new Connection(api, docs, workers, in, out, client::close).serve();
					} finally {
						sessions.decrementAndGet();
					}
				});
			}
		}
	}

	private static byte[] read(Path file, int offset, int length) {
		try (InputStream in = Files.newInputStream(file)) {
			in.skipNBytes(offset); // seeks
			return in.readNBytes(length);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static ServerSocketChannel listen(String address) throws IOException {
		if (address.startsWith("/")) {
			Files.deleteIfExists(Path.of(address));
			return ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(UnixDomainSocketAddress.of(address), 128);
		}
		return ServerSocketChannel.open().bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), Integer.parseInt(address)), 128);
	}
}
