package com.teoe.map.style;

import com.teoe.map.core.Lod;
import com.teoe.map.render.PixelTextures;

import net.minecraft.resources.Identifier;

import java.util.concurrent.CompletableFuture;

/**
 * Un motivo dello sfondo nelle sue texture (WP-153), fermo o in movimento. I pixel si calcolano su un thread di lavoro,
 * uno stato alla volta e sempre negli stessi buffer: li scrive il lavoro in corso, li legge il render thread quando è
 * finito e solo dopo ne parte un altro. Il tempo avanza soltanto nei frame in cui il motivo si muove, quindi alla
 * riapertura della mappa riparte da dov'era. Solo render thread.
 */
final class BackdropPattern {
	private static final int TILE = Lod.TILE_SIZE;
	/** Texture lungo un lato del motivo. */
	static final int PER_SIDE = BackdropPixels.SIZE / TILE;
	/** Il tempo massimo che passa in un frame: dopo una pausa il motivo non salta. */
	private static final double MAX_STEP = 0.1;

	/** Disegna in {@code out} il motivo all'istante {@code seconds}; {@code work} è un buffer di appoggio. */
	interface Painter {
		void paint(double seconds, float[] work, int[] out);
	}

	private final PixelTextures textures;
	private final Painter painter;
	private final long everyNanos;
	private final int[][] pixels = new int[PER_SIDE * PER_SIDE][];
	private float[] noise;
	private int[] image;
	private Identifier[] tiles;
	private CompletableFuture<Void> job;
	private double seconds;
	private long lastFrame;
	private long lastStart;

	/** @param everyNanos quanto passa almeno tra due stati di un motivo in movimento */
	BackdropPattern(PixelTextures textures, long everyNanos, Painter painter) {
		this.textures = textures;
		this.everyNanos = everyNanos;
		this.painter = painter;
	}

	/**
	 * Le texture da disegnare in questo frame, {@link #PER_SIDE} × {@link #PER_SIDE} per righe; {@code null} finché non
	 * sono pronte.
	 */
	Identifier[] frame(boolean moving, long now) {
		if (job != null && job.isDone()) {
			job.join();
			job = null;
			upload();
		}
		if (moving) {
			seconds += Math.clamp((now - lastFrame) / 1e9, 0, MAX_STEP);
		}
		lastFrame = now;
		if (job == null && (tiles == null || moving && now - lastStart >= everyNanos)) {
			lastStart = now;
			double at = seconds;
			job = CompletableFuture.runAsync(() -> paint(at));
		}
		return tiles;
	}

	private void paint(double at) {
		if (image == null) {
			noise = new float[BackdropPixels.SIZE * BackdropPixels.SIZE];
			image = new int[noise.length];
		}
		painter.paint(at, noise, image);
		for (int i = 0; i < pixels.length; i++) {
			if (pixels[i] == null) {
				pixels[i] = new int[TILE * TILE];
			}
			for (int y = 0; y < TILE; y++) {
				System.arraycopy(image, (i / PER_SIDE * TILE + y) * BackdropPixels.SIZE + i % PER_SIDE * TILE, pixels[i],
						y * TILE, TILE);
			}
		}
	}

	private void upload() { // bianco e alpha: ABGR e ARGB coincidono
		if (tiles != null) {
			for (int i = 0; i < tiles.length; i++) {
				textures.update(tiles[i], pixels[i]);
			}
			return;
		}
		tiles = new Identifier[pixels.length];
		for (int i = 0; i < tiles.length; i++) {
			tiles[i] = textures.create(pixels[i]);
		}
	}
}
