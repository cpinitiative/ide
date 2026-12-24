package javalite;

/** Reads the big-endian archives written by tools/BuildApi.java. */
public final class ByteReader {
	private final byte[] data;
	public int position;

	public ByteReader(byte[] data) {
		this.data = data;
	}

	public int readByte() {
		return this.data[this.position++];
	}

	public int readInt() {
		return readShort() << 16 | readShort();
	}

	private int readShort() {
		return (readByte() & 0xff) << 8 | readByte() & 0xff;
	}

	/** A length-prefixed ASCII string. */
	public String readName() {
		char[] name = new char[readShort()];
		for (int i = 0; i < name.length; i++) name[i] = (char) readByte();
		return new String(name);
	}
}
