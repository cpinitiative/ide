package javalite;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.jdt.core.formatter.CodeFormatter;
import org.eclipse.jdt.core.formatter.DefaultCodeFormatterConstants;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.parser.Scanner;
import org.eclipse.jdt.internal.compiler.parser.TerminalToken;
import org.eclipse.jdt.internal.formatter.DefaultCodeFormatter;
import org.eclipse.jdt.internal.formatter.DefaultCodeFormatterOptions;
import org.eclipse.text.edits.MultiTextEdit;
import org.eclipse.text.edits.ReplaceEdit;
import org.eclipse.text.edits.TextEdit;

/** Eclipse's formatter, set up as in jdtls. */
final class Formatting {
	private static final int KIND = CodeFormatter.K_COMPILATION_UNIT | CodeFormatter.F_INCLUDE_COMMENTS;

	private Formatting() {
	}

	/** The edits for the whole document, or for the "range" in the parameters. None if the program is too broken. */
	static List<Object> format(TextDocument document, Object params) {
		String text = document.text();
		Object range = Json.get(params, "range");
		int start = range == null ? 0 : document.offset(Json.get(range, "start"));
		int end = range == null ? text.length() : document.offset(Json.get(range, "end"));
		TextEdit edit;
		try {
			edit = new DefaultCodeFormatter(options(Json.get(params, "options"))).format(KIND, text, start, end - start, 0, document.newline());
		} catch (OperationCanceledException e) {
			throw e;
		} catch (RuntimeException e) {
			return List.of(); // It trips over some syntax errors.
		}
		List<Object> edits = new ArrayList<>();
		StringBuilder formatted = new StringBuilder();
		int last = 0;
		if (edit != null) for (TextEdit child : ((MultiTextEdit) edit).children) {
			ReplaceEdit replace = (ReplaceEdit) child;
			formatted.append(text, last, replace.getOffset()).append(replace.getText());
			last = replace.getOffset() + replace.getLength();
			edits.add(minimal(document, replace));
		}
		formatted.append(text, last, text.length());
		return isSameProgram(text, formatted.toString()) ? edits : List.of();
	}

	private static Map<String, String> options(Object request) {
		Map<String, String> options = DefaultCodeFormatterOptions.getEclipseDefaultSettings().getMap();
		options.put(CompilerOptions.OPTION_Source, CompilerOptions.VERSION_21);
		options.put(DefaultCodeFormatterConstants.FORMATTER_JOIN_WRAPPED_LINES, DefaultCodeFormatterConstants.FALSE);
		options.put(DefaultCodeFormatterConstants.FORMATTER_JOIN_LINES_IN_COMMENTS, DefaultCodeFormatterConstants.FALSE);
		options.put(DefaultCodeFormatterConstants.FORMATTER_INDENT_SWITCHSTATEMENTS_COMPARE_TO_SWITCH, DefaultCodeFormatterConstants.TRUE);
		options.put(DefaultCodeFormatterConstants.FORMATTER_USE_ON_OFF_TAGS, DefaultCodeFormatterConstants.TRUE);
		options.put(DefaultCodeFormatterConstants.FORMATTER_COMMENT_FORMAT_LINE_COMMENT_STARTING_ON_FIRST_COLUMN, DefaultCodeFormatterConstants.TRUE);
		boolean useSpaces = Boolean.TRUE.equals(Json.get(request, "insertSpaces"));
		options.put(DefaultCodeFormatterConstants.FORMATTER_TAB_CHAR, useSpaces ? "space" : "tab");
		if (Json.get(request, "tabSize") instanceof Integer size && size > 0) options.put(DefaultCodeFormatterConstants.FORMATTER_TAB_SIZE, size.toString());
		return options;
	}

	/** Leaves out what stays the same at both ends, so that the cursors of other users stay where they are. */
	private static Object minimal(TextDocument document, ReplaceEdit edit) {
		String before = document.text().substring(edit.getOffset(), edit.getOffset() + edit.getLength());
		String after = edit.getText();
		int common = Math.min(before.length(), after.length());
		int prefix = 0;
		while (prefix < common && before.charAt(prefix) == after.charAt(prefix)) prefix++;
		int suffix = 0;
		while (suffix < common - prefix && before.charAt(before.length() - 1 - suffix) == after.charAt(after.length() - 1 - suffix)) suffix++;
		return Json.object("range", document.range(edit.getOffset() + prefix, edit.getOffset() + edit.getLength() - suffix),
				"newText", after.substring(prefix, after.length() - suffix));
	}

	/** Whether only white space and comments differ. An unterminated string or comment can make the formatter move code into it. */
	private static boolean isSameProgram(String before, String after) {
		Scanner a = Imports.scanner(before);
		Scanner b = Imports.scanner(after);
		while (true) {
			TerminalToken token = Imports.next(a);
			if (token != Imports.next(b)) return false;
			if (token == TerminalToken.TokenNameEOF) return true;
			String textA = new String(a.getRawTokenSource());
			String textB = new String(b.getRawTokenSource());
			if (!textA.equals(textB) && !(token == TerminalToken.TokenNameTextBlock && stripIndent(textA).equals(stripIndent(textB)))) return false;
		}
	}

	/** As String.stripIndent(), which is wrong in TeaVM, for a text block with its quotes. */
	private static String stripIndent(String textBlock) {
		String[] lines = textBlock.split("\n");
		int indentation = Integer.MAX_VALUE;
		for (int i = 1; i < lines.length; i++)
			if (!lines[i].isBlank()) indentation = Math.min(indentation, lines[i].length() - lines[i].stripLeading().length());
		StringBuilder result = new StringBuilder(lines[0].stripTrailing());
		for (int i = 1; i < lines.length; i++) result.append('\n').append(lines[i].substring(Math.min(indentation, lines[i].length())).stripTrailing());
		return result.toString();
	}
}
