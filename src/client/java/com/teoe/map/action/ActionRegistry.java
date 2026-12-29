package com.teoe.map.action;

import com.teoe.map.TeoeMapClient;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Le azioni del menu contestuale, per i punti e per le aree. Nel menu compaiono quelle con
 * {@link MapAction#isAvailable} vero, ordinate per {@link MapAction#order()} e poi per {@link MapAction#id()}.
 * <p>
 * Thread-safe; si registra all'avvio ({@link DefaultActions}, {@code nav.NavActions}) e si legge dal render thread.
 * Interno dal WP-49 (fino al WP-48 era nell'API pubblica).
 */
public final class ActionRegistry {
	/** L'ordine del menu: {@code order()} crescente, poi {@code id()}. */
	private static final Comparator<Entry<?>> ORDER = Comparator.<Entry<?>>comparingInt(Entry::order)
			.thenComparing(Entry::id);

	private final List<Entry<PointContext>> point = new ArrayList<>();
	private final List<Entry<AreaContext>> area = new ArrayList<>();
	private final Set<String> failingAvailability = new HashSet<>();

	/**
	 * Un'azione registrata, con {@code id}, {@code order}, {@code supportsShape} (WP-84) e {@code navigation} (WP-148)
	 * letti una volta.
	 */
	private record Entry<C extends ActionContext>(String id, int order, boolean supportsShape, boolean navigation,
			MapAction<C> action) {
	}

	/** @throws IllegalArgumentException se l'id è vuoto o c'è già un'azione di punto con lo stesso id */
	public void registerPoint(MapAction<PointContext> action) {
		register(point, action);
	}

	/** @throws IllegalArgumentException se l'id è vuoto o c'è già un'azione d'area con lo stesso id */
	public void registerArea(MapAction<AreaContext> action) {
		register(area, action);
	}

	/** Tutte le azioni di punto, nell'ordine del menu. */
	public synchronized List<MapAction<PointContext>> pointActions() {
		return actions(point);
	}

	/** Tutte le azioni d'area, nell'ordine del menu. */
	public synchronized List<MapAction<AreaContext>> areaActions() {
		return actions(area);
	}

	/** Le azioni di punto da mostrare per {@code ctx}, nell'ordine del menu. */
	public List<MapAction<PointContext>> available(PointContext ctx) {
		return available(ctx, false);
	}

	/** @param navigationOnly solo quelle con {@link MapAction#navigation} (WP-148); le altre non si interrogano */
	public List<MapAction<PointContext>> available(PointContext ctx, boolean navigationOnly) {
		return available(snapshot(point, navigationOnly), ctx);
	}

	/**
	 * Le azioni d'area da mostrare per {@code ctx}, nell'ordine del menu; con un poligono (WP-84) solo quelle con
	 * {@link MapAction#supportsShape}.
	 */
	public List<MapAction<AreaContext>> available(AreaContext ctx) {
		return available(ctx, false);
	}

	/** @param navigationOnly solo quelle con {@link MapAction#navigation} (WP-148); le altre non si interrogano */
	public List<MapAction<AreaContext>> available(AreaContext ctx, boolean navigationOnly) {
		Objects.requireNonNull(ctx, "ctx");
		List<Entry<AreaContext>> entries = snapshot(area, navigationOnly);
		if (!ctx.shape().isRect()) {
			entries = entries.stream().filter(Entry::supportsShape).toList();
		}
		return available(entries, ctx);
	}

	private synchronized <C extends ActionContext> void register(List<Entry<C>> list, MapAction<C> action) {
		Objects.requireNonNull(action, "action");
		String id = action.id();
		if (id == null || id.isBlank()) {
			throw new IllegalArgumentException("Azione senza id: " + action.getClass().getName());
		}
		for (Entry<C> e : list) {
			if (e.id().equals(id)) {
				throw new IllegalArgumentException("Azione già registrata: " + id);
			}
		}
		list.add(new Entry<>(id, action.order(), action.supportsShape(), action.navigation(), action));
		list.sort(ORDER);
	}

	private synchronized <C extends ActionContext> List<Entry<C>> snapshot(List<Entry<C>> list,
			boolean navigationOnly) {
		return navigationOnly ? list.stream().filter(Entry::navigation).toList() : List.copyOf(list);
	}

	private static <C extends ActionContext> List<MapAction<C>> actions(List<Entry<C>> list) {
		List<MapAction<C>> out = new ArrayList<>(list.size());
		for (Entry<C> e : list) {
			out.add(e.action());
		}
		return List.copyOf(out);
	}

	private <C extends ActionContext> List<MapAction<C>> available(List<Entry<C>> entries, C ctx) {
		Objects.requireNonNull(ctx, "ctx");
		List<MapAction<C>> out = new ArrayList<>(entries.size());
		for (Entry<C> e : entries) {
			boolean ok;
			try {
				ok = e.action().isAvailable(ctx);
			} catch (RuntimeException ex) {
				ok = false;
				boolean first;
				synchronized (this) {
					first = failingAvailability.add(e.id());
				}
				if (first) {
					TeoeMapClient.LOGGER.error("isAvailable dell'azione {} ha lanciato un'eccezione (le successive non "
							+ "vengono loggate)", e.id(), ex);
				}
			}
			if (ok) {
				out.add(e.action());
			}
		}
		return List.copyOf(out);
	}
}
