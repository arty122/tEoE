package com.teoe.map.nav;

import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimTransform;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;
import com.teoe.map.nav.plan.TrailGapFiller;
import com.teoe.map.nav.plan.TrailGrid;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.MaskTile;
import com.teoe.map.storage.StateTile;
import com.teoe.map.storage.TileSnapshot;
import com.teoe.map.view.MapView;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * La lettura delle trail del Nether di un'area (WP-19) nella {@link TrailGrid} di {@link
 * com.teoe.map.nav.plan.TrailLinePlanner}, <b>un tile alla volta</b> come {@code select.ScreenshotRenderer}: Java
 * puro, gira sul thread di IO, dove {@link DimensionStore#loadTile} legge subito; si leggono solo i tile con
 * {@link DimensionStore#hasTile}.
 * <ul>
 * <li><b>Area:</b> nella vista Nether il rettangolo selezionato; nell'overlay (spazio Overworld) i chunk del Nether che
 * coprono la selezione ({@code ÷ 8}, {@link #netherRect}), così le due viste danno la stessa griglia.</li>
 * <li><b>Livello</b> ({@link #levelFor}): 0 se la griglia sta in {@link TrailGrid#MAX_CELLS} celle; altrimenti il
 * livello più alto con la cella non più larga di {@code max(1, gap / 8)} chunk del Nether (i {@code gap} chunk
 * dell'Overworld tra due linee del planner), se lì ci sta; se non ci sta nemmeno lì, o quel livello è 0, l'area si
 * rifiuta.</li>
 * <li><b>Bersaglio:</b> al livello 0 una cella con uno degli stati di {@code navTrailStates}; ai livelli ≥ 1 una
 * cella il cui bitmask ha uno di quegli stati.</li>
 * <li><b>Chunk NEW</b> (esclusione del bordo, {@code navTrailEdgeExclusion} = N &gt; 0): si leggono anche le celle
 * NEW (al livello 0 lo stato {@code NEW}, ai livelli ≥ 1 una cella il cui bitmask ha il bit di {@code NEW}), nel
 * rettangolo e in un margine di {@code ceil(N / 2^L)} celle intorno, che conta nel limite di celle; i bersagli restano
 * quelli del rettangolo. L'esclusione si applica dopo la lettura con {@link TrailGrid#excludeNearNew}. Contano come
 * NEW anche i chunk {@code SOFT_OLD} (caricati da poco, WP-26), salvo quando sono tra gli stati delle trail. Le
 * stesse celle, nel solo rettangolo, si leggono anche senza esclusione: servono alla stima dell'angolo delle linee
 * (WP-65, {@link TrailGrid#setSeenNew}).</li>
 * <li><b>Riempimento dei buchi</b> (WP-27, {@code navTrailFill}): solo al livello 0, le celle del rettangolo sono anche
 * l'ingresso di {@link TrailGapFiller} ({@link #fillCells}): {@code OLD} e {@code SOFT_OLD} sono sorgenti OLD,
 * {@code OLD_GEN} sorgente OLD_GEN (WP-104: una OLD che dà l'etichetta pre-1.12), {@code NEW} sorgente NEW,
 * indipendentemente da {@code navTrailStates}. Gli stati delle trail decidono invece quali OLD presunte diventano
 * bersagli ({@link #fillOldTargets}, {@link #fillGenTargets}): con {@code OLD} e {@code OLD_GEN} tutte, come prima del
 * WP-104.</li>
 * <li><b>Poligono</b> (WP-84, {@link Mask}): la griglia è quella del rettangolo che lo contiene, come oggi; le celle fuori
 * dal poligono (centro della cella fuori, {@link ChunkShape#cellSpans}) non sono bersagli né ingresso del riempimento:
 * contano vuote, come fuori dal rettangolo. Anche le celle presunte del riempimento fuori dal poligono si tolgono
 * ({@link #maskFill}). Le celle NEW invece si leggono come prima, anche fuori dal poligono: escludono il bordo e servono
 * alla stima dell'angolo come i chunk NEW appena fuori dalla selezione rettangolare.</li>
 * </ul>
 * Non thread-safe: si usa da un thread alla volta (il thread di IO, tile dopo tile).
 */
final class TrailGridReader {
	/**
	 * La forma di una selezione a poligono (WP-84) per la lettura delle trail: la forma nello spazio della vista e lo
	 * spostamento delle celle del Nether in quello spazio ({@code 0} nella vista Nether, {@code 3} nell'overlay, dove un
	 * chunk del Nether copre 8 × 8 chunk dell'Overworld). Al livello {@code L} una cella del Nether è dentro se lo è la
	 * cella di {@code 2^(L + extraShift)} chunk della vista con le stesse coordinate. Immutabile.
	 */
	record Mask(ChunkShape shape, int extraShift) {
		Mask {
			Objects.requireNonNull(shape, "shape");
			if (extraShift != 0 && extraShift != 3) {
				throw new IllegalArgumentException("extraShift 0 o 3: " + extraShift);
			}
		}

		/** La maschera della forma {@code shape} selezionata nella vista {@code view}; {@code null} per un rettangolo. */
		static @Nullable Mask of(MapView view, ChunkShape shape) {
			if (shape.isRect()) {
				return null;
			}
			return new Mask(shape, view.spaceDim().isNether() ? 0 : 3);
		}

		/** Gli intervalli delle celle dentro sulla riga {@code cellZ} delle celle del livello {@code level}. */
		int[] spans(int cellZ, int level) {
			return shape.cellSpans(cellZ, level + extraShift);
		}
	}


	private final DimensionStore store;
	private final ChunkRect rect;
	private final int level;
	private final TrailGrid grid;
	private final List<TileKey> tiles;
	/** Al livello 0: gli id degli stati bersaglio. */
	private final boolean[] targetIds = new boolean[16];
	/** Ai livelli ≥ 1: i bit degli stati bersaglio. */
	private final int targetMask;
	/** Al livello 0: gli id degli stati che escludono il bordo (NEW, e SOFT_OLD se non è un bersaglio). */
	private final boolean[] edgeIds = new boolean[16];
	/** Ai livelli ≥ 1: i bit degli stati che escludono il bordo. */
	private final int edgeMask;
	/** L'esclusione del bordo in chunk del Nether ({@code navTrailEdgeExclusion}). */
	private final int edgeChunks;
	/** Al livello 0: la classe di {@link TrailGapFiller} di ogni id di stato. */
	private static final byte[] FILL_CLASS = fillClasses();
	/** L'ingresso del riempimento dei buchi (WP-27); {@code null} senza {@code navTrailFill}. */
	private final TrailGapFiller.@Nullable Cells fillCells;
	/** Il poligono della selezione (WP-84); {@code null} = tutto il rettangolo. */
	private final @Nullable Mask mask;
	/** Gli intervalli della maschera per le righe del tile corrente (WP-84), dalla riga {@link #maskRowsFrom}. */
	private final int[][] maskRows = new int[Lod.TILE_SIZE][];
	private int maskRowsFrom = Integer.MIN_VALUE;
	private int read;

	/**
	 * @param store  i dati del Nether
	 * @param rect   l'area in chunk del Nether
	 * @param level  il livello da leggere (da {@link #levelFor})
	 * @param states gli stati delle trail ({@code navTrailStates}), non vuoti
	 */
	TrailGridReader(DimensionStore store, ChunkRect rect, int level, Collection<CellState> states) {
		this(store, rect, level, states, 0);
	}

	/**
	 * @param store      i dati del Nether
	 * @param rect       l'area in chunk del Nether
	 * @param level      il livello da leggere (da {@link #levelFor(ChunkRect, int, int)})
	 * @param states     gli stati delle trail ({@code navTrailStates}), non vuoti
	 * @param edgeChunks l'esclusione del bordo in chunk del Nether ({@code navTrailEdgeExclusion}), 0 = nessuna: con
	 *                   {@code N > 0} si leggono anche le celle NEW, con un margine di {@link #marginCells} celle
	 */
	TrailGridReader(DimensionStore store, ChunkRect rect, int level, Collection<CellState> states, int edgeChunks) {
		this(store, rect, level, states, edgeChunks, false);
	}

	/**
	 * Come {@link #TrailGridReader(DimensionStore, ChunkRect, int, Collection, int)}; con {@code fill} (WP-27,
	 * {@code navTrailFill}) si leggono anche le classi per {@link TrailGapFiller} ({@link #fillCells}).
	 *
	 * @throws IllegalArgumentException se {@code fill} e {@code level} non è 0
	 */
	TrailGridReader(DimensionStore store, ChunkRect rect, int level, Collection<CellState> states, int edgeChunks,
			boolean fill) {
		this(store, rect, null, level, states, edgeChunks, fill);
	}

	/**
	 * Come {@link #TrailGridReader(DimensionStore, ChunkRect, int, Collection, int, boolean)}, con le celle fuori da
	 * {@code polygon} (WP-84, il poligono della selezione; {@code null} = nessuna maschera) vuote per i bersagli e il
	 * riempimento.
	 */
	TrailGridReader(DimensionStore store, ChunkRect rect, @Nullable Mask polygon, int level, Collection<CellState> states,
			int edgeChunks, boolean fill) {
		this.mask = polygon;
		if (fill && level != 0) {
			throw new IllegalArgumentException("il riempimento dei buchi richiede il livello 0: " + level);
		}
		this.store = Objects.requireNonNull(store, "store");
		this.rect = Objects.requireNonNull(rect, "rect");
		this.level = level;
		this.edgeChunks = edgeChunks;
		int margin = TrailGrid.marginCells(edgeChunks, level);
		this.grid = TrailGrid.covering(rect, level, margin);
		this.fillCells = fill ? new TrailGapFiller.Cells(grid.width(), grid.height()) : null;
		int mask = 0;
		for (CellState s : states) {
			if (s != CellState.EMPTY) {
				targetIds[s.id()] = true;
				mask |= s.bit();
			}
		}
		this.targetMask = mask;
		// NEW esclude sempre (come prima del WP-26); SOFT_OLD solo se non è un bersaglio, altrimenti si escluderebbe da sé.
		edgeIds[CellState.NEW.id()] = true;
		int edge = CellState.NEW.bit();
		if (!targetIds[CellState.SOFT_OLD.id()]) {
			edgeIds[CellState.SOFT_OLD.id()] = true;
			edge |= CellState.SOFT_OLD.bit();
		}
		this.edgeMask = edge;
		this.tiles = new ArrayList<>();
		int m = margin << level; // il margine in chunk del Nether, allineato alle celle del livello
		ChunkRect withMargin = m == 0 ? rect
				: new ChunkRect(rect.minX() - m, rect.minZ() - m, rect.maxX() + m, rect.maxZ() + m);
		for (TileKey key : withMargin.tilesAt(level)) {
			if (store.hasTile(key)) {
				tiles.add(key);
			}
		}
	}

	/**
	 * Il rettangolo in chunk del Nether di una selezione: nella vista Nether quello selezionato; nella vista overlay
	 * (spazio Overworld) i chunk del Nether che coprono i chunk Overworld selezionati.
	 */
	static ChunkRect netherRect(MapView view, ChunkRect rectInViewSpace) {
		if (view.spaceDim().isNether()) {
			return rectInViewSpace;
		}
		return new ChunkRect(DimTransform.overworldToNether(rectInViewSpace.minX()),
				DimTransform.overworldToNether(rectInViewSpace.minZ()),
				DimTransform.overworldToNether(rectInViewSpace.maxX()),
				DimTransform.overworldToNether(rectInViewSpace.maxZ()));
	}

	/** I chunk dell'Overworld coperti da {@code netherRect} (×8). */
	static ChunkRect overworldRect(ChunkRect netherRect) {
		return new ChunkRect(Math.multiplyExact(netherRect.minX(), DimTransform.SCALE),
				Math.multiplyExact(netherRect.minZ(), DimTransform.SCALE),
				Math.multiplyExact(netherRect.maxX(), DimTransform.SCALE) + DimTransform.SCALE - 1,
				Math.multiplyExact(netherRect.maxZ(), DimTransform.SCALE) + DimTransform.SCALE - 1);
	}

	/**
	 * Il livello a cui leggere {@code netherRect} con linee distanti {@code gapChunks} chunk dell'Overworld: 0 se ci sta
	 * in {@link TrailGrid#MAX_CELLS} celle, altrimenti il livello {@code L ≥ 1} più alto con {@code 2^L ≤ gap / 8} (la
	 * cella non supera la distanza tra due linee) se lì ci sta; {@code -1} se l'area è troppo grande.
	 */
	static int levelFor(ChunkRect netherRect, int gapChunks) {
		return levelFor(netherRect, gapChunks, 0);
	}

	/**
	 * Come {@link #levelFor(ChunkRect, int)}, ma il limite di celle conta anche il margine dell'esclusione del bordo
	 * ({@code edgeChunks} chunk del Nether, {@link #marginCells} celle per lato al livello scelto).
	 */
	static int levelFor(ChunkRect netherRect, int gapChunks, int edgeChunks) {
		if (fits(netherRect, 0, edgeChunks)) {
			return 0;
		}
		int cell = Math.max(1, gapChunks / DimTransform.SCALE);
		int level = Math.min(Lod.MAX_LEVEL, 31 - Integer.numberOfLeadingZeros(cell)); // floor(log2)
		return level > 0 && fits(netherRect, level, edgeChunks) ? level : -1;
	}

	private static boolean fits(ChunkRect rect, int level, int edgeChunks) {
		long m = 2L * TrailGrid.marginCells(edgeChunks, level);
		long w = (long) (rect.maxX() >> level) - (rect.minX() >> level) + 1;
		long h = (long) (rect.maxZ() >> level) - (rect.minZ() >> level) + 1;
		return TrailGrid.fits(w, h) && TrailGrid.fits(w + m, h + m);
	}

	/**
	 * Il margine in celle del livello {@code level} per un'esclusione di {@code edgeChunks} chunk del Nether:
	 * {@code ceil(N / 2^L)}.
	 */
	static int marginCells(int edgeChunks, int level) {
		return TrailGrid.marginCells(edgeChunks, level);
	}

	/** L'esclusione del bordo in chunk del Nether. */
	int edgeChunks() {
		return edgeChunks;
	}

	/** L'esclusione del bordo in celle del livello ({@link #marginCells}): i passi di {@link TrailGrid#excludeNearNew}. */
	int edgeCells() {
		return grid.margin();
	}

	ChunkRect rect() {
		return rect;
	}

	int level() {
		return level;
	}

	/** I tile da leggere (quelli con dati nell'indice). */
	int tiles() {
		return tiles.size();
	}

	/** I tile già letti. */
	int read() {
		return read;
	}

	boolean done() {
		return read >= tiles.size();
	}

	/** Legge il prossimo tile (sul thread di IO) e ne segna le celle bersaglio nella griglia. */
	void readNext() {
		TileKey key = tiles.get(read++);
		TileSnapshot t = store.loadTile(key).join();
		if (t.isEmpty()) {
			return;
		}
		// celle del tile dentro la griglia, in coordinate del livello
		int tx0 = key.x() << Lod.TILE_SHIFT;
		int tz0 = key.z() << Lod.TILE_SHIFT;
		int m = grid.margin();
		int gx0 = grid.originX();
		int gz0 = grid.originZ();
		int gx1 = gx0 + grid.width() - 1;
		int gz1 = gz0 + grid.height() - 1;
		int x0 = Math.max(gx0 - m, tx0);
		int x1 = Math.min(gx1 + m, tx0 + Lod.TILE_SIZE - 1);
		int z0 = Math.max(gz0 - m, tz0);
		int z1 = Math.min(gz1 + m, tz0 + Lod.TILE_SIZE - 1);
		StateTile st = t instanceof StateTile s ? s : null;
		MaskTile mt = st == null ? (MaskTile) t : null;
		for (int z = z0; z <= z1; z++) {
			int row = (z - tz0) << Lod.TILE_SHIFT;
			boolean rowInside = z >= gz0 && z <= gz1;
			int[] spans = rowInside && this.mask != null ? maskRow(tz0, z) : null;
			int k = 0; // l'intervallo della maschera da cui cercare: x cresce
			for (int x = x0; x <= x1; x++) {
				int i = row | (x - tx0);
				int id = st != null ? st.stateId(i) : 0;
				int mask = mt != null ? mt.mask(i) : 0;
				// bersaglio solo nel rettangolo, NEW anche nel margine
				boolean inside = rowInside && x >= gx0 && x <= gx1;
				if (inside && spans != null) {
					while (k < spans.length && spans[k + 1] < x) {
						k += 2;
					}
					inside = k < spans.length && spans[k] <= x; // WP-84: fuori dal poligono conta vuota
				}
				if (inside && (st != null ? targetIds[id] : (mask & targetMask) != 0)) {
					grid.set(x - gx0, z - gz0);
				}
				if (inside && fillCells != null && st != null && FILL_CLASS[id] != TrailGapFiller.EMPTY) {
					fillCells.set(x - gx0, z - gz0, FILL_CLASS[id]);
				}
				if (st != null ? edgeIds[id] : (mask & edgeMask) != 0) {
					if (m > 0) {
						grid.setNew(x - gx0, z - gz0);
					} else {
						grid.setSeenNew(x - gx0, z - gz0); // senza margine si leggono solo le celle del rettangolo
					}
				}
			}
		}
	}

	/** Gli intervalli della maschera della riga di celle {@code z} del tile che parte dalla riga {@code tz0}. */
	private int[] maskRow(int tz0, int z) {
		if (maskRowsFrom != tz0) {
			maskRowsFrom = tz0;
			Arrays.fill(maskRows, null);
		}
		int r = z - tz0;
		int[] s = maskRows[r];
		if (s == null) {
			s = Objects.requireNonNull(mask).spans(z, level);
			maskRows[r] = s;
		}
		return s;
	}

	/** Il poligono della selezione (WP-84); {@code null} senza. */
	@Nullable Mask mask() {
		return mask;
	}

	/**
	 * Le celle presunte di {@code fill} (sulla griglia letta) senza quelle fuori dal poligono (WP-84): il riempimento
	 * chiude anche le concavità del poligono, fuori dalla selezione. Senza poligono {@code fill} così com'è.
	 */
	TrailGapFiller.Result maskFill(TrailGapFiller.Result fill) {
		if (mask == null) {
			return fill;
		}
		long[] old = fill.oldBits().clone();
		long[] nb = fill.newBits().clone();
		long[] gen = fill.genBits().clone();
		int wpr = fill.wordsPerRow();
		long oldCount = 0;
		long newCount = 0;
		long genCount = 0;
		for (int z = 0; z < fill.height(); z++) {
			long[] keep = rowMask(mask.spans(grid.originZ() + z, level), grid.originX(), fill.width(), wpr);
			int base = z * wpr;
			for (int w = 0; w < wpr; w++) {
				old[base + w] &= keep[w];
				nb[base + w] &= keep[w];
				gen[base + w] &= keep[w];
				oldCount += Long.bitCount(old[base + w]);
				newCount += Long.bitCount(nb[base + w]);
				genCount += Long.bitCount(gen[base + w]);
			}
		}
		return new TrailGapFiller.Result(fill.width(), fill.height(), fill.angle(), fill.area(), old, nb, oldCount,
				newCount, fill.nanos(), fill.mode(), fill.bridged(), gen, genCount);
	}

	/** I bit delle colonne {@code 0..width-1} (relative a {@code originX}) dentro gli intervalli assoluti {@code spans}. */
	static long[] rowMask(int[] spans, int originX, int width, int wordsPerRow) {
		long[] bits = new long[wordsPerRow];
		for (int i = 0; i < spans.length; i += 2) {
			long from = Math.max(0, (long) spans[i] - originX);
			long to = Math.min(width - 1L, (long) spans[i + 1] - originX);
			for (long x = from; x <= to; x++) {
				bits[(int) (x >>> 6)] |= 1L << x;
			}
		}
		return bits;
	}

	/** La griglia letta (completa quando {@link #done()}). */
	TrailGrid grid() {
		return grid;
	}

	/**
	 * L'ingresso del riempimento dei buchi (WP-27), con le stesse celle della griglia (completo quando {@link #done()});
	 * {@code null} senza {@code navTrailFill}.
	 */
	TrailGapFiller.@Nullable Cells fillCells() {
		return fillCells;
	}

	/**
	 * {@code true} se le OLD presunte non pre-1.12 diventano bersagli (WP-104): {@code OLD} o {@code SOFT_OLD} tra gli
	 * stati delle trail (le sorgenti di quelle celle).
	 */
	boolean fillOldTargets() {
		return targetIds[CellState.OLD.id()] || targetIds[CellState.SOFT_OLD.id()];
	}

	/** {@code true} se le OLD presunte pre-1.12 diventano bersagli (WP-104): {@code OLD_GEN} tra gli stati delle trail. */
	boolean fillGenTargets() {
		return targetIds[CellState.OLD_GEN.id()];
	}

	/** La classe del riempimento per id di stato: OLD e SOFT_OLD → OLD, OLD_GEN → OLD_GEN, NEW → NEW, il resto EMPTY. */
	private static byte[] fillClasses() {
		byte[] c = new byte[16];
		c[CellState.OLD.id()] = TrailGapFiller.OLD;
		c[CellState.OLD_GEN.id()] = TrailGapFiller.OLD_GEN;
		c[CellState.SOFT_OLD.id()] = TrailGapFiller.OLD;
		c[CellState.NEW.id()] = TrailGapFiller.NEW;
		return c;
	}
}
