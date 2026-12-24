package org.eclipse.jface.text;

public record Region(int getOffset, int getLength) implements IRegion {
}
