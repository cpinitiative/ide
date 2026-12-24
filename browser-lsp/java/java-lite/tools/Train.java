import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Plays a short editing session against a server started with the given command, so that a JVM
 * running with -XX:AOTCacheOutput sees the classes and the hot methods of real use.
 *
 * Usage: Train.java CORPUS COMMAND...
 */
public class Train {
	static OutputStream toServer;
	static InputStream fromServer;
	static int id;

	public static void main(String[] args) throws Exception {
		Process server = new ProcessBuilder(Arrays.asList(args).subList(1, args.length)).redirectError(ProcessBuilder.Redirect.INHERIT).start();
		toServer = server.getOutputStream();
		fromServer = new BufferedInputStream(server.getInputStream());
		String file = "{\"uri\":\"file:///workspace/main.java\",\"version\":1";
		request("initialize", "{\"capabilities\":{}}");
		send("{\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":" + file + ",\"languageId\":\"java\",\"text\":\"\"}}}");
		String[] cases = Files.readString(Path.of(args[0])).split("\n=== ");
		for (int i = 1; i < cases.length; i++) {
			String code = cases[i].substring(cases[i].indexOf('\n') + 1);
			int offset = code.indexOf("@@");
			String before = code.substring(0, offset);
			long line = before.chars().filter(c -> c == '\n').count();
			String at = "{\"textDocument\":" + file + "},\"position\":{\"line\":" + line + ",\"character\":" + (offset - before.lastIndexOf('\n') - 1) + "}}";
			send("{\"method\":\"textDocument/didChange\",\"params\":{\"textDocument\":" + file + "},\"contentChanges\":[{\"text\":" + quote(code.replace("@@", "")) + "}]}}");
			request("textDocument/completion", at);
			request("textDocument/signatureHelp", at);
			request("textDocument/semanticTokens/full", at);
			request("textDocument/hover", at);
			if (i % 10 == 0) await("publishDiagnostics");
		}
		send("{\"method\":\"exit\"}");
		if (server.waitFor() != 0) throw new IllegalStateException("The server failed");
	}

	static String quote(String s) {
		return '"' + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t") + '"';
	}

	static void send(String message) throws IOException {
		byte[] body = ("{\"jsonrpc\":\"2.0\"," + message.substring(1)).getBytes(StandardCharsets.UTF_8);
		toServer.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
		toServer.write(body);
		toServer.flush();
	}

	static void request(String method, String params) throws IOException {
		send("{\"id\":" + ++id + ",\"method\":\"" + method + "\",\"params\":" + params + "}");
		await("\"id\":" + id);
	}

	static void await(String text) throws IOException {
		while (true) {
			int length = 0;
			for (String line; !(line = line()).isEmpty();) length = Integer.parseInt(line.substring(line.indexOf(':') + 1).strip());
			String message = new String(fromServer.readNBytes(length), StandardCharsets.UTF_8);
			if (message.contains("\"error\"")) throw new IllegalStateException(message);
			if (message.contains(text)) return;
		}
	}

	static String line() throws IOException {
		var line = new StringBuilder();
		for (int c; (c = fromServer.read()) != '\n';) {
			if (c < 0) throw new EOFException("The server quit");
			line.append((char) c);
		}
		return line.toString().strip();
	}
}
