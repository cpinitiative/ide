import com.sun.source.doctree.*;
import com.sun.source.doctree.LiteralTree;
import com.sun.source.doctree.ReturnTree;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.io.*;
import java.lang.classfile.*;
import java.lang.classfile.attribute.*;
import java.lang.constant.*;
import java.lang.reflect.AccessFlag;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;
import java.util.zip.*;
import javax.lang.model.element.Modifier;
import javax.tools.*;

/**
 * Extracts what a language server needs to know about the JDK from a JDK installation:
 * <ul>
 * <li>api.bin: class files without code, from lib/ct.sym (the data behind {@code javac --release}),
 * with the parameter names of lib/src.zip added. ApiArchive reads it.
 * <li>docs.bin: Javadoc of java.base as Markdown, from lib/src.zip. DocArchive reads it.
 * </ul>
 * Usage: BuildApi.java JDK_HOME RELEASE MODULE[,MODULE...] API_OUT DOCS_OUT
 */
public class BuildApi {
	record Member(List<String> parameters, String doc) {
	}

	/** Binary class name to member key to documentation; the class itself has an empty key. */
	static final Map<String, Map<String, Member>> sources = new TreeMap<>();

	public static void main(String[] args) throws Exception {
		Path home = Path.of(args[0]);
		char release = Character.forDigit(Integer.parseInt(args[1]), 36);
		List<String> modules = List.of(args[2].split(","));
		readSources(home.resolve("lib/src.zip"), modules);

		var classes = new TreeMap<String, byte[]>();
		var common = new HashSet<String>();
		try (var zip = new ZipFile(home.resolve("lib/ct.sym").toFile())) {
			for (ZipEntry e : Collections.list(zip.entries())) {
				// Entries are named <releases>/<module>/<class>.sig, with one character per release.
				String[] path = e.getName().split("/", 3);
				if (path.length < 3 || path[0].indexOf(Character.toUpperCase(release)) < 0 || !modules.contains(path[1])
						|| !path[2].endsWith(".sig") || path[2].equals("module-info.sig")) continue;
				String name = path[2].substring(0, path[2].length() - 4);
				classes.put(name, strip(name, zip.getInputStream(e).readAllBytes()));
				if (path[1].equals("java.base") && name.startsWith("java/")) common.add(name);
			}
		}
		if (classes.isEmpty()) throw new IOException("ct.sym has no classes for release " + args[1]);

		var api = new ByteArrayOutputStream();
		var out = new DataOutputStream(api);
		out.writeInt(classes.size());
		for (var e : classes.entrySet()) {
			out.writeUTF(e.getKey());
			out.writeBoolean(common.contains(e.getKey()));
			out.writeInt(e.getValue().length);
			out.write(e.getValue());
		}
		write(Path.of(args[3]), api.toByteArray());

		var docs = new ByteArrayOutputStream();
		out = new DataOutputStream(docs);
		var documented = sources.entrySet().stream().filter(e -> common.contains(e.getKey())
				&& e.getValue().values().stream().anyMatch(m -> !m.doc.isEmpty())).toList();
		out.writeInt(documented.size());
		for (var e : documented) {
			// One compressed block per class, so that the archive can stay compressed in memory.
			var text = new StringBuilder();
			e.getValue().forEach((key, m) -> {
				if (!m.doc.isEmpty()) text.append(key).append('\n').append(m.doc).append('\0');
			});
			var block = new ByteArrayOutputStream();
			try (var gzip = new DeflaterOutputStream(block, new Deflater(9))) {
				gzip.write(text.toString().getBytes(StandardCharsets.UTF_8));
			}
			out.writeUTF(e.getKey());
			out.writeInt(block.size());
			block.writeTo(out);
		}
		write(Path.of(args[4]), docs.toByteArray());
	}

	static void write(Path file, byte[] data) throws IOException {
		Files.write(file, data);
		System.out.println(file + ": " + data.length / 1024 + " KiB");
	}

	// Class files

	static byte[] strip(String className, byte[] data) {
		var classFile = ClassFile.of(ClassFile.ConstantPoolSharingOption.NEW_POOL);
		return classFile.transformClass(classFile.parse(data), (builder, element) -> {
			switch (element) {
				case RuntimeInvisibleAnnotationsAttribute _ -> { }
				case SourceFileAttribute _ -> { }
				case MethodModel m when m.flags().has(AccessFlag.SYNTHETIC) -> { }
				case MethodModel m -> builder.transformMethod(m, (mb, me) -> {
					if (me instanceof AccessFlags) {
						Member source = find(className, m);
						if (source != null) mb.with(MethodParametersAttribute.of(source.parameters.stream()
								.map(n -> MethodParameterInfo.ofParameter(Optional.of(n), 0)).toList()));
					}
					if (!(me instanceof RuntimeInvisibleAnnotationsAttribute || me instanceof MethodParametersAttribute)) mb.with(me);
				});
				case FieldModel f -> builder.transformField(f, (fb, fe) -> {
					if (!(fe instanceof RuntimeInvisibleAnnotationsAttribute)) fb.with(fe);
				});
				default -> builder.with(element);
			}
		});
	}

	static Member find(String className, MethodModel m) {
		Map<String, Member> members = sources.get(className);
		if (members == null) return null;
		var types = m.methodTypeSymbol().parameterList().stream().map(BuildApi::simpleName).toList();
		return types.isEmpty() ? null : members.get(m.methodName().stringValue() + "(" + String.join(",", types) + ")");
	}

	static String simpleName(ClassDesc type) {
		String name = type.displayName();
		return name.substring(name.lastIndexOf('$') + 1);
	}

	// Sources

	static void readSources(Path zip, List<String> modules) throws IOException {
		var files = new ArrayList<JavaFileObject>();
		try (var in = new ZipFile(zip.toFile())) {
			for (ZipEntry e : Collections.list(in.entries())) {
				String[] path = e.getName().split("/", 2);
				if (path.length < 2 || !modules.contains(path[0]) || !path[1].matches("javax?/.*\\.java") || path[1].contains("-info.")) continue;
				String text = new String(in.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
				files.add(new SimpleJavaFileObject(URI.create("mem:/" + path[1]), JavaFileObject.Kind.SOURCE) {
					@Override
					public CharSequence getCharContent(boolean ignore) {
						return text;
					}
				});
			}
		}
		var task = (JavacTask) ToolProvider.getSystemJavaCompiler().getTask(null, null, d -> { }, List.of("-proc:none"), null, files);
		DocTrees trees = DocTrees.instance(task);
		for (CompilationUnitTree unit : task.parse()) {
			if (unit.getPackageName() == null) continue;
			String prefix = unit.getPackageName().toString().replace('.', '/') + "/";
			for (Tree t : unit.getTypeDecls())
				if (t instanceof ClassTree c) readClass(new TreePath(new TreePath(unit), c), c, prefix + c.getSimpleName(), Map.of(), trees);
		}
	}

	static void readClass(TreePath path, ClassTree type, String name, Map<String, String> outerVariables, DocTrees trees) {
		var members = new TreeMap<String, Member>();
		sources.put(name, members);
		members.put("", new Member(List.of(), doc(path, trees)));
		var variables = new HashMap<>(outerVariables);
		addVariables(type.getTypeParameters(), variables);
		boolean isInterface = type.getKind() == Tree.Kind.INTERFACE;
		for (Tree t : type.getMembers()) {
			var memberPath = new TreePath(path, t);
			switch (t) {
				case ClassTree c -> readClass(memberPath, c, name + "$" + c.getSimpleName(), variables, trees);
				case MethodTree m -> {
					var local = new HashMap<>(variables);
					addVariables(m.getTypeParameters(), local);
					String key = m.getName() + "(" + m.getParameters().stream().map(p -> erase(p.getType(), local)).collect(Collectors.joining(",")) + ")";
					members.put(key, new Member(m.getParameters().stream().map(p -> p.getName().toString()).toList(),
							isInterface || isApi(m.getModifiers()) ? doc(memberPath, trees) : ""));
				}
				case VariableTree v when isInterface || isApi(v.getModifiers()) || type.getKind() == Tree.Kind.ENUM ->
					members.put(v.getName().toString(), new Member(List.of(), doc(memberPath, trees)));
				default -> { }
			}
		}
	}

	static boolean isApi(ModifiersTree m) {
		return m.getFlags().contains(Modifier.PUBLIC) || m.getFlags().contains(Modifier.PROTECTED);
	}

	static void addVariables(List<? extends TypeParameterTree> parameters, Map<String, String> variables) {
		for (var p : parameters) variables.put(p.getName().toString(), "Object");
		for (var p : parameters)
			if (!p.getBounds().isEmpty()) variables.put(p.getName().toString(), erase(p.getBounds().getFirst(), variables));
	}

	static String erase(Tree type, Map<String, String> variables) {
		return switch (type) {
			case ArrayTypeTree a -> erase(a.getType(), variables) + "[]";
			case ParameterizedTypeTree p -> erase(p.getType(), variables);
			case AnnotatedTypeTree a -> erase(a.getUnderlyingType(), variables);
			case MemberSelectTree s -> s.getIdentifier().toString();
			default -> variables.getOrDefault(type.toString(), type.toString());
		};
	}

	// Javadoc

	static final int MAX_DOC = 1500;

	static String doc(TreePath path, DocTrees trees) {
		DocCommentTree comment = trees.getDocCommentTree(path);
		if (comment == null) return "";
		String body = markdown(comment.getFullBody());
		// Tags alone usually add to an inherited description, which would not be found if this counted as one.
		if (body.isEmpty() && path.getLeaf() instanceof MethodTree) return "";
		if (body.length() > MAX_DOC) {
			int end = body.lastIndexOf("\n\n", MAX_DOC);
			body = body.substring(0, end > 0 ? end : MAX_DOC) + (end > 0 ? "\n\n..." : "...");
			if (body.split("```", -1).length % 2 == 0) body += "\n```";
		}
		var out = new StringBuilder(body);
		for (DocTree tag : comment.getBlockTags()) {
			switch (tag) {
				case ParamTree p when !p.isTypeParameter() -> tag(out, "@param* `" + p.getName() + "`", p.getDescription());
				case ReturnTree r -> tag(out, "@return*", r.getDescription());
				case ThrowsTree t -> tag(out, "@throws* `" + t.getExceptionName() + "`", t.getDescription());
				default -> { }
			}
		}
		return out.toString().strip();
	}

	static void tag(StringBuilder out, String label, List<? extends DocTree> description) {
		out.append("\n\n*").append(label).append(' ').append(markdown(description).replaceAll("\\s+", " "));
	}

	static String markdown(List<? extends DocTree> trees) {
		var out = new StringBuilder();
		boolean[] pre = {false};
		for (DocTree t : trees) markdown(t, out, pre);
		return out.toString().replaceAll("[ \t]+\n", "\n").replaceAll("\n{3,}", "\n\n").strip();
	}

	static void markdown(DocTree tree, StringBuilder out, boolean[] pre) {
		switch (tree) {
			case TextTree t -> out.append(pre[0] ? t.getBody() : t.getBody().replaceAll("\\s*\n\\s*", "\n"));
			case RawTextTree t -> out.append(t.getContent());
			case LiteralTree l when l.getKind() == DocTree.Kind.CODE && !pre[0] -> out.append('`').append(l.getBody().getBody().strip()).append('`');
			case LiteralTree l -> out.append(l.getBody().getBody());
			case LinkTree l -> {
				String label = l.getLabel().isEmpty() ? l.getReference().getSignature().replaceAll("^#", "").replace('#', '.') : markdown(l.getLabel()).replace("`", "");
				out.append(pre[0] ? label : "`" + label + "`");
			}
			case SummaryTree s -> s.getSummary().forEach(t -> markdown(t, out, pre));
			case ReturnTree r -> {
				out.append("Returns ");
				r.getDescription().forEach(t -> markdown(t, out, pre));
				out.append('.');
			}
			case SnippetTree s when s.getBody() != null -> out.append("\n```java\n").append(s.getBody().getBody().stripIndent().strip()).append("\n```\n");
			case EntityTree e -> out.append(switch (e.getName().toString()) {
				case "lt" -> "<";
				case "gt" -> ">";
				case "amp" -> "&";
				case "nbsp" -> " ";
				case "le", "#8804" -> "<=";
				case "ge" -> ">=";
				case "times" -> "x";
				default -> "&" + e.getName() + ";";
			});
			case StartElementTree e -> {
				switch (e.getName().toString().toLowerCase()) {
					case "p", "ul", "ol", "dl", "table" -> out.append("\n\n");
					case "li", "dt" -> out.append("\n- ");
					case "dd", "br", "tr" -> out.append("\n");
					case "td" -> out.append(' ');
					case "sup" -> out.append("^");
					case "h1", "h2", "h3", "h4" -> out.append("\n\n**");
					case "pre", "blockquote" -> {
						if (!pre[0] && e.getName().contentEquals("pre")) out.append("\n```java\n");
						pre[0] |= e.getName().contentEquals("pre");
					}
					case "code", "tt" -> out.append(pre[0] ? "" : "`");
					case "i", "em", "var" -> out.append(pre[0] ? "" : "*");
					case "b", "strong" -> out.append(pre[0] ? "" : "**");
					default -> { }
				}
			}
			case EndElementTree e -> {
				switch (e.getName().toString().toLowerCase()) {
					case "ul", "ol", "dl", "table" -> out.append("\n\n");
					case "h1", "h2", "h3", "h4" -> out.append("**\n\n");
					case "pre" -> {
						out.append("\n```\n");
						pre[0] = false;
					}
					case "code", "tt" -> out.append(pre[0] ? "" : "`");
					case "i", "em", "var" -> out.append(pre[0] ? "" : "*");
					case "b", "strong" -> out.append(pre[0] ? "" : "**");
					default -> { }
				}
			}
			default -> { }
		}
	}
}
