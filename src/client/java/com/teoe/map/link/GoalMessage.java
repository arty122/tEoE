package com.teoe.map.link;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.UUID;

/**
 * Un goal mandato dalla console web a un'istanza (WP-139), un'azione mandata dal Goal Manager (WP-146) e la risposta a
 * entrambi (guida §7.1): il contenuto di un {@link LinkProtocol.Direct}, big-endian. Versione {@code u8}, tipo {@code u8}
 * (1 richiesta della console, 2 risposta, 3 comando del Goal Manager), id della richiesta {@code i64}, poi:
 * <ul>
 *   <li>richiesta: vista {@code u8}, X e Z {@code i32}, indicatori {@code u8} (1 = avvia la navigazione);</li>
 *   <li>risposta: esito {@code u8}, coda {@code u8} (0 = nessuna), posizione {@code i32}, quando parte {@code u8} (0 = non
 *   si sa), indicatori {@code u8} (1 = <i>Segui la trail</i> interrotto, 2 = segue l'id dell'azione), id dell'azione
 *   accodata {@code 2 × i64} (solo ai comandi);</li>
 *   <li>comando: azione {@code u8}, vista {@code u8}, indicatori {@code u8} (1 = avvia la navigazione), dove
 *   {@code u8} (0 in fondo, 1 all'inizio, 2 dopo un'azione, e allora il suo id {@code 2 × i64}), poi i dati
 *   dell'azione ({@link Action}).</li>
 * </ul>
 * Gli id sono fissati qui, mai {@code ordinal()}. I byte in più in fondo si ignorano. La decodifica controlla solo la
 * forma e i bordi del mondo; i limiti di giri, distanze e area sono di chi esegue ({@code nav.RemoteCommands}). Java puro.
 */
public sealed interface GoalMessage {
	int VERSION = 1;
	/** Coordinata massima: il bordo del mondo di Minecraft. */
	int MAX_COORD = 30_000_000;

	/** Coordinata massima di un'area, in chunk. */
	int MAX_CHUNK = MAX_COORD / 16;

	/** L'id della richiesta, casuale: lo sceglie chi chiede e torna nella risposta. */
	long id();

	record Request(long id, Goal goal) implements GoalMessage {
	}

	/** @param task l'azione messa in coda da un {@link Command}; {@code null} con un rifiuto e per la console */
	record Reply(long id, Outcome outcome, @Nullable UUID task) implements GoalMessage {
		public Reply(long id, Outcome outcome) {
			this(id, outcome, null);
		}
	}

	record Command(long id, Order order) implements GoalMessage {
	}

	/**
	 * Un'azione del Goal Manager per un'altra istanza (WP-146): il comando, non il percorso. Coda, conversioni e percorsi
	 * li calcola chi riceve.
	 *
	 * @param view  la vista in cui si è scelto il punto o l'area
	 * @param start riprende la navigazione se è in pausa
	 * @param at    dove entra l'azione nella coda; <i>Segui la trail</i> va sempre in fondo
	 */
	record Order(Space view, boolean start, Place at, Action action) {
		public Order {
			Objects.requireNonNull(view, "view");
			Objects.requireNonNull(at, "at");
			Objects.requireNonNull(action, "action");
		}
	}

	/**
	 * Dove entra un'azione nella coda, come {@code nav.InsertPoint}.
	 *
	 * @param first all'inizio
	 * @param after dopo questa azione; {@code null} con {@code first} o <i>in fondo</i>
	 */
	record Place(boolean first, @Nullable UUID after) {
		public static final Place END = new Place(false, null);
		public static final Place START = new Place(true, null);

		public Place {
			if (first && after != null) {
				throw new IllegalArgumentException("all'inizio e dopo " + after);
			}
		}

		public static Place after(UUID task) {
			return new Place(false, Objects.requireNonNull(task, "task"));
		}
	}

	/**
	 * Che cosa mettere in coda. I punti sono in blocchi delle coordinate della vista, le aree in chunk.
	 * <ul>
	 *   <li>1 <i>Vai qui</i>, 2 <i>Finisci qui</i>, 4 <i>Segui la trail</i>: X e Z {@code i32};</li>
	 *   <li>3 spirale: X e Z {@code i32}, giri e distanza {@code u16};</li>
	 *   <li>5 <i>Carica l'area</i>, 6 <i>Carica in OW le trail del Nether</i>: distanza tra le righe {@code u16}, forma
	 *   {@code u8}: 1 = rettangolo ({@code minX, minZ, maxX, maxZ} {@code i32}, estremi compresi), 2 = poligono (numero di
	 *   vertici {@code u8}, X e Z {@code i32} di ognuno).</li>
	 * </ul>
	 */
	sealed interface Action {
	}

	record GoTo(int x, int z) implements Action {
		public GoTo {
			checkBlock(x, z);
		}
	}

	record Finish(int x, int z) implements Action {
		public Finish {
			checkBlock(x, z);
		}
	}

	/** @param gap la distanza tra i giri, in chunk della coda */
	record Spiral(int x, int z, int turns, int gap) implements Action {
		public Spiral {
			checkBlock(x, z);
			checkU16(turns);
			checkU16(gap);
		}
	}

	record Follow(int x, int z) implements Action {
		public Follow {
			checkBlock(x, z);
		}
	}

	/** @param gap la distanza tra le righe, in chunk */
	record ScanArea(ChunkShape shape, int gap) implements Action {
		public ScanArea {
			checkShape(shape);
			checkU16(gap);
		}
	}

	/** @param gap la distanza tra le righe, in chunk dell'Overworld; le altre opzioni delle trail sono di chi riceve */
	record ScanTrails(ChunkShape shape, int gap) implements Action {
		public ScanTrails {
			checkShape(shape);
			checkU16(gap);
		}
	}

	private static void checkBlock(int x, int z) {
		if (Math.abs((long) x) > MAX_COORD || Math.abs((long) z) > MAX_COORD) {
			throw new IllegalArgumentException("goal fuori dal mondo: " + x + " " + z);
		}
	}

	private static void checkShape(ChunkShape shape) {
		ChunkRect r = shape.bounds();
		if (r.minX() < -MAX_CHUNK || r.minZ() < -MAX_CHUNK || r.maxX() > MAX_CHUNK || r.maxZ() > MAX_CHUNK) {
			throw new IllegalArgumentException("area fuori dal mondo: " + r);
		}
	}

	private static void checkU16(int v) {
		if (v < 0 || v > 0xFFFF) {
			throw new IllegalArgumentException("fuori da 0..65535: " + v);
		}
	}

	/**
	 * Un punto scelto nella pagina.
	 *
	 * @param x     in blocchi delle coordinate della vista (nell'overlay dell'Overworld), come {@code z}
	 * @param start riprende la navigazione se è in pausa
	 */
	record Goal(Space space, int x, int z, boolean start) {
		public Goal {
			checkBlock(x, z);
		}
	}

	/** La vista in cui il punto è stato scelto. */
	enum Space {
		OVERWORLD(1, DimKey.OVERWORLD), NETHER(2, DimKey.NETHER), END(3, DimKey.END), OVERLAY(4, DimKey.OVERWORLD);

		final int id;
		private final DimKey dim;

		Space(int id, DimKey dim) {
			this.id = id;
			this.dim = dim;
		}

		/** La dimensione delle coordinate. */
		public DimKey dim() {
			return dim;
		}

		/** La vista di una sola dimensione, {@code null} per una custom. */
		public static @Nullable Space of(DimKey dim) {
			for (Space s : values()) {
				if (s != OVERLAY && s.dim.equals(dim)) {
					return s;
				}
			}
			return null;
		}

		static @Nullable Space byId(int id) {
			for (Space s : values()) {
				if (s.id == id) {
					return s;
				}
			}
			return null;
		}
	}

	/** Com'è andata. Quelli con id 0 non viaggiano: un esito sconosciuto vale {@link #REFUSED}. */
	enum Result {
		/** Rifiutato, senza dire perché. */
		REFUSED(0),
		/** In coda. */
		ADDED(1),
		/**
		 * L'istanza non accetta goal: non si manda più (WP-146), ma lo può mandare una versione precedente. L'id non si
		 * riusa.
		 */
		DISABLED(2),
		/** Nessuna sessione, mondo o code non ancora caricati. */
		NOT_READY(3),
		/** Dall'overlay, con il giocatore fuori da Overworld e Nether. */
		WRONG_DIM(4),
		/** Troppe richieste in poco tempo. */
		TOO_MANY(5),
		/** Solo ai comandi (WP-146): il percorso si sta calcolando, con lo stesso id arriva un altro esito. */
		PLANNING(6),
		/** C'è già una scansione delle trail in corso. */
		BUSY(7),
		/** L'area ha troppi goal, o è troppo grande per la scansione. */
		TOO_LARGE(8),
		/** Nessuna trail nell'area, o tutte già caricate. */
		NO_TRAIL(9),
		/** <i>Segui la trail</i> è già in coda. */
		ALREADY_FOLLOWING(10),
		/** Solo dalla console: il giocatore non è più collegato. */
		GONE(0),
		/** Solo dalla console: nessuna risposta; il goal può essere in coda lo stesso. */
		TIMEOUT(0);

		private final int id;

		Result(int id) {
			this.id = id;
		}

		private static Result byId(int id) {
			for (Result r : values()) {
				if (r.id == id) {
					return r;
				}
			}
			return REFUSED;
		}
	}

	/** Quando parte un goal accodato. */
	enum When {
		/** Subito: è nella coda del giocatore, con la navigazione attiva. */
		NOW(1),
		/** Quando il giocatore entra nella dimensione della coda. */
		ON_ENTER(2),
		/** La navigazione è in pausa. */
		PAUSED(3);

		private final int id;

		When(int id) {
			this.id = id;
		}

		private static @Nullable When byId(int id) {
			for (When w : values()) {
				if (w.id == id) {
					return w;
				}
			}
			return null;
		}
	}

	/**
	 * @param queue          la coda in cui è finito il goal, {@code null} se non è in coda (o non si dice)
	 * @param position       la posizione nella coda, da 1; 0 senza coda
	 * @param followerStopped il goal ha interrotto <i>Segui la trail</i>
	 */
	record Outcome(Result result, @Nullable DimKey queue, int position, @Nullable When when, boolean followerStopped) {
		/** Un esito senza altro. */
		public static Outcome of(Result result) {
			return new Outcome(result, null, 0, null, false);
		}
	}

	static byte[] encode(GoalMessage m) {
		ByteBuffer b = ByteBuffer.allocate(LinkProtocol.MAX_DIRECT);
		b.put((byte) VERSION);
		switch (m) {
			case Request r -> {
				Goal g = r.goal();
				b.put((byte) 1).putLong(r.id()).put((byte) g.space().id).putInt(g.x()).putInt(g.z())
						.put((byte) (g.start() ? 1 : 0));
			}
			case Reply r -> {
				Outcome o = r.outcome();
				Space queue = o.queue() == null ? null : Space.of(o.queue());
				b.put((byte) 2).putLong(r.id()).put((byte) o.result().id).put((byte) (queue == null ? 0 : queue.id))
						.putInt(o.position()).put((byte) (o.when() == null ? 0 : o.when().id))
						.put((byte) ((o.followerStopped() ? 1 : 0) | (r.task() == null ? 0 : 2)));
				if (r.task() != null) {
					putUuid(b, r.task());
				}
			}
			case Command c -> {
				b.put((byte) 3).putLong(c.id());
				putOrder(b, c.order());
			}
		}
		byte[] out = new byte[b.position()];
		b.flip().get(out);
		return out;
	}

	private static void putOrder(ByteBuffer b, Order o) {
		b.put((byte) switch (o.action()) {
			case GoTo g -> 1;
			case Finish f -> 2;
			case Spiral s -> 3;
			case Follow f -> 4;
			case ScanArea a -> 5;
			case ScanTrails t -> 6;
		});
		b.put((byte) o.view().id).put((byte) (o.start() ? 1 : 0));
		UUID after = o.at().after();
		b.put((byte) (after != null ? 2 : o.at().first() ? 1 : 0));
		if (after != null) {
			putUuid(b, after);
		}
		switch (o.action()) {
			case GoTo g -> b.putInt(g.x()).putInt(g.z());
			case Finish f -> b.putInt(f.x()).putInt(f.z());
			case Spiral s -> b.putInt(s.x()).putInt(s.z()).putShort((short) s.turns()).putShort((short) s.gap());
			case Follow f -> b.putInt(f.x()).putInt(f.z());
			case ScanArea a -> putShape(b.putShort((short) a.gap()), a.shape());
			case ScanTrails t -> putShape(b.putShort((short) t.gap()), t.shape());
		}
	}

	private static void putShape(ByteBuffer b, ChunkShape shape) {
		switch (shape) {
			case ChunkShape.Rect r -> b.put((byte) 1).putInt(r.rect().minX()).putInt(r.rect().minZ())
					.putInt(r.rect().maxX()).putInt(r.rect().maxZ());
			case ChunkShape.Polygon p -> {
				b.put((byte) 2).put((byte) p.size());
				for (int i = 0; i < p.size(); i++) {
					b.putInt(p.x(i)).putInt(p.z(i));
				}
			}
		}
	}

	private static void putUuid(ByteBuffer b, UUID id) {
		b.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
	}

	private static Order order(ByteBuffer b) {
		int action = b.get();
		Space view = Space.byId(b.get());
		if (view == null) {
			throw new IllegalArgumentException("vista sconosciuta");
		}
		boolean start = (b.get() & 1) != 0;
		int where = b.get();
		Place at = switch (where) {
			case 0 -> Place.END;
			case 1 -> Place.START;
			case 2 -> Place.after(new UUID(b.getLong(), b.getLong()));
			default -> throw new IllegalArgumentException("posto sconosciuto: " + where);
		};
		return new Order(view, start, at, switch (action) {
			case 1 -> new GoTo(b.getInt(), b.getInt());
			case 2 -> new Finish(b.getInt(), b.getInt());
			case 3 -> new Spiral(b.getInt(), b.getInt(), u16(b), u16(b));
			case 4 -> new Follow(b.getInt(), b.getInt());
			case 5 -> {
				int gap = u16(b);
				yield new ScanArea(shape(b), gap);
			}
			case 6 -> {
				int gap = u16(b);
				yield new ScanTrails(shape(b), gap);
			}
			default -> throw new IllegalArgumentException("azione sconosciuta: " + action);
		});
	}

	private static ChunkShape shape(ByteBuffer b) {
		int type = b.get();
		if (type == 1) {
			return ChunkShape.rect(new ChunkRect(b.getInt(), b.getInt(), b.getInt(), b.getInt()));
		}
		int n = Byte.toUnsignedInt(b.get());
		if (type != 2 || n > ChunkShape.MAX_VERTICES) { // prima di allocare
			throw new IllegalArgumentException("forma non valida: " + type + ", " + n);
		}
		int[] xs = new int[n];
		int[] zs = new int[n];
		for (int i = 0; i < n; i++) {
			xs[i] = b.getInt();
			zs[i] = b.getInt();
			// prima di calcolare i bordi: con numeri enormi traboccherebbero
			if (Math.abs((long) xs[i]) > MAX_CHUNK + 1 || Math.abs((long) zs[i]) > MAX_CHUNK + 1) {
				throw new IllegalArgumentException("vertice fuori dal mondo: " + xs[i] + " " + zs[i]);
			}
		}
		return ChunkShape.polygon(xs, zs);
	}

	private static int u16(ByteBuffer b) {
		return Short.toUnsignedInt(b.getShort());
	}

	/** {@code null} se il contenuto non è valido o è di un'altra versione. */
	static @Nullable GoalMessage decode(byte[] payload) {
		try {
			ByteBuffer b = ByteBuffer.wrap(payload);
			if (b.get() != VERSION) {
				return null;
			}
			int type = b.get();
			long id = b.getLong();
			return switch (type) {
				case 1 -> {
					Space space = Space.byId(b.get());
					int x = b.getInt();
					int z = b.getInt();
					boolean start = (b.get() & 1) != 0;
					yield space == null ? null : new Request(id, new Goal(space, x, z, start));
				}
				case 2 -> {
					Result result = Result.byId(b.get());
					Space queue = Space.byId(b.get());
					int position = b.getInt();
					When when = When.byId(b.get());
					int flags = b.get();
					UUID task = (flags & 2) != 0 ? new UUID(b.getLong(), b.getLong()) : null;
					yield new Reply(id, new Outcome(result, queue == null ? null : queue.dim(), Math.max(0, position), when,
							(flags & 1) != 0), task);
				}
				case 3 -> new Command(id, order(b));
				default -> null;
			};
		} catch (BufferUnderflowException | IllegalArgumentException e) {
			return null;
		}
	}
}
