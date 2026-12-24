package javalite;

import org.eclipse.jdt.core.compiler.InvalidInputException;
import org.eclipse.jdt.internal.compiler.parser.Scanner;
import org.eclipse.jdt.internal.compiler.parser.TerminalToken;

/**
 * The innermost unclosed parenthesis before an offset.
 *
 * @param open offset just after the parenthesis
 * @param argument how many commas separate it from the offset
 */
record CallSite(int open, int argument) {
	/** Null if the offset is not inside parentheses. */
	static CallSite find(String text, int offset) {
		Scanner scanner = Imports.scanner(text);
		int[] opens = new int[64];
		int[] commas = new int[64];
		int depth = 0;
		int generics = 0;
		boolean afterTypeName = false;
		int last = -1;
		while (scanner.currentPosition > last) {
			last = scanner.currentPosition;
			try {
				TerminalToken token = scanner.getNextToken();
				if (token == TerminalToken.TokenNameEOF || scanner.startPosition >= offset) break;
				boolean typeName = token == TerminalToken.TokenNameIdentifier && Character.isUpperCase(text.charAt(scanner.startPosition));
				switch (token) {
					case TokenNameLPAREN, TokenNameLBRACE, TokenNameLBRACKET -> {
						if (++depth == opens.length) return null;
						opens[depth] = token == TerminalToken.TokenNameLPAREN ? scanner.currentPosition : -1;
						commas[depth] = 0;
					}
					case TokenNameRPAREN, TokenNameRBRACE, TokenNameRBRACKET -> {
						if (depth > 0) depth--;
					}
					case TokenNameSEMICOLON -> {
						// Recover from a parenthesis that was never closed, except in "for (;;)".
						while (depth > 0 && opens[depth] >= 0 && !isFor(text, opens[depth])) depth--;
					}
					case TokenNameCOMMA -> commas[depth] += generics > 0 ? 0 : 1;
					// "<" after a capitalized name opens type arguments, whose commas do not count.
					case TokenNameLESS -> generics = afterTypeName || generics > 0 ? generics + 1 : 0;
					case TokenNameGREATER -> generics = Math.max(generics - 1, 0);
					case TokenNameRIGHT_SHIFT -> generics = Math.max(generics - 2, 0);
					case TokenNameUNSIGNED_RIGHT_SHIFT -> generics = Math.max(generics - 3, 0);
					default -> { }
				}
				afterTypeName = typeName;
			} catch (InvalidInputException e) {
				// An unterminated literal, for example. The scanner has moved past it.
			}
		}
		return depth > 0 && opens[depth] >= 0 ? new CallSite(opens[depth], commas[depth]) : null;
	}

	private static boolean isFor(String text, int open) {
		return text.substring(0, open - 1).stripTrailing().endsWith("for");
	}
}
