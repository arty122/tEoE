package com.teoe.map.draw;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.MapMessages;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.session.MapSession;
import com.teoe.map.session.SessionManager;
import com.teoe.map.view.Camera;
import com.teoe.map.view.DrawMode;
import com.teoe.map.view.MapController;
import com.teoe.map.view.MapInputController;
import com.teoe.map.view.MapView;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Il collante dei disegni (WP-95): lo {@link DrawingStore} della sessione corrente (aperto al JOIN nella cartella dello
 * storage della sessione, lasciato al DISCONNECT, come {@code Checkpoints}; le scritture già accodate sul thread di IO
 * terminano comunque) e i gestori della modalità disegno della mappa: una forma finita va nello store con lo stile
 * delle forme nuove della config, il tasto destro su una forma apre {@link DrawingMenu}.
 * <p>
 * Solo main/render thread.
 */
public final class Drawings {
	private static @Nullable DrawingStore store;

	private Drawings() {
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@code SessionManager.init()} e {@code MapActions.init()}. */
	public static void init() {
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(Drawings::current));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> store = null));
		MapInputController input = MapController.get().input();
		input.setDrawHandler(new MapInputController.DrawHandler() {
			@Override
			public void onDrawn(DrawMode.Shape shape) {
				Drawings.onDrawn(shape);
			}

			@Override
			public void onNoDimension() {
				MapMessages.error(Component.translatable("teoe_map.draw.no_dimension"));
			}
		});
		input.setDrawRightClickHandler(Drawings::onRightClick);
	}

	/**
	 * Lo store del mondo della sessione corrente, aperto (e caricato in modo asincrono) al primo uso dopo il JOIN;
	 * {@code null} senza sessione.
	 */
	public static @Nullable DrawingStore current() {
		MapSession session = MapSession.current().orElse(null);
		if (session == null) {
			return null;
		}
		DrawingStore s = store;
		if (s == null || !s.worldId().equals(session.worldId())) {
			DrawingStore opened = DrawingStore.open(session.worldId(), session.storage().root(), SessionManager.io(),
					Minecraft.getInstance());
			opened.loaded().thenRun(() -> TeoeMapClient.LOGGER.info("Disegni di {}: {}", opened.worldId().id(),
					opened.all().size()));
			store = opened;
			s = opened;
		}
		return s;
	}

	/** La forma nuova di {@code shape} con lo stile della config: colore della linea o del riempimento, spessore. */
	static Drawing create(DrawMode.Shape shape, TeoeMapConfig config, UUID id, long now) {
		int argb = shape.kind().isLine() ? config.drawingLineArgb() : config.drawingFillArgb();
		return new Drawing(id, shape.kind(), shape.dim(), shape.cell(), shape.x1(), shape.z1(), shape.x2(), shape.z2(),
				argb, config.drawingLineWidth, now);
	}

	private static void onDrawn(DrawMode.Shape shape) {
		DrawingStore s = current();
		if (s != null) {
			s.add(create(shape, TeoeMapConfig.get(), UUID.randomUUID(), System.currentTimeMillis()));
		}
	}

	/** Il tasto destro in modalità disegno: il menu della forma sotto il cursore (la più recente); fuori, nulla. */
	private static void onRightClick(double x, double y) {
		MapController controller = MapController.get();
		MapView view = controller.currentView();
		Drawing d = view == null ? null : at(view, controller.camera(), x, y);
		if (d != null) {
			DrawingMenu.open(d, x, y);
		}
	}

	/**
	 * La forma che il tasto destro aprirebbe nel punto {@code (x, y)} della mappa aperta ({@link DrawingGeometry#hitTest}
	 * sulla camera della mappa: la più recente sotto il punto); {@code null} se nessuna o senza sessione. Per il menu
	 * della forma e per l'evidenziazione di {@code MapHud} (WP-97). Render/main thread.
	 */
	public static @Nullable Drawing at(MapView view, Camera cam, double x, double y) {
		DrawingStore s = current();
		return s == null ? null : DrawingGeometry.hitTest(s.all(), view, cam, cam.width(), cam.height(), x, y);
	}
}
