package javalite;

/** Javadoc of the JDK, for hovers and completion details. */
public interface Docs {
	/**
	 * @param binaryName such as {@code java/util/Map$Entry}
	 * @param member empty for the type itself, a field name, or a method such as {@code put(Object,Object)}
	 * @return Markdown, or null
	 */
	String find(String binaryName, String member);
}
