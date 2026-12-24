package javalite;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** JSON as Map, List, String, Integer, Double, Boolean and null. No reflection, so that it runs anywhere. */
public final class Json {
	/** Deeper input is rejected rather than allowed to exhaust the stack. */
	private static final int MAX_DEPTH = 64;

	private final String text;
	private int position;
	private int depth;

	private Json(String text) {
		this.text = text;
	}

	/** Builds an object from alternating keys and values. */
	public static Map<String, Object> object(Object... entries) {
		Map<String, Object> map = new LinkedHashMap<>();
		for (int i = 0; i < entries.length; i += 2) map.put((String) entries[i], entries[i + 1]);
		return map;
	}

	/** Follows object keys, giving null as soon as one is missing. */
	public static Object get(Object value, String... path) {
		for (String key : path) {
			if (!(value instanceof Map<?, ?> map)) return null;
			value = map.get(key);
		}
		return value;
	}

	// Parsing

	/** @throws IllegalArgumentException if the text is not valid JSON */
	public static Object parse(String text) {
		Json parser = new Json(text);
		Object value = parser.value();
		parser.skipSpace();
		if (parser.position < text.length()) throw parser.error();
		return value;
	}

	private IllegalArgumentException error() {
		return new IllegalArgumentException("Invalid JSON at " + this.position);
	}

	private void skipSpace() {
		while (this.position < this.text.length() && this.text.charAt(this.position) <= ' ') this.position++;
	}

	private char next() {
		skipSpace();
		if (this.position == this.text.length()) throw error();
		return this.text.charAt(this.position);
	}

	private boolean accept(char c) {
		if (next() != c) return false;
		this.position++;
		return true;
	}

	private void expect(char c) {
		if (!accept(c)) throw error();
	}

	private Object value() {
		if (++this.depth > MAX_DEPTH) throw error();
		try {
			switch (next()) {
				case '{':
					return object();
				case '[':
					return array();
				case '"':
					return string();
				case 't':
					return literal("true", Boolean.TRUE);
				case 'f':
					return literal("false", Boolean.FALSE);
				case 'n':
					return literal("null", null);
				default:
					return number();
			}
		} finally {
			this.depth--;
		}
	}

	private Object literal(String word, Object value) {
		if (!this.text.startsWith(word, this.position)) throw error();
		this.position += word.length();
		return value;
	}

	private Map<String, Object> object() {
		Map<String, Object> map = new LinkedHashMap<>();
		expect('{');
		if (accept('}')) return map;
		do {
			if (next() != '"') throw error();
			String key = string();
			expect(':');
			map.put(key, value());
		} while (accept(','));
		expect('}');
		return map;
	}

	private List<Object> array() {
		List<Object> list = new ArrayList<>();
		expect('[');
		if (accept(']')) return list;
		do list.add(value());
		while (accept(','));
		expect(']');
		return list;
	}

	private Object number() {
		int start = this.position;
		while (this.position < this.text.length() && "+-.eE0123456789".indexOf(this.text.charAt(this.position)) >= 0) this.position++;
		String number = this.text.substring(start, this.position);
		try {
			double value = Double.parseDouble(number);
			if (value == (int) value) return (int) value;
			return value;
		} catch (NumberFormatException e) {
			throw error();
		}
	}

	private String string() {
		this.position++;
		int start = this.position;
		StringBuilder out = null;
		while (true) {
			if (this.position == this.text.length()) throw error();
			char c = this.text.charAt(this.position++);
			if (c == '"') break;
			if (c != '\\') continue;
			if (out == null) out = new StringBuilder();
			out.append(this.text, start, this.position - 1);
			if (this.position == this.text.length()) throw error();
			char escape = this.text.charAt(this.position++);
			switch (escape) {
				case 'n' -> out.append('\n');
				case 't' -> out.append('\t');
				case 'r' -> out.append('\r');
				case 'b' -> out.append('\b');
				case 'f' -> out.append('\f');
				case 'u' -> {
					if (this.position + 4 > this.text.length()) throw error();
					out.append((char) Integer.parseInt(this.text.substring(this.position, this.position + 4), 16));
					this.position += 4;
				}
				default -> out.append(escape);
			}
			start = this.position;
		}
		String rest = this.text.substring(start, this.position - 1);
		return out == null ? rest : out.append(rest).toString();
	}

	// Writing

	public static String write(Object value) {
		StringBuilder out = new StringBuilder();
		write(value, out);
		return out.toString();
	}

	private static void write(Object value, StringBuilder out) {
		if (value instanceof Map<?, ?> map) {
			char separator = '{';
			if (map.isEmpty()) out.append(separator);
			for (Map.Entry<?, ?> e : map.entrySet()) {
				out.append(separator);
				write((String) e.getKey(), out);
				out.append(':');
				write(e.getValue(), out);
				separator = ',';
			}
			out.append('}');
		} else if (value instanceof List<?> list) {
			char separator = '[';
			if (list.isEmpty()) out.append(separator);
			for (Object item : list) {
				out.append(separator);
				write(item, out);
				separator = ',';
			}
			out.append(']');
		} else if (value instanceof String string) {
			write(string, out);
		} else {
			out.append(value);
		}
	}

	private static void write(String string, StringBuilder out) {
		out.append('"');
		for (int i = 0; i < string.length(); i++) {
			char c = string.charAt(i);
			switch (c) {
				case '"' -> out.append("\\\"");
				case '\\' -> out.append("\\\\");
				case '\n' -> out.append("\\n");
				case '\r' -> out.append("\\r");
				case '\t' -> out.append("\\t");
				default -> {
					// Lone surrogates have no UTF-8 encoding, so all surrogates are escaped.
					if (c < ' ' || Character.isSurrogate(c)) {
						String hex = Integer.toHexString(c);
						out.append("\\u").append("0000", 0, 4 - hex.length()).append(hex);
					} else {
						out.append(c);
					}
				}
			}
		}
		out.append('"');
	}
}
