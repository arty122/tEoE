package com.teoe.map.nav.plan;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;

import java.util.ArrayList;
import java.util.Arrays;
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
 * <b>Forma</b> (WP-84, {@link #plan(ChunkShape, int, BlockXZ)}): le righe sono quelle del rettangolo che contiene la
 * forma ({@link ChunkShape#bounds()}), tagliate sugli intervalli dei chunk dentro ({@link ChunkShape#spans}; per le righe
 * lungo Z quelli della forma trasposta): una riga di un poligono concavo può dare più tratti, ognuno con i suoi due
 * estremi (uno se è lungo un chunk), percorsi nel verso della riga; il trasferimento tra due tratti della stessa riga è
 * in linea retta, anche fuori dal poligono. Le righe senza chunk dentro si saltano e la serpentina alterna il verso tra
 * le righe rimaste; gli angoli di partenza sono gli estremi della prima e dell'ultima riga rimaste. Con il rettangolo il
 * piano è quello di sempre.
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
		return plan(ChunkShape.rect(rect), gapChunks, start);
	}

	/**
	 * I waypoint della scansione di {@code shape} (WP-84): le righe del rettangolo che la contiene tagliate sugli
	 * intervalli dei chunk dentro (vedi la descrizione della classe). Con un rettangolo è
	 * {@link #plan(ChunkRect, int, BlockXZ)}.
	 *
	 * @param shape     la forma, in chunk della dimensione della scansione, con almeno un chunk dentro
	 * @param gapChunks la distanza massima tra due righe in chunk, almeno 1
	 * @param start     la posizione di partenza (il giocatore), in blocchi della stessa dimensione
	 * @return gli estremi dei tratti nell'ordine di percorrenza, in blocchi
	 * @throws IllegalArgumentException se {@code gapChunks} è minore di 1 o la forma non ha chunk dentro
	 * @throws ArithmeticException      se un waypoint esce dall'intervallo di {@code int}
	 */
	public static List<BlockXZ> plan(ChunkShape shape, int gapChunks, BlockXZ start) {
		Objects.requireNonNull(shape, "shape");
		Objects.requireNonNull(start, "start");
		boolean alongX = alongX(shape.bounds());
		Rows rows = rows(shape, gapChunks);
		int n = rows.cross.length;

		// l'angolo più vicino: prima o ultima riga, estremo minimo o massimo
		int[] first = rows.spans[0];
		int[] last = rows.spans[n - 1];
		boolean fromLastRow = false;
		boolean fromMax = false;
		long best = Long.MAX_VALUE;
		for (int corner = 0; corner < 4; corner++) {
			boolean isLast = (corner & 2) != 0;
			boolean max = (corner & 1) != 0;
			int[] s = isLast ? last : first;
			long d = distanceSq(point(alongX, max ? s[s.length - 1] : s[0], rows.cross[isLast ? n - 1 : 0]), start);
			if (d < best) {
				best = d;
				fromLastRow = isLast;
				fromMax = max;
			}
		}

		List<BlockXZ> goals = new ArrayList<>(2 * n);
		boolean forward = !fromMax;
		for (int i = 0; i < n; i++) {
			int r = fromLastRow ? n - 1 - i : i;
			int cross = rows.cross[r];
			int[] s = rows.spans[r];
			for (int k = 0; k < s.length; k += 2) {
				int from = forward ? s[k] : s[s.length - 1 - k];
				int to = forward ? s[k + 1] : s[s.length - 2 - k];
				goals.add(point(alongX, from, cross));
				if (from != to) {
					goals.add(point(alongX, to, cross));
				}
			}
			forward = !forward;
		}
		return goals;
	}

	/** Le righe con chunk dentro: la coordinata trasversale e gli intervalli lungo la riga, crescenti. */
	private record Rows(int[] cross, int[][] spans) {
	}

	/**
	 * Le righe della scansione di {@code shape} con almeno un chunk dentro. Se nessuna riga ne ha (un poligono più sottile
	 * di un chunk dove passano le righe) una sola riga, quella con chunk dentro più vicina al centro del rettangolo, con
	 * il solo chunk a metà del suo primo intervallo.
	 */
	private static Rows rows(ChunkShape shape, int gapChunks) {
		ChunkRect rect = shape.bounds();
		boolean alongX = alongX(rect);
		ChunkShape lines = alongX ? shape : shape.transposed();
		int across = alongX ? rect.height() : rect.width();
		int crossMin = alongX ? rect.minZ() : rect.minX();
		int[] offsets = rowOffsets(across, gapChunks);
		int[] cross = new int[offsets.length];
		int[][] spans = new int[offsets.length][];
		int n = 0;
		for (int off : offsets) {
			int c = crossMin + off;
			int[] s = lines.spans(c);
			if (s.length > 0) {
				cross[n] = c;
				spans[n++] = s;
			}
		}
		if (n > 0) {
			return new Rows(Arrays.copyOf(cross, n), Arrays.copyOf(spans, n));
		}
		int middle = (across - 1) / 2;
		for (int d = 0; d <= across; d++) {
			for (int c : new int[] {middle - d, middle + d}) {
				if (c < 0 || c >= across) {
					continue;
				}
				int[] s = lines.spans(crossMin + c);
				if (s.length > 0) {
					int mid = (int) (((long) s[0] + s[1]) >> 1);
					return new Rows(new int[] {crossMin + c}, new int[][] {{mid, mid}});
				}
			}
		}
		throw new IllegalArgumentException("forma senza chunk dentro: " + shape);
	}

	/**
	 * Quanti goal danno le righe di {@code shape} (WP-146), senza tenerle in memoria: ci si ferma appena sono più di
	 * {@code limit}, perché un poligono può avere decine di tratti per riga. {@code 0} se nessuna riga ha chunk dentro:
	 * allora {@link #plan(ChunkShape, int, BlockXZ)} cerca un chunk su tutto il lato corto.
	 */
	public static int countGoals(ChunkShape shape, int gapChunks, int limit) {
		ChunkRect rect = shape.bounds();
		boolean alongX = alongX(rect);
		ChunkShape lines = alongX ? shape : shape.transposed();
		int crossMin = alongX ? rect.minZ() : rect.minX();
		int goals = 0;
		for (int off : rowOffsets(alongX ? rect.height() : rect.width(), gapChunks)) {
			int[] s = lines.spans(crossMin + off);
			for (int k = 0; k < s.length; k += 2) {
				goals += s[k] == s[k + 1] ? 1 : 2;
			}
			if (goals > limit) {
				break;
			}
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
	 * Il numero di righe della scansione di {@code shape} con chunk dentro (WP-84; per un rettangolo
	 * {@link #rowCount(ChunkRect, int)}).
	 */
	public static int rowCount(ChunkShape shape, int gapChunks) {
		if (shape.isRect()) {
			return rowCount(shape.bounds(), gapChunks);
		}
		return rows(shape, gapChunks).cross.length;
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
