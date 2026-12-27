package com.teoe.map.link;

import org.jetbrains.annotations.Nullable;

/**
 * Quando mandare la posizione del giocatore alla stanza (WP-118, guida §7.1). Java puro, orologio passato da chi
 * chiama (millisecondi monotoni); si interroga a ogni tick del client.
 * <ul>
 *   <li>al più una volta ogni {@value #MIN_INTERVAL_MILLIS} ms (4 al secondo);</li>
 *   <li>solo se rispetto all'ultima mandata la posizione si è spostata di almeno {@value #MIN_MOVE_BLOCKS} blocchi, lo
 *   yaw di almeno {@value #MIN_TURN_DEGREES}°, o sono cambiati dimensione o nome (gli spostamenti piccoli si
 *   sommano: il confronto è con l'ultima mandata);</li>
 *   <li>anche da fermi se cambia l'attività: stato, azione, goal o goal rimanenti (WP-135,
 *   {@link PlayerActivity#changed}), ma non per la sola distanza o il solo tempo;</li>
 *   <li>comunque una volta ogni {@value #HEARTBEAT_MILLIS} ms, così chi sta fermo non scade per gli altri
 *   ({@link OtherPlayers#EXPIRE_MILLIS});</li>
 *   <li>dopo {@link #reset()} (ingresso nella stanza, membri cambiati) subito.</li>
 * </ul>
 * <b>Thread:</b> solo main thread.
 */
public final class PositionSender {
	/** Intervallo minimo tra due invii: al più 4 al secondo. */
	public static final long MIN_INTERVAL_MILLIS = 250;
	/** Da fermi si manda comunque ogni tanto. */
	public static final long HEARTBEAT_MILLIS = 2_000;
	static final double MIN_MOVE_BLOCKS = 0.05;
	static final float MIN_TURN_DEGREES = 1f;

	private @Nullable PlayerPosition last;
	private long lastAt;

	/** La posizione da mandare adesso, o {@code null} se non serve. Se non è {@code null} conta come mandata. */
	public @Nullable PlayerPosition next(PlayerPosition now, long nowMillis) {
		PlayerPosition prev = last;
		if (prev != null) {
			long elapsed = nowMillis - lastAt;
			if (elapsed < MIN_INTERVAL_MILLIS || (elapsed < HEARTBEAT_MILLIS && !changed(prev, now))) {
				return null;
			}
		}
		last = now;
		lastAt = nowMillis;
		return now;
	}

	/** Il prossimo {@link #next} manda subito. */
	public void reset() {
		last = null;
	}

	static boolean changed(PlayerPosition a, PlayerPosition b) {
		if (!a.dim().equals(b.dim()) || !a.playerName().equals(b.playerName())
				|| PlayerActivity.changed(a.activity(), b.activity())) {
			return true;
		}
		double dx = b.x() - a.x();
		double dz = b.z() - a.z();
		return dx * dx + dz * dz >= MIN_MOVE_BLOCKS * MIN_MOVE_BLOCKS
				|| Math.abs(PlayerPosition.wrapDegrees(b.yaw() - a.yaw())) >= MIN_TURN_DEGREES;
	}
}
