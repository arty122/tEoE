package com.teoe.map.blocks;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.session.MapSession;
import com.teoe.map.session.SessionManager;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapController;
import com.teoe.map.view.MapInputController;
import com.teoe.map.view.MapView;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Le aree mappate della sessione corrente (WP-126), l'unica {@link BlockAreas} del client: {@link #get()}. Tiene lo
 * {@link MappedAreaStore} del mondo, aperto al JOIN e lasciato alla fine della sessione, e i gestori della modalità
 * mappa: un'area finita va nello store, il tasto destro su un'area apre {@link MappedAreaMenu}.
 * <p>
 * Lo store si apre di nuovo a <b>ogni</b> sessione, anche nello stesso mondo, così i listener ricevono
 * {@link BlockAreas.Listener#added} per ogni area a ogni JOIN. Il DISCONNECT può perdersi (WP-120): se la sessione non
 * c'è più lo store si lascia al tick dopo.
 * <p>
 * Solo main/render thread, tranne {@link #contains} (qualsiasi thread).
 */
public final class MappedAreas implements BlockAreas {
	private static final MappedAreas INSTANCE = new MappedAreas();

	private final List<Listener> listeners = new CopyOnWriteArrayList<>();
	private volatile @Nullable MappedAreaStore store;
	/** La sessione per cui è aperto {@link #store}. */
	private @Nullable MapSession session;

	/** Per i test; in gioco c'è solo {@link #get()}. */
	MappedAreas() {
	}

	/** L'istanza del client. */
	public static MappedAreas get() {
		return INSTANCE;
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@code SessionManager.init()} e {@code MapActions.init()}. */
	public static void init() {
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(INSTANCE::current));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(INSTANCE::current));
		ClientTickEvents.END_CLIENT_TICK.register(client -> INSTANCE.current());
		MapInputController input = MapController.get().input();
		input.setMappedAreaHandler(INSTANCE::onDrawn);
		input.setMappedAreaRightClickHandler(INSTANCE::onRightClick);
	}

	/**
	 * Lo store della sessione corrente, aperto (e caricato in modo asincrono) al primo uso; {@code null} senza sessione.
	 */
	public @Nullable MappedAreaStore current() {
		MapSession now = MapSession.current().orElse(null);
		if (now != session) {
			session = now;
			attach(null);
			if (now != null) {
				MappedAreaStore opened = MappedAreaStore.open(now.worldId(), now.storage().root(), SessionManager.io(),
						Minecraft.getInstance());
				attach(opened);
				opened.loaded().thenRun(() -> TeoeMapClient.LOGGER.info("Aree mappate di {}: {}", opened.worldId().id(),
						opened.all().size()));
			}
		}
		return store;
	}

	/** Passa allo store {@code opened}, o a nessuno, senza chiamare {@link BlockAreas.Listener#removed}. */
	void attach(@Nullable MappedAreaStore opened) {
		store = opened;
		if (opened == null) {
			return;
		}
		opened.addListener(new MappedAreaStore.Listener() {
			@Override
			public void added(MappedArea a) {
				forward(true, a);
			}

			@Override
			public void removed(MappedArea a) {
				forward(false, a);
			}

			private void forward(boolean added, MappedArea a) {
				if (store != opened) {
					return; // caricamento finito dopo l'uscita dal mondo
				}
				for (Listener l : listeners) {
					try {
						if (added) {
							l.added(a.dim(), a.shape());
						} else {
							l.removed(a.dim(), a.shape());
						}
					} catch (RuntimeException e) {
						TeoeMapClient.LOGGER.error("Errore in un listener delle aree mappate", e);
					}
				}
			}
		});
	}

	@Override
	public boolean contains(DimKey dim, int cx, int cz) {
		MappedAreaStore s = store;
		return s != null && s.contains(dim, cx, cz);
	}

	/** {@inheritDoc} Va aggiunto da {@code onInitializeClient}: le aree già lette non si ripetono. */
	@Override
	public void addListener(Listener listener) {
		listeners.add(Objects.requireNonNull(listener));
	}

	/**
	 * L'area che il tasto destro aprirebbe nel punto {@code (x, y)} della mappa aperta: la più recente sotto il punto;
	 * {@code null} se nessuna. Per il menu e per l'evidenziazione di {@code MapHud}.
	 */
	public @Nullable MappedArea at(MapView view, Camera cam, double x, double y) {
		MappedAreaStore s = current();
		return s == null ? null : MappedAreaLayer.hitTest(s.all(), view.spaceDim(), cam, x, y);
	}

	private void onDrawn(DimKey dim, ChunkShape shape) {
		MappedAreaStore s = current();
		if (s != null) {
			s.add(new MappedArea(UUID.randomUUID(), dim, shape, System.currentTimeMillis()));
		}
	}

	private void onRightClick(double x, double y) {
		MapController controller = MapController.get();
		MapView view = controller.currentView();
		MappedArea a = view == null ? null : at(view, controller.camera(), x, y);
		if (a != null) {
			MappedAreaMenu.open(a, x, y);
		}
	}
}
