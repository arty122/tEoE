package com.teoe.map.link;

import org.jetbrains.annotations.Nullable;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Che cosa sta facendo un giocatore (WP-135, guida §7.1): lo stato della navigazione, l'azione in testa alla coda della
 * sua dimensione e, solo in esecuzione, quanto manca. Viaggia in fondo al {@link PlayerPosition}, dove le versioni della
 * mod che non lo conoscono ignorano i byte in più. Java puro.
 * <p>
 * <b>Formato</b> (big-endian): versione {@code u8} = {@value #VERSION}, lunghezza {@code u16} del resto, poi stato
 * {@code u8} e indicatori {@code u8} (1 = c'è l'azione, 2 = c'è la distanza, 4 = la distanza è un minimo, 8 = c'è il
 * tempo). Azione: tipo {@code u8}, modalità {@code u8}, etichetta ({@code u16} + UTF-8, al più {@value #MAX_LABEL_BYTES}
 * byte), X e Z del goal, goal rimanenti, azioni in coda ({@code i32}). Distanza in blocchi e tempo in secondi
 * ({@code f64}). Gli enum viaggiano con l'id scritto qui, mai con {@code ordinal()}; un id sconosciuto vale
 * {@code OTHER}.
 *
 * @param task     l'azione in testa, {@code null} se la coda della dimensione del giocatore è vuota
 * @param progress quanto manca, {@code null} se non è in esecuzione
 */
public record PlayerActivity(State state, @Nullable Task task, @Nullable Progress progress) {
	public static final int VERSION = 1;
	static final int MAX_LABEL_BYTES = 256;
	/** Le coordinate del goal stanno in ±questo valore, come quelle del giocatore. */
	public static final int MAX_GOAL = (int) PlayerPosition.MAX_COORD;

	private static final int HAS_TASK = 1;
	private static final int HAS_PROGRESS = 2;
	private static final int MINIMUM = 4;
	private static final int HAS_SECONDS = 8;

	public static final PlayerActivity IDLE = new PlayerActivity(State.IDLE, null, null);

	/** Lo stato della navigazione; {@link #WAITING}: attiva, ma con azioni solo in un'altra dimensione. */
	public enum State {
		OTHER(0), IDLE(1), RUNNING(2), PAUSED(3), WAITING(4);

		final int id;

		State(int id) {
			this.id = id;
		}
	}

	/** Il tipo di azione ({@code nav.NavTask.Kind}). */
	public enum Kind {
		OTHER(0), GOTO(1), SPIRAL(2), AREA_SCAN(3), TRAIL_SCAN(4), FINISH(5), TRAIL_FOLLOW(6);

		final int id;

		Kind(int id) {
			this.id = id;
		}
	}

	/** Come si raggiungono i goal ({@code nav.NavTask.Mode}). */
	public enum Mode {
		OTHER(0), ELYTRA(1), LOOK(2);

		final int id;

		Mode(int id) {
			this.id = id;
		}
	}

	/**
	 * @param label     l'etichetta come la mostra la mappa, con le coordinate visibili; testo di un'altra istanza
	 * @param goalX     il goal corrente, in blocchi della dimensione del giocatore
	 * @param goalsLeft i goal rimanenti in tutta la coda, compreso quello corrente
	 * @param tasks     le azioni in coda
	 */
	public record Task(Kind kind, Mode mode, String label, int goalX, int goalZ, int goalsLeft, int tasks) {
		public Task {
			Objects.requireNonNull(kind, "kind");
			Objects.requireNonNull(mode, "mode");
			label = PlayerPosition.shorten(label, MAX_LABEL_BYTES); // uguale prima e dopo il viaggio
			if (Math.abs((long) goalX) > MAX_GOAL || Math.abs((long) goalZ) > MAX_GOAL || goalsLeft < 0 || tasks < 0) {
				throw new IllegalArgumentException("azione non valida: " + goalX + ", " + goalZ + ", " + goalsLeft + ", "
						+ tasks);
			}
		}
	}

	/**
	 * @param blocks  la distanza che manca, in blocchi
	 * @param minimum la distanza vera è almeno {@code blocks} (trail follower)
	 * @param seconds il tempo stimato, {@code NaN} senza una velocità misurata
	 */
	public record Progress(double blocks, boolean minimum, double seconds) {
		public Progress {
			if (!Double.isFinite(blocks) || blocks < 0 || seconds < 0 || Double.isInfinite(seconds)) {
				throw new IllegalArgumentException("distanza non valida: " + blocks + ", " + seconds);
			}
		}
	}

	public PlayerActivity {
		Objects.requireNonNull(state, "state");
	}

	/**
	 * {@code true} se tra le due cambia qualcosa da mandare subito: stato, azione, goal o goal rimanenti. Distanza e tempo
	 * da soli no: viaggiano con l'invio successivo.
	 */
	static boolean changed(@Nullable PlayerActivity a, @Nullable PlayerActivity b) {
		return a == null || b == null ? a != b : a.state != b.state || !Objects.equals(a.task, b.task);
	}

	// ------------------------------------------------------------------ formato

	byte[] encode() {
		byte[] label = task == null ? new byte[0] : PlayerPosition.utf8(task.label(), MAX_LABEL_BYTES);
		boolean seconds = progress != null && !Double.isNaN(progress.seconds());
		int length = 2 + (task == null ? 0 : 2 + 2 + label.length + 16) + (progress == null ? 0 : 8) + (seconds ? 8 : 0);
		ByteBuffer b = ByteBuffer.allocate(3 + length);
		b.put((byte) VERSION).putShort((short) length);
		b.put((byte) state.id);
		b.put((byte) ((task == null ? 0 : HAS_TASK) | (progress == null ? 0 : HAS_PROGRESS)
				| (progress != null && progress.minimum() ? MINIMUM : 0) | (seconds ? HAS_SECONDS : 0)));
		if (task != null) {
			b.put((byte) task.kind().id).put((byte) task.mode().id);
			b.putShort((short) label.length).put(label);
			b.putInt(task.goalX()).putInt(task.goalZ()).putInt(task.goalsLeft()).putInt(task.tasks());
		}
		if (progress != null) {
			b.putDouble(progress.blocks());
			if (seconds) {
				b.putDouble(progress.seconds());
			}
		}
		return b.array();
	}

	/**
	 * L'attività dai byte dopo la posizione; {@code null} (<i>sconosciuta</i>) se non c'è, è di un'altra versione, è
	 * troncata o non è valida. I byte dopo il blocco, e quelli in più dentro, si ignorano.
	 */
	static @Nullable PlayerActivity decode(ByteBuffer rest) {
		try {
			if (!rest.hasRemaining() || (rest.get() & 0xFF) != VERSION) {
				return null;
			}
			int length = rest.getShort() & 0xFFFF;
			if (length > rest.remaining()) {
				return null;
			}
			ByteBuffer b = rest.slice(rest.position(), length);
			State state = state(b.get() & 0xFF);
			int flags = b.get();
			Task task = null;
			if ((flags & HAS_TASK) != 0) {
				Kind kind = kind(b.get() & 0xFF);
				Mode mode = mode(b.get() & 0xFF);
				String label = PlayerPosition.str(b, MAX_LABEL_BYTES);
				if (label == null) {
					return null;
				}
				task = new Task(kind, mode, label, b.getInt(), b.getInt(), b.getInt(), b.getInt());
			}
			Progress progress = null;
			if ((flags & HAS_PROGRESS) != 0) {
				double blocks = b.getDouble();
				progress = new Progress(blocks, (flags & MINIMUM) != 0,
						(flags & HAS_SECONDS) != 0 ? b.getDouble() : Double.NaN);
			}
			return new PlayerActivity(state, task, progress);
		} catch (BufferUnderflowException | IllegalArgumentException e) {
			return null;
		}
	}

	private static State state(int id) {
		for (State s : State.values()) {
			if (s.id == id) {
				return s;
			}
		}
		return State.OTHER;
	}

	/** Il tipo con questo id, {@link Kind#OTHER} se sconosciuto. */
	static Kind kind(int id) {
		for (Kind k : Kind.values()) {
			if (k.id == id) {
				return k;
			}
		}
		return Kind.OTHER;
	}

	/** La modalità con questo id, {@link Mode#OTHER} se sconosciuta. */
	static Mode mode(int id) {
		for (Mode m : Mode.values()) {
			if (m.id == id) {
				return m;
			}
		}
		return Mode.OTHER;
	}
}
