package com.teoe.map.blocks;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.hide.HiddenAreas;
import com.teoe.map.render.LayerRenderContext;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.TileBlit;
import com.teoe.map.render.TileTexture;
import com.teoe.map.view.Camera;

/**
 * I blocchi dei chunk mappati (WP-128), sopra le celle della dimensione: sempre a grandezza piena, anche nell'overlay,
 * dove coprono la cella ridotta dell'Overworld e il Nether sotto. I chunk non catturati sono trasparenti, quindi si vede
 * la cella. Da L3 in su ({@link #levelFor}) il layer non disegna e restano le celle.
 * <p>
 * Un tile non pronto si copre con quelli pronti degli altri livelli. Le aree nascoste sono trasparenti nelle texture;
 * finché non sono caricate il layer non disegna nulla, come {@code ChunkLayer}. Lo spazio della vista dev'essere quello
 * della dimensione.
 */
public final class MappedBlocksLayer implements MapLayer {
	/** Pixel fisici per chunk sotto i quali un pixel della texture è una cella intera ({@code B4..B6}, WP-131). */
	private static final double CELL_PIXELS_PER_CHUNK = 2;
	/** I livelli più dettagliati provati per coprire un tile non pronto: oltre costerebbero troppi blit. */
	private static final int MAX_FINER_LEVELS = 3;
	private static final int WHITE = 0xFFFFFFFF;

	private final DimKey dim;
	private final String id;

	public MappedBlocksLayer(DimKey dim) {
		this.dim = dim;
		this.id = "teoe_map:blocks/" + dim.id();
	}

	public DimKey dim() {
		return dim;
	}

	@Override
	public String id() {
		return id;
	}

	/**
	 * Il livello dei tile per lo zoom di {@code cam}. Da {@value #CELL_PIXELS_PER_CHUNK} pixel fisici per chunk in su il
	 * primo con al più un pixel della texture per pixel dello schermo ({@code B0..B3}); sotto, quello con un pixel per
	 * cella del livello della mappa ({@code B4..B6} per L0..L2); -1 da L3.
	 */
	public static int levelFor(Camera cam) {
		double pixelsPerChunk = 1 / cam.chunksPerPhysicalPixel();
		if (pixelsPerChunk < CELL_PIXELS_PER_CHUNK) {
			int level = BlockTile.CHUNK_LEVEL + cam.level();
			return level < BlockTile.LEVELS ? level : -1;
		}
		int level = 0;
		while ((16 >> level) > pixelsPerChunk) {
			level++;
		}
		return level;
	}

	@Override
	public void render(GuiCanvas g, LayerRenderContext ctx) {
		Camera cam = ctx.camera();
		int level = levelFor(cam);
		if (level < 0 || !HiddenAreas.ready()) {
			return;
		}
		BlockTileCache<TileTexture> cache = BlockTextures.frame(ctx.session(), dim, ctx.cache().palette());
		BlockStore store = ctx.session().blocks(dim);
		ChunkRect r = cam.visibleRect(ctx.width(), ctx.height());
		BlockTile.Key min = BlockTile.Key.ofChunk(level, r.minX(), r.minZ());
		BlockTile.Key max = BlockTile.Key.ofChunk(level, r.maxX(), r.maxZ());
		for (int z = min.z(); z <= max.z(); z++) {
			for (int x = min.x(); x <= max.x(); x++) {
				BlockTile.Key key = new BlockTile.Key(level, x, z);
				if (!store.hasTile(key)) {
					continue;
				}
				TileTexture t = cache.get(dim, key);
				if (t != null) {
					draw(g, cam, t, key, key);
				} else if (!drawFiner(g, cam, cache, key, MAX_FINER_LEVELS)) {
					drawCoarser(g, cam, cache, key);
				}
			}
		}
	}

	/**
	 * Copre {@code key} con i discendenti pronti, al più {@code depth} livelli sotto (zoom che si allontana);
	 * {@code true} se ne ha disegnato uno.
	 */
	private boolean drawFiner(GuiCanvas g, Camera cam, BlockTileCache<TileTexture> cache, BlockTile.Key key, int depth) {
		if (key.level() == 0 || depth == 0) {
			return false;
		}
		boolean drawn = false;
		for (int i = 0; i < 4; i++) {
			BlockTile.Key child = key.child(i);
			TileTexture t = cache.peek(dim, child);
			if (t != null) {
				draw(g, cam, t, child, child);
				drawn = true;
			} else {
				drawn |= drawFiner(g, cam, cache, child, depth - 1);
			}
		}
		return drawn;
	}

	/** Copre {@code key} con la sua parte del primo antenato pronto (zoom che si avvicina). */
	private void drawCoarser(GuiCanvas g, Camera cam, BlockTileCache<TileTexture> cache, BlockTile.Key key) {
		for (BlockTile.Key up = key; up.level() < BlockTile.LEVELS - 1; ) {
			up = up.parent();
			TileTexture t = cache.peek(dim, up);
			if (t != null) {
				draw(g, cam, t, up, key);
				return;
			}
		}
	}

	/** Disegna in {@code target} la sua parte della texture {@code t} del tile {@code source} (lui o un antenato). */
	private static void draw(GuiCanvas g, Camera cam, TileTexture t, BlockTile.Key source, BlockTile.Key target) {
		int chunks = BlockPixels.chunks(target.level());
		// Stessa formula per tutti i bordi: tile adiacenti condividono esattamente lo stesso bordo.
		double x0 = cam.chunkToScreenX((double) target.x() * chunks);
		double y0 = cam.chunkToScreenZ((double) target.z() * chunks);
		double size = cam.chunkToScreenX((target.x() + 1.0) * chunks) - x0;
		int dl = source.level() - target.level();
		int cells = BlockTile.SIZE >> dl;
		TileBlit.drawRegion(g, t, (float) x0, (float) y0, (float) size, (target.x() - (source.x() << dl)) * cells,
				(target.z() - (source.z() << dl)) * cells, cells, WHITE);
	}
}
