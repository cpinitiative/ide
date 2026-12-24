package javalite.teavm;

import java.io.File;
import java.util.stream.Stream;
import org.teavm.tooling.ConsoleTeaVMToolLog;
import org.teavm.tooling.TeaVMProblemRenderer;
import org.teavm.tooling.TeaVMTargetType;
import org.teavm.tooling.TeaVMTool;
import org.teavm.vm.TeaVMOptimizationLevel;

/** Usage: Compile OUT_DIR CLASSPATH */
final class Compile {
	private Compile() {
	}

	public static void main(String[] args) throws Exception {
		var log = new ConsoleTeaVMToolLog(false);
		var tool = new TeaVMTool();
		tool.setLog(log);
		tool.setTargetType(TeaVMTargetType.WEBASSEMBLY_GC);
		tool.setTargetDirectory(new File(args[0]));
		tool.setTargetFileName("java-lite.wasm");
		tool.setClassPath(Stream.of(args[1].split(File.pathSeparator)).map(File::new).toList());
		tool.setMainClass("javalite.browser.Main");
		tool.getTransformers().add(JdtSupport.Methods.class.getName());
		// Smaller than both SIMPLE and FULL, and as fast as FULL.
		tool.setOptimizationLevel(TeaVMOptimizationLevel.ADVANCED);
		// Bad indexes and nulls must throw Java exceptions: JDT catches them, for example at the end of a file.
		tool.setStrict(true);
		tool.setAssertionsRemoved(true); // as on the JVM, where they are off by default
		tool.generate();
		TeaVMProblemRenderer.describeProblems(tool.getDependencyInfo().getCallGraph(), tool.getProblemProvider(), log);
		// With strict mode a missing class or method is a problem at build time rather than an exception at run time.
		if (!tool.getProblemProvider().getSevereProblems().isEmpty()) System.exit(1);
	}
}
