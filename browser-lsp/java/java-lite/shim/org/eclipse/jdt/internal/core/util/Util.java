package org.eclipse.jdt.internal.core.util;

import org.eclipse.jdt.internal.compiler.parser.ScannerHelper;

public final class Util {
	public static boolean isValidFolderNameForPackage(String name, String sourceLevel, String complianceLevel) {
		if (name.isEmpty() || !ScannerHelper.isJavaIdentifierStart(name.charAt(0))) return false;
		for (int i = 1; i < name.length(); i++)
			if (!ScannerHelper.isJavaIdentifierPart(name.charAt(i))) return false;
		return true;
	}

	public static String[] splitOn(char divider, String string, int start, int end) {
		return string.substring(start, end).split(java.util.regex.Pattern.quote(String.valueOf(divider)), -1);
	}

	/** Of messages about bugs only. */
	public static String findLineSeparator(char[] text) {
		return "\n";
	}

	public static void log(Throwable error, String message) {
	}

	public static boolean startsWithIgnoreCase(String[] name, String[] prefix, boolean partialMatch) {
		int last = prefix.length - 1;
		if (last >= name.length || !(partialMatch || prefix.length == name.length)) return false;
		for (int i = 0; i < last; i++)
			if (!name[i].equalsIgnoreCase(prefix[i])) return false;
		return name[last].toLowerCase().startsWith(prefix[last].toLowerCase());
	}
}
