package javalite;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** Reads docs.bin, written by tools/BuildApi.java. */
public final class DocArchive implements Docs {
	/** Gives the host the choice to leave the text on disk: people look at a few entries a minute. */
	public interface Source {
		byte[] read(int offset, int length);
	}

	private record Block(int offset, int length) {
	}

	private final Source source;
	private final Map<String, Block> blocks = new HashMap<>();

	/** @param data the whole file, of which only the index is kept */
	public DocArchive(byte[] data, Source source) {
		this.source = source;
		ByteReader in = new ByteReader(data);
		for (int n = in.readInt(); n > 0; n--) {
			String name = in.readName();
			int length = in.readInt();
			this.blocks.put(name, new Block(in.position, length));
			in.position += length;
		}
	}

	@Override
	public String find(String binaryName, String member) {
		Block block = this.blocks.get(binaryName);
		if (block == null) return null;
		// Entries are "key\ntext\0", in the order of their keys.
		String text = "\0" + inflate(this.source.read(block.offset, block.length));
		int start = text.indexOf("\0" + member + "\n");
		if (start < 0) return null;
		start += member.length() + 2;
		return text.substring(start, text.indexOf('\0', start));
	}

	private static String inflate(byte[] compressed) {
		Inflater inflater = new Inflater();
		inflater.setInput(compressed);
		ByteArrayOutputStream out = new ByteArrayOutputStream(compressed.length * 4);
		byte[] buffer = new byte[8192];
		try {
			while (!inflater.finished()) out.write(buffer, 0, inflater.inflate(buffer));
		} catch (DataFormatException e) {
			throw new IllegalStateException(e);
		} finally {
			inflater.end();
		}
		return new String(out.toByteArray(), StandardCharsets.UTF_8);
	}
}
