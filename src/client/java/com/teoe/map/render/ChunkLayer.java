package com.teoe.map.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.TileKey;
import com.teoe.map.hide.HiddenAreas;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.view.Camera;

import java.util.HashSet;
import java.util.Set;

/**
 * Le celle di una dimensione (SPEC §7.1, §7.3): disegna i tile del livello scelto che intersecano lo schermo, solo
 * quelli con {@code hasTile}.
 * <p>
 * <b>Niente buchi né flicker:</b> un tile non ancora pronto si sostituisce con il più vicino antenato già in cache
 * ({@link TileTextureCache#getBestAvailable}, utile quando si avvicina lo zoom). Quando lo zoom si allontana gli
 * antenati di solito non sono in cache: si continuano a disegnare i tile del livello precedente che erano pronti
 * all'ultimo frame su quel livello, finché tutti i tile del nuovo livello non sono pronti.
 * <p>
 * Con {@link ChunkLayerStyle#coordScale()} > 1 (Nether nello spazio dell'Overworld) un chunk dei dati occupa
 * {@code coordScale} chunk della vista e il livello dei dati è {@code max(0, livello − log2(coordScale))}: per il
 * Nether nell'overlay, ai livelli Overworld sotto il 3 ogni cella Nether occupa {@code 8 >> L} celle Overworld.
 * Con {@link ChunkLayerStyle#inset()} < 1 le celle si ritagliano nello shader ({@link TilePipelines#forInset}).
 * <p>
 * <b>Aree nascoste</b> (WP-108): le celle nascoste sono già trasparenti nelle texture ({@link TileTextureCache}); finché
 * le aree del mondo non sono caricate ({@link HiddenAreas#ready()}) il layer non disegna nulla.
 */
public final class ChunkLayer implements MapLayer {
	/** Oltre questo salto di livelli il fallback sui tile del livello precedente costerebbe troppi blit. */
	private static final int MAX_FALLBACK_LEVELS = 3;

	private final DimKey dataDim;
	private final ChunkLayerStyle style;
	private final String id;
	private final RenderPipeline pipeline;

	// Stato del fallback, solo render thread.
	private DimensionStore lastStore;
	private int lastLevel = -1;
	private int fallbackLevel = -1;
	private Set<TileKey> fallbackTiles = new HashSet<>();
	private Set<TileKey> readyLastFrame = new HashSet<>();
	private Set<TileKey> readyThisFrame = new HashSet<>();

	public ChunkLayer(DimKey dataDim, ChunkLayerStyle style) {
		this.dataDim = dataDim;
		this.style = style;
		this.id = "teoe_map:chunks/" + dataDim.id();
		this.pipeline = TilePipelines.forInset(style.inset());
	}

	public DimKey dataDim() {
		return dataDim;
	}

	public ChunkLayerStyle style() {
		return style;
	}

	@Override
	public String id() {
		return id;
	}

	@Override
	public void render(GuiCanvas g, LayerRenderContext ctx) {
		if (!HiddenAreas.ready()) {
			return; // WP-108: mai un frame con i chunk nascosti all'ingresso nel mondo
		}
		DimensionStore store = ctx.session().storage().dimension(dataDim);
		TileTextureCache cache = ctx.cache();
		Camera cam = ctx.camera();
		int level = style.dataLevel(ctx.level());
		updateFallback(store, level);

		ChunkRect data = style.toDataRect(cam.visibleRect(ctx.width(), ctx.height()));
		int tint = style.tint();
		boolean allReady = true;
		for (TileKey key : data.tilesAt(level)) {
			if (!store.hasTile(key)) {
				continue;
			}
			TileTexture t = cache.getBestAvailable(store, key);
			boolean ready = t != null && (t.isEmpty() || key.equals(t.key()));
			if (ready) {
				readyThisFrame.add(key);
				draw(g, cam, t, key, tint);
				continue;
			}
			allReady = false;
			if (!drawFallbackDescendants(g, cam, cache, store, key, tint) && t != null) {
				draw(g, cam, t, key, tint);
			}
		}

		if (allReady) {
			fallbackLevel = -1;
			fallbackTiles.clear();
		}
		// I tile pronti di questo frame diventano il fallback se al prossimo frame lo zoom si allontana.
		Set<TileKey> swap = readyLastFrame;
		readyLastFrame = readyThisFrame;
		readyThisFrame = swap;
		readyThisFrame.clear();
	}

	private void updateFallback(DimensionStore store, int level) {
		if (store != lastStore) {
			lastStore = store;
			lastLevel = -1;
			fallbackLevel = -1;
			fallbackTiles.clear();
			readyLastFrame.clear();
		}
		if (level == lastLevel) {
			return;
		}
		if (lastLevel >= 0 && level > lastLevel && fallbackLevel < 0) {
			// Zoom che si allontana: si tengono i tile pronti del livello appena lasciato.
			fallbackLevel = lastLevel;
			Set<TileKey> swap = fallbackTiles;
			fallbackTiles = readyLastFrame;
			readyLastFrame = swap;
		} else if (level <= fallbackLevel) {
			fallbackLevel = -1;
			fallbackTiles.clear();
		}
		readyLastFrame.clear();
		lastLevel = level;
	}

	/** Disegna i discendenti di {@code key} pronti al livello di fallback; {@code true} se ne ha disegnato almeno uno. */
	private boolean drawFallbackDescendants(GuiCanvas g, Camera cam, TileTextureCache cache, DimensionStore store,
			TileKey key, int tint) {
		int dl = key.level() - fallbackLevel;
		if (fallbackLevel < 0 || dl <= 0 || dl > MAX_FALLBACK_LEVELS || fallbackTiles.isEmpty()) {
			return false;
		}
		boolean drawn = false;
		int n = 1 << dl;
		for (int dz = 0; dz < n; dz++) {
			for (int dx = 0; dx < n; dx++) {
				TileKey child = new TileKey(fallbackLevel, (key.x() << dl) + dx, (key.z() << dl) + dz);
				if (!fallbackTiles.contains(child)) {
					continue;
				}
				// Era pronto all'ultimo frame sul suo livello: get() lo restituisce senza caricarlo (salvo espulsioni).
				TileTexture t = cache.get(store, child);
				if (t != null && !t.isEmpty() && child.equals(t.key())) {
					draw(g, cam, t, child, tint);
					drawn = true;
				}
			}
		}
		return drawn;
	}

	/** Disegna {@code t} (il tile {@code target} o un suo antenato) nella posizione di {@code target}. */
	private void draw(GuiCanvas g, Camera cam, TileTexture t, TileKey target, int tint) {
		if (t.isEmpty()) {
			return;
		}
		// Stessa formula per tutti i bordi: tile adiacenti condividono esattamente lo stesso bordo.
		ChunkRect r = style.toViewRect(target);
		double x0 = cam.chunkToScreenX(r.minX());
		double y0 = cam.chunkToScreenZ(r.minZ());
		double size = cam.chunkToScreenX(r.maxX() + 1.0) - x0;
		TileBlit.drawAs(g, pipeline, t, target, (float) x0, (float) y0, (float) size, tint);
	}
}
