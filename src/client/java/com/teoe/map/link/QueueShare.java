package com.teoe.map.link;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Le code di navigazione di un'istanza per le altre della stanza (WP-145, guida §7.1): il contenuto di un
 * {@link LinkProtocol.Queues}, big-endian. Versione {@code u8} = {@value #VERSION}, tipo {@code u8}, revisione {@code i64}
 * del mittente, poi:
 * <ul>
 *   <li><b>1, completo</b> ({@link Full}), tutto il resto compresso con Deflate: navigazione attiva {@code u8}, azioni
 *   omesse {@code i32}, numero di code {@code u8}; ogni coda: dimensione {@code u8} (gli id di {@link GoalMessage.Space}),
 *   numero di azioni {@code u16}; ogni azione: UUID, tipo {@code u8}, modalità {@code u8} (gli id di
 *   {@link PlayerActivity}), colore {@code u8}, etichetta ({@code u16} + UTF-8, al più {@value #MAX_LABEL_BYTES} byte), goal
 *   corrente {@code i32}, numero di goal {@code i32}, X e Z {@code i32} di ognuno;</li>
 *   <li><b>2, avanzamento</b> ({@link Advance}): dimensione {@code u8}, UUID dell'azione in testa, goal corrente
 *   {@code i32}, navigazione attiva {@code u8}. Vale solo sopra il completo con la stessa revisione; le azioni prima della
 *   testa sono finite.</li>
 * </ul>
 * I dati ricevuti non sono fidati: {@link #decode} controlla ogni limite prima di allocare. I byte in più in fondo si
 * ignorano. Java puro, tutto immutabile.
 */
public sealed interface QueueShare {
	int VERSION = 1;
	/** Goal al massimo in un completo, in tutte le code. */
	int MAX_GOALS = 60_000;
	/** Azioni al massimo in un completo, in tutte le code. */
	int MAX_TASKS = 1_000;
	int MAX_LABEL_BYTES = 256;
	int MAX_COORD = GoalMessage.MAX_COORD;
	/** Byte al massimo di un completo decompresso. */
	int MAX_INFLATED = 2 << 20;
	/** Quanti colori ha un'azione, come {@code nav.NavTask.COLORS}. */
	int COLORS = 16;
	/** Colore sconosciuto, come {@code nav.NavTask.NO_COLOR}. */
	int NO_COLOR = -1;

	/** Byte di versione, tipo e revisione. */
	int HEADER_BYTES = 10;
	/** Byte di un avanzamento. */
	int ADVANCE_BYTES = HEADER_BYTES + 22;

	/** Cresce a ogni completo del mittente. */
	long revision();

	/** Tutte le code. */
	record Full(long revision, Queues queues) implements QueueShare {
	}

	/**
	 * Quello che è cambiato dall'ultimo completo in una coda.
	 *
	 * @param head    l'azione in testa adesso
	 * @param index   il suo goal corrente
	 * @param running se la navigazione è attiva
	 */
	record Advance(long revision, DimKey dim, UUID head, int index, boolean running) implements QueueShare {
	}

	/**
	 * Le code di un'istanza.
	 *
	 * @param running se la navigazione è attiva
	 * @param omitted quante azioni non ci sono perché oltre i limiti ({@link #limited})
	 * @param queues  una voce per dimensione, anche vuota
	 */
	record Queues(boolean running, int omitted, List<Queue> queues) {
		public Queues {
			queues = List.copyOf(queues);
		}

		/** Le azioni della coda di {@code dim}, in ordine di esecuzione; vuota se non c'è. */
		public List<Task> tasks(DimKey dim) {
			for (Queue q : queues) {
				if (q.dim().equals(dim)) {
					return q.tasks();
				}
			}
			return List.of();
		}
	}

	/** La coda di una dimensione. */
	record Queue(DimKey dim, List<Task> tasks) {
		public Queue {
			tasks = List.copyOf(tasks);
		}
	}

	/**
	 * Un'azione in coda, con i dati di {@code nav.NavTask}.
	 *
	 * @param color {@code 0..}{@value #COLORS}{@code  - 1} o {@link #NO_COLOR}
	 * @param label l'etichetta come sta nella coda, con le coordinate vere; testo di un'altra istanza
	 * @param index il goal corrente dentro {@code goals}: quelli prima sono raggiunti
	 * @param goals tutti i goal, in blocchi della dimensione della coda
	 */
	record Task(UUID id, PlayerActivity.Kind kind, PlayerActivity.Mode mode, int color, String label, int index,
			List<BlockXZ> goals) {
		public Task {
			Objects.requireNonNull(id, "id");
			Objects.requireNonNull(kind, "kind");
			Objects.requireNonNull(mode, "mode");
			label = PlayerPosition.shorten(label, MAX_LABEL_BYTES); // uguale prima e dopo il viaggio
			goals = List.copyOf(goals);
			Objects.checkIndex(index, goals.size());
			if (color < 0 || color >= COLORS) {
				color = NO_COLOR;
			}
		}

		Task withIndex(int index) {
			return new Task(id, kind, mode, color, label, index, goals);
		}
	}

	/**
	 * Le code entro {@link #MAX_TASKS} e {@link #MAX_GOALS} in tutto. Si prende la prima azione di ogni coda, poi la
	 * seconda e così via; dalla prima azione che non ci sta la sua coda si ferma. Così mancano sempre le ultime azioni di
	 * una coda, e una coda lunga non toglie le teste delle altre.
	 */
	static Queues limited(boolean running, List<Queue> all) {
		int total = 0;
		int longest = 0;
		for (Queue q : all) {
			total += q.tasks().size();
			longest = Math.max(longest, q.tasks().size());
		}
		int[] kept = new int[all.size()];
		int tasks = 0;
		int goals = 0;
		for (int i = 0; i < longest && tasks < MAX_TASKS; i++) {
			for (int q = 0; q < kept.length; q++) {
				List<Task> list = all.get(q).tasks();
				if (kept[q] == i && i < list.size() && tasks < MAX_TASKS
						&& list.get(i).goals().size() <= MAX_GOALS - goals) {
					kept[q]++;
					tasks++;
					goals += list.get(i).goals().size();
				}
			}
		}
		List<Queue> out = new ArrayList<>(kept.length);
		for (int q = 0; q < kept.length; q++) {
			Queue queue = all.get(q);
			out.add(kept[q] == queue.tasks().size() ? queue : new Queue(queue.dim(), queue.tasks().subList(0, kept[q])));
		}
		return new Queues(running, total - tasks, out);
	}

	// ------------------------------------------------------------------ formato

	/** Costa decine di ms con molti goal: dal thread di rete. */
	default byte[] encode() {
		return switch (this) {
			case Full f -> {
				byte[] packed = deflate(body(f.queues()));
				yield ByteBuffer.allocate(HEADER_BYTES + packed.length).put((byte) VERSION).put((byte) 1).putLong(f.revision())
						.put(packed).array();
			}
			case Advance a -> ByteBuffer.allocate(ADVANCE_BYTES).put((byte) VERSION).put((byte) 2).putLong(a.revision())
					.put((byte) space(a.dim()).id)
					.putLong(a.head().getMostSignificantBits()).putLong(a.head().getLeastSignificantBits())
					.putInt(a.index()).put((byte) (a.running() ? 1 : 0)).array();
		};
	}

	/** Il contenuto di un completo prima della compressione. */
	static byte[] body(Queues all) {
		List<byte[]> labels = new ArrayList<>();
		int size = 1 + 4 + 1;
		for (Queue q : all.queues()) {
			size += 1 + 2;
			for (Task t : q.tasks()) {
				byte[] label = PlayerPosition.utf8(t.label(), MAX_LABEL_BYTES);
				labels.add(label);
				size += 16 + 1 + 1 + 1 + 2 + label.length + 4 + 4 + 8 * t.goals().size();
			}
		}
		ByteBuffer b = ByteBuffer.allocate(size);
		b.put((byte) (all.running() ? 1 : 0)).putInt(all.omitted()).put((byte) all.queues().size());
		int n = 0;
		for (Queue q : all.queues()) {
			b.put((byte) space(q.dim()).id).putShort((short) q.tasks().size());
			for (Task t : q.tasks()) {
				byte[] label = labels.get(n++);
				b.putLong(t.id().getMostSignificantBits()).putLong(t.id().getLeastSignificantBits());
				b.put((byte) t.kind().id).put((byte) t.mode().id).put((byte) t.color());
				b.putShort((short) label.length).put(label);
				b.putInt(t.index()).putInt(t.goals().size());
				for (BlockXZ g : t.goals()) {
					b.putInt(clamp(g.x())).putInt(clamp(g.z()));
				}
			}
		}
		return b.array();
	}

	/** Un goal accodato da un'altra mod può stare ovunque: chi riceve scarterebbe tutto. */
	private static int clamp(int v) {
		return Math.clamp(v, -MAX_COORD, MAX_COORD);
	}

	private static GoalMessage.Space space(DimKey dim) {
		GoalMessage.Space s = GoalMessage.Space.of(dim);
		if (s == null) {
			throw new IllegalArgumentException("dimensione senza coda: " + dim.id());
		}
		return s;
	}

	/** Il messaggio, {@code null} se non è valido o è di un'altra versione. */
	static @Nullable QueueShare decode(byte[] payload) {
		try {
			ByteBuffer b = ByteBuffer.wrap(payload);
			if ((b.get() & 0xFF) != VERSION) {
				return null;
			}
			int type = b.get();
			long revision = b.getLong();
			return switch (type) {
				case 1 -> new Full(revision, readBody(inflate(payload, b.position())));
				case 2 -> new Advance(revision, dim(b), new UUID(b.getLong(), b.getLong()), index(b.getInt(), MAX_GOALS),
						b.get() != 0);
				default -> null;
			};
		} catch (BufferUnderflowException | IllegalArgumentException | DataFormatException e) {
			return null;
		}
	}

	/** Il contrario di {@link #body}; lancia se un valore è fuori dai limiti o i dati finiscono prima. */
	static Queues readBody(ByteBuffer b) {
		boolean running = b.get() != 0;
		int omitted = b.getInt();
		int queues = b.get() & 0xFF;
		if (omitted < 0) {
			throw new IllegalArgumentException("azioni omesse: " + omitted);
		}
		Set<DimKey> dims = new HashSet<>();
		int tasksLeft = MAX_TASKS;
		int goalsLeft = MAX_GOALS;
		List<Queue> out = new ArrayList<>();
		for (int q = 0; q < queues; q++) {
			DimKey dim = dim(b);
			if (!dims.add(dim)) {
				throw new IllegalArgumentException("dimensione ripetuta: " + dim.id());
			}
			int count = b.getShort() & 0xFFFF;
			if (count > tasksLeft) {
				throw new IllegalArgumentException("troppe azioni: " + count);
			}
			tasksLeft -= count;
			Set<UUID> ids = new HashSet<>();
			List<Task> tasks = new ArrayList<>(count);
			for (int i = 0; i < count; i++) {
				UUID id = new UUID(b.getLong(), b.getLong());
				if (!ids.add(id)) {
					throw new IllegalArgumentException("azione ripetuta: " + id);
				}
				PlayerActivity.Kind kind = PlayerActivity.kind(b.get() & 0xFF);
				PlayerActivity.Mode mode = PlayerActivity.mode(b.get() & 0xFF);
				int color = b.get() & 0xFF;
				String label = PlayerPosition.str(b, MAX_LABEL_BYTES);
				if (label == null) {
					throw new IllegalArgumentException("etichetta troppo lunga");
				}
				int current = b.getInt();
				int n = b.getInt();
				if (n < 0 || n > goalsLeft || (long) n * 8 > b.remaining()) {
					throw new IllegalArgumentException("numero di goal non valido: " + n);
				}
				goalsLeft -= n;
				index(current, n);
				List<BlockXZ> goals = new ArrayList<>(n);
				for (int g = 0; g < n; g++) {
					goals.add(new BlockXZ(coord(b.getInt()), coord(b.getInt())));
				}
				tasks.add(new Task(id, kind, mode, color, label, current, goals));
			}
			out.add(new Queue(dim, tasks));
		}
		return new Queues(running, omitted, out);
	}

	private static DimKey dim(ByteBuffer b) {
		GoalMessage.Space s = GoalMessage.Space.byId(b.get() & 0xFF);
		if (s == null || s == GoalMessage.Space.OVERLAY) {
			throw new IllegalArgumentException("dimensione sconosciuta");
		}
		return s.dim();
	}

	private static int index(int index, int size) {
		if (index < 0 || index >= size) {
			throw new IllegalArgumentException("goal corrente non valido: " + index);
		}
		return index;
	}

	private static int coord(int v) {
		if (v < -MAX_COORD || v > MAX_COORD) {
			throw new IllegalArgumentException("goal fuori dal mondo: " + v);
		}
		return v;
	}

	private static byte[] deflate(byte[] body) {
		Deflater d = new Deflater(Deflater.BEST_SPEED);
		try {
			d.setInput(body);
			d.finish();
			byte[] out = new byte[Math.max(256, body.length / 2)];
			int n = 0;
			while (!d.finished()) {
				if (n == out.length) {
					out = Arrays.copyOf(out, n * 2);
				}
				n += d.deflate(out, n, out.length - n);
			}
			return Arrays.copyOf(out, n);
		} finally {
			d.end();
		}
	}

	/** Al più {@link #MAX_INFLATED} byte: il buffer cresce solo con i dati che ci sono davvero. */
	private static ByteBuffer inflate(byte[] data, int from) throws DataFormatException {
		Inflater inf = new Inflater();
		try {
			inf.setInput(data, from, data.length - from);
			byte[] out = new byte[Math.clamp(4L * data.length, 256, MAX_INFLATED)];
			int n = 0;
			while (!inf.finished()) {
				if (n == out.length) {
					if (n == MAX_INFLATED) {
						throw new IllegalArgumentException("contenuto decompresso troppo grande");
					}
					out = Arrays.copyOf(out, Math.min(MAX_INFLATED, n * 2));
				}
				int r = inf.inflate(out, n, out.length - n);
				if (r == 0 && !inf.finished() && (inf.needsInput() || inf.needsDictionary())) {
					throw new IllegalArgumentException("contenuto compresso troncato");
				}
				n += r;
			}
			return ByteBuffer.wrap(out, 0, n);
		} finally {
			inf.end();
		}
	}
}
