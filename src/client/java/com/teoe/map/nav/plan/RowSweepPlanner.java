package com.teoe.map.nav.plan;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.ChunkRect;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * La scansione a righe di un rettangolo di chunk (SPEC §15.5, WP-18; riusata dal WP-19), in Java puro.
 * <ul>
 * <li>Le righe sono <b>parallele al lato più lungo</b> (a parità di lati lungo X) e distanti al più
 * {@code gapChunks} chunk.</li>
 * <li>La prima e l'ultima riga stanno a {@code h = gapChunks / 2} chunk (per difetto) dal bordo, contati tra i centri
 * dei chunk: il chunk del bordo e la riga distano {@code h}. Le righe intermedie sono distribuite in modo uniforme tra
 * le due, con il passo arrotondato all'intero ({@code ≤ gapChunks}), quindi ogni chunk del rettangolo è a non più di
 * {@code h} chunk da una riga. Se il lato corto non supera {@code 2h + 1} chunk (l'area è più stretta del gap) c'è una
 * sola riga, al centro (per difetto).</li>
 * <li>Si parte dall'<b>angolo più vicino a {@code start}</b> (estremo della prima o dell'ultima riga), poi a
 * serpentina: ogni riga si percorre nel verso opposto della precedente.</li>
 * <li>Waypoint = gli estremi di ogni riga, al centro del chunk ({@code chunk × 16 + 8}); una riga lunga un chunk ha un
 * solo waypoint.</li>
 * </ul>
 */
public final class RowSweepPlanner {
	/** Blocchi per chunk. */
	public static final int CHUNK = 16;

	private RowSweepPlanner() {
	}

	/**
	 * I waypoint della scansione di {@code rect}.
	 *
	 * @param rect      il rettangolo, in chunk della dimensione della scansione
	 * @param gapChunks la distanza massima tra due righe in chunk, almeno 1
	 * @param start     la posizione di partenza (il giocatore), in blocchi della stessa dimensione
	 * @return gli estremi delle righe nell'ordine di percorrenza, in blocchi
	 * @throws IllegalArgumentException se {@code gapChunks} è minore di 1
	 * @throws ArithmeticException      se un waypoint esce dall'intervallo di {@code int}
	 */
	public static List<BlockXZ> plan(ChunkRect rect, int gapChunks, BlockXZ start) {
		Objects.requireNonNull(rect, "rect");
		Objects.requireNonNull(start, "start");
		boolean alongX = alongX(rect);
		int[] rows = rowOffsets(alongX ? rect.height() : rect.width(), gapChunks);
		// asse delle righe (lungo) e asse trasversale, in chunk
		int lineMin = alongX ? rect.minX() : rect.minZ();
		int lineMax = alongX ? rect.maxX() : rect.maxZ();
		int crossMin = alongX ? rect.minZ() : rect.minX();

		// l'angolo più vicino: prima o ultima riga, estremo minimo o massimo
		int firstRow = crossMin + rows[0];
		int lastRow = crossMin + rows[rows.length - 1];
		boolean fromLastRow = false;
		boolean fromMax = false;
		long best = Long.MAX_VALUE;
		for (int corner = 0; corner < 4; corner++) {
			boolean last = (corner & 2) != 0;
			boolean max = (corner & 1) != 0;
			long d = distanceSq(point(alongX, max ? lineMax : lineMin, last ? lastRow : firstRow), start);
			if (d < best) {
				best = d;
				fromLastRow = last;
				fromMax = max;
			}
		}

		List<BlockXZ> goals = new ArrayList<>(2 * rows.length);
		boolean forward = !fromMax;
		for (int i = 0; i < rows.length; i++) {
			int cross = crossMin + rows[fromLastRow ? rows.length - 1 - i : i];
			int from = forward ? lineMin : lineMax;
			int to = forward ? lineMax : lineMin;
			goals.add(point(alongX, from, cross));
			if (from != to) {
				goals.add(point(alongX, to, cross));
			}
			forward = !forward;
		}
		return goals;
	}

	/** {@code true} se le righe di {@code rect} corrono lungo X (rettangolo largo o quadrato), {@code false} lungo Z. */
	public static boolean alongX(ChunkRect rect) {
		return rect.width() >= rect.height();
	}

	/** Il numero di righe della scansione di {@code rect} (uguale per ogni partenza). */
	public static int rowCount(ChunkRect rect, int gapChunks) {
		return rowOffsets(alongX(rect) ? rect.height() : rect.width(), gapChunks).length;
	}

	/**
	 * Le posizioni delle righe sul lato corto, in chunk da 0 (il primo chunk) a {@code across - 1}, crescenti.
	 *
	 * @param across    il lato corto in chunk, almeno 1
	 * @param gapChunks la distanza massima tra due righe in chunk, almeno 1
	 */
	public static int[] rowOffsets(int across, int gapChunks) {
		if (across < 1) {
			throw new IllegalArgumentException("across < 1: " + across);
		}
		if (gapChunks < 1) {
			throw new IllegalArgumentException("gapChunks < 1: " + gapChunks);
		}
		int h = gapChunks / 2;
		long span = (long) across - 1 - 2L * h; // dalla prima all'ultima riga
		if (span <= 0) {
			return new int[] {(across - 1) / 2};
		}
		int intervals = (int) ((span + gapChunks - 1) / gapChunks);
		int[] rows = new int[intervals + 1];
		for (int j = 0; j <= intervals; j++) {
			// arrotondamento al più vicino: i passi sono floor o ceil di span / intervals, quindi ≤ gapChunks
			rows[j] = h + (int) ((2 * span * j + intervals) / (2L * intervals));
		}
		return rows;
	}

	/**
	 * La lunghezza in blocchi del percorso tra i waypoint, dal primo all'ultimo (senza il tratto per arrivare al
	 * primo): somma delle distanze in linea retta.
	 */
	public static long length(List<BlockXZ> waypoints) {
		double total = 0;
		for (int i = 1; i < waypoints.size(); i++) {
			BlockXZ a = waypoints.get(i - 1);
			BlockXZ b = waypoints.get(i);
			total += Math.hypot((double) b.x() - a.x(), (double) b.z() - a.z());
		}
		return Math.round(total);
	}

	/** Il centro del chunk in blocchi. */
	public static int center(int chunk) {
		return Math.toIntExact((long) chunk * CHUNK + CHUNK / 2);
	}

	private static BlockXZ point(boolean alongX, int line, int cross) {
		return alongX ? new BlockXZ(center(line), center(cross)) : new BlockXZ(center(cross), center(line));
	}

	private static long distanceSq(BlockXZ a, BlockXZ b) {
		long dx = (long) a.x() - b.x();
		long dz = (long) a.z() - b.z();
		return dx * dx + dz * dz;
	}
}
