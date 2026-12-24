package javalite.browser;

import java.nio.file.Path;

/** Replaces methods that TeaVM's class library lacks; see JdtSupport.Methods. */
final class Jre {
	private Jre() {
	}

	static int compare(char[] a, char[] b) {
		for (int i = 0; i < Math.min(a.length, b.length); i++) if (a[i] != b[i]) return a[i] - b[i];
		return a.length - b.length;
	}

	/** Only called by a debugging aid that is switched off. */
	static void sleep(long millis) {
		throw new UnsupportedOperationException();
	}

	/** The parser compares the version to compile for with the latest one it knows. Ours is a constant. */
	static Runtime.Version parseVersion(String version) {
		return Runtime.version();
	}

	/** For snippets in Javadoc that name a file. */
	static String readString(Path file) {
		throw new UnsupportedOperationException();
	}
}
