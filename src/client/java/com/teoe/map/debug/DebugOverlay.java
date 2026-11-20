package com.teoe.map.debug;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.compat.Hud;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.TileKey;
import com.teoe.map.render.CacheStats;
import com.teoe.map.render.ChunkLayer;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.TileTextureCache;
import com.teoe.map.session.MapSession;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapController;
import com.teoe.map.view.MapView;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Overlay di debug della mappa (WP12, {@code /teoemap debug}): in alto a sinistra, sopra la mappa aperta, livello LOD,
 * tile visibili (con dati / nel rettangolo) per layer, caricamenti in volo, upload per frame e millisecondi spesi
 * dall'elemento HUD della mappa nel frame (ultimo, media e massimo degli ultimi {@value #WINDOW} frame), più la cache e
 * l'eventuale fill in corso. A mappa chiusa mostra solo la cache (che usa anche la minimappa).
 * <p>
 * Elemento HUD agganciato prima della chat <b>dopo</b> la mappa (va inizializzato dopo {@link MapController#init}):
 * si disegna sopra di lei. Solo render thread; nessun IO ({@code hasTile} legge l'indice in RAM).
 */
public final class DebugOverlay {
	private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath(TeoeMapClient.MOD_ID, "debug_overlay");
	private static final int WINDOW = 120;
	private static final int BACKGROUND = 0xA0000000;
	private static final int TEXT = 0xFFFFFFFF;

	private static boolean enabled = Boolean.getBoolean("teoe_map.debugOverlay");
	private static final long[] frameNanos = new long[WINDOW];
	private static int frameCount;
	private static int frameNext;

	private DebugOverlay() {
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@link MapController#init}. */
	public static void init() {
		Hud.attachElementBefore(Hud.CHAT, HUD_ID, DebugOverlay::render);
	}

	/** @return true se ora è attivo */
	static boolean toggle() {
		enabled = !enabled;
		frameCount = 0;
		frameNext = 0;
		return enabled;
	}

	private static void render(GuiCanvas g, DeltaTracker delta) {
		if (!enabled) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		MapController map = MapController.get();
		TileTextureCache cache = map.cache();
		CacheStats cs = cache.stats();
		List<String> lines = new ArrayList<>();
		MapSession session = MapSession.current().orElse(null);
		MapView view = map.currentView();
		if (map.isOpen() && session != null && view != null) {
			MapController.FrameTimes t = map.lastFrameTimes();
			record(t.frameNanos());
			Camera cam = map.camera();
			lines.add(String.format(Locale.ROOT, "tEoE debug | %s | L%d | %.5f px/chunk", view.id(), t.level(),
					cam.pixelsPerChunk()));
			lines.add(String.format(Locale.ROOT, "mappa %.2f ms (layer %.2f) | media %.2f, max %.2f su %d frame",
					t.frameNanos() / 1e6, t.layersNanos() / 1e6, average() / 1e6, max() / 1e6, frameCount));
			if (t.level() >= 0) {
				for (MapLayer layer : view.layers()) {
					if (layer instanceof ChunkLayer cl && layer.isEnabled()) {
						lines.add(visibleTiles(session, cl, cam, t.level()));
					}
				}
			}
		} else {
			lines.add("tEoE debug | mappa chiusa");
		}
		lines.add(String.format(Locale.ROOT, "in volo %d | upload ultimo frame %d/%d, in attesa %d",
				cs.inFlight(), cs.uploadsLastFrame(), cache.options().uploadsPerFrame(), cs.pendingUploads()));
		long hits = cache.hits();
		long misses = cache.misses();
		lines.add(String.format(Locale.ROOT, "cache dati %d tile %.1f/%d MB | texture %d/%d | hit %.1f%%",
				cs.dataTiles(), cs.dataBytes() / 1048576.0, cs.dataBudgetBytes() >> 20, cs.textures(),
				cs.textureBudget(), hits + misses == 0 ? 0 : 100.0 * hits / (hits + misses)));
		Runtime rt = Runtime.getRuntime();
		lines.add(String.format(Locale.ROOT, "heap %d/%d MB", (rt.totalMemory() - rt.freeMemory()) >> 20,
				rt.maxMemory() >> 20));
		SyntheticFill fill = DebugCommands.running();
		if (fill != null) {
			lines.add(String.format(Locale.ROOT, "fill %s: %.1f%%", DebugCommands.runningLabel(),
					fill.progress().fraction() * 100));
		}
		draw(g, mc.font, lines);
	}

	/** "chunk/<dim> L<n>: <con dati>/<nel rettangolo> tile". */
	private static String visibleTiles(MapSession session, ChunkLayer layer, Camera cam, int viewLevel) {
		int level = layer.style().dataLevel(viewLevel);
		ChunkRect data = layer.style().toDataRect(cam.visibleRect());
		int inRect = 0;
		int withData = 0;
		try {
			DimensionStore store = session.storage().dimension(layer.dataDim());
			for (TileKey key : data.tilesAt(level)) {
				inRect++;
				if (store.hasTile(key)) {
					withData++;
				}
			}
		} catch (IllegalStateException e) {
			// storage chiuso durante la disconnessione
		}
		return String.format(Locale.ROOT, "  %s L%d: %d tile visibili con dati (%d nel rettangolo)",
				layer.dataDim().id(), level, withData, inRect);
	}

	private static void draw(GuiCanvas g, Font font, List<String> lines) {
		int w = 0;
		for (String s : lines) {
			w = Math.max(w, font.width(s));
		}
		int x = 2;
		int y = 2;
		g.fill(x, y, x + w + 4, y + lines.size() * 10 + 2, BACKGROUND);
		for (String s : lines) {
			g.drawString(font, s, x + 2, y + 2, TEXT, false);
			y += 10;
		}
	}

	private static void record(long nanos) {
		frameNanos[frameNext] = nanos;
		frameNext = (frameNext + 1) % WINDOW;
		frameCount = Math.min(WINDOW, frameCount + 1);
	}

	private static double average() {
		long sum = 0;
		for (int i = 0; i < frameCount; i++) {
			sum += frameNanos[i];
		}
		return frameCount == 0 ? 0 : sum / (double) frameCount;
	}

	private static long max() {
		long m = 0;
		for (int i = 0; i < frameCount; i++) {
			m = Math.max(m, frameNanos[i]);
		}
		return m;
	}
}
