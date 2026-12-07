package com.teoe.map.importer;

import com.teoe.map.TeoeMapClient;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * La finestra di selezione di cartelle del sistema (WP-99), con {@code TinyFileDialogs} di LWJGL ({@code lwjgl-tinyfd},
 * già tra le librerie di Minecraft in tutte le versioni, con la stessa firma: niente nel jar della mod).
 * <p>
 * La chiamata di tinyfd <b>blocca</b> finché il giocatore non sceglie: gira su un thread daemon a parte
 * ({@value #THREAD}), uno alla volta ({@link #isOpen()}), mai sul main o sul render thread. Anche la cartella iniziale
 * (che controlla il disco) si sceglie lì. Il risultato torna con l'executor del chiamante (il main thread).
 * <p>
 * <i>Annulla</i> nella finestra del sistema dà {@code null}, come una finestra che non si è potuta aprire senza errori
 * (su Linux tinyfd vuole {@code zenity}, {@code kdialog} o simili e, se mancano, restituisce {@code null} senza dirlo).
 * Un'eccezione (libreria nativa assente, ...) resta in {@link #failure()}: la finestra non si riprova più.
 */
public final class FolderDialog {
	/** Il nome del thread della finestra. */
	public static final String THREAD = "teoe-map-folder-dialog";
	private static final AtomicBoolean OPEN = new AtomicBoolean();
	private static volatile @Nullable String failure;

	private FolderDialog() {
	}

	/**
	 * L'esito di una finestra.
	 *
	 * @param folder la cartella scelta; {@code null} se il giocatore ha annullato o la finestra non si è aperta
	 * @param error  il motivo, se la finestra non si è potuta aprire per un'eccezione
	 */
	public record Outcome(@Nullable Path folder, @Nullable String error) {
	}

	/** {@code true} mentre una finestra è aperta. */
	public static boolean isOpen() {
		return OPEN.get();
	}

	/** Il motivo per cui la finestra non si può aprire (dalla prima eccezione), o {@code null}. */
	public static @Nullable String failure() {
		return failure;
	}

	/**
	 * Apre la finestra su un thread a parte; non blocca.
	 *
	 * @param title      il titolo della finestra (senza virgolette né apostrofi: tinyfd rifiuta i testi che li hanno)
	 * @param candidates le cartelle iniziali possibili, nell'ordine: vale la prima che esiste (percorsi come testo,
	 *                   anche non validi); nessuna → quella di default del sistema
	 * @param callback   l'executor del risultato (il main thread)
	 * @param done       riceve l'esito
	 * @return {@code false} se una finestra è già aperta o la finestra non si può aprire ({@link #failure()})
	 */
	public static boolean open(String title, List<String> candidates, Executor callback, Consumer<Outcome> done) {
		if (failure != null || !OPEN.compareAndSet(false, true)) {
			return false;
		}
		Thread t = new Thread(() -> {
			Outcome outcome;
			try {
				String chosen = TinyFileDialogs.tinyfd_selectFolderDialog(safe(title), initial(candidates));
				outcome = new Outcome(toPath(chosen), null);
			} catch (Throwable e) { // anche UnsatisfiedLinkError e simili: la libreria nativa può mancare
				TeoeMapClient.LOGGER.warn("Finestra di selezione delle cartelle non disponibile", e);
				failure = String.valueOf(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
				outcome = new Outcome(null, failure);
			} finally {
				OPEN.set(false);
			}
			Outcome result = outcome;
			callback.execute(() -> done.accept(result));
		}, THREAD);
		t.setDaemon(true);
		t.start();
		return true;
	}

	/** La prima cartella di {@code candidates} che esiste, con il separatore in fondo; {@code null} se nessuna. */
	static @Nullable String initial(List<String> candidates) {
		for (String c : candidates) {
			if (c == null || c.isBlank() || c.indexOf('"') >= 0 || c.indexOf('\'') >= 0) {
				continue; // tinyfd rifiuta i percorsi con le virgolette
			}
			try {
				Path p = Path.of(c.strip()).toAbsolutePath().normalize();
				if (Files.isDirectory(p)) {
					String s = p.toString();
					return s.endsWith(File.separator) ? s : s + File.separator;
				}
			} catch (InvalidPathException e) {
				// percorso scritto a metà: il prossimo
			}
		}
		return null;
	}

	/** Il percorso scelto; {@code null} se annullato o non valido. */
	static @Nullable Path toPath(@Nullable String chosen) {
		if (chosen == null || chosen.isBlank()) {
			return null;
		}
		try {
			return Path.of(chosen);
		} catch (InvalidPathException e) {
			return null;
		}
	}

	private static String safe(String s) {
		return s.replace('"', ' ').replace('\'', ' ');
	}
}
