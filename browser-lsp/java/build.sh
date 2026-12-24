#!/bin/bash
# Compiles java-lite to WebAssembly and writes static/lsp/java/<version>/ and version.json.
#
# Usage: JAVA_HOME=<JDK 25> build.sh
#
# Needs curl. With the same JDK and sources the output, and hence its version, is reproducible.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
java_lite=$here/java-lite
static=$here/../../static/lsp/java
cache=$here/.cache
lite=$cache/java-lite
downloads=$cache/downloads
out=$cache/out
: "${JAVA_HOME:?}"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS

# The server for the JVM: the source of the archives and of Eclipse JDT, and what the tests compare with.
"$java_lite/build.sh" "$lite"

mkdir -p "$downloads"
while read -r _ name url; do
	# Now and then a mirror of Maven Central lacks a file. curl's own --retry would ask the same one again.
	for _ in {1..10}; do
		[ -f "$downloads/$name" ] && break
		curl -fsSL -o "$downloads/$name.part" "$url" && mv "$downloads/$name.part" "$downloads/$name" || sleep 1
	done
done < "$here/downloads.txt"
(cd "$downloads" && awk '{ print $1 "  " $2 }' "$here/downloads.txt" | sha256sum --check --quiet)

rm -rf "$out"
mkdir -p "$out/assets"
compile() { # NAME CLASSPATH SOURCE_DIR
	find "$3" -name '*.java' -print0 | xargs -0 "$JAVA_HOME/bin/javac" --release 21 -proc:none -nowarn -Xlint:-options -d "$out/$1" -cp "$2"
}
teavm=$(printf '%s:' "$downloads"/*.jar)
work=$lite/work
compile shim "$work/jdt-core.jar:$work/ecj.jar" "$here/shim"
"$JAVA_HOME/bin/java" "$java_lite/tools/Link.java" "$out/core.jar" "" javalite.Session,javalite.DocArchive \
	"$out/shim" "$work/classes" "$work/shim" "$work/jdt-core.jar" "$work/ecj.jar"
compile host "$out/core.jar:$teavm" "$here/host"
compile teavm "$teavm" "$here/teavm"
cp -r "$here/teavm/META-INF" "$out/teavm/"
"$JAVA_HOME/bin/java" -Xmx4g -cp "$out/teavm:$teavm" javalite.teavm.Compile "$out" "$out/teavm:$out/host:$out/core.jar:$teavm"

# Not named .gz: some servers would announce that as Content-Encoding: gzip, and the worker would
# get data that is already decompressed.
gzip -9nc "$out/java-lite.wasm" > "$out/assets/java-lite.wasm.gzip"
gzip -9nc "$lite/api.bin" > "$out/assets/api.bin.gzip"
cp "$lite/docs.bin" "$here/worker.js" "$out/assets/"
unzip -p "$downloads"/teavm-core-*.jar org/teavm/backend/wasm/wasm-gc-module-runtime.min.js > "$out/assets/runtime.js"

# These have to accompany every copy of the files above.
{
	section() { printf '%s\n%s\n%s\n\n' "${1//?/=}" "$1" "${1//?/=}"; }
	section "Eclipse JDT 3.46.0 (parts of it, in java-lite.wasm). Source code: https://github.com/eclipse-jdt"
	cat "$downloads/jdt-license.txt"
	section "TeaVM (its class library, in java-lite.wasm, and runtime.js)"
	cat "$downloads/teavm-notice.txt" "$downloads/teavm-license.txt"
	section "JZlib (in java-lite.wasm)"
	cat "$downloads/jzlib-license.txt"
	section "OpenJDK (declarations and documentation, in api.bin.gzip and docs.bin). Source code: https://github.com/openjdk"
	# The modules repeat each other's.
	find "$lite/licenses" -mindepth 2 -type f | LC_ALL=C sort | xargs sha256sum | awk '!seen[$1]++ { print $2 }' | while read -r file; do
		printf -- '--- %s\n\n' "${file#"$lite/licenses/"}"
		cat "$file"
	done
} > "$out/assets/LICENSES.txt"

# The directory name changes with the contents, so it can be cached forever.
version=$(cd "$out/assets" && sha256sum -- * | sha256sum | cut -c1-12)
rm -rf "$static"
mkdir -p "$static"
cp -r "$out/assets" "$static/$version"
echo "{ \"version\": \"$version\" }" > "$here/version.json"
ls -l "$static/$version"
