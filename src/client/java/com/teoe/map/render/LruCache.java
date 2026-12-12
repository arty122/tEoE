package com.teoe.map.render;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.ToLongFunction;

/**
 * LRU con un budget sul peso totale (byte, numero di texture, …). Non thread-safe.
 * <p>
 * Il peso di un valore si calcola quando lo si inserisce con {@link #put}: se un valore cambia peso va reinserito.
 * Dopo ogni {@link #put} le voci meno usate di recente vengono espulse finché il peso totale rientra nel budget;
 * l'espulsione chiama {@code onEvict}. {@link #remove} e {@link #clear} non lo chiamano.
 */
final class LruCache<K, V> {
	private final LinkedHashMap<K, Node<V>> map = new LinkedHashMap<>(); // ordine di inserimento = ordine LRU
	private final ToLongFunction<? super V> weigher;
	private final BiConsumer<? super K, ? super V> onEvict;
	private long budget;
	private long weight;
	private long evictions;

	LruCache(long budget, ToLongFunction<? super V> weigher, BiConsumer<? super K, ? super V> onEvict) {
		if (budget < 0) {
			throw new IllegalArgumentException("budget < 0");
		}
		this.budget = budget;
		this.weigher = weigher;
		this.onEvict = onEvict;
	}

	/** Valore e aggiornamento dell'ordine LRU. */
	V get(K key) {
		Node<V> node = map.remove(key);
		if (node == null) {
			return null;
		}
		map.put(key, node);
		return node.value;
	}

	/** Le chiavi, dalla meno usata di recente (copia: si può modificare la cache mentre la si scorre). */
	List<K> keys() {
		return new ArrayList<>(map.keySet());
	}

	/** Valore senza toccare l'ordine LRU. */
	V peek(K key) {
		Node<V> node = map.get(key);
		return node == null ? null : node.value;
	}

	/** Inserisce o sostituisce (come il più recente), poi rientra nel budget. Restituisce il valore precedente. */
	V put(K key, V value) {
		long w = weigher.applyAsLong(value);
		if (w < 0) {
			throw new IllegalArgumentException("peso < 0");
		}
		Node<V> old = map.remove(key);
		if (old != null) {
			weight -= old.weight;
		}
		map.put(key, new Node<>(value, w));
		weight += w;
		trim();
		return old == null ? null : old.value;
	}

	V remove(K key) {
		Node<V> old = map.remove(key);
		if (old == null) {
			return null;
		}
		weight -= old.weight;
		return old.value;
	}

	/** Svuota la cache e restituisce i valori, dal meno al più recente. Non chiama {@code onEvict}. */
	List<V> clear() {
		List<V> values = new ArrayList<>(map.size());
		for (Node<V> node : map.values()) {
			values.add(node.value);
		}
		map.clear();
		weight = 0;
		return values;
	}

	int size() {
		return map.size();
	}

	long weight() {
		return weight;
	}

	long budget() {
		return budget;
	}

	/** Cambia il budget; se scende, espelle subito le voci meno usate (con {@code onEvict}). */
	void setBudget(long budget) {
		if (budget < 0) {
			throw new IllegalArgumentException("budget < 0");
		}
		this.budget = budget;
		trim();
	}

	/** Numero totale di voci espulse per il budget. */
	long evictions() {
		return evictions;
	}

	private void trim() {
		Iterator<Map.Entry<K, Node<V>>> it = map.entrySet().iterator();
		while (weight > budget && it.hasNext()) {
			Map.Entry<K, Node<V>> eldest = it.next();
			it.remove();
			weight -= eldest.getValue().weight;
			evictions++;
			onEvict.accept(eldest.getKey(), eldest.getValue().value);
		}
	}

	private record Node<V>(V value, long weight) {
	}
}
