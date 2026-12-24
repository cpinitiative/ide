package javalite;

import java.util.List;
import java.util.Map;

/** The text of an open file, addressed by offset or by LSP position (line and UTF-16 column). */
final class TextDocument {
	final String uri;
	private String text;
	private int[] lineStarts;

	TextDocument(String uri, String text) {
		this.uri = uri;
		setText(text);
	}

	String text() {
		return this.text;
	}

	/** The one that is used in the text. */
	String newline() {
		return this.text.contains("\r\n") ? "\r\n" : "\n";
	}

	private void setText(String text) {
		this.text = text;
		int[] starts = new int[16];
		int count = 1;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c != '\n' && !(c == '\r' && (i + 1 == text.length() || text.charAt(i + 1) != '\n'))) continue;
			if (count == starts.length) System.arraycopy(starts, 0, starts = new int[count * 2], 0, count);
			starts[count++] = i + 1;
		}
		System.arraycopy(starts, 0, this.lineStarts = new int[count], 0, count);
	}

	void apply(List<?> changes) {
		for (Object change : changes) {
			String replacement = (String) Json.get(change, "text");
			Object range = Json.get(change, "range");
			setText(range == null ? replacement
					: this.text.substring(0, offset(Json.get(range, "start"))) + replacement
							+ this.text.substring(offset(Json.get(range, "end"))));
		}
	}

	int offset(Object position) {
		int line = (Integer) Json.get(position, "line");
		if (line >= this.lineStarts.length) return this.text.length();
		int end = line + 1 < this.lineStarts.length ? this.lineStarts[line + 1] - 1 : this.text.length();
		if (end > this.lineStarts[line] && end < this.text.length() && this.text.charAt(end) == '\n' && this.text.charAt(end - 1) == '\r') end--;
		return Math.min(this.lineStarts[line] + (Integer) Json.get(position, "character"), end);
	}

	Map<String, Object> position(int offset) {
		offset = Math.max(0, Math.min(offset, this.text.length()));
		int line = offsetLine(offset);
		return Json.object("line", line, "character", offset - this.lineStarts[line]);
	}

	int lineStart(int line) {
		return this.lineStarts[line];
	}

	int offsetLine(int offset) {
		int low = 0;
		int high = this.lineStarts.length - 1;
		while (low < high) {
			int middle = (low + high + 1) >>> 1;
			if (this.lineStarts[middle] <= offset) low = middle;
			else high = middle - 1;
		}
		return low;
	}

	Map<String, Object> range(int start, int end) {
		return Json.object("start", position(start), "end", position(end));
	}
}
