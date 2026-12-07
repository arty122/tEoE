package com.teoe.map.importer;

import com.teoe.map.TeoeMapClient;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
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
 * <i>Annulla</i> nella finestra del sistema dà {@code null}, come una finestra che non si è potuta aprire senza errori:
 * su Linux tinyfd vuole {@code zenity}, {@code kdialog} o simili ({@link #LINUX_TOOLS}) e, se mancano, restituisce
 * {@code null} senza dirlo. Per distinguere i due casi, dopo un {@code null} su Linux si cerca uno di quei programmi nel
 * {@code PATH}: se non c'è, l'esito ha {@link Outcome#noTool()} (la finestra della mod dice cosa installare).
 * Un'eccezione (libreria nativa assente, ...) resta in {@link #failure()}: la finestra non si riprova più.
 */
public final class FolderDialog {
	/** Il nome del thread della finestra. */
	public static final String THREAD = "teoe-map-folder-dialog";
	/** I programmi con cui tinyfd apre le finestre su Linux (oltre al tkinter di Python, che qui non si cerca). */
	public static final List<String> LINUX_TOOLS = List.of("zenity", "kdialog", "matedialog", "qarma", "shellementary",
			"yad", "Xdialog");
	private static final AtomicBoolean OPEN = new AtomicBoolean();
	private static volatile @Nullable String failure;

	private FolderDialog() {
	}

	/**
	 * L'esito di una finestra.
	 *
	 * @param folder la cartella scelta; {@code null} se il giocatore ha annullato o la finestra non si è aperta
	 * @param error  il motivo, se la finestra non si è potuta aprire per un'eccezione
	 * @param noTool su Linux, nessun risultato e nessuno dei {@link #LINUX_TOOLS} nel {@code PATH}: la finestra quasi
	 *               certamente non si è aperta
	 */
	public record Outcome(@Nullable Path folder, @Nullable String error, boolean noTool) {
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
				Path folder = toPath(chosen);
				outcome = new Outcome(folder, null, folder == null
						&& !hasLinuxTool(System.getProperty("os.name", ""), System.getenv("PATH")));
			} catch (Throwable e) { // anche UnsatisfiedLinkError e simili: la libreria nativa può mancare
				TeoeMapClient.LOGGER.warn("Finestra di selezione delle cartelle non disponibile", e);
				failure = String.valueOf(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
				outcome = new Outcome(null, failure, false);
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

	/**
	 * {@code true} se il sistema non è Linux (gli altri hanno la finestra nativa) o se nel {@code PATH} c'è uno dei
	 * {@link #LINUX_TOOLS}. Fa IO: solo sul thread della finestra.
	 */
	static boolean hasLinuxTool(String osName, @Nullable String pathEnv) {
		if (!osName.toLowerCase(Locale.ROOT).contains("linux")) {
			return true;
		}
		if (pathEnv == null) {
			return false;
		}
		for (String dir : pathEnv.split(File.pathSeparator)) {
			if (dir.isBlank()) {
				continue;
			}
			for (String tool : LINUX_TOOLS) {
				try {
					if (Files.isExecutable(Path.of(dir, tool))) {
						return true;
					}
				} catch (InvalidPathException e) {
					break; // voce del PATH non valida: la prossima
				}
			}
		}
		return false;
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
