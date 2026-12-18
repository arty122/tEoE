package com.teoe.map.session;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Lock della cartella {@code .minecraft/teoe_map/} contro due client aperti sulla stessa {@code .minecraft} (WP-119,
 * GUIDE §7): un {@link FileChannel#tryLock() tryLock} esclusivo sul file {@code session.lock}, tenuto per tutta la vita
 * del client. Il sistema operativo lo rilascia da solo alla chiusura o al crash del processo: nessun lock vecchio da
 * cancellare a mano.
 * <p>
 * Il file non si cancella mai (cancellarlo mentre è tenuto permetterebbe a un terzo client di crearne un altro e
 * bloccare quello) e resta vuoto: nessuno lo legge (su Windows un file bloccato non si legge).
 * <p>
 * Una volta {@link State#HELD preso} il lock resta preso; negli altri stati {@link #acquire()} riprova. Il canale si
 * tiene aperto solo col lock preso: su alcuni sistemi (lock POSIX) chiudere un canale qualsiasi sul file rilascerebbe
 * tutti i lock del processo, quindi l'istanza non apre mai un secondo canale mentre tiene il lock.
 * <p>
 * Java puro. Thread-safe (metodi sincronizzati); nel client lo usa solo il main thread al JOIN.
 */
public final class FolderLock implements AutoCloseable {
	/** Nome del file del lock nella cartella {@code teoe_map/}. */
	public static final String FILE_NAME = "session.lock";

	/** Esito dell'ultimo tentativo. */
	public enum State {
		/** Nessun tentativo ancora (il client non è mai entrato in un mondo). */
		NOT_TRIED,
		/** Lock preso: questa istanza può scrivere nella cartella. */
		HELD,
		/** La cartella è usata da un altro client (o da un altro canale dello stesso processo). */
		BUSY,
		/** Errore di IO nel creare o bloccare il file (file system di sola lettura o senza lock): si continua senza. */
		UNAVAILABLE
	}

	private final Path file;
	private State state = State.NOT_TRIED;
	private @Nullable FileChannel channel;
	private @Nullable FileLock lock;
	private @Nullable IOException lastError;

	public FolderLock(Path file) {
		this.file = file;
	}

	/** Il lock per la cartella {@code folder} ({@code .minecraft/teoe_map/}): il file {@link #FILE_NAME} lì dentro. */
	public static FolderLock in(Path folder) {
		return new FolderLock(folder.resolve(FILE_NAME));
	}

	public Path file() {
		return file;
	}

	/**
	 * Prende il lock se non è già preso: crea la cartella e il file se mancano, apre il canale e prova
	 * {@code tryLock()} senza attendere.
	 *
	 * @return {@link State#HELD} se il lock è di questa istanza, {@link State#BUSY} se è di un altro,
	 *         {@link State#UNAVAILABLE} con un errore di IO ({@link #lastError()})
	 */
	public synchronized State acquire() {
		if (state == State.HELD) {
			return state;
		}
		lastError = null;
		FileChannel ch = null;
		try {
			Path parent = file.toAbsolutePath().getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
			ch = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
			FileLock l;
			try {
				l = ch.tryLock();
			} catch (OverlappingFileLockException e) {
				l = null;
			}
			if (l == null) {
				closeQuietly(ch);
				state = State.BUSY;
				return state;
			}
			channel = ch;
			lock = l;
			state = State.HELD;
			return state;
		} catch (IOException | UnsupportedOperationException e) {
			closeQuietly(ch);
			lastError = e instanceof IOException io ? io : new IOException(e);
			state = State.UNAVAILABLE;
			return state;
		}
	}

	/** Esito dell'ultimo {@link #acquire()}. */
	public synchronized State state() {
		return state;
	}

	/** {@code true} se l'ultimo tentativo ha trovato la cartella occupata da un altro client. */
	public synchronized boolean busy() {
		return state == State.BUSY;
	}

	/** L'errore dell'ultimo tentativo finito in {@link State#UNAVAILABLE}; {@code null} negli altri stati. */
	public synchronized @Nullable IOException lastError() {
		return lastError;
	}

	/**
	 * Rilascia il lock e chiude il canale (il file resta). Il client non lo chiama: il lock vale fino alla chiusura del
	 * processo. Dopo la chiusura {@link #acquire()} può riprenderlo.
	 */
	@Override
	public synchronized void close() {
		FileLock l = lock;
		FileChannel ch = channel;
		lock = null;
		channel = null;
		if (l != null) {
			try {
				l.release();
			} catch (IOException ignored) {
				// il canale si chiude comunque sotto
			}
		}
		closeQuietly(ch);
		state = State.NOT_TRIED;
	}

	private static void closeQuietly(@Nullable FileChannel ch) {
		if (ch != null) {
			try {
				ch.close();
			} catch (IOException ignored) {
				// niente da fare
			}
		}
	}
}
