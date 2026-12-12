package com.teoe.map.nav;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.hide.HiddenAreas;
import com.teoe.map.hide.HiddenMask;
import com.teoe.map.nav.plan.TrailGapFiller;
import com.teoe.map.render.LayerRenderContext;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.TileBlit;
import com.teoe.map.render.TileTexture;
import com.teoe.map.view.Camera;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import org.lwjgl.system.MemoryUtil;

import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * Le celle presunte del riempimento dei buchi delle trail (WP-27), dalle scansioni in coda ({@link TrailFillOverlays}):
 * OLD presunte {@link #OLD_COLOR}, OLD presunte pre-1.12 {@link #OLD_GEN_COLOR} (WP-104), NEW presunte {@link #NEW_COLOR}. Nella vista Nether ({@code coordScale} 1) e
 * nell'overlay ({@code coordScale} 8, con l'alpha del Nether), sopra i chunk del Nether; mai nella minimappa né nello
 * screenshot.
 * <p>
 * Disegno: ogni esito si divide in blocchi di {@value #BLOCK} × {@value #BLOCK} celle, ognuno una texture costruita una
 * volta (al massimo {@value #BUILDS_PER_FRAME} per frame, solo i blocchi visibili) e disegnata come i tile di
 * {@code ChunkLayer}; i blocchi senza celle presunte non hanno texture. Le texture sono condivise dai layer delle due
 * viste e si rilasciano quando l'esito esce da {@link TrailFillOverlays}. Solo render thread.
 * <p>
 * <b>Aree nascoste</b> (WP-108): le celle presunte dentro un'area nascosta (del Nether o dell'Overworld collegato,
 * {@link HiddenMask}) non si disegnano; quando le aree cambiano le texture di un esito si ricostruiscono da capo (un
 * blocco non ancora ricostruito non si disegna). Finché le aree non sono caricate il layer non disegna nulla.
 */
public final class TrailFillLayer implements MapLayer {
	/** Il colore delle OLD presunte (verde acqua). */
	public static final int OLD_COLOR = 0xB000E0C0;
	/** Il colore delle OLD presunte pre-1.12 (arancione, WP-104): distinto dal giallo dei pre-1.12 noti. */
	public static final int OLD_GEN_COLOR = 0xB0FF9020;
	/** Il colore delle NEW presunte (magenta). */
	public static final int NEW_COLOR = 0xB0FF40C0;
	static final int BLOCK = 256;
	private static final int BUILDS_PER_FRAME = 8;
	/** Le texture degli esiti, condivise dai layer (render thread). */
	private static final Map<TrailFillOverlays.Fill, Textures> TEXTURES = new IdentityHashMap<>();
	private static int nextId;

	private final float alpha;
	private final int coordScale;

	/**
	 * @param alpha      l'alpha del layer (quello dei chunk del Nether della vista)
	 * @param coordScale i chunk della vista per chunk del Nether: 1 nella vista Nether, 8 nell'overlay
	 */
	public TrailFillLayer(float alpha, int coordScale) {
		this.alpha = alpha;
		this.coordScale = coordScale;
	}

	@Override
	public String id() {
		return TeoeMapClient.MOD_ID + ":trail_fill";
	}

	public float alpha() {
		return alpha;
	}

	/** {@code true} se ci sono celle presunte da mostrare (per la legenda). */
	public boolean hasData() {
		return !Navigation.trailFills().isEmpty();
	}

	@Override
	public void render(GuiCanvas g, LayerRenderContext ctx) {
		Map<UUID, TrailFillOverlays.Fill> fills = Navigation.trailFills().snapshot();
		release(fills.values());
		if (fills.isEmpty() || !HiddenAreas.ready()) {
			return;
		}
		HiddenMask hidden = HiddenAreas.mask();
		Camera cam = ctx.camera();
		ChunkRect view = cam.visibleRect(ctx.width(), ctx.height());
		// i chunk del Nether visibili
		int vx0 = Math.floorDiv(view.minX(), coordScale);
		int vz0 = Math.floorDiv(view.minZ(), coordScale);
		int vx1 = Math.floorDiv(view.maxX(), coordScale);
		int vz1 = Math.floorDiv(view.maxZ(), coordScale);
		int tint = (Math.round(alpha * 255) << 24) | 0xFFFFFF;
		int[] budget = {BUILDS_PER_FRAME};
		for (TrailFillOverlays.Fill fill : fills.values()) {
			Textures t = TEXTURES.get(fill);
			if (t == null || t.hidden != hidden) {
				if (t != null) {
					t.close(); // aree nascoste cambiate: le celle da togliere sono altre
				}
				t = new Textures(fill, hidden);
				TEXTURES.put(fill, t);
			}
			ChunkRect r = fill.netherRect();
			int bx0 = Math.max(0, Math.floorDiv(vx0 - r.minX(), BLOCK));
			int bz0 = Math.max(0, Math.floorDiv(vz0 - r.minZ(), BLOCK));
			int bx1 = Math.min(t.bw - 1, Math.floorDiv(vx1 - r.minX(), BLOCK));
			int bz1 = Math.min(t.bh - 1, Math.floorDiv(vz1 - r.minZ(), BLOCK));
			for (int bz = bz0; bz <= bz1; bz++) {
				for (int bx = bx0; bx <= bx1; bx++) {
					TileTexture tex = t.get(bx, bz, budget);
					if (tex == null || tex.isEmpty()) {
						continue;
					}
					double x0 = cam.chunkToScreenX((double) (r.minX() + bx * BLOCK) * coordScale);
					double y0 = cam.chunkToScreenZ((double) (r.minZ() + bz * BLOCK) * coordScale);
					double size = cam.chunkToScreenX((double) (r.minX() + (bx + 1) * BLOCK) * coordScale) - x0;
					TileBlit.drawRegion(g, tex, (float) x0, (float) y0, (float) size, 0, 0, BLOCK, tint);
				}
			}
		}
	}

	/** Rilascia le texture degli esiti non più in {@code current}. */
	private static void release(Collection<TrailFillOverlays.Fill> current) {
		if (TEXTURES.isEmpty()) {
			return;
		}
		Map<TrailFillOverlays.Fill, Boolean> alive = new IdentityHashMap<>();
		for (TrailFillOverlays.Fill f : current) {
			alive.put(f, Boolean.TRUE);
		}
		for (Iterator<Map.Entry<TrailFillOverlays.Fill, Textures>> it = TEXTURES.entrySet().iterator(); it.hasNext(); ) {
			Map.Entry<TrailFillOverlays.Fill, Textures> e = it.next();
			if (!alive.containsKey(e.getKey())) {
				e.getValue().close();
				it.remove();
			}
		}
	}

	/** ARGB → ABGR (l'ordine dei pixel di {@code NativeImage}). */
	static int toAbgr(int argb) {
		return (argb & 0xFF00FF00) | ((argb >> 16) & 0xFF) | ((argb & 0xFF) << 16);
	}

	/** Le texture dei blocchi di un esito; {@code null} = non ancora costruito. */
	private static final class Textures {
		private static final int OLD_ABGR = toAbgr(OLD_COLOR);
		private static final int OLD_GEN_ABGR = toAbgr(OLD_GEN_COLOR);
		private static final int NEW_ABGR = toAbgr(NEW_COLOR);

		final TrailGapFiller.Result cells;
		final ChunkRect netherRect;
		/** Le aree nascoste con cui si costruiscono i blocchi. */
		final HiddenMask hidden;
		final int bw;
		final int bh;
		final TileTexture[] blocks;

		Textures(TrailFillOverlays.Fill fill, HiddenMask hidden) {
			this.cells = fill.cells();
			this.netherRect = fill.netherRect();
			this.hidden = hidden;
			this.bw = (cells.width() + BLOCK - 1) / BLOCK;
			this.bh = (cells.height() + BLOCK - 1) / BLOCK;
			this.blocks = new TileTexture[bw * bh];
		}

		/** La texture del blocco, costruendola se c'è ancora budget in questo frame; {@code null} se non è pronta. */
		TileTexture get(int bx, int bz, int[] budget) {
			int i = bz * bw + bx;
			TileTexture t = blocks[i];
			if (t != null || budget[0] <= 0) {
				return t;
			}
			budget[0]--;
			int[] abgr = new int[BLOCK * BLOCK];
			boolean any = false;
			int x0 = bx * BLOCK;
			int z0 = bz * BLOCK;
			int x1 = Math.min(cells.width(), x0 + BLOCK);
			int z1 = Math.min(cells.height(), z0 + BLOCK);
			long[] masked = hidden.maskCells(DimKey.NETHER, 0, netherRect.minX() + x0, netherRect.minZ() + z0, BLOCK,
					BLOCK);
			for (int z = z0; z < z1; z++) {
				for (int x = x0; x < x1; x++) {
					if (HiddenMask.isHidden(masked, (z - z0) * BLOCK + (x - x0))) {
						continue;
					}
					int c = cells.isOldGen(x, z) ? OLD_GEN_ABGR : cells.isOld(x, z) ? OLD_ABGR
							: cells.isNew(x, z) ? NEW_ABGR : 0;
					if (c != 0) {
						abgr[(z - z0) * BLOCK + (x - x0)] = c;
						any = true;
					}
				}
			}
			if (!any) {
				blocks[i] = TileTexture.EMPTY;
				return TileTexture.EMPTY;
			}
			Identifier id = Identifier.fromNamespaceAndPath(TeoeMapClient.MOD_ID, "trail_fill/" + nextId++);
			BlockTexture texture = new BlockTexture(id.toString());
			texture.write(abgr);
			Minecraft.getInstance().getTextureManager().register(id, texture);
			blocks[i] = new TileTexture(null, id);
			return blocks[i];
		}

		void close() {
			for (TileTexture t : blocks) {
				if (t != null && !t.isEmpty()) {
					Minecraft.getInstance().getTextureManager().release(t.id()); // chiude la texture
				}
			}
		}
	}

	/** {@link DynamicTexture} {@value #BLOCK}² con campionamento nearest e senza ripetizione ai bordi. */
	private static final class BlockTexture extends DynamicTexture {
		BlockTexture(String label) {
			super(() -> label, BLOCK, BLOCK, false);
			sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
		}

		void write(int[] abgr) {
			NativeImage pixels = getPixels();
			MemoryUtil.memIntBuffer(pixels.getPointer(), BLOCK * BLOCK).put(0, abgr);
			upload();
		}
	}
}
