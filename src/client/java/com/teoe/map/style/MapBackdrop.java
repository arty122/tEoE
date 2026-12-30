package com.teoe.map.style;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.Lod;
import com.teoe.map.render.MapTheme;
import com.teoe.map.render.PixelTextures;
import com.teoe.map.view.Camera;

import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

import org.joml.Matrix3x2fStack;

import java.util.concurrent.CompletableFuture;

/**
 * Lo sfondo sotto i chunk (WP-153): il colore del fondo, i motivi della tavolozza (curve di livello, stelle, carta) con
 * una leggera parallasse, l'ombra ai bordi, braci e scintillii. Tutto segue l'opacità dello sfondo della config: a 0 si
 * vede solo il gioco. Un'istanza per la mappa e una per la minimappa, con le texture in comune. Solo render thread; i
 * pixel si calcolano una volta su un thread di lavoro e finché non ci sono si vede il solo colore.
 */
public final class MapBackdrop {
	private static final int TILE = Lod.TILE_SIZE;
	private static final int PER_SIDE = BackdropPixels.SIZE / TILE;
	/** Una brace ogni tanti pixel quadrati della GUI. */
	private static final int EMBER_AREA = 7000;
	private static final int SPARKLE_AREA = 14000;
	private static final int EMBER = 0xFFB070;

	private static final PixelTextures TEXTURES = new PixelTextures("backdrop");
	private static CompletableFuture<Pixels> pixels;
	private static Textures textures;

	private final BackdropDrift drift = new BackdropDrift();

	private record Pixels(int[] contours, int[] stars, int[] paper, int[] vignette) {
	}

	/** Le texture dei motivi, {@link #PER_SIDE} × {@link #PER_SIDE} per motivo, per righe. */
	private record Textures(Identifier[] contours, Identifier[] stars, Identifier[] paper, Identifier vignette) {
	}

	/** Disegna lo sfondo in {@code [0, w) × [0, h)} della {@code pose} attuale. */
	public void render(GuiCanvas g, Camera cam, int w, int h) {
		Palette p = MapTheme.palette();
		float opacity = TeoeMapConfig.get().backgroundOpacity;
		g.fill(0, 0, w, h, MapTheme.alpha(p.background(), Math.round(opacity * 255)));
		drift.update(cam.centerX(), cam.centerZ(), cam.pixelsPerChunk(), Math.max(w, h));
		if (p.plain() || opacity <= 0) {
			return;
		}
		Textures t = textures();
		if (t != null) {
			tiled(g, t.paper(), tint(p, p.paper() * opacity), cam.guiScale(), w, h);
			tiled(g, t.contours(), tint(p, p.contours() * opacity), cam.guiScale(), w, h);
			tiled(g, t.stars(), tint(p, p.stars() * opacity), cam.guiScale(), w, h);
			int shade = Math.round(p.vignette() * opacity * 255);
			if (shade > 0) {
				g.blit(RenderPipelines.GUI_TEXTURED, t.vignette(), 0, 0, 0, 0, w, h, TILE, TILE, TILE, TILE,
						MapTheme.alpha(0xFFFFFF, shade));
			}
		}
		if (MapStyles.animated()) {
			double seconds = System.nanoTime() / 1e9 % 86_400;
			embers(g, p.embers() * opacity, seconds, w, h);
			sparkles(g, p, p.stars() * opacity, seconds, w, h);
		}
	}

	private static int tint(Palette p, float alpha) {
		return MapTheme.alpha(p.patternTint(), Math.round(alpha * 255));
	}

	/** Affianca le texture di un motivo dallo spostamento attuale, sul pixel fisico più vicino. */
	private void tiled(GuiCanvas g, Identifier[] tiles, int argb, double guiScale, int w, int h) {
		if (argb >>> 24 == 0) {
			return;
		}
		double x0 = Math.round(drift.x() * guiScale) / guiScale - BackdropPixels.SIZE;
		double y0 = Math.round(drift.y() * guiScale) / guiScale - BackdropPixels.SIZE;
		Matrix3x2fStack pose = g.pose();
		pose.pushMatrix();
		pose.translate((float) x0, (float) y0);
		for (int j = 0; y0 + j * TILE < h; j++) {
			for (int i = 0; x0 + i * TILE < w; i++) {
				if (x0 + (i + 1) * TILE > 0 && y0 + (j + 1) * TILE > 0) {
					g.blit(RenderPipelines.GUI_TEXTURED, tiles[j % PER_SIDE * PER_SIDE + i % PER_SIDE], i * TILE,
							j * TILE, 0, 0, TILE, TILE, TILE, TILE, TILE, TILE, argb);
				}
			}
		}
		pose.popMatrix();
	}

	/** Braci che salgono ondeggiando; la posizione dipende solo dal tempo e dall'indice. */
	private static void embers(GuiCanvas g, float strength, double seconds, int w, int h) {
		if (strength <= 0) {
			return;
		}
		int n = Math.clamp(w * h / EMBER_AREA, 2, 90);
		for (int i = 0; i < n; i++) {
			double life = 7 + 9 * hash(i, 1);
			double t = seconds / life + hash(i, 2);
			int turn = (int) Math.floor(t); // a ogni giro riparte da un altro punto
			t -= turn;
			double x = hash(i, turn * 7 + 3) * w + Math.sin(t * 9 + i) * 5;
			double y = h * (1.02 - t * (0.35 + 0.6 * hash(i, turn * 7 + 4)));
			int alpha = (int) Math.round(170 * strength * Math.sin(Math.PI * t));
			dot(g, (int) x, (int) y, MapTheme.alpha(EMBER, alpha));
		}
	}

	/** Stelle che si accendono e si spengono, ogni volta in un punto diverso. */
	private static void sparkles(GuiCanvas g, Palette p, float strength, double seconds, int w, int h) {
		if (strength <= 0) {
			return;
		}
		int n = Math.clamp(w * h / SPARKLE_AREA, 1, 40);
		for (int i = 0; i < n; i++) {
			double t = seconds / (2.5 + 3 * hash(i, 11)) + hash(i, 12);
			int turn = (int) Math.floor(t);
			t -= turn;
			int x = (int) (hash(i, turn * 5 + 13) * w);
			int y = (int) (hash(i, turn * 5 + 14) * h);
			int alpha = (int) Math.round(230 * strength * Math.sin(Math.PI * t));
			dot(g, x, y, MapTheme.alpha(p.patternTint(), alpha));
			int ray = MapTheme.alpha(p.patternTint(), alpha / 3);
			dot(g, x - 1, y, ray);
			dot(g, x + 1, y, ray);
			dot(g, x, y - 1, ray);
			dot(g, x, y + 1, ray);
		}
	}

	private static void dot(GuiCanvas g, int x, int y, int argb) {
		if (argb >>> 24 != 0) {
			g.fill(x, y, x + 1, y + 1, argb);
		}
	}

	/** Un numero in 0..1 che dipende solo dai due argomenti. */
	private static double hash(int a, int b) {
		int h = a * 0x27D4EB2D ^ b * 0x165667B1;
		h = (h ^ h >>> 15) * 0x2C1B3C6D;
		h = (h ^ h >>> 12) * 0x297A2D39;
		return ((h ^ h >>> 15) >>> 8) / (double) (1 << 24);
	}

	/** Le texture, create al primo frame in cui i pixel sono pronti; {@code null} prima. */
	private static Textures textures() {
		if (textures == null) {
			if (pixels == null) {
				pixels = CompletableFuture.supplyAsync(() -> new Pixels(BackdropPixels.contours(),
						BackdropPixels.stars(), BackdropPixels.paper(), BackdropPixels.vignette(TILE)));
			}
			if (pixels.isDone()) {
				Pixels p = pixels.join();
				textures = new Textures(split(p.contours()), split(p.stars()), split(p.paper()),
						TEXTURES.create(p.vignette()));
				pixels = null;
			}
		}
		return textures;
	}

	private static Identifier[] split(int[] image) {
		Identifier[] out = new Identifier[PER_SIDE * PER_SIDE];
		for (int i = 0; i < out.length; i++) {
			int[] tile = new int[TILE * TILE];
			for (int y = 0; y < TILE; y++) {
				System.arraycopy(image, (i / PER_SIDE * TILE + y) * BackdropPixels.SIZE + i % PER_SIDE * TILE, tile,
						y * TILE, TILE);
			}
			out[i] = TEXTURES.create(tile); // bianco e alpha: ABGR e ARGB coincidono
		}
		return out;
	}
}
