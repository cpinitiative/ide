package org.eclipse.jdt.internal.codeassist;

import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.ITypeRoot;
import org.eclipse.jdt.core.WorkingCopyOwner;
import org.eclipse.jdt.internal.codeassist.complete.CompletionParser;
import org.eclipse.jdt.internal.compiler.ast.ASTNode;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.lookup.LookupEnvironment;
import org.eclipse.jdt.internal.compiler.lookup.Scope;
import org.eclipse.jdt.internal.compiler.util.ObjectVector;

/**
 * The original exposes the completion site as Java model elements. Only the syntax node is of use
 * without that model.
 */
public class InternalExtendedCompletionContext {
	private final ASTNode node;
	private final ASTNode parent;

	public InternalExtendedCompletionContext(InternalCompletionContext context, ITypeRoot typeRoot,
			CompilationUnitDeclaration unit, LookupEnvironment environment, Scope scope, ASTNode node, ASTNode parent,
			WorkingCopyOwner owner, CompletionParser parser) {
		this.node = node;
		this.parent = parent;
	}

	public ASTNode getCompletionNode() {
		return this.node;
	}

	public ASTNode getCompletionNodeParent() {
		return this.parent;
	}

	public IJavaElement getEnclosingElement() {
		return null;
	}

	public IJavaElement[] getVisibleElements(String typeSignature) {
		return new IJavaElement[0];
	}

	public ObjectVector getVisibleLocalVariables() {
		return new ObjectVector();
	}

	public ObjectVector getVisibleFields() {
		return new ObjectVector();
	}

	public ObjectVector getVisibleMethods() {
		return new ObjectVector();
	}

	public boolean canUseDiamond(String[] parameterTypes, char[] typeName) {
		return false;
	}

	public boolean canUseDiamond(String[] parameterTypes, char[][] typeVariables) {
		return false;
	}
}
