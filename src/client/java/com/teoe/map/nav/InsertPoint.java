package com.teoe.map.nav;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * Dove entra un'azione nuova in una {@link NavQueue} (WP-144): in fondo (come sempre), all'inizio, o dopo l'azione con un
 * certo id. Lavora per id e non per posizione, perché la coda può cambiare tra la scelta del punto e l'inserimento; un id
 * che non c'è più vale <i>in fondo</i>. Java puro, immutabile.
 *
 * @param kind  il tipo di punto
 * @param after l'azione che precede il punto; non {@code null} solo con {@link Kind#AFTER}
 */
public record InsertPoint(Kind kind, @Nullable UUID after) {
	public enum Kind {
		START, AFTER, END
	}

	/** In fondo: {@link NavQueue#enqueue}. */
	public static final InsertPoint END = new InsertPoint(Kind.END, null);
	/** Prima di tutte le azioni. */
	public static final InsertPoint START = new InsertPoint(Kind.START, null);

	public InsertPoint {
		Objects.requireNonNull(kind, "kind");
		if ((kind == Kind.AFTER) != (after != null)) {
			throw new IllegalArgumentException("InsertPoint " + kind + " con id " + after);
		}
	}

	/** Dopo l'azione {@code taskId}. */
	public static InsertPoint after(UUID taskId) {
		return new InsertPoint(Kind.AFTER, Objects.requireNonNull(taskId, "taskId"));
	}

	/** {@code true} se è dopo l'azione {@code taskId}. */
	public boolean isAfter(UUID taskId) {
		return taskId.equals(after);
	}

	/**
	 * Mette {@code task} in {@code queue} in questo punto. Main thread.
	 *
	 * @return la posizione dell'azione nella coda, da 1
	 */
	public int add(NavQueue queue, NavTask task) {
		return kind == Kind.END ? queue.enqueue(task) : queue.insert(task, after);
	}
}
