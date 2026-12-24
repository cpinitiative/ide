package javalite.browser;

import java.util.Arrays;
import java.util.function.BooleanSupplier;
import javalite.ApiArchive;
import javalite.DocArchive;
import javalite.Docs;
import javalite.Json;
import javalite.Session;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSExport;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;
import org.teavm.jso.typedarrays.Int8Array;

/** What worker.js calls. Everything runs to completion on the worker's only thread. */
public final class Main {
	@JSFunctor
	public interface Output extends JSObject {
		void accept(String message);
	}

	private static Session session;
	/** Null until the archive has arrived, some time after the start. */
	private static Docs docs;
	private static double deadline;

	private Main() {
	}

	@JSBody(script = "return performance.now();")
	private static native double now();

	/** Required by TeaVM. */
	public static void main(String[] args) {
	}

	@JSExport
	public static void start(Int8Array api, Output output) {
		BooleanSupplier isLate = () -> now() > deadline;
		session = new Session(new ApiArchive(api.copyToJavaArray()), (type, member) -> docs == null ? null : docs.find(type, member),
				output::accept, isLate);
	}

	@JSExport
	public static void addDocs(Int8Array archive) {
		byte[] data = archive.copyToJavaArray();
		docs = new DocArchive(data, (offset, length) -> Arrays.copyOfRange(data, offset, offset + length));
	}

	@JSExport
	public static void receive(String message, double timeoutMillis) {
		deadline = now() + timeoutMillis;
		session.receive(Json.parse(message));
	}

	@JSExport
	public static void publishDiagnostics(double timeoutMillis) {
		deadline = now() + timeoutMillis;
		session.publishDiagnostics();
	}
}
