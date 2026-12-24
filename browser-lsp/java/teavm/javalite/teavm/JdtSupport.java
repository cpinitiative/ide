package javalite.teavm;

import java.util.Collection;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.teavm.extension.spi.reflection.SimpleReflectionPolicy;
import org.teavm.extension.spi.resources.ResourcesPolicy;
import org.teavm.extension.spi.substitution.SimpleSubstitutionPolicy;
import org.teavm.extension.spi.substitution.SubstitutionSink;
import org.teavm.model.BasicBlock;
import org.teavm.model.ClassHolder;
import org.teavm.model.ClassHolderTransformer;
import org.teavm.model.ClassHolderTransformerContext;
import org.teavm.model.Instruction;
import org.teavm.model.MethodHolder;
import org.teavm.model.MethodReference;
import org.teavm.model.instructions.InvocationType;
import org.teavm.model.instructions.InvokeInstruction;

/** What TeaVM has to know, or lacks, to compile Eclipse JDT. */
public final class JdtSupport {
	private static final String COMPILER = "org/eclipse/jdt/internal/compiler/";
	private static final String JRE = "javalite.browser.Jre";

	private JdtSupport() {
	}

	/** Files read through getResourceAsStream. */
	public static final class Resources implements ResourcesPolicy {
		@Override
		public String[] supplyResources(Collection<? extends String> classes) {
			Stream<String> tables = IntStream.rangeClosed(1, 24).mapToObj(i -> "parser" + i + ".rsc");
			// Which characters identifiers consist of. Comments are always read as Java 8, the rest as Java 21.
			Stream<String> unicode8 = Stream.of("start0", "start1", "start2", "part0", "part1", "part2", "part14").map(name -> "unicode6_2/" + name);
			Stream<String> unicode21 = Stream.of("start0", "start1", "start2", "start3", "part0", "part1", "part2", "part3", "part14")
					.map(name -> "unicode15/" + name);
			Stream<String> unicode = Stream.concat(unicode8, unicode21).map(name -> name + ".rsc");
			Stream<String> parser = Stream.of(tables, unicode, Stream.of("readableNames.props")).flatMap(names -> names).map(name -> "parser/" + name);
			return Stream.concat(parser, Stream.of("messages.properties")).map(name -> COMPILER + name).toArray(String[]::new);
		}
	}

	/** Messages fills its fields from messages.properties by reflection. */
	public static final class Reflection extends SimpleReflectionPolicy {
		@Override
		protected void setup() {
			selectClass("org.eclipse.jdt.internal.compiler.util.Messages").reflectableFields(field -> true);
		}
	}

	/** JRE classes that TeaVM's class library does not have. */
	public static final class Classes extends SimpleSubstitutionPolicy {
		@Override
		public void contribute(SubstitutionSink sink) {
			sink.selectClasses(named("java.lang.ExceptionInInitializerError")).replacePackage("java.lang", "javalite.browser");
		}
	}

	/** JRE methods that TeaVM's class library does not have. All are static. */
	public static final class Methods implements ClassHolderTransformer {
		private static final Map<String, String> REPLACEMENTS = Map.of(
				"java.util.Arrays.compare([C[C)I", "compare",
				"java.lang.Thread.sleep(J)V", "sleep",
				"java.lang.Runtime$Version.parse(Ljava/lang/String;)Ljava/lang/Runtime$Version;", "parseVersion",
				"java.nio.file.Files.readString(Ljava/nio/file/Path;)Ljava/lang/String;", "readString");

		@Override
		public void transformClass(ClassHolder type, ClassHolderTransformerContext context) {
			if (!type.getName().startsWith("org.eclipse.jdt.")) return;
			for (MethodHolder method : type.getMethods()) {
				if (method.getProgram() == null) continue;
				for (BasicBlock block : method.getProgram().getBasicBlocks()) {
					for (Instruction instruction : block) {
						if (!(instruction instanceof InvokeInstruction call) || call.getType() != InvocationType.SPECIAL) continue;
						String name = REPLACEMENTS.get(call.getMethod().toString());
						if (name != null) call.setMethod(new MethodReference(JRE, name, call.getMethod().getSignature()));
					}
				}
			}
		}
	}
}
