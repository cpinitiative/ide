#!/bin/bash
# Builds the Java language server.  Usage: build.sh OUT_DIR   (needs curl; JAVA_HOME must be JDK 25)
#
# OUT_DIR then holds all that is needed at run time besides the JDK:
#   java-lite       starts the server
#   java-lite.jar   the server and the parts of Eclipse JDT it uses
#   java-lite.aot   makes starting faster; only valid for the very same JDK and jar
#   api.bin         the JDK's public classes, for the compiler
#   docs.bin        their documentation
#   licenses/       of Eclipse JDT and the JDK, whose code and documentation the files above contain
set -euo pipefail

JDT=3.46.0
JDT_CORE_SHA256=52b3c3d995bd67f9c1445500d4597299ddcfab7d585e208eec3db3d102239a5f
ECJ_SHA256=d0d43f8e2d7003e5efed612e2cbb5f01870043397d8f1bbe536fd9128f4fcbf7
MAVEN=https://repo1.maven.org/maven2/org/eclipse/jdt

# The Java version that programs are written in, and the modules they can use.
RELEASE=21
MODULES=java.base,java.compiler,java.datatransfer,java.desktop,java.instrument,java.logging,java.management,java.naming,java.net.http,java.prefs,java.rmi,java.scripting,java.sql,java.xml

src=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$1/work"
out=$(cd "$1" && pwd)
work=$out/work
java=${JAVA_HOME:?}/bin/java
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS # would end up in the AOT cache

fetch() { # NAME SHA256 URL
	[ -f "$work/$1" ] || {
		curl -fsSL --retry 5 --retry-all-errors -o "$work/$1.part" "$3"
		mv "$work/$1.part" "$work/$1" # so that an interrupted download is not taken for the file
	}
	echo "$2  $work/$1" | sha256sum --check --quiet
}
fetch jdt-core.jar $JDT_CORE_SHA256 $MAVEN/org.eclipse.jdt.core/$JDT/org.eclipse.jdt.core-$JDT.jar
fetch ecj.jar $ECJ_SHA256 $MAVEN/ecj/$JDT/ecj-$JDT.jar

compile() { # NAME CLASSPATH SOURCE_DIR...
	rm -rf "${work:?}/$1"
	mkdir "$work/$1"
	# shellcheck disable=SC2046
	"$JAVA_HOME/bin/javac" --release 21 -proc:none -Xlint:-options -nowarn -d "$work/$1" -cp "$2" $(find "${@:3}" -name '*.java')
}
compile shim "$work/jdt-core.jar:$work/ecj.jar" "$src/shim"
compile classes "$work/shim:$work/jdt-core.jar:$work/ecj.jar" "$src/core" "$src/server"
"$java" "$src/tools/Link.java" "$out/java-lite.jar" javalite.server.Server javalite.server.Server,javalite.Session \
	"$work/classes" "$work/shim" "$work/jdt-core.jar" "$work/ecj.jar"
"$java" "$src/tools/BuildApi.java" "$JAVA_HOME" $RELEASE $MODULES "$out/api.bin" "$out/docs.bin"

rm -rf "$out/licenses"
mkdir "$out/licenses"
(cd "$out/licenses" && "$JAVA_HOME/bin/jar" xf "$work/ecj.jar" about.html && mv about.html eclipse-jdt.html)
for module in ${MODULES//,/ }; do cp -RL "$JAVA_HOME/legal/$module" "$out/licenses/"; done

cat > "$out/java-lite" <<EOF
#!/bin/bash
# Usage: java-lite --stdio | --listen PORT | --listen /SOCKET
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
dir=\$(cd "\$(dirname "\$0")" && pwd)
# Sessions keep about 40 KB each; the heap is mostly for the compiler. C2 would take longer to pay for itself than
# most containers live.
exec "$java" -XX:+UseSerialGC -Xms16m -Xmx\${JAVA_LITE_HEAP:-256m} -Xss512k -XX:TieredStopAtLevel=1 -XX:-UsePerfData \\
	"\${JAVA_LITE_AOT:--XX:AOTCache=\$dir/java-lite.aot}" -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=30 -jar "\$dir/java-lite.jar" "\$@" --data "\$dir"
EOF
chmod +x "$out/java-lite"

rm -f "$out/java-lite.aot"
JAVA_LITE_AOT="-XX:AOTCacheOutput=$out/java-lite.aot" "$java" "$src/tools/Train.java" "$src/test/completion.txt" "$out/java-lite" --stdio
ls -l "$out"
