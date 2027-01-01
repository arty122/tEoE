package com.teoe.map.stats;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.CellState;
import com.teoe.map.storage.AtomicFiles;
import com.teoe.map.storage.FileStamp;
import com.teoe.map.storage.IoExecutor;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.LongPredicate;
import java.util.function.LongSupplier;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * I conteggi dei chunk per tile salvati in {@code <worldId>/chunk-counts.bin} (WP-157), per non rileggere tutti i tile a
 * ogni sessione. È un dato derivato: se il file manca, è rotto o di un'altra versione si riconta.
 * <p>
 * <b>Validità:</b> una voce dice «il file con questa {@link FileStamp} ha questi chunk», e si crea solo leggendo quel
 * file. I conteggi presi dalla RAM non entrano mai, quindi una voce resta vera anche se il gioco si chiude male; se il file
 * cambia, da qualunque programma, la voce non vale più. Un file modificato da meno di {@link #SETTLE} si conta ma non si
 * salva: potrebbe essere riscritto con la stessa data, dove l'orologio del file system è grossolano.
 * <p>
 * <b>File</b> (big-endian): magic {@code "TEOC"}, {@code version} u8, CRC32 i32 del contenuto, contenuto compresso con
 * zlib: numero e id degli stati di {@link CellState} nell'ordine dei conteggi (diversi = si riconta), numero di sezioni;
 * per ognuna cartella dei tile, tipi per tile, numero di voci; per ognuna {@code tileX} i32, {@code tileZ} i32, dimensione
 * del file, data i64 in nanosecondi, un numero per tipo. I numeri senza tipo indicato sono varint.
 * <p>
 * <b>Thread:</b> {@link #load} e le {@link Section} dal thread che conta; {@link #save} da qualsiasi thread, senza attendere:
 * codifica e scrittura stanno sul thread di IO.
 */
final class ChunkCountCache {
	static final String FILE_NAME = "chunk-counts.bin";
	static final int MAGIC = 0x54454F43; // "TEOC"
	static final int VERSION = 1;
	private static final int HEADER_BYTES = 4 + 1 + 4;
	/** L'età minima di un file per salvarne il conteggio: la data su FAT ha passi di 2 s. */
	static final Duration SETTLE = Duration.ofSeconds(3);
	/** Ogni quanto si salva durante un conteggio lungo, per non perderlo se il gioco si chiude male. */
	static final Duration SAVE_INTERVAL = Duration.ofSeconds(10);

	/** Legge un file di tile. */
	interface FileCount {
		/** I chunk del file, uno per tipo. */
		int[] read() throws IOException;
	}

	private record Entry(FileStamp stamp, int[] counts) {
	}

	private final Path root;
	private final Path file;
	private final IoExecutor io;
	private final LongSupplier millis;

	// protetti da this
	private final Map<String, Section> sections = new TreeMap<>();
	private boolean loaded;
	private boolean dirty;
	private long lastSaveNanos;

	/**
	 * @param root   la cartella del mondo
	 * @param millis l'ora di sistema (nei test una finta)
	 */
	ChunkCountCache(Path root, IoExecutor io, LongSupplier millis) {
		this.root = root;
		this.file = root.resolve(FILE_NAME);
		this.io = io;
		this.millis = millis;
	}

	/** All'inizio di ogni conteggio: la prima volta legge il file e attende. Non dal thread di IO. */
	void load() throws Exception {
		synchronized (this) {
			lastSaveNanos = System.nanoTime();
			if (loaded) {
				return;
			}
		}
		// sul thread di IO: dopo l'ultima scrittura della sessione prima
		Map<String, Section> read = io.submit(this::read).get();
		synchronized (this) {
			sections.putAll(read);
			loaded = true;
		}
	}

	/** Scrive se è cambiato qualcosa. Non attende. Qualsiasi thread. */
	void save() {
		synchronized (this) {
			if (!dirty) {
				return;
			}
			dirty = false;
			lastSaveNanos = System.nanoTime();
		}
		io.run(() -> AtomicFiles.write(file, encode())).exceptionally(e -> {
			synchronized (this) {
				dirty = true;
			}
			if (e instanceof RejectedExecutionException) {
				TeoeMapClient.LOGGER.debug("Statistiche: {} non salvato, il gioco si sta chiudendo", file);
			} else {
				TeoeMapClient.LOGGER.warn("Impossibile salvare {}: i chunk si ricontano alla prossima sessione", file, e);
			}
			return null;
		});
	}

	/**
	 * Le voci di una cartella di tile.
	 *
	 * @param dir   la cartella coi file {@code <x>.<z>.bin}, dentro quella del mondo
	 * @param kinds i numeri di ogni voce
	 */
	synchronized Section section(Path dir, int kinds) {
		String name = root.relativize(dir).toString().replace('\\', '/');
		Section s = sections.get(name);
		if (s == null || s.kinds != kinds) {
			s = new Section(dir, kinds);
			sections.put(name, s);
		}
		return s;
	}

	private void changed() {
		dirty = true;
	}

	private void saveIfLate() {
		synchronized (this) {
			if (System.nanoTime() - lastSaveNanos < SAVE_INTERVAL.toNanos()) {
				return;
			}
		}
		save();
	}

	/** Le voci dei tile di una cartella. */
	final class Section {
		private final Path dir;
		private final int kinds;
		private final Long2ObjectOpenHashMap<Entry> entries = new Long2ObjectOpenHashMap<>();

		private Section(Path dir, int kinds) {
			this.dir = dir;
			this.kinds = kinds;
		}

		/**
		 * I conteggi dei file rimasti uguali, controllati tutti insieme; le voci dei file spariti si tolgono. Il
		 * chiamante deve già ricevere gli avvisi delle modifiche.
		 *
		 * @param unsaved i tile con modifiche in RAM, chiesto prima di guardare i file: un tile scritto dopo la domanda ha
		 *                già la data nuova o è tra quelli da escludere
		 */
		Long2ObjectMap<int[]> known(LongPredicate unsaved) throws IOException {
			long[] tiles;
			synchronized (ChunkCountCache.this) {
				tiles = entries.keySet().toLongArray();
			}
			Long2ObjectMap<int[]> out = new Long2ObjectOpenHashMap<>();
			if (tiles.length == 0) {
				return out;
			}
			boolean[] skip = new boolean[tiles.length];
			for (int i = 0; i < tiles.length; i++) {
				skip[i] = unsaved.test(tiles[i]);
			}
			Long2ObjectMap<FileStamp> stamps = FileStamp.ofTiles(dir);
			synchronized (ChunkCountCache.this) {
				for (int i = 0; i < tiles.length; i++) {
					FileStamp stamp = stamps.get(tiles[i]);
					Entry e = entries.get(tiles[i]);
					if (stamp == null) {
						entries.remove(tiles[i]);
						changed();
					} else if (!skip[i] && e.stamp.equals(stamp)) {
						out.put(tiles[i], e.counts);
					}
				}
			}
			return out;
		}

		/**
		 * I chunk del file di un tile, dalla voce se il file è lo stesso, altrimenti leggendolo. Solo per un tile senza
		 * modifiche in RAM.
		 *
		 * @return {@code null} se il file manca o non si legge
		 */
		int @Nullable [] count(long tile, Path file, FileCount reader) {
			long now = millis.getAsLong();
			FileStamp stamp = FileStamp.of(file);
			Entry old;
			synchronized (ChunkCountCache.this) {
				old = entries.get(tile);
			}
			if (stamp != null && old != null && old.stamp.equals(stamp)) {
				return old.counts;
			}
			int[] counts = null;
			if (stamp != null) {
				try {
					counts = reader.read();
				} catch (IOException e) {
					TeoeMapClient.LOGGER.debug("Statistiche: {} non letto", file, e);
				}
			}
			// riscritto durante la lettura, o da troppo poco tempo: il conteggio vale adesso ma non si salva
			boolean keep = counts != null && stamp.modifiedNanos() / 1_000_000 <= now - SETTLE.toMillis()
					&& stamp.equals(FileStamp.of(file));
			synchronized (ChunkCountCache.this) {
				if (keep) {
					entries.put(tile, new Entry(stamp, counts));
					changed();
				} else if (old != null) {
					entries.remove(tile);
					changed();
				}
			}
			saveIfLate();
			return counts;
		}
	}

	// ------------------------------------------------------------------ file, sul thread di IO

	private Map<String, Section> read() {
		try {
			return decode(Files.readAllBytes(file));
		} catch (NoSuchFileException e) {
			return Map.of();
		} catch (IOException | RuntimeException e) {
			TeoeMapClient.LOGGER.info("{} non valido ({}): i chunk si ricontano", file, e.getMessage());
			return Map.of();
		}
	}

	private byte[] encode() throws IOException {
		ByteArrayOutputStream raw = new ByteArrayOutputStream(1 << 16);
		DataOutputStream out = new DataOutputStream(raw);
		synchronized (this) {
			out.writeByte(ChunkCounts.STATES);
			for (CellState state : CellState.values()) {
				out.writeByte(state.id());
			}
			writeVar(out, sections.size());
			for (Map.Entry<String, Section> named : sections.entrySet()) {
				Section s = named.getValue();
				out.writeUTF(named.getKey());
				writeVar(out, s.kinds);
				writeVar(out, s.entries.size());
				for (Long2ObjectMap.Entry<Entry> e : s.entries.long2ObjectEntrySet()) {
					out.writeInt(ChunkCounts.unpackX(e.getLongKey()));
					out.writeInt(ChunkCounts.unpackZ(e.getLongKey()));
					writeVar(out, e.getValue().stamp.size());
					out.writeLong(e.getValue().stamp.modifiedNanos());
					for (int n : e.getValue().counts) {
						writeVar(out, n);
					}
				}
			}
		}
		byte[] content = raw.toByteArray();
		CRC32 crc = new CRC32();
		crc.update(content);
		ByteArrayOutputStream packed = new ByteArrayOutputStream(content.length / 2 + HEADER_BYTES);
		packed.writeBytes(ByteBuffer.allocate(HEADER_BYTES).putInt(MAGIC).put((byte) VERSION).putInt((int) crc.getValue())
				.array());
		try (DeflaterOutputStream deflate = new DeflaterOutputStream(packed)) {
			deflate.write(content);
		}
		return packed.toByteArray();
	}

	private Map<String, Section> decode(byte[] data) throws IOException {
		if (data.length < HEADER_BYTES) {
			throw new IOException("troppo corto");
		}
		ByteBuffer header = ByteBuffer.wrap(data);
		if (header.getInt() != MAGIC) {
			throw new IOException("magic");
		}
		int version = header.get() & 0xFF;
		if (version != VERSION) {
			throw new IOException("versione " + version + ", attesa " + VERSION);
		}
		int expected = header.getInt();
		byte[] content = new InflaterInputStream(
				new ByteArrayInputStream(data, HEADER_BYTES, data.length - HEADER_BYTES)).readAllBytes();
		CRC32 crc = new CRC32();
		crc.update(content);
		if ((int) crc.getValue() != expected) {
			throw new IOException("CRC");
		}
		DataInputStream in = new DataInputStream(new ByteArrayInputStream(content));
		CellState[] states = CellState.values();
		boolean same = in.readUnsignedByte() == states.length;
		for (int i = 0; same && i < states.length; i++) {
			same = in.readUnsignedByte() == states[i].id();
		}
		if (!same) {
			throw new IOException("stati diversi");
		}
		Map<String, Section> out = new TreeMap<>();
		for (long left = readVar(in); left > 0; left--) {
			String name = in.readUTF();
			Section s = new Section(root.resolve(name), (int) readVar(in));
			for (long entries = readVar(in); entries > 0; entries--) {
				long tile = ChunkCounts.pack(in.readInt(), in.readInt());
				FileStamp stamp = new FileStamp(readVar(in), in.readLong());
				int[] counts = new int[s.kinds];
				for (int i = 0; i < counts.length; i++) {
					counts[i] = (int) readVar(in);
				}
				s.entries.put(tile, new Entry(stamp, counts));
			}
			if (Files.isDirectory(s.dir)) { // una dimensione cancellata non lascia voci
				out.put(name, s);
			}
		}
		return out;
	}

	private static void writeVar(DataOutputStream out, long v) throws IOException {
		while ((v & ~0x7FL) != 0) {
			out.writeByte((int) v & 0x7F | 0x80);
			v >>>= 7;
		}
		out.writeByte((int) v);
	}

	private static long readVar(DataInputStream in) throws IOException {
		long v = 0;
		for (int shift = 0; shift < 64; shift += 7) {
			int b = in.readUnsignedByte();
			v |= (long) (b & 0x7F) << shift;
			if (b < 0x80) {
				return v;
			}
		}
		throw new IOException("varint");
	}
}
