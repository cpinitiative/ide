package javalite;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFormatException;

/**
 * The JDK's public API: the class files written by tools/BuildApi.java. One instance is shared by
 * all sessions. Classes are decoded on first use and are immutable from then on.
 */
public final class ApiArchive {
	/** A class that has not necessarily been decoded yet. */
	public final class Entry {
		/** Such as {@code java/util/Map$Entry}. */
		public final String binaryName;
		public final char[] packageName;
		/** The name without package and enclosing types. */
		public final char[] simpleName;
		public final char[][] enclosingNames;
		/** False for GUI, XML, SQL and so on, which are not offered unless imported or qualified. */
		public final boolean common;
		private final int offset;
		private final int length;
		private ClassFileReader reader;

		private Entry(String binaryName, boolean common, int offset, int length) {
			this.binaryName = binaryName;
			this.common = common;
			this.offset = offset;
			this.length = length;
			int slash = binaryName.lastIndexOf('/');
			this.packageName = binaryName.substring(0, Math.max(slash, 0)).replace('/', '.').toCharArray();
			String[] names = binaryName.substring(slash + 1).split("\\$");
			this.simpleName = names[names.length - 1].toCharArray();
			this.enclosingNames = new char[names.length - 1][];
			for (int i = 0; i < names.length - 1; i++) this.enclosingNames[i] = names[i].toCharArray();
		}

		public ClassFileReader read() {
			synchronized (ApiArchive.this) {
				if (this.reader == null) {
					byte[] bytes = new byte[this.length];
					System.arraycopy(ApiArchive.this.data, this.offset, bytes, 0, this.length);
					try {
						// Decoding everything now leaves no lazily written state for sessions to race on.
						this.reader = new ClassFileReader(bytes, (this.binaryName + ".class").toCharArray(), true);
					} catch (ClassFormatException e) {
						throw new IllegalStateException(this.binaryName, e);
					}
				}
				return this.reader;
			}
		}
	}

	private final byte[] data;
	private final Map<String, Entry> byName = new HashMap<>();
	private final List<Entry> entries = new ArrayList<>();
	private final Set<String> packages = new HashSet<>();

	public ApiArchive(byte[] data) {
		this.data = data;
		ByteReader in = new ByteReader(data);
		for (int n = in.readInt(); n > 0; n--) {
			String name = in.readName();
			boolean common = in.readByte() != 0 && !name.startsWith("java/rmi/");
			int length = in.readInt();
			Entry entry = new Entry(name, common, in.position, length);
			in.position += length;
			this.entries.add(entry);
			this.byName.put(name, entry);
			for (int slash = name.lastIndexOf('/'); slash > 0; slash = name.lastIndexOf('/', slash - 1))
				if (!this.packages.add(name.substring(0, slash))) break;
		}
	}

	/** @param binaryName such as {@code java/util/Map$Entry} */
	public Entry find(String binaryName) {
		return this.byName.get(binaryName);
	}

	/** All classes, sorted by name. */
	public List<Entry> entries() {
		return this.entries;
	}

	/** Slash-separated names of all packages and their parents. */
	public Set<String> packages() {
		return this.packages;
	}
}
