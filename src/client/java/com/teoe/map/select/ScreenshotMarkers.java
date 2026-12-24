package com.teoe.map.select;

import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.hide.HiddenMask;
import com.teoe.map.pin.Pin;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * I checkpoint e i pin disegnati sopra uno screenshot (WP-81), Java puro e immutabile: si costruisce una volta con
 * {@link #of} e si legge dal thread di IO, una striscia alla volta ({@link #draw}).
 * <p>
 * <b>Posizione:</b> il pixel del blocco alla scala dell'immagine: il blocco della vista
 * {@code blocco << scaleShift} (Nether ×8 nell'overlay) diviso per i blocchi di un pixel, meno il primo pixel del piano
 * ({@link #pixel}). Lo sprite ha un'ancora ({@link Sprite#anchorX}, {@link Sprite#anchorY}) che sta su
 * quel pixel: il centro del rombo, la punta dell'asta della bandierina. I marker hanno una grandezza fissa in pixel
 * dell'immagine, a ogni livello; quello che sporge dai bordi si taglia.
 * <p>
 * <b>Cosa entra:</b> i marker delle dimensioni dei layer chunk dello screenshot il cui blocco sta in un chunk della
 * vista dentro l'area ({@link ChunkShape#contains}: col poligono, il centro del chunk dentro) e fuori dalle aree
 * nascoste (WP-108, {@link HiddenMask#hidesBlock} della dimensione del marker).
 * <p>
 * <b>Ordine di disegno:</b> prima i pin, poi i checkpoint (come sulla mappa: i checkpoint sopra); tra marker dello
 * stesso tipo l'ordine delle liste, quindi il più recente sopra. Per la ricerca per riga i marker hanno anche un
 * indice ordinato per la prima riga dello sprite.
 */
public final class ScreenshotMarkers {
	/** Nessun marker. */
	public static final ScreenshotMarkers EMPTY = new ScreenshotMarkers(new Marker[0]);

	/**
	 * Un'immagine ARGB non premoltiplicata di {@code width × height} pixel, per righe, con l'ancora in
	 * {@code (anchorX, anchorY)} (il pixel che va sul blocco). L'array non si modifica dopo la creazione: gli sprite
	 * uguali sono condivisi tra i marker.
	 */
	public record Sprite(int width, int height, int anchorX, int anchorY, int[] argb) {
		public Sprite {
			if (width <= 0 || height <= 0 || argb.length != width * height) {
				throw new IllegalArgumentException("sprite non valido: " + width + " × " + height + ", " + argb.length
						+ " pixel");
			}
		}
	}

	/** Un marker: lo sprite con l'ancora sul pixel {@code (x, y)} dell'immagine. */
	public record Marker(int x, int y, Sprite sprite) {
		/** La colonna del primo pixel dello sprite. */
		public int left() {
			return x - sprite.anchorX();
		}

		/** La riga del primo pixel dello sprite. */
		public int top() {
			return y - sprite.anchorY();
		}
	}

	/** Gli sprite dei marker; {@code null} = il marker non si disegna. */
	public interface Sprites {
		@Nullable Sprite pin(Pin pin, boolean otherDim);

		@Nullable Sprite checkpoint(Checkpoint checkpoint, boolean otherDim);
	}

	/** In ordine di disegno. */
	private final Marker[] markers;
	/** Gli indici di {@link #markers} ordinati per {@link Marker#top()}, e le loro righe. */
	private final int[] byTop;
	private final int[] tops;
	private final int maxHeight;

	private ScreenshotMarkers(Marker[] markers) {
		this.markers = markers;
		int n = markers.length;
		long[] keys = new long[n];
		int h = 0;
		for (int i = 0; i < n; i++) {
			keys[i] = ((long) markers[i].top() << 32) | i; // ordine per riga, a pari riga per indice
			h = Math.max(h, markers[i].sprite().height());
		}
		Arrays.sort(keys);
		byTop = new int[n];
		tops = new int[n];
		for (int k = 0; k < n; k++) {
			byTop[k] = (int) keys[k];
			tops[k] = (int) (keys[k] >> 32);
		}
		maxHeight = h;
	}

	/**
	 * I marker dello screenshot {@code plan} dentro {@code area} (nello spazio della vista), in ordine di disegno: prima
	 * {@code pins}, poi {@code checkpoints}, ognuna nel suo ordine (il più recente in fondo). Un marker di una dimensione
	 * che non è in {@code scaleShifts} non entra; {@code otherDim} per gli sprite è vero con uno scale shift sopra 0 (il
	 * Nether nell'overlay).
	 *
	 * @param scaleShifts dimensione dei layer chunk → {@code log2} dei chunk della vista per chunk dei dati
	 *                    ({@link #scaleShifts})
	 */
	public static ScreenshotMarkers of(ScreenshotPlan plan, ChunkShape area, Map<DimKey, Integer> scaleShifts,
			List<Pin> pins, List<Checkpoint> checkpoints, Sprites sprites) {
		return of(plan, area, scaleShifts, pins, checkpoints, sprites, HiddenMask.EMPTY);
	}

	/**
	 * Come {@link #of(ScreenshotPlan, ChunkShape, Map, List, List, Sprites)}, senza i marker col blocco in un chunk
	 * nascosto da {@code hidden} (WP-108).
	 */
	public static ScreenshotMarkers of(ScreenshotPlan plan, ChunkShape area, Map<DimKey, Integer> scaleShifts,
			List<Pin> pins, List<Checkpoint> checkpoints, Sprites sprites, HiddenMask hidden) {
		Objects.requireNonNull(sprites, "sprites");
		Objects.requireNonNull(hidden, "hidden");
		List<Marker> out = new ArrayList<>(pins.size() + checkpoints.size());
		for (Pin p : pins) {
			Integer shift = scaleShifts.get(p.dim());
			if (shift != null && inside(area, p.blockX(), p.blockZ(), shift)
					&& !hidden.hidesBlock(p.dim(), p.blockX(), p.blockZ())) {
				add(out, plan, p.blockX(), p.blockZ(), shift, sprites.pin(p, shift > 0));
			}
		}
		for (Checkpoint c : checkpoints) {
			Integer shift = scaleShifts.get(c.dim());
			if (shift != null && inside(area, c.blockX(), c.blockZ(), shift)
					&& !hidden.hidesBlock(c.dim(), c.blockX(), c.blockZ())) {
				add(out, plan, c.blockX(), c.blockZ(), shift, sprites.checkpoint(c, shift > 0));
			}
		}
		return out.isEmpty() ? EMPTY : new ScreenshotMarkers(out.toArray(new Marker[0]));
	}

	/** Lo scale shift di ogni layer chunk ({@link ScreenshotRenderer.Layer}), nell'ordine dei layer. */
	public static Map<DimKey, Integer> scaleShifts(List<ScreenshotRenderer.Layer> layers) {
		Map<DimKey, Integer> out = new LinkedHashMap<>();
		for (ScreenshotRenderer.Layer l : layers) {
			out.putIfAbsent(l.dim(), l.style().scaleShift());
		}
		return Map.copyOf(out);
	}

	/**
	 * Il pixel (colonna o riga) del blocco {@code block} alla scala {@code scale} ({@link ScreenshotPlan#scale}): il
	 * blocco della vista {@code block << scaleShift} diviso per difetto per i {@code 2^(4 + scale)} blocchi di un pixel,
	 * meno {@code cellMin} (il primo pixel del piano). Fuori dall'immagine può essere negativo o oltre il lato.
	 */
	static int pixel(int block, int scaleShift, int scale, int cellMin) {
		return (int) (((long) block << scaleShift >> scale - ScreenshotPlan.BLOCK_SCALE) - cellMin);
	}

	private static long viewChunk(int block, int scaleShift) {
		return Math.floorDiv((long) block << scaleShift, 16);
	}

	private static boolean inside(ChunkShape area, int blockX, int blockZ, int scaleShift) {
		long cx = viewChunk(blockX, scaleShift);
		long cz = viewChunk(blockZ, scaleShift);
		return cx == (int) cx && cz == (int) cz && area.contains((int) cx, (int) cz);
	}

	private static void add(List<Marker> out, ScreenshotPlan plan, int blockX, int blockZ, int shift,
			@Nullable Sprite sprite) {
		if (sprite != null) {
			out.add(new Marker(pixel(blockX, shift, plan.scale(), plan.cellMinX()),
					pixel(blockZ, shift, plan.scale(), plan.cellMinZ()), sprite));
		}
	}

	/** Il numero dei marker. */
	public int size() {
		return markers.length;
	}

	/** I marker in ordine di disegno (per i test). */
	List<Marker> markers() {
		return List.of(markers);
	}

	/**
	 * Disegna con "source over" ({@link ScreenshotRenderer#over}) i marker che toccano le righe
	 * {@code firstRow .. firstRow + rows − 1} dell'immagine larga {@code width}, in ordine di disegno; la riga
	 * {@code firstRow} sta in {@code buf[0 .. width)}. Le parti fuori dalle righe o dalla larghezza si tagliano.
	 */
	public void draw(int[] buf, int width, int firstRow, int rows) {
		if (markers.length == 0 || rows <= 0) {
			return;
		}
		int lastRow = firstRow + rows - 1;
		int from = firstAtOrAfter((long) firstRow - maxHeight + 1);
		int to = firstAtOrAfter((long) lastRow + 1);
		if (from >= to) {
			return;
		}
		int[] hit = new int[to - from];
		int n = 0;
		for (int k = from; k < to; k++) {
			Marker m = markers[byTop[k]];
			if (tops[k] + m.sprite().height() > firstRow) {
				hit[n++] = byTop[k];
			}
		}
		Arrays.sort(hit, 0, n); // ordine di disegno
		for (int i = 0; i < n; i++) {
			blit(buf, width, firstRow, lastRow, markers[hit[i]]);
		}
	}

	/** Il primo indice di {@link #tops} con la riga ≥ {@code row}. */
	private int firstAtOrAfter(long row) {
		int lo = 0;
		int hi = tops.length;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (tops[mid] < row) {
				lo = mid + 1;
			} else {
				hi = mid;
			}
		}
		return lo;
	}

	private static void blit(int[] buf, int width, int firstRow, int lastRow, Marker m) {
		Sprite s = m.sprite();
		int left = m.left();
		int top = m.top();
		int sy0 = Math.max(0, firstRow - top);
		int sy1 = Math.min(s.height(), lastRow - top + 1);
		int sx0 = Math.max(0, -left);
		int sx1 = Math.min(s.width(), width - left);
		int[] px = s.argb();
		for (int sy = sy0; sy < sy1; sy++) {
			int off = (top + sy - firstRow) * width + left;
			int src = sy * s.width();
			for (int sx = sx0; sx < sx1; sx++) {
				int c = px[src + sx];
				if (c >>> 24 != 0) {
					buf[off + sx] = ScreenshotRenderer.over(c, buf[off + sx]);
				}
			}
		}
	}
}
