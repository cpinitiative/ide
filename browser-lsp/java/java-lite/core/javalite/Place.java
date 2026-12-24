package javalite;

import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.ast.AND_AND_Expression;
import org.eclipse.jdt.internal.compiler.ast.ASTNode;
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ArrayAllocationExpression;
import org.eclipse.jdt.internal.compiler.ast.ArrayReference;
import org.eclipse.jdt.internal.compiler.ast.Assignment;
import org.eclipse.jdt.internal.compiler.ast.BinaryExpression;
import org.eclipse.jdt.internal.compiler.ast.Block;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.CompoundAssignment;
import org.eclipse.jdt.internal.compiler.ast.ConditionalExpression;
import org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration;
import org.eclipse.jdt.internal.compiler.ast.DoStatement;
import org.eclipse.jdt.internal.compiler.ast.EqualExpression;
import org.eclipse.jdt.internal.compiler.ast.Expression;
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration;
import org.eclipse.jdt.internal.compiler.ast.FieldReference;
import org.eclipse.jdt.internal.compiler.ast.ForStatement;
import org.eclipse.jdt.internal.compiler.ast.ForeachStatement;
import org.eclipse.jdt.internal.compiler.ast.IfStatement;
import org.eclipse.jdt.internal.compiler.ast.LambdaExpression;
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration;
import org.eclipse.jdt.internal.compiler.ast.MessageSend;
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.OR_OR_Expression;
import org.eclipse.jdt.internal.compiler.ast.OperatorIds;
import org.eclipse.jdt.internal.compiler.ast.PostfixExpression;
import org.eclipse.jdt.internal.compiler.ast.PrefixExpression;
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference;
import org.eclipse.jdt.internal.compiler.ast.ReturnStatement;
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference;
import org.eclipse.jdt.internal.compiler.ast.Statement;
import org.eclipse.jdt.internal.compiler.ast.SwitchExpression;
import org.eclipse.jdt.internal.compiler.ast.SwitchStatement;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.ast.UnaryExpression;
import org.eclipse.jdt.internal.compiler.ast.WhileStatement;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.ClassScope;
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.MethodScope;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;

/** What is around an offset in the syntax tree. */
final class Place extends ASTVisitor {
	final int offset;

	// The innermost ones. Null if there is none, or none inside of the innermost type or lambda expression.
	TypeDeclaration type;
	AbstractMethodDeclaration method;
	LambdaExpression lambda;
	/** One that is in a block, and hence can be replaced by several. */
	Statement statement;
	/** The statements around that one. */
	Statement[] block;
	ForStatement loop;

	/** The use of a variable or method whose name starts at the offset, or null. */
	Expression name;
	BlockScope scope;
	/** The declaration, assignment or return statement whose value starts at the offset, or the return statement that starts there. */
	ASTNode destination;

	private Place(int offset) {
		this.offset = offset;
	}

	static Place of(CompilationUnitDeclaration unit, int offset) {
		Place place = new Place(offset);
		unit.traverse(place, unit.scope);
		return place;
	}

	static int start(Statement statement) {
		return statement instanceof LocalDeclaration local ? local.declarationSourceStart : statement.sourceStart;
	}

	/** Just after the semicolon. */
	static int end(Statement statement) {
		return 1 + (statement instanceof LocalDeclaration local ? local.declarationEnd
				: statement instanceof Expression expression && expression.statementEnd > 0 ? expression.statementEnd : statement.sourceEnd);
	}

	private boolean contains(int start, int last) {
		return start <= this.offset && this.offset <= last;
	}

	private void enter(Statement[] statements) {
		if (statements == null) return;
		for (Statement s : statements) {
			if (!contains(start(s), end(s) - 1)) continue;
			this.statement = s;
			this.block = statements;
		}
	}

	private boolean enter(TypeDeclaration type) {
		if (contains(type.declarationSourceStart, type.declarationSourceEnd)) {
			this.type = type;
			this.method = null;
			this.lambda = null;
			this.statement = null;
			this.loop = null;
		}
		return true;
	}

	private void enter(AbstractMethodDeclaration method) {
		if (!contains(method.declarationSourceStart, method.declarationSourceEnd)) return;
		this.method = method;
		enter(method.statements);
	}

	private boolean at(long position) {
		return (int) (position >>> 32) == this.offset;
	}

	private boolean found(Expression name, BlockScope scope) {
		this.name = name;
		this.scope = scope;
		return true;
	}

	@Override
	public boolean visit(TypeDeclaration type, BlockScope scope) {
		return enter(type);
	}

	@Override
	public boolean visit(TypeDeclaration type, ClassScope scope) {
		return enter(type);
	}

	@Override
	public boolean visit(TypeDeclaration type, CompilationUnitScope scope) {
		return enter(type);
	}

	@Override
	public boolean visit(MethodDeclaration method, ClassScope scope) {
		enter(method);
		return true;
	}

	@Override
	public boolean visit(ConstructorDeclaration method, ClassScope scope) {
		enter(method);
		return true;
	}

	@Override
	public boolean visit(LambdaExpression lambda, BlockScope scope) {
		if (contains(lambda.sourceStart, lambda.sourceEnd)) {
			this.lambda = lambda;
			this.statement = null;
			this.loop = null;
		}
		return true;
	}

	@Override
	public boolean visit(Block block, BlockScope scope) {
		enter(block.statements);
		return true;
	}

	@Override
	public boolean visit(SwitchStatement statement, BlockScope scope) {
		if ((statement.switchBits & SwitchStatement.LabeledRules) == 0) enter(statement.statements);
		return true;
	}

	@Override
	public boolean visit(SwitchExpression statement, BlockScope scope) {
		return visit((SwitchStatement) statement, scope);
	}

	@Override
	public boolean visit(ForStatement loop, BlockScope scope) {
		if (contains(loop.sourceStart, loop.sourceEnd)) this.loop = loop;
		return true;
	}

	private boolean value(Expression value, ASTNode destination) {
		if (value != null && value.sourceStart == this.offset) this.destination = destination;
		return true;
	}

	@Override
	public boolean visit(LocalDeclaration local, BlockScope scope) {
		return value(local.initialization, local);
	}

	@Override
	public boolean visit(FieldDeclaration field, MethodScope scope) {
		return value(field.initialization, field);
	}

	@Override
	public boolean visit(Assignment assignment, BlockScope scope) {
		return value(assignment.expression, assignment);
	}

	@Override
	public boolean visit(ReturnStatement statement, BlockScope scope) {
		if (statement.sourceStart == this.offset) this.destination = statement;
		return value(statement.expression, statement);
	}

	@Override
	public boolean visit(SingleNameReference name, BlockScope scope) {
		return name.sourceStart != this.offset || found(name, scope);
	}

	@Override
	public boolean visit(QualifiedNameReference name, BlockScope scope) {
		for (long position : name.sourcePositions) if (at(position)) found(name, scope);
		return true;
	}

	@Override
	public boolean visit(FieldReference field, BlockScope scope) {
		return !at(field.nameSourcePosition) || found(field, scope);
	}

	@Override
	public boolean visit(MessageSend call, BlockScope scope) {
		return !at(call.nameSourcePosition) || found(call, scope);
	}

	/** The type that the code around {@link #name} wants it to have; null if that is not clear, void if none is needed. */
	TypeBinding expectedType(CompilationUnitDeclaration unit) {
		if (this.name == this.statement) return TypeBinding.VOID;
		Expectation expectation = new Expectation(this.name);
		unit.traverse(expectation, unit.scope);
		int dimensions = 0;
		// "a[i] = 1" wants an array of what "a[i]" should be.
		while (expectation.array != null) {
			dimensions++;
			expectation = new Expectation(expectation.array);
			unit.traverse(expectation, unit.scope);
		}
		TypeBinding type = expectation.type;
		if (type == TypeBinding.NULL) type = this.scope.getJavaLangObject();
		if (type == null || type == TypeBinding.VOID || !type.isValidBinding()) {
			if (dimensions == 0) return null;
			type = TypeBinding.INT;
		}
		return dimensions == 0 ? type : this.scope.createArrayType(type.leafComponentType(), type.dimensions() + dimensions);
	}

	/** Looks at the parent of an expression. */
	private static final class Expectation extends ASTVisitor {
		private final ASTNode child;
		TypeBinding type;
		/** Set instead of the type if the child is the array in this expression. */
		ArrayReference array;

		Expectation(ASTNode child) {
			this.child = child;
		}

		private boolean expect(ASTNode child, TypeBinding type) {
			if (child == this.child && child != null) this.type = type;
			return true;
		}

		private static int operator(Expression expression) {
			return (expression.bits & ASTNode.OperatorMASK) >> ASTNode.OperatorSHIFT;
		}

		private boolean operands(BinaryExpression expression, boolean isPlus) {
			for (Expression[] sides : new Expression[][] { { expression.left, expression.right }, { expression.right, expression.left } }) {
				TypeBinding other = sides[1].resolvedType;
				// Anything can be appended to a string.
				if (!isPlus || other != null && other.isBaseType()) expect(sides[0], other);
			}
			return true;
		}

		@Override
		public boolean visit(Assignment assignment, BlockScope scope) {
			expect(assignment.lhs, assignment.expression.resolvedType);
			return expect(assignment.expression, assignment.lhs.resolvedType);
		}

		@Override
		public boolean visit(CompoundAssignment assignment, BlockScope scope) {
			return visit((Assignment) assignment, scope);
		}

		@Override
		public boolean visit(PostfixExpression expression, BlockScope scope) {
			return expect(expression.lhs, TypeBinding.INT);
		}

		@Override
		public boolean visit(PrefixExpression expression, BlockScope scope) {
			return expect(expression.lhs, TypeBinding.INT);
		}

		@Override
		public boolean visit(LocalDeclaration local, BlockScope scope) {
			return expect(local.initialization, local.binding == null || local.type != null && local.type.isTypeNameVar(scope) ? null : local.binding.type);
		}

		@Override
		public boolean visit(FieldDeclaration field, MethodScope scope) {
			return expect(field.initialization, field.binding == null ? null : field.binding.type);
		}

		@Override
		public boolean visit(BinaryExpression expression, BlockScope scope) {
			return operands(expression, operator(expression) == OperatorIds.PLUS);
		}

		@Override
		public boolean visit(EqualExpression expression, BlockScope scope) {
			return operands(expression, false);
		}

		private boolean conditions(BinaryExpression expression) {
			expect(expression.left, TypeBinding.BOOLEAN);
			return expect(expression.right, TypeBinding.BOOLEAN);
		}

		@Override
		public boolean visit(AND_AND_Expression expression, BlockScope scope) {
			return conditions(expression);
		}

		@Override
		public boolean visit(OR_OR_Expression expression, BlockScope scope) {
			return conditions(expression);
		}

		@Override
		public boolean visit(UnaryExpression expression, BlockScope scope) {
			return expect(expression.expression, operator(expression) == OperatorIds.NOT ? TypeBinding.BOOLEAN : TypeBinding.INT);
		}

		@Override
		public boolean visit(ConditionalExpression expression, BlockScope scope) {
			expect(expression.condition, TypeBinding.BOOLEAN);
			expect(expression.valueIfTrue, expression.valueIfFalse.resolvedType);
			return expect(expression.valueIfFalse, expression.valueIfTrue.resolvedType);
		}

		@Override
		public boolean visit(IfStatement statement, BlockScope scope) {
			return expect(statement.condition, TypeBinding.BOOLEAN);
		}

		@Override
		public boolean visit(WhileStatement statement, BlockScope scope) {
			return expect(statement.condition, TypeBinding.BOOLEAN);
		}

		@Override
		public boolean visit(DoStatement statement, BlockScope scope) {
			return expect(statement.condition, TypeBinding.BOOLEAN);
		}

		@Override
		public boolean visit(ForStatement statement, BlockScope scope) {
			return expect(statement.condition, TypeBinding.BOOLEAN);
		}

		@Override
		public boolean visit(ForeachStatement statement, BlockScope scope) {
			TypeBinding element = statement.elementVariable.binding == null ? null : statement.elementVariable.binding.type;
			return expect(statement.collection, element == null || !element.isValidBinding() ? null
					: scope.createArrayType(element.leafComponentType(), element.dimensions() + 1));
		}

		@Override
		public boolean visit(ReturnStatement statement, BlockScope scope) {
			MethodScope method = scope.methodScope();
			return expect(statement.expression, method.isLambdaScope() || method.referenceMethodBinding() == null ? null : method.referenceMethodBinding().returnType);
		}

		@Override
		public boolean visit(ArrayReference reference, BlockScope scope) {
			if (reference.receiver == this.child) this.array = reference;
			return expect(reference.position, TypeBinding.INT);
		}

		@Override
		public boolean visit(ArrayAllocationExpression expression, BlockScope scope) {
			for (Expression dimension : expression.dimensions) expect(dimension, TypeBinding.INT);
			return true;
		}

		@Override
		public boolean visit(MessageSend call, BlockScope scope) {
			if (call.arguments == null || call.binding == null || call.binding.declaringClass == null) return true;
			MethodBinding method = call.binding.original();
			for (int i = 0; i < Math.min(call.arguments.length, method.parameters.length); i++) {
				TypeBinding type = method.parameters[i];
				// For println the compiler could just as well have picked the one for char[].
				for (MethodBinding overload : method.declaringClass.getMethods(method.selector))
					if (overload.parameters.length == method.parameters.length && overload.parameters[i] == TypeBinding.INT) type = TypeBinding.INT;
				if (!type.isTypeVariable()) expect(call.arguments[i], type);
			}
			return true;
		}
	}
}
