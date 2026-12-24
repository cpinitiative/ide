package org.eclipse.jdt.internal.compiler.batch;

import java.util.Map;
import org.eclipse.jdt.internal.compiler.env.AccessRuleSet;

/** Class path handling of the command line compiler; class files come from an ApiArchive instead. */
public final class FileSystem {
	public interface Classpath {
	}

	public static Classpath getClasspath(String name, String encoding, AccessRuleSet rules, Map<String, String> options, String release) {
		return null;
	}

	public static Classpath getJrtClasspath(String home, String encoding, AccessRuleSet rules, Map<String, String> options) {
		return null;
	}
}
