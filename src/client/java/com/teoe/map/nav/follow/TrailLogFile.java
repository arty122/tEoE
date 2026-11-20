package com.teoe.map.nav.follow;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.storage.AtomicFiles;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;

/**
 * Il file del registro cronologico di una dimensione (WP-47, GUIDE §5.1): {@code <worldId>/<dimFolder>/trail-log.bin}.
 * <p>
 * Formato big-endian: {@code "TEOL"}, {@code version u8 = 2}, poi per {@code NEW}, {@code OLD}, {@code OLD_GEN}
 * nell'ordine ({@link TrailChunkLog#STATES}): {@code count i32}, {@code count × (cx i32, cz i32, arrival i64)} dalla voce
 * più vecchia alla più nuova, con {@code arrival} il numero di arrivo comune a tutte le code (WP-63): dentro una coda
 * strettamente crescente, da 0 a {@link #MAX_ARRIVAL} escluso. Niente zlib: al massimo ~3 MB con 65.536 voci per stato.
 * Deviazione voluta dal prototipo (un file di testo per categoria, solo in coda): qui si riscrive la fotografia delle
 * code, con lo stesso contenuto dopo il caricamento.
 * <p>
 * La <b>versione 1</b> (WP-47) è uguale senza {@code arrival}: si legge ancora, con i numeri assegnati nell'ordine del
 * file ({@link TrailChunkLog.Snapshot#inOrder}); si scrive sempre la 2. Una versione precedente della mod rinomina un
 * file versione 2 in {@code .corrupt} e riparte vuota: il registro si ricostruisce volando.
 * <p>
 * {@link #read} e {@link #write} fanno IO: solo sul thread {@code teoe-map-io}.
 */
public final class TrailLogFile {
	public static final String FILE_NAME = "trail-log.bin";
	static final byte[] MAGIC = "TEOL".getBytes(StandardCharsets.US_ASCII);
	static final int VERSION = 2;
	/** La versione senza numeri di arrivo, che si legge e non si scrive più. */
	static final int VERSION_1 = 1;
	/** Limite dei numeri di arrivo letti: spostarli al caricamento non può traboccare ({@link TrailChunkLog#restore}). */
	static final long MAX_ARRIVAL = 1L << 62;
	private static final int HEADER = MAGIC.length + 1;
	private static final int ENTRY_V1 = 8;
	private static final int ENTRY = 16;

	private TrailLogFile() {
	}

	/** Il file del registro nella cartella di una dimensione. */
	public static Path in(Path dimFolder) {
		return dimFolder.resolve(FILE_NAME);
	}

	/** I byte del file per le code {@code log} ({@link TrailChunkLog#snapshot()}), sempre nell'ultima versione. */
	public static byte[] encode(TrailChunkLog.Snapshot log) {
		long bytes = HEADER;
		for (long[] e : log.entries()) {
			bytes += 4 + (long) ENTRY * e.length;
		}
		ByteBuffer b = ByteBuffer.allocate(Math.toIntExact(bytes));
		b.put(MAGIC).put((byte) VERSION);
		for (int s = 0; s < log.entries().length; s++) {
			long[] e = log.entries()[s];
			long[] n = log.arrivals()[s];
			b.putInt(e.length);
			for (int i = 0; i < e.length; i++) {
				b.putInt(TrailChunkLog.unpackX(e[i])).putInt(TrailChunkLog.unpackZ(e[i])).putLong(n[i]);
			}
		}
		return b.array();
	}

	/**
	 * Le code lette dai byte di un file, versione 1 o 2.
	 *
	 * @throws IOException magic, versione, conteggi, numeri di arrivo o lunghezza non validi
	 */
	public static TrailChunkLog.Snapshot decode(byte[] data) throws IOException {
		ByteBuffer b = ByteBuffer.wrap(data);
		if (data.length < HEADER) {
			throw new IOException("file troppo corto: " + data.length + " byte");
		}
		byte[] magic = new byte[MAGIC.length];
		b.get(magic);
		if (!Arrays.equals(magic, MAGIC)) {
			throw new IOException("magic non valido");
		}
		int version = Byte.toUnsignedInt(b.get());
		if (version != VERSION && version != VERSION_1) {
			throw new IOException("versione sconosciuta: " + version);
		}
		boolean numbered = version == VERSION;
		long[][] entries = new long[TrailChunkLog.STATES.size()][];
		long[][] arrivals = new long[entries.length][];
		for (int s = 0; s < entries.length; s++) {
			if (b.remaining() < 4) {
				throw new IOException("conteggio mancante");
			}
			int count = b.getInt();
			if (count < 0 || (long) count * (numbered ? ENTRY : ENTRY_V1) > b.remaining()) {
				throw new IOException("conteggio non valido: " + count);
			}
			long[] e = new long[count];
			long[] n = new long[numbered ? count : 0];
			long previous = -1;
			for (int i = 0; i < count; i++) {
				e[i] = TrailChunkLog.pack(b.getInt(), b.getInt());
				if (numbered) {
					n[i] = b.getLong();
					if (n[i] <= previous || n[i] >= MAX_ARRIVAL) {
						throw new IOException("numero di arrivo non valido: " + n[i]);
					}
					previous = n[i];
				}
			}
			entries[s] = e;
			arrivals[s] = n;
		}
		if (b.hasRemaining()) {
			throw new IOException(b.remaining() + " byte in più");
		}
		return numbered ? new TrailChunkLog.Snapshot(entries, arrivals) : TrailChunkLog.Snapshot.inOrder(entries);
	}

	/**
	 * Legge il file (thread di IO). Mancante → {@code null}; illeggibile o di una versione sconosciuta → rinominato in
	 * {@code .corrupt}, warning e {@code null} (GUIDE §3).
	 */
	public static TrailChunkLog.@Nullable Snapshot read(Path file) {
		byte[] data;
		try {
			data = Files.readAllBytes(file);
		} catch (NoSuchFileException e) {
			return null;
		} catch (IOException e) {
			TeoeMapClient.LOGGER.warn("Registro della trail illeggibile: {}", file, e);
			moveAside(file);
			return null;
		}
		try {
			return decode(data);
		} catch (IOException e) {
			TeoeMapClient.LOGGER.warn("Registro della trail non valido ({}): {} rinominato in .corrupt, registro vuoto",
					e.getMessage(), file);
			moveAside(file);
			return null;
		}
	}

	/** Scrive il file in modo atomico (thread di IO). */
	public static void write(Path file, TrailChunkLog.Snapshot log) throws IOException {
		AtomicFiles.write(file, encode(log));
	}

	private static void moveAside(Path file) {
		try {
			Files.move(file, file.resolveSibling(file.getFileName() + ".corrupt"), StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			TeoeMapClient.LOGGER.error("Impossibile rinominare {} in .corrupt", file, e);
		}
	}
}
