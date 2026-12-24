package org.eclipse.text.edits;

public record ReplaceEdit(int getOffset, int getLength, String getText) implements TextEdit {
}
