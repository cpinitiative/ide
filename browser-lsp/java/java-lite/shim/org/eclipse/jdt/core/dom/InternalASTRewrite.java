package org.eclipse.jdt.core.dom;

import java.util.Map;
import org.eclipse.jface.text.IDocument;
import org.eclipse.text.edits.TextEdit;

/** Trees are only read here. */
class InternalASTRewrite extends NodeEventHandler {
	InternalASTRewrite(CompilationUnit root) {
	}

	TextEdit rewriteAST(IDocument document, Map<String, String> options) {
		throw new UnsupportedOperationException();
	}
}
