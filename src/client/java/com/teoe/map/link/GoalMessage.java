package com.teoe.map.link;

import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;

/**
 * Un goal mandato dalla console web a un'istanza e la sua risposta (WP-139, guida §7.1): il contenuto di un
 * {@link LinkProtocol.Direct}, big-endian. Versione {@code u8}, tipo {@code u8} (1 richiesta, 2 risposta), id della
 * richiesta {@code i64}, poi:
 * <ul>
 *   <li>richiesta: vista {@code u8}, X e Z {@code i32}, indicatori {@code u8} (1 = avvia la navigazione);</li>
 *   <li>risposta: esito {@code u8}, coda {@code u8} (0 = nessuna), posizione {@code i32}, quando parte {@code u8} (0 = non
 *   si sa), indicatori {@code u8} (1 = <i>Segui la trail</i> interrotto).</li>
 * </ul>
 * Gli id sono fissati qui, mai {@code ordinal()}. I byte in più in fondo si ignorano. Java puro.
 */
public sealed interface GoalMessage {
	int VERSION = 1;
	/** Coordinata massima: il bordo del mondo di Minecraft. */
	int MAX_COORD = 30_000_000;

	/** L'id della richiesta, casuale: lo sceglie chi chiede e torna nella risposta. */
	long id();

	record Request(long id, Goal goal) implements GoalMessage {
	}

	record Reply(long id, Outcome outcome) implements GoalMessage {
	}

	/**
	 * Un punto scelto nella pagina.
	 *
	 * @param x     in blocchi delle coordinate della vista (nell'overlay dell'Overworld), come {@code z}
	 * @param start riprende la navigazione se è in pausa
	 */
	record Goal(Space space, int x, int z, boolean start) {
		public Goal {
			if (Math.abs((long) x) > MAX_COORD || Math.abs((long) z) > MAX_COORD) {
				throw new IllegalArgumentException("goal fuori dal mondo: " + x + " " + z);
			}
		}
	}

	/** La vista in cui il punto è stato scelto. */
	enum Space {
		OVERWORLD(1, DimKey.OVERWORLD), NETHER(2, DimKey.NETHER), END(3, DimKey.END), OVERLAY(4, DimKey.OVERWORLD);

		private final int id;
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

		private static @Nullable Space byId(int id) {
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
		/** L'istanza non accetta goal ({@code linkAcceptGoals} spento). */
		DISABLED(2),
		/** Nessuna sessione, mondo o code non ancora caricati. */
		NOT_READY(3),
		/** Dall'overlay, con il giocatore fuori da Overworld e Nether. */
		WRONG_DIM(4),
		/** Troppe richieste in poco tempo. */
		TOO_MANY(5),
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
		ByteBuffer b = ByteBuffer.allocate(20);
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
						.put((byte) (o.followerStopped() ? 1 : 0));
			}
		}
		byte[] out = new byte[b.position()];
		b.flip().get(out);
		return out;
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
					boolean follower = (b.get() & 1) != 0;
					yield new Reply(id, new Outcome(result, queue == null ? null : queue.dim(), Math.max(0, position), when,
							follower));
				}
				default -> null;
			};
		} catch (BufferUnderflowException | IllegalArgumentException e) {
			return null;
		}
	}
}
