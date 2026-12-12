package com.teoe.map.pin;

import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;
import com.teoe.map.hide.HiddenMask;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Cosa disegnare dei pin in un frame (WP-79), Java puro: diradamento, pin sullo schermo e hit-test. Un'istanza per
 * {@link PinLayer} (quindi per vista; la minimappa usa la stessa, con lo stesso zoom), solo render thread.
 * <p>
 * <b>Posizione:</b> la punta dell'asta sta al centro del blocco segnato, nello spazio della vista
 * ({@code (b + 0,5) / 16} chunk; il Nether nell'overlay ×8, come {@link MapView#toViewSpace}).
 * <p>
 * <b>Diradamento:</b> un pin a meno di {@link #MIN_SPACING} px da uno già tenuto non si disegna né si colpisce; si
 * parte dal più recente (l'ultimo della lista dello store), quindi vince lui. Le distanze sullo schermo dipendono solo
 * dallo zoom, non dal pan: la scelta si fa una volta per <b>livello</b> ({@link #levelFor}: il più grande {@code L}
 * con {@code 2^L} ≤ pixel per chunk) su tutti i pin della vista, alla scala di {@code 2^L} px per chunk, e si tiene in
 * cache (al massimo {@link #MAX_LEVELS} livelli, gli ultimi usati) finché l'indice dello store non cambia. Allo zoom
 * attuale i pin tenuti distano quindi almeno {@code MIN_SPACING} (fino al doppio nella parte alta del livello), come i
 * goal di navigazione (WP-77), e la scelta non cambia scorrendo la mappa. A zoom lontano i pin si diradano, non
 * spariscono.
 * <p>
 * <b>Per frame:</b> i pin tenuti stanno in un {@link PinIndex} loro, con celle di circa {@link #CELL_PX} px alla scala
 * del livello; si chiedono solo le celle intorno allo schermo (e intorno al cursore per l'hit-test), quindi il costo
 * dipende dai pin tenuti vicini allo schermo, non dal totale.
 * <p>
 * <b>Grandezza</b> (WP-85, per pin dal WP-86): l'icona è grande al più {@link #ICON_SIZE} px e copre al più
 * {@link Pin#worldSize()} blocchi del mondo: allontanando lo zoom, da dove i blocchi sono troppo piccoli rimpicciolisce
 * con la mappa, come le celle ({@link #iconSize}); sotto mezzo pixel il pin non si disegna né si colpisce. Un pin con
 * {@link Pin#UNLIMITED_SIZE} (il default) è sempre grande {@code ICON_SIZE}. Un pin che al livello del diradamento
 * è sotto mezzo pixel non partecipa al diradamento, così non toglie un pin più grande vicino. La distanza minima del
 * diradamento non dipende dalla grandezza.
 */
final class PinDrawPlan {
	/** Distanza minima tra due pin disegnati, in pixel della GUI. */
	static final double MIN_SPACING = 6;
	/** Livelli tenuti in cache per vista. */
	static final int MAX_LEVELS = 4;
	static final int MIN_LEVEL = -16;
	static final int MAX_LEVEL = 6;
	/** Lato massimo dell'icona sullo schermo, in pixel della GUI. */
	static final int ICON_SIZE = 12;
	/**
	 * Dove sta la punta dell'asta nella bandierina, come frazione del lato dal bordo sinistro (1 px su 12): una
	 * bandierina grande {@code s} px va da {@code x - round(s / 12)} ({@link #iconLeft}). Dipende dal disegno della
	 * texture, non da {@link #ICON_SIZE}. Le icone delle mod (WP-80) stanno invece centrate sul blocco.
	 */
	static final double FLAG_TIP_FRACTION = 1.0 / 12;
	/** {@code log2} del lato delle celle dell'indice dei pin tenuti, in pixel alla scala del livello. */
	static final int CELL_SHIFT_PX = 6;
	/** Il lato delle celle dell'indice dei pin tenuti, in pixel alla scala del livello. */
	static final int CELL_PX = 1 << CELL_SHIFT_PX;
	/** Margine oltre il bordo dello schermo in cui un pin si cerca ancora (la sua icona può entrare nello schermo). */
	static final int MARGIN = ICON_SIZE + 4;

	private final Set<DimKey> dims;
	private @Nullable PinIndex cachedIndex;
	private @Nullable DimKey cachedSpace;
	private HiddenMask cachedHidden = HiddenMask.EMPTY;
	private final Map<Integer, Level> levels = new LinkedHashMap<>(8, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<Integer, Level> eldest) {
			return size() > MAX_LEVELS;
		}
	};
	private int levelsBuilt;

	/** Un pin sullo schermo: la punta dell'asta in {@code (x, y)}, pixel della GUI; l'icona grande {@code size} px. */
	record Placed(Pin pin, double x, double y, boolean otherDim, int size) {
	}

	/** I pin tenuti a un livello, con il loro indice. */
	record Level(int level, PinIndex kept) {
	}

	/** @param dims le dimensioni dei pin mostrati (overlay: Overworld e Nether) */
	PinDrawPlan(Set<DimKey> dims) {
		this.dims = Set.copyOf(dims);
	}

	Set<DimKey> dims() {
		return dims;
	}

	/** I livelli calcolati finora (per i test: un pan non ricalcola). */
	int levelsBuilt() {
		return levelsBuilt;
	}

	/**
	 * Il lato in pixel della GUI allo zoom {@code pixelsPerChunk} dell'icona di un pin grande al più {@code worldSize}
	 * blocchi nel mondo ({@link Pin#worldSize()}, WP-85 e WP-86): {@code worldSize} blocchi sullo schermo (arrotondato),
	 * al più {@link #ICON_SIZE}; sempre {@code ICON_SIZE} con {@link Pin#UNLIMITED_SIZE}. {@code 0} sotto mezzo pixel:
	 * il pin non si disegna né si colpisce.
	 */
	static int iconSize(double pixelsPerChunk, int worldSize) {
		if (worldSize == Pin.UNLIMITED_SIZE) {
			return ICON_SIZE;
		}
		if (!(pixelsPerChunk > 0)) {
			return 0;
		}
		double px = worldSize * pixelsPerChunk / 16;
		return px >= ICON_SIZE ? ICON_SIZE : (int) Math.round(px);
	}

	/** Il livello del diradamento per {@code pixelsPerChunk}: {@code floor(log2)}, entro {@link #MIN_LEVEL}..{@link #MAX_LEVEL}. */
	static int levelFor(double pixelsPerChunk) {
		if (!(pixelsPerChunk > 0)) {
			return MIN_LEVEL;
		}
		int l = Math.getExponent(pixelsPerChunk); // floor(log2) per i double normali
		return Math.max(MIN_LEVEL, Math.min(MAX_LEVEL, l));
	}

	/**
	 * Quanto vale un chunk di {@code dim} nello spazio della vista: 1 nella stessa dimensione, 8 per il Nether visto
	 * dall'Overworld, 1/8 al contrario; {@code NaN} se la vista non mostra {@code dim}.
	 */
	static double scaleFor(DimKey space, DimKey dim) {
		if (dim.equals(space)) {
			return 1;
		}
		if (dim.isNether() && space.equals(DimKey.OVERWORLD)) {
			return DimTransform.SCALE;
		}
		if (dim.equals(DimKey.OVERWORLD) && space.isNether()) {
			return 1.0 / DimTransform.SCALE;
		}
		return Double.NaN;
	}

	/** La punta dell'asta del pin nello spazio della vista, in chunk; {@code null} se la vista non mostra la sua dimensione. */
	static double @Nullable [] viewPos(MapView view, Pin p) {
		double s = scaleFor(view.spaceDim(), p.dim());
		if (Double.isNaN(s)) {
			return null;
		}
		return new double[] {(p.blockX() + 0.5) / 16 * s, (p.blockZ() + 0.5) / 16 * s};
	}

	/** I pin tenuti al livello {@code level} per la vista {@code view} (dalla cache, o calcolati). */
	Level level(PinIndex index, MapView view, int level) {
		return level(index, HiddenMask.EMPTY, view, level);
	}

	/**
	 * Come {@link #level(PinIndex, MapView, int)}, senza i pin nelle aree nascoste {@code hidden} (WP-108: si saltano già
	 * nel diradamento, così non tolgono i pin vicini). Un cambio delle aree ricalcola i livelli.
	 */
	Level level(PinIndex index, HiddenMask hidden, MapView view, int level) {
		if (index != cachedIndex || !view.spaceDim().equals(cachedSpace) || hidden != cachedHidden) {
			levels.clear();
			cachedIndex = index;
			cachedSpace = view.spaceDim();
			cachedHidden = hidden;
		}
		Level lv = levels.get(level);
		if (lv == null) {
			lv = new Level(level, thin(index, hidden, view.spaceDim(), level));
			levels.put(level, lv);
			levelsBuilt++;
		}
		return lv;
	}

	/**
	 * Il diradamento: dal pin più recente al più vecchio, tiene un pin se nessuno di quelli già tenuti è a meno di
	 * {@link #MIN_SPACING} px alla scala di {@code 2^level} px per chunk. Griglia di celle grandi quanto la distanza
	 * minima: basta guardare le 3 × 3 celle intorno. Un pin sotto mezzo pixel a {@code 2^level} px per chunk
	 * ({@link #iconSize} = 0, WP-86) si salta: non si vedrebbe in quasi tutto il livello e non deve togliere i pin
	 * più grandi vicini (nella parte alta del livello, sotto il pixel, sparisce un po' prima).
	 */
	private PinIndex thin(PinIndex index, HiddenMask hidden, DimKey space, int level) {
		int n = index.size();
		double levelPpc = Math.scalb(1.0, level);
		double spacing = MIN_SPACING / levelPpc; // in chunk della vista
		double inv = 1 / spacing;
		double spacing2 = spacing * spacing;
		PinIndex.LongIntTable heads = new PinIndex.LongIntTable(n);
		double[] kx = new double[n];
		double[] kz = new double[n];
		int[] next = new int[n];
		int[] keptOrder = new int[n];
		int k = 0;
		for (int o = n - 1; o >= 0; o--) {
			Pin p = index.pin(o);
			if (!dims.contains(p.dim()) || hidden.hidesBlock(p.dim(), p.blockX(), p.blockZ())) {
				continue;
			}
			double s = scaleFor(space, p.dim());
			if (Double.isNaN(s) || iconSize(levelPpc * s, p.worldSize()) == 0) {
				continue;
			}
			double vx = (p.blockX() + 0.5) / 16 * s;
			double vz = (p.blockZ() + 0.5) / 16 * s;
			int gx = (int) Math.floor(vx * inv);
			int gz = (int) Math.floor(vz * inv);
			boolean blocked = false;
			for (int dz = -1; dz <= 1 && !blocked; dz++) {
				for (int dx = -1; dx <= 1 && !blocked; dx++) {
					for (int j = heads.get(cellKey(gx + dx, gz + dz)); j >= 0; j = next[j]) {
						double ddx = kx[j] - vx;
						double ddz = kz[j] - vz;
						if (ddx * ddx + ddz * ddz < spacing2) {
							blocked = true;
							break;
						}
					}
				}
			}
			if (!blocked) {
				kx[k] = vx;
				kz[k] = vz;
				keptOrder[k] = o;
				next[k] = heads.put(cellKey(gx, gz), k);
				k++;
			}
		}
		List<Pin> kept = new ArrayList<>(k);
		for (int i = k - 1; i >= 0; i--) {
			kept.add(index.pin(keptOrder[i]));
		}
		// Celle di circa CELL_PX px allo zoom del livello: le query dello schermo e del cursore toccano poche celle con
		// pochi pin (al più ~(CELL_PX / MIN_SPACING)² tenuti per cella).
		return PinIndex.of(kept, dim -> cellShift(space, dim, level));
	}

	/**
	 * Il lato delle celle dell'indice dei pin tenuti per {@code dim} al livello {@code level}: {@code 2^shift} chunk di
	 * {@code dim} ≈ {@link #CELL_PX} px alla scala del livello.
	 */
	static int cellShift(DimKey space, DimKey dim, int level) {
		double s = scaleFor(space, dim);
		if (Double.isNaN(s)) {
			return PinIndex.DEFAULT_SHIFT;
		}
		int scaleShift = Math.getExponent(s); // 3 per il Nether nell'overlay, -3 al contrario, 0 altrimenti
		return Math.max(0, Math.min(PinIndex.MAX_SHIFT, CELL_SHIFT_PX - level - scaleShift));
	}

	private static long cellKey(int x, int z) {
		return ((long) x << 32) | (z & 0xFFFFFFFFL);
	}

	/**
	 * I pin tenuti allo zoom della camera che stanno sullo schermo (più {@link #MARGIN}), dal più vecchio al più recente
	 * (l'ordine di disegno: il più recente sopra).
	 */
	List<Placed> visible(PinIndex index, MapView view, Camera cam) {
		return visible(index, HiddenMask.EMPTY, view, cam);
	}

	/** Come {@link #visible(PinIndex, MapView, Camera)}, senza i pin nelle aree nascoste {@code hidden} (WP-108). */
	List<Placed> visible(PinIndex index, HiddenMask hidden, MapView view, Camera cam) {
		return placedIn(index, hidden, view, cam, -MARGIN, -MARGIN, cam.width() + MARGIN, cam.height() + MARGIN);
	}

	/**
	 * Il pin sotto il cursore {@code (x, y)}: tra i pin tenuti allo zoom della camera, quelli con l'icona (grande
	 * {@link #iconSize} per pin, con 1 px in più intorno, {@link #iconContains}) sotto il cursore; vince il più recente (disegnato sopra).
	 * {@code null} se non c'è.
	 */
	@Nullable Pin hitTest(PinIndex index, MapView view, Camera cam, double x, double y) {
		return hitTest(index, HiddenMask.EMPTY, view, cam, x, y);
	}

	/** Come {@link #hitTest(PinIndex, MapView, Camera, double, double)}, senza i pin nelle aree nascoste (WP-108). */
	@Nullable Pin hitTest(PinIndex index, HiddenMask hidden, MapView view, Camera cam, double x, double y) {
		List<Placed> near = placedIn(index, hidden, view, cam, x - MARGIN, y - MARGIN, x + MARGIN, y + MARGIN);
		for (int i = near.size() - 1; i >= 0; i--) {
			Placed p = near.get(i);
			if (iconContains(p.pin(), p.x(), p.y(), p.size(), x, y)) {
				return p.pin();
			}
		}
		return null;
	}

	/**
	 * {@code true} se {@code (x, y)} sta sull'icona grande {@code size} px del pin {@code pin} con la punta in
	 * {@code (px, py)}, con 1 px di tolleranza.
	 */
	static boolean iconContains(Pin pin, double px, double py, int size, double x, double y) {
		double left = iconLeft(pin, px, size);
		double top = iconTop(pin, py, size);
		return x >= left - 1 && x < left + size + 1 && y >= top - 1 && y < top + size + 1;
	}

	/**
	 * Il bordo sinistro dell'icona grande {@code size} px del pin con la punta in {@code px}: la bandierina ha la punta
	 * dell'asta a {@link #FLAG_TIP_FRACTION} del lato dal bordo; un pin con un'icona della mod
	 * ({@link Pin#icon()}, WP-80) sta centrato sul blocco, anche quando la sua texture manca e si disegna la bandierina
	 * (la forma dipende solo dal pin, non dal caricamento).
	 */
	static int iconLeft(Pin pin, double px, int size) {
		int offset = pin.icon() == null ? (int) Math.round(size * FLAG_TIP_FRACTION) : size / 2;
		return (int) Math.round(px) - offset;
	}

	/** Il bordo in alto dell'icona grande {@code size} px: sopra il blocco la bandierina, centrata l'icona di una mod. */
	static int iconTop(Pin pin, double py, int size) {
		return (int) Math.round(py) - (pin.icon() == null ? size : size / 2);
	}

	/** I pin tenuti con la punta nel rettangolo dello schermo {@code [x0, x1] × [y0, y1]}, in ordine di disegno. */
	private List<Placed> placedIn(PinIndex index, HiddenMask hidden, MapView view, Camera cam, double x0, double y0,
			double x1, double y1) {
		if (index.size() == 0) {
			return List.of();
		}
		Level lv = level(index, hidden, view, levelFor(cam.pixelsPerChunk()));
		PinIndex kept = lv.kept();
		DimKey space = view.spaceDim();
		double vx0 = cam.screenToChunkX(x0);
		double vx1 = cam.screenToChunkX(x1);
		double vz0 = cam.screenToChunkZ(y0);
		double vz1 = cam.screenToChunkZ(y1);
		int[] all = new int[0];
		for (DimKey dim : dims) {
			double s = scaleFor(space, dim);
			if (Double.isNaN(s)) {
				continue;
			}
			int[] found = kept.query(dim, toChunk(vx0 / s), toChunk(vz0 / s), toChunk(vx1 / s), toChunk(vz1 / s));
			if (found.length > 0) {
				all = all.length == 0 ? found : concat(all, found);
			}
		}
		if (all.length == 0) {
			return List.of();
		}
		if (dims.size() > 1) {
			Arrays.sort(all); // più dimensioni: ordine di disegno comune
		}
		List<Placed> out = new ArrayList<>(all.length);
		for (int o : all) {
			Pin p = kept.pin(o);
			double s = scaleFor(space, p.dim());
			double sx = cam.chunkToScreenX((p.blockX() + 0.5) / 16 * s);
			double sy = cam.chunkToScreenZ((p.blockZ() + 0.5) / 16 * s);
			int size = iconSize(cam.pixelsPerChunk() * s, p.worldSize()); // 0: né disegno né hit-test
			if (size > 0 && sx >= x0 && sx <= x1 && sy >= y0 && sy <= y1) {
				out.add(new Placed(p, sx, sy, !p.dim().equals(space), size));
			}
		}
		return out;
	}

	/** Un chunk (con {@code floor}), entro i limiti di un {@code int}. */
	private static int toChunk(double c) {
		return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, Math.floor(c)));
	}

	private static int[] concat(int[] a, int[] b) {
		int[] out = Arrays.copyOf(a, a.length + b.length);
		System.arraycopy(b, 0, out, a.length, b.length);
		return out;
	}
}
