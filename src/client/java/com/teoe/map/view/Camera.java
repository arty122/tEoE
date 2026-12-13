package com.teoe.map.view;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.Lod;

/**
 * Camera della mappa (SPEC §7.1). Lo spazio della vista è in chunk ({@code double}): il chunk {@code c} occupa
 * {@code [c, c + 1)}; lo schermo è in pixel della GUI, con l'origine in alto a sinistra e la z che cresce verso il
 * basso. Il centro della camera sta al centro del viewport.
 * <p>
 * I limiti di zoom dipendono dalla scala della GUI ({@link #setViewport}): al massimo {@link #MAX_PIXELS_PER_CHUNK}
 * pixel della GUI per chunk, al minimo {@link #MAX_CHUNKS_PER_PHYSICAL_PIXEL} chunk per pixel fisico, cioè il livello
 * {@link Lod#MAX_LEVEL} con una cella per pixel (circa 200k chunk su una finestra di 854 px, 490k su 1920 px).
 * <p>
 * Java puro, non thread-safe: si usa dal render thread.
 */
public final class Camera {
	public static final double MAX_PIXELS_PER_CHUNK = 32;
	public static final double MAX_CHUNKS_PER_PHYSICAL_PIXEL = 1 << Lod.MAX_LEVEL;
	/** Il centro resta entro ±2^22 chunk (oltre il bordo del mondo, ±1,875M chunk): niente overflow negli int. */
	public static final double MAX_CENTER = 1 << 22;
	/** Lo zoom di una camera nuova (WP-112: quello della prima vista aperta, {@link SharedCamera}). */
	static final double DEFAULT_PIXELS_PER_CHUNK = 4;

	private double centerX;
	private double centerZ;
	private double pixelsPerChunk = DEFAULT_PIXELS_PER_CHUNK;
	private int width = 1;
	private int height = 1;
	private double guiScale = 1;

	public double centerX() {
		return centerX;
	}

	public double centerZ() {
		return centerZ;
	}

	public double pixelsPerChunk() {
		return pixelsPerChunk;
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	public double guiScale() {
		return guiScale;
	}

	/** Dimensioni dello schermo in pixel della GUI e scala della GUI (pixel fisici per pixel della GUI). */
	public void setViewport(int width, int height, double guiScale) {
		this.width = Math.max(1, width);
		this.height = Math.max(1, height);
		this.guiScale = guiScale > 0 ? guiScale : 1;
		pixelsPerChunk = clampZoom(pixelsPerChunk);
	}

	public double minPixelsPerChunk() {
		return 1 / (MAX_CHUNKS_PER_PHYSICAL_PIXEL * guiScale);
	}

	public double maxPixelsPerChunk() {
		return MAX_PIXELS_PER_CHUNK;
	}

	/** Chunk per pixel fisico: è la grandezza da cui si sceglie il livello (SPEC §7.1). */
	public double chunksPerPhysicalPixel() {
		return 1 / (pixelsPerChunk * guiScale);
	}

	/** {@code clamp(floor(log2(chunksPerPhysicalPixel)), 0, MAX_LEVEL)}. */
	public int level() {
		return Lod.levelFor(chunksPerPhysicalPixel());
	}

	/**
	 * {@link #level()}, alzato finché i tile visibili nel viewport non sono al massimo {@code maxTiles}: su schermi
	 * molto grandi la cache delle texture non deve espellere tile ancora visibili.
	 */
	public int levelWithin(int maxTiles) {
		int level = level();
		ChunkRect r = visibleRect();
		while (level < Lod.MAX_LEVEL && tileCount(r, level) > maxTiles) {
			level++;
		}
		return level;
	}

	/** Numero di tile del livello {@code level} che intersecano {@code r}. */
	public static long tileCount(ChunkRect r, int level) {
		long nx = (long) Lod.tileCoord(level, r.maxX()) - Lod.tileCoord(level, r.minX()) + 1;
		long nz = (long) Lod.tileCoord(level, r.maxZ()) - Lod.tileCoord(level, r.minZ()) + 1;
		return nx * nz;
	}

	public void centerOn(double chunkX, double chunkZ) {
		centerX = clampCenter(chunkX);
		centerZ = clampCenter(chunkZ);
	}

	public void setPixelsPerChunk(double ppc) {
		pixelsPerChunk = clampZoom(ppc);
	}

	/** Sposta la vista come se si trascinasse la mappa di {@code (dx, dy)} pixel. */
	public void panPixels(double dx, double dy) {
		centerOn(centerX - dx / pixelsPerChunk, centerZ - dy / pixelsPerChunk);
	}

	/** Zoom di {@code factor} (> 1 avvicina) tenendo fermo il punto sotto {@code (screenX, screenY)}. */
	public void zoomAt(double factor, double screenX, double screenY) {
		if (!(factor > 0)) {
			return;
		}
		zoomTo(pixelsPerChunk * factor, screenX, screenY);
	}

	/**
	 * Porta lo zoom a {@code ppc} (limitato come {@link #setPixelsPerChunk}) tenendo fermo il punto sotto
	 * {@code (screenX, screenY)}: come {@link #zoomAt}, ma con lo zoom finale esatto (WP-100, {@link ZoomGlide}).
	 */
	public void zoomTo(double ppc, double screenX, double screenY) {
		double cx = screenToChunkX(screenX);
		double cz = screenToChunkZ(screenY);
		pixelsPerChunk = clampZoom(ppc);
		centerOn(cx - (screenX - width / 2.0) / pixelsPerChunk, cz - (screenY - height / 2.0) / pixelsPerChunk);
	}

	public double screenToChunkX(double sx) {
		return centerX + (sx - width / 2.0) / pixelsPerChunk;
	}

	public double screenToChunkZ(double sy) {
		return centerZ + (sy - height / 2.0) / pixelsPerChunk;
	}

	public double chunkToScreenX(double cx) {
		return (cx - centerX) * pixelsPerChunk + width / 2.0;
	}

	public double chunkToScreenZ(double cz) {
		return (cz - centerZ) * pixelsPerChunk + height / 2.0;
	}

	/** I chunk almeno in parte visibili in uno schermo di {@code screenW × screenH} pixel. */
	public ChunkRect visibleRect(int screenW, int screenH) {
		double halfW = Math.max(1, screenW) / 2.0 / pixelsPerChunk;
		double halfH = Math.max(1, screenH) / 2.0 / pixelsPerChunk;
		return new ChunkRect(floorClamp(centerX - halfW), floorClamp(centerZ - halfH),
				ceilClamp(centerX + halfW) - 1, ceilClamp(centerZ + halfH) - 1);
	}

	/** {@link #visibleRect(int, int)} sul viewport attuale. */
	public ChunkRect visibleRect() {
		return visibleRect(width, height);
	}

	/** Copia indipendente (per ricordare la posizione di una vista). */
	public Camera copy() {
		Camera c = new Camera();
		c.centerX = centerX;
		c.centerZ = centerZ;
		c.pixelsPerChunk = pixelsPerChunk;
		c.width = width;
		c.height = height;
		c.guiScale = guiScale;
		return c;
	}

	private double clampZoom(double ppc) {
		if (!(ppc > 0)) {
			ppc = DEFAULT_PIXELS_PER_CHUNK;
		}
		return Math.max(minPixelsPerChunk(), Math.min(MAX_PIXELS_PER_CHUNK, ppc));
	}

	private static double clampCenter(double c) {
		if (Double.isNaN(c)) {
			return 0;
		}
		return Math.max(-MAX_CENTER, Math.min(MAX_CENTER, c));
	}

	// Il rettangolo visibile resta entro ±2^29 chunk anche al massimo zoom-out su schermi enormi.
	private static final double LIMIT = 1 << 29;

	private static int floorClamp(double v) {
		return (int) Math.floor(Math.max(-LIMIT, Math.min(LIMIT, v)));
	}

	private static int ceilClamp(double v) {
		return (int) Math.ceil(Math.max(-LIMIT, Math.min(LIMIT, v)));
	}
}
