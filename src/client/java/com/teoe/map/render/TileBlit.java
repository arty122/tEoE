package com.teoe.map.render;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;

import com.mojang.blaze3d.pipeline.RenderPipeline;

import net.minecraft.client.renderer.RenderPipelines;

import org.joml.Matrix3x2fStack;

/**
 * Disegno delle texture dei tile nella GUI di 1.21.11.
 * <p>
 * {@code GuiCanvas.blit} accetta solo coordinate intere: posizione e scala in virgola mobile passano dalla matrice
 * {@code pose()}. La pipeline è {@link RenderPipelines#GUI_TEXTURED} (blending attivo, il colore moltiplica i pixel);
 * il filtro nearest viene dal sampler della texture ({@code TileTextureCache} usa nearest + clamp).
 * Le texture vuote ({@link TileTexture#isEmpty()}) non disegnano nulla. Le varianti con {@link RenderPipeline} usano
 * un'altra pipeline con lo stesso formato dei vertici (es. {@link TilePipelines#forInset}).
 */
public final class TileBlit {
	private TileBlit() {
	}

	/** Disegna il tile intero nel quadrato {@code (x, y)}–{@code (x + size, y + size)}, in pixel della GUI. */
	public static void draw(GuiCanvas g, TileTexture t, float x, float y, float size, int argbTint) {
		drawRegion(g, t, x, y, size, 0, 0, Lod.TILE_SIZE, argbTint);
	}

	/**
	 * Disegna la parte {@code target} di {@code t} nel quadrato dato: se {@code t} è il tile {@code target} lo disegna
	 * intero, se è un suo antenato (da {@link TileTextureCache#getBestAvailable}) ne disegna solo la porzione che copre
	 * {@code target}, scalata.
	 */
	public static void drawAs(GuiCanvas g, TileTexture t, TileKey target, float x, float y, float size, int argbTint) {
		drawAs(g, RenderPipelines.GUI_TEXTURED, t, target, x, y, size, argbTint);
	}

	/** {@link #drawAs(GuiCanvas, TileTexture, TileKey, float, float, float, int)} con la pipeline data. */
	public static void drawAs(GuiCanvas g, RenderPipeline pipeline, TileTexture t, TileKey target, float x, float y,
			float size, int argbTint) {
		if (t.isEmpty()) {
			return;
		}
		int dl = t.key().level() - target.level();
		if (dl == 0) {
			drawRegion(g, pipeline, t, x, y, size, 0, 0, Lod.TILE_SIZE, argbTint);
			return;
		}
		if (dl < 0 || (target.x() >> dl) != t.key().x() || (target.z() >> dl) != t.key().z()) {
			throw new IllegalArgumentException(t.key() + " non è un antenato di " + target);
		}
		int cells = Lod.TILE_SIZE >> dl;
		int u = (target.x() - (t.key().x() << dl)) * cells;
		int v = (target.z() - (t.key().z() << dl)) * cells;
		drawRegion(g, pipeline, t, x, y, size, u, v, cells, argbTint);
	}

	/**
	 * Disegna il quadrato di {@code cells × cells} pixel della texture che parte da {@code (u, v)} nel quadrato dato.
	 */
	public static void drawRegion(GuiCanvas g, TileTexture t, float x, float y, float size, int u, int v, int cells,
			int argbTint) {
		drawRegion(g, RenderPipelines.GUI_TEXTURED, t, x, y, size, u, v, cells, argbTint);
	}

	/** {@link #drawRegion(GuiCanvas, TileTexture, float, float, float, int, int, int, int)} con la pipeline data. */
	public static void drawRegion(GuiCanvas g, RenderPipeline pipeline, TileTexture t, float x, float y, float size,
			int u, int v, int cells, int argbTint) {
		if (t.isEmpty() || !(size > 0) || cells <= 0) {
			return;
		}
		Matrix3x2fStack pose = g.pose();
		pose.pushMatrix();
		pose.translate(x, y);
		pose.scale(size / cells, size / cells);
		g.blit(pipeline, t.id(), 0, 0, u, v, cells, cells, cells, cells,
				Lod.TILE_SIZE, Lod.TILE_SIZE, argbTint);
		pose.popMatrix();
	}
}
