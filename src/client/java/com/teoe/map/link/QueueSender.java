package com.teoe.map.link;

import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Supplier;

/**
 * Quando e che cosa mandare delle code di navigazione alla stanza (WP-145, guida §7.1). Java puro, orologio passato da chi
 * chiama (millisecondi monotoni); si interroga a ogni tick del client.
 * <ul>
 *   <li>{@link #changed()} segna solo che c'è qualcosa da mandare; che cosa si decide in {@link #next}, <b>confrontando le
 *   code mandate con quelle di adesso</b>: un {@link QueueShare.Advance} se in una sola coda è cambiato il goal corrente
 *   della testa o mancano azioni in testa, o se è cambiato solo se la navigazione è attiva; altrimenti un
 *   {@link QueueShare.Full};</li>
 *   <li>una coda che si svuota chiede un completo: un avanzamento ha sempre un'azione in testa;</li>
 *   <li>al più un messaggio ogni {@value #MIN_INTERVAL_MILLIS} ms e un completo ogni {@value #FULL_INTERVAL_MILLIS} ms,
 *   sempre con lo stato di quel momento: quelli intermedi non partono;</li>
 *   <li>dopo {@link #reset()} (stanza nuova, membri cambiati) un completo.</li>
 * </ul>
 * <b>Thread:</b> solo main thread. Le liste dei goal sono immutabili e si confrontano per identità: il costo non dipende da
 * quanti goal ci sono. Una lista rifatta uguale fa partire un completo in più, mai uno in meno.
 */
public final class QueueSender {
	/** Intervallo minimo tra due invii: al più 4 al secondo. */
	public static final long MIN_INTERVAL_MILLIS = 250;
	/** Intervallo minimo tra due completi. */
	public static final long FULL_INTERVAL_MILLIS = 2_000;

	/** Le code che hanno gli altri; {@code null} se serve un completo. */
	private QueueShare.@Nullable Queues sent;
	/** Le code di adesso, lette dopo l'ultima modifica; {@code null} se vanno rilette. */
	private QueueShare.@Nullable Queues latest;
	private boolean pending = true;
	private long revision;
	private long nextAt = Long.MIN_VALUE;
	private long nextFullAt = Long.MIN_VALUE;

	/** Le code sono cambiate. */
	public void changed() {
		pending = true;
		latest = null;
	}

	/** Gli altri possono non avere niente: il prossimo invio è un completo. */
	public void reset() {
		sent = null;
		changed();
	}

	/**
	 * Il messaggio da mandare adesso, {@code null} se non serve o è presto. Se non è {@code null} conta come mandato.
	 *
	 * @param now le code di adesso; si chiama solo se sono cambiate
	 */
	public @Nullable QueueShare next(Supplier<QueueShare.Queues> now, long nowMillis) {
		if (!pending || nowMillis < nextAt) {
			return null;
		}
		QueueShare.Queues q = latest;
		if (q == null) {
			q = now.get();
			latest = q;
		}
		QueueShare share = share(sent, q, revision);
		if (share == null) {
			pending = false; // cambiate e tornate com'erano
			return null;
		}
		if (share instanceof QueueShare.Full) {
			if (nowMillis < nextFullAt) {
				return null;
			}
			nextFullAt = nowMillis + FULL_INTERVAL_MILLIS;
			revision = share.revision();
		}
		nextAt = nowMillis + MIN_INTERVAL_MILLIS;
		sent = q;
		pending = false;
		return share;
	}

	/** Come si va da {@code sent} a {@code now}; {@code null} se sono uguali. */
	private static @Nullable QueueShare share(QueueShare.@Nullable Queues sent, QueueShare.Queues now, long revision) {
		QueueShare full = new QueueShare.Full(revision + 1, now);
		if (sent == null || sent.omitted() != now.omitted() || sent.queues().size() != now.queues().size()) {
			return full;
		}
		QueueShare.Queue moved = null;
		QueueShare.Queue any = null;
		for (int i = 0; i < now.queues().size(); i++) {
			QueueShare.Queue a = sent.queues().get(i);
			QueueShare.Queue b = now.queues().get(i);
			if (!a.dim().equals(b.dim()) || !advanced(a.tasks(), b.tasks())) {
				return full;
			}
			if (b.tasks().isEmpty()) {
				continue;
			}
			if (any == null) {
				any = b;
			}
			if (a.tasks().size() != b.tasks().size() || a.tasks().getFirst().index() != b.tasks().getFirst().index()) {
				if (moved != null) {
					return full;
				}
				moved = b;
			}
		}
		if (moved == null) {
			if (sent.running() == now.running()) {
				return null;
			}
			moved = any;
		}
		return moved == null ? full : advance(revision, moved.dim(), moved.tasks().getFirst(), now.running());
	}

	private static QueueShare advance(long revision, DimKey dim, QueueShare.Task head, boolean running) {
		return new QueueShare.Advance(revision, dim, head.id(), head.index(), running);
	}

	/** {@code now} è {@code before} senza zero o più azioni in testa e con un goal corrente qualunque nella nuova testa. */
	private static boolean advanced(List<QueueShare.Task> before, List<QueueShare.Task> now) {
		int gone = before.size() - now.size();
		if (gone < 0 || now.isEmpty() && gone > 0) {
			return false;
		}
		for (int i = 0; i < now.size(); i++) {
			QueueShare.Task a = before.get(gone + i);
			QueueShare.Task b = now.get(i);
			if (!a.id().equals(b.id()) || a.goals() != b.goals() || a.kind() != b.kind() || a.mode() != b.mode()
					|| a.color() != b.color() || !a.label().equals(b.label()) || i > 0 && a.index() != b.index()) {
				return false;
			}
		}
		return true;
	}
}
