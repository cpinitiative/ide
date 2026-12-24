package javalite;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.jdt.core.compiler.InvalidInputException;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.parser.Scanner;
import org.eclipse.jdt.internal.compiler.parser.TerminalToken;

/** Which types have a simple name in the file, read with the scanner only so that it works however broken the file is. */
final class Imports {
	private final TextDocument document;
	/** Dotted names; those of static imports start with "static ". */
	private final List<String> names = new ArrayList<>();
	/** Offsets just after each import's semicolon. */
	private final List<Integer> ends = new ArrayList<>();
	/** Simple names of the classes in this file. */
	private final Set<String> declared = new HashSet<>();
	/** Where the first import would go. */
	private int start;

	Imports(TextDocument document) {
		this.document = document;
		readImports();
		readDeclarations();
	}

	private void readDeclarations() {
		Scanner scanner = scanner(this.document.text());
		String previous = "";
		for (TerminalToken token; (token = next(scanner)) != TerminalToken.TokenNameEOF;) {
			// Such as a string that is being typed. The next line is fine again.
			if (token == TerminalToken.TokenNameNotAToken) continue;
			String text = token == TerminalToken.TokenNameIdentifier ? new String(scanner.getCurrentIdentifierSource()) : "";
			switch (previous) {
				case "class", "interface", "enum", "record" -> this.declared.add(text);
				default -> { }
			}
			previous = text.isEmpty() ? new String(scanner.getCurrentTokenSource()) : text;
		}
	}

	private void readImports() {
		Scanner scanner = scanner(this.document.text());
		try {
			TerminalToken token = scanner.getNextToken();
			while (token == TerminalToken.TokenNamepackage || token == TerminalToken.TokenNameimport) {
				boolean isImport = token == TerminalToken.TokenNameimport;
				StringBuilder name = new StringBuilder();
				int line = this.document.offsetLine(scanner.startPosition);
				while ((token = scanner.getNextToken()) != TerminalToken.TokenNameSEMICOLON) {
					// An unfinished import ends with its line.
					if (token == TerminalToken.TokenNameEOF || this.document.offsetLine(scanner.startPosition) != line) return;
					name.append(scanner.getCurrentTokenSource());
					if (token == TerminalToken.TokenNamestatic) name.append(' ');
				}
				int end = scanner.currentPosition;
				if (isImport) {
					this.names.add(name.toString());
					this.ends.add(end);
				} else {
					this.start = end;
				}
				token = scanner.getNextToken();
			}
		} catch (InvalidInputException e) {
			// Keep what was read up to here.
		}
	}

	static Scanner scanner(String text) {
		Scanner scanner = new Scanner(false, false, false, ClassFileConstants.JDK21, ClassFileConstants.JDK21, null, null, true, false);
		scanner.setSource(text.toCharArray());
		return scanner;
	}

	/** The next token of a program that may be broken: TokenNameNotAToken for an unterminated literal, for example. */
	static TerminalToken next(Scanner scanner) {
		int last = scanner.currentPosition;
		try {
			return scanner.getNextToken();
		} catch (InvalidInputException e) {
			// The scanner has moved past it, or else is at the end.
			return scanner.currentPosition > last ? TerminalToken.TokenNameNotAToken : TerminalToken.TokenNameEOF;
		}
	}

	/** Whether an import or a class in the file already gives this simple name to another type. */
	boolean conflicts(String qualifiedName) {
		if (this.declared.contains(qualifiedName.substring(qualifiedName.lastIndexOf('.') + 1))) return true;
		String simple = qualifiedName.substring(qualifiedName.lastIndexOf('.'));
		for (String name : this.names)
			if (name.endsWith(simple) && !name.equals(qualifiedName)) return true;
		return false;
	}

	boolean contains(String qualifiedName) {
		String onDemand = qualifiedName.substring(0, qualifiedName.lastIndexOf('.')) + ".*";
		return this.names.contains(qualifiedName) || this.names.contains(onDemand);
	}

	/** The edit that imports the type, keeping sorted imports sorted. */
	Map<String, Object> add(String qualifiedName) {
		return add(List.of(qualifiedName)).get(0);
	}

	/** The edits that import the types, whose names have to be sorted. */
	List<Map<String, Object>> add(List<String> qualifiedNames) {
		if (qualifiedNames.isEmpty()) return List.of();
		String newline = this.document.newline();
		if (this.names.isEmpty()) {
			String lines = String.join(newline, qualifiedNames.stream().map(name -> "import " + name + ";").toList());
			return List.of(edit(this.start, this.start == 0 ? lines + newline + newline : newline + newline + lines));
		}
		List<Map<String, Object>> edits = new ArrayList<>();
		for (String qualifiedName : qualifiedNames) {
			String line = "import " + qualifiedName + ";";
			int after = -1;
			for (int i = 0; i < this.names.size(); i++)
				if (this.names.get(i).compareTo(qualifiedName) < 0) after = i;
			edits.add(after >= 0 ? edit(this.ends.get(after), newline + line)
					: edit(this.document.text().lastIndexOf("import", this.ends.get(0)), line + newline));
		}
		return edits;
	}

	/** The program with these imports, for finding out what else is wrong with it. */
	String with(Set<String> qualifiedNames) {
		String text = this.document.text();
		StringBuilder result = new StringBuilder(text.substring(0, this.start));
		for (String name : qualifiedNames) result.append("import ").append(name).append(';');
		return result.append(text.substring(this.start)).toString();
	}

	private Map<String, Object> edit(int offset, String text) {
		return Json.object("range", this.document.range(offset, offset), "newText", text);
	}
}
