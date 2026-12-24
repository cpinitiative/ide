package org.eclipse.jdt.core;

import java.util.Hashtable;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;

/** The constants of the original are inlined into its callers, so only called methods remain. */
public final class JavaCore {
	private JavaCore() {
	}

	public static int compareJavaVersions(String first, String second) {
		return Long.compare(CompilerOptions.versionToJdkLevel(first), CompilerOptions.versionToJdkLevel(second));
	}

	public static Hashtable<String, String> getOptions() {
		return new Hashtable<>();
	}

	public static Hashtable<String, String> getDefaultOptions() {
		return getOptions();
	}

	public static String latestSupportedJavaVersion() {
		return CompilerOptions.getLatestVersion();
	}
}
