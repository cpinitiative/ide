package org.eclipse.text.edits;

import java.util.ArrayList;
import java.util.List;

public final class MultiTextEdit implements TextEdit {
	public final List<TextEdit> children = new ArrayList<>();

	public void addChild(TextEdit child) {
		this.children.add(child);
	}
}
