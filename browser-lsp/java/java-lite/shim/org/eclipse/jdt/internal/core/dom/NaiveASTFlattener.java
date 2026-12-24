package org.eclipse.jdt.internal.core.dom;

import org.eclipse.jdt.core.dom.ASTVisitor;

/** Only used by toString() of syntax tree nodes. */
public final class NaiveASTFlattener extends ASTVisitor {
	public String getResult() {
		return "";
	}
}
