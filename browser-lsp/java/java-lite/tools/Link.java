import java.io.*;
import java.lang.classfile.*;
import java.lang.classfile.constantpool.*;
import java.lang.constant.*;
import java.lang.reflect.AccessFlag;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import java.util.jar.Attributes;
import java.util.stream.*;

/**
 * Links the given class directories and jars into one jar holding only the classes reachable from
 * the roots. Earlier inputs win, which is how shim/ replaces Eclipse classes that need a workspace.
 * Fails if a class or member that a kept class refers to does not exist, so nothing is silently
 * left to a NoClassDefFoundError at run time.
 *
 * It also makes the compiler interruptible, see core/javalite/Cancellation.java.
 *
 * Usage: Link.java OUT.jar MAIN-CLASS ROOT[,ROOT...] INPUT...
 */
public class Link {
	/** Methods that all potentially endless work passes through: of the compiler, and "token" of the formatter. */
	static final Set<String> CANCELLATION_POINTS = Set.of("resolveType", "resolve", "analyseCode", "generateCode", "traverse",
			"scopeTrialCheck", "parseCheck", "primaryPhase", "secondaryPhase", "reduce", "copy", "genericTypeSignature", "token");
	static final ClassDesc CANCELLATION = ClassDesc.of("javalite.Cancellation");

	static final Map<String, byte[]> input = new HashMap<>();
	static final Map<String, ClassModel> kept = new TreeMap<>();
	static final Set<String> errors = new TreeSet<>();

	public static void main(String[] args) throws Exception {
		for (int i = args.length - 1; i > 2; i--) read(Path.of(args[i]));
		var queue = new ArrayDeque<String>();
		for (String root : args[2].split(",")) queue.add(root.replace('.', '/'));
		var resources = new TreeSet<String>();
		while (!queue.isEmpty()) {
			String name = queue.poll();
			if (kept.containsKey(name) || !input.containsKey(name + ".class")) continue;
			ClassModel model = ClassFile.of().parse(input.get(name + ".class"));
			kept.put(name, model);
			for (PoolEntry e : model.constantPool()) {
				if (e instanceof ClassEntry c) queue.add(element(c.asInternalName()));
				// Message bundles and parser tables are looked up by names held in string constants.
				if (e instanceof StringEntry s) {
					String path = s.stringValue().replace('.', '/') + ".properties";
					if (input.containsKey(path)) resources.add(path);
				}
			}
		}
		input.keySet().stream().filter(n -> n.endsWith(".rsc") || n.endsWith(".props")).forEach(resources::add);
		kept.values().forEach(Link::check);
		if (!errors.isEmpty()) {
			errors.forEach(System.err::println);
			System.exit(1);
		}
		var manifest = new Manifest();
		manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
		if (!args[1].isEmpty()) manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, args[1]);
		try (var out = new JarOutputStream(new FileOutputStream(args[0]))) {
			add(out, JarFile.MANIFEST_NAME, bytes(manifest));
			for (String name : kept.keySet()) add(out, name + ".class", interruptible(name));
			for (String name : resources) add(out, name, input.get(name));
		}
		System.out.println(args[0] + ": " + kept.size() + " classes, " + Files.size(Path.of(args[0])) / 1024 + " KiB");
	}

	static void read(Path path) throws IOException {
		if (Files.isDirectory(path)) {
			try (Stream<Path> files = Files.walk(path)) {
				for (Path f : files.filter(Files::isRegularFile).toList())
					input.put(path.relativize(f).toString(), Files.readAllBytes(f));
			}
		} else {
			try (var jar = new JarFile(path.toFile())) {
				for (JarEntry e : Collections.list(jar.entries()))
					if (!e.getName().startsWith("META-INF/")) input.put(e.getName(), jar.getInputStream(e).readAllBytes());
			}
		}
	}

	/** The input's classes are not on this program's own class path. */
	static final ClassHierarchyResolver HIERARCHY = ((ClassHierarchyResolver) type -> {
		String descriptor = type.descriptorString();
		byte[] data = input.get(descriptor.substring(1, descriptor.length() - 1) + ".class");
		if (data == null) return null;
		ClassModel model = ClassFile.of().parse(data);
		return model.flags().has(AccessFlag.INTERFACE) ? ClassHierarchyResolver.ClassHierarchyInfo.ofInterface()
				: ClassHierarchyResolver.ClassHierarchyInfo.ofClass(model.superclass().get().asSymbol());
	}).orElse(ClassHierarchyResolver.defaultResolver());

	static byte[] interruptible(String name) {
		byte[] data = input.get(name + ".class");
		if (!name.startsWith("org/eclipse/jdt/internal/")) return data;
		var insert = CodeTransform.ofStateful(() -> new CodeTransform() {
			@Override
			public void atStart(CodeBuilder code) {
				code.invokestatic(CANCELLATION, "check", MethodTypeDesc.of(ConstantDescs.CD_void));
			}

			@Override
			public void accept(CodeBuilder code, CodeElement element) {
				code.with(element);
			}
		});
		return ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(HIERARCHY)).transformClass(kept.get(name),
				ClassTransform.transformingMethodBodies(m -> CANCELLATION_POINTS.contains(m.methodName().stringValue()), insert));
	}

	static byte[] bytes(Manifest manifest) throws IOException {
		var out = new ByteArrayOutputStream();
		manifest.write(out);
		return out.toByteArray();
	}

	static void add(JarOutputStream out, String name, byte[] data) throws IOException {
		var entry = new JarEntry(name);
		entry.setTime(315532800000L); // fixed, for reproducible output
		out.putNextEntry(entry);
		out.write(data);
	}

	static String element(String name) {
		int dims = 0;
		while (name.charAt(dims) == '[') dims++;
		return dims > 0 && name.charAt(dims) == 'L' ? name.substring(dims + 1, name.length() - 1) : name;
	}

	static void check(ClassModel model) {
		String user = model.thisClass().asInternalName();
		for (PoolEntry e : model.constantPool()) {
			if (e instanceof ClassEntry c) {
				String name = element(c.asInternalName());
				// Nest and InnerClasses attributes may name classes that are never loaded.
				if (name.startsWith("org/") && !kept.containsKey(name)) errors.add("missing class " + name + " <- " + user);
			} else if (e instanceof MemberRefEntry m) {
				String owner = element(m.owner().asInternalName());
				if (kept.containsKey(owner) && !m.owner().asInternalName().startsWith("[") && !hasMember(owner, m))
					errors.add("missing member " + owner + "." + m.name() + " " + m.type() + " <- " + user);
			}
		}
	}

	static boolean hasMember(String owner, MemberRefEntry ref) {
		ClassModel model = kept.get(owner);
		if (model == null) return true; // JDK class: provided by the runtime
		Predicate match = (n, t) -> n.equals(ref.name().stringValue()) && t.equals(ref.type().stringValue());
		boolean here = ref instanceof FieldRefEntry
				? model.fields().stream().anyMatch(f -> match.test(f.fieldName().stringValue(), f.fieldType().stringValue()))
				: model.methods().stream().anyMatch(m -> match.test(m.methodName().stringValue(), m.methodType().stringValue()));
		if (here) return true;
		// java.lang.Object declares no fields, and its methods are never missing.
		if (model.superclass().isPresent()) {
			String parent = model.superclass().get().asInternalName();
			if (parent.equals("java/lang/Object") ? isObjectMethod(ref) : hasMember(parent, ref)) return true;
		}
		return model.interfaces().stream().anyMatch(i -> hasMember(i.asInternalName(), ref));
	}

	static boolean isObjectMethod(MemberRefEntry ref) {
		return !(ref instanceof FieldRefEntry)
				&& Arrays.stream(Object.class.getDeclaredMethods()).anyMatch(m -> m.getName().equals(ref.name().stringValue()));
	}

	interface Predicate {
		boolean test(String name, String type);
	}
}
