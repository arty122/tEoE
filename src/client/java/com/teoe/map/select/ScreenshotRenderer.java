package com.teoe.map.select;

import com.teoe.map.blocks.BlockPixels;
import com.teoe.map.blocks.BlockTile;
import com.teoe.map.blocks.BlockTiles;
import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;
import com.teoe.map.hide.HiddenMask;
import com.teoe.map.render.ChunkLayerStyle;
import com.teoe.map.render.ColorPalette;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.MaskTile;
import com.teoe.map.storage.StateTile;
import com.teoe.map.storage.TileSnapshot;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Composizione di uno screenshot dai dati (SPEC §10), una <b>striscia</b> alla volta: le righe di celle di una riga di
 * tile della vista (al massimo 256). Java puro, gira sul thread di IO: i tile si leggono con
 * {@link DimensionStore#loadTile} (dal thread di IO la lettura è immediata), mai dalla cache delle texture.
 * <p>
 * <b>Composizione:</b> i layer chunk della vista dal basso verso l'alto, con la loro geometria
 * ({@link ChunkLayerStyle#dataLevel}, ×8 per il Nether nell'overlay), i colori della {@link ColorPalette} e l'alpha del
 * layer, fusi con "source over" su uno sfondo trasparente. Un layer con {@code inset < 1} (le tracce dell'Overworld
 * nell'overlay) a 1 pixel per cella non può mostrare il ritaglio: la cella si disegna intera e opaca (alpha del
 * layer), come fa lo shader della mappa sotto i 3 pixel per cella (SPEC §7.3).
 * <p>
 * <b>Scala sotto 0</b> (WP-129, più pixel per chunk): dati L0, ogni cella ripetuta sui suoi pixel; da 3 pixel per cella
 * in su le celle con {@code inset < 1} si ritagliano con la stessa regola dello shader ({@link #insetPixels}). Maschera
 * e aree nascoste si decidono sempre per chunk.
 * <p>
 * <b>Blocchi dei chunk mappati</b> (WP-129, {@link Blocks}): opachi, subito sopra le celle della loro dimensione, dal
 * tile {@code B(4 + scala)} che ha un pixel per pixel dell'immagine, con velo e aree nascoste di {@link BlockPixels}.
 * Non catturato = trasparente. Oltre l'ultimo livello dei blocchi restano le celle, come sulla mappa.
 * <p>
 * <b>Memoria:</b> un buffer di {@code larghezza × 256} pixel e, per ogni layer, i tile della riga di tile corrente
 * (al massimo {@code larghezza / 256 + 1}); dei blocchi un tile alla volta. Non thread-safe.
 * <p>
 * <b>Maschera</b> (WP-84, selezione a poligono): con una forma i pixel delle celle fuori sono trasparenti; una cella
 * del livello dell'immagine è dentro se il suo centro è dentro ({@link ChunkShape#cellSpans}, una riga di intervalli
 * per riga di pixel). La forma è immutabile: si legge dal thread di IO. Senza forma (selezione rettangolare) nulla
 * cambia.
 * <p>
 * <b>Aree nascoste</b> (WP-108): ogni layer salta le sue celle nascoste ({@link HiddenMask#maskTile} della sua
 * dimensione e del suo livello dei dati, una bitmask per tile letto), come le texture della mappa: nell'overlay le
 * celle del Nether e dell'Overworld spariscono ognuna con la sua regola, così l'immagine è quella della mappa.
 * <p>
 * <b>Marker</b> (WP-81): checkpoint e pin ({@link ScreenshotMarkers}, immutabili) si disegnano sopra ogni striscia,
 * dopo i chunk e la maschera, così un marker sul bordo del poligono non si taglia.
 */
public final class ScreenshotRenderer {
	/**
	 * I blocchi mappati di una dimensione.
	 *
	 * @param mapColors i colori ARGB dei 256 valori di un pixel
	 */
	public record Blocks(BlockTiles tiles, int[] mapColors) {
	}

	/**
	 * Un layer chunk da comporre: la dimensione dei dati, il suo stile, lo store da cui leggere e i blocchi da disegnare
	 * sopra le sue celle ({@code null} = nessuno; solo se dati e vista hanno gli stessi chunk).
	 */
	public record Layer(DimKey dim, ChunkLayerStyle style, DimensionStore store, @Nullable Blocks blocks) {
		public Layer {
			Objects.requireNonNull(dim, "dim");
			Objects.requireNonNull(style, "style");
			Objects.requireNonNull(store, "store");
			if (blocks != null && style.scaleShift() != 0) {
				throw new IllegalArgumentException("Blocchi con coordScale " + style.coordScale());
			}
		}

		public Layer(DimKey dim, ChunkLayerStyle style, DimensionStore store) {
			this(dim, style, store, null);
		}
	}

	private final ScreenshotPlan plan;
	private final LayerState[] layers;
	/** I blocchi sopra le celle di {@link #layers}; {@code null} dove non ce ne sono. */
	private final @Nullable BlocksState[] blocks;
	private final int firstTileZ;
	private final int strips;
	private final int[] buffer;
	private final @Nullable ChunkShape mask;
	private final ScreenshotMarkers markers;

	public ScreenshotRenderer(ScreenshotPlan plan, List<Layer> layers, ColorPalette palette) {
		this(plan, layers, palette, null);
	}

	/**
	 * Come {@link #ScreenshotRenderer(ScreenshotPlan, List, ColorPalette, ChunkShape, ScreenshotMarkers)}, senza
	 * marker.
	 */
	public ScreenshotRenderer(ScreenshotPlan plan, List<Layer> layers, ColorPalette palette,
			@Nullable ChunkShape mask) {
		this(plan, layers, palette, mask, ScreenshotMarkers.EMPTY);
	}

	/**
	 * Come {@link #ScreenshotRenderer(ScreenshotPlan, List, ColorPalette)}, con le celle fuori da {@code mask} (nello
	 * spazio della vista; {@code null} = nessuna maschera) trasparenti (WP-84) e i {@code markers} sopra (WP-81).
	 */
	public ScreenshotRenderer(ScreenshotPlan plan, List<Layer> layers, ColorPalette palette,
			@Nullable ChunkShape mask, ScreenshotMarkers markers) {
		this(plan, layers, palette, mask, markers, HiddenMask.EMPTY);
	}

	/**
	 * Come {@link #ScreenshotRenderer(ScreenshotPlan, List, ColorPalette, ChunkShape, ScreenshotMarkers)}, con le celle
	 * delle aree nascoste {@code hidden} trasparenti (WP-108; immutabile: si legge dal thread di IO).
	 */
	public ScreenshotRenderer(ScreenshotPlan plan, List<Layer> layers, ColorPalette palette,
			@Nullable ChunkShape mask, ScreenshotMarkers markers, HiddenMask hidden) {
		Objects.requireNonNull(hidden, "hidden");
		this.plan = Objects.requireNonNull(plan);
		this.mask = mask;
		this.markers = Objects.requireNonNull(markers, "markers");
		this.layers = new LayerState[layers.size()];
		this.blocks = new BlocksState[layers.size()];
		for (int i = 0; i < layers.size(); i++) {
			this.layers[i] = new LayerState(layers.get(i), plan, palette, hidden);
			if (layers.get(i).blocks() != null && plan.scale() - ScreenshotPlan.BLOCK_SCALE < BlockTile.LEVELS) {
				blocks[i] = new BlocksState(layers.get(i), plan, palette, hidden);
			}
		}
		this.firstTileZ = plan.cellMinZ() >> Lod.TILE_SHIFT;
		this.strips = (plan.cellMaxZ() >> Lod.TILE_SHIFT) - firstTileZ + 1;
		this.buffer = new int[Math.multiplyExact(plan.width(), Math.min(plan.height(), Lod.TILE_SIZE))];
	}

	public ScreenshotPlan plan() {
		return plan;
	}

	/** Numero di strisce: le righe di tile della vista toccate dall'immagine. */
	public int strips() {
		return strips;
	}

	/** Compone la striscia {@code index} (0..{@link #strips()}−1, in ordine) e ne scrive le righe in {@code out}. */
	public void renderStrip(int index, StreamingPngWriter out) throws IOException {
		Objects.checkIndex(index, strips);
		int tileZ = firstTileZ + index;
		int z0 = Math.max(plan.cellMinZ(), tileZ << Lod.TILE_SHIFT);
		int z1 = Math.min(plan.cellMaxZ(), (tileZ << Lod.TILE_SHIFT) + Lod.TILE_SIZE - 1);
		int width = plan.width();
		int rows = z1 - z0 + 1;
		int[] buf = buffer;
		Arrays.fill(buf, 0, width * rows, 0);
		for (int i = 0; i < layers.length; i++) {
			layers[i].compose(buf, z0, z1);
			if (blocks[i] != null) {
				blocks[i].compose(buf, z0, z1);
			}
		}
		if (mask != null) {
			for (int r = 0; r < rows; r++) {
				clearOutside(buf, r * width, mask.cellSpans(z0 + r >> plan.cellShift(), plan.level()));
			}
		}
		markers.draw(buf, width, z0 - plan.cellMinZ(), rows);
		for (int r = 0; r < rows; r++) {
			out.writeRow(buf, r * width);
		}
	}

	/** Rende trasparenti i pixel della riga che parte da {@code off} fuori dagli intervalli di celle {@code spans}. */
	private void clearOutside(int[] buf, int off, int[] spans) {
		int width = plan.width();
		int cellMinX = plan.cellMinX();
		int s = plan.cellShift();
		int from = 0; // il primo pixel non ancora controllato
		for (int i = 0; i < spans.length && from < width; i += 2) {
			int a = (int) Math.clamp(((long) spans[i] << s) - cellMinX, 0, width);
			int b = (int) Math.clamp(((long) spans[i + 1] + 1 << s) - cellMinX, 0, width);
			if (a > from) {
				Arrays.fill(buf, off + from, off + a, 0);
			}
			from = Math.max(from, b);
		}
		if (from < width) {
			Arrays.fill(buf, off + from, off + width, 0);
		}
	}

	/** "Source over" di due colori ARGB non premoltiplicati. */
	static int over(int src, int dst) {
		int sa = src >>> 24;
		if (sa == 255 || dst == 0) {
			return src;
		}
		if (sa == 0) {
			return dst;
		}
		int da = dst >>> 24;
		int dw = da * (255 - sa); // peso del fondo, scala 255²
		int sw = sa * 255;
		int ow = sw + dw;
		int r = (((src >>> 16) & 0xFF) * sw + ((dst >>> 16) & 0xFF) * dw + ow / 2) / ow;
		int g = (((src >>> 8) & 0xFF) * sw + ((dst >>> 8) & 0xFF) * dw + ow / 2) / ow;
		int b = ((src & 0xFF) * sw + (dst & 0xFF) * dw + ow / 2) / ow;
		int a = (ow + 127) / 255;
		return (a << 24) | (r << 16) | (g << 8) | b;
	}

	/**
	 * Colore di una cella del layer: l'alpha della palette moltiplicato per quello del layer, oppure, se
	 * {@code opaque}, solo quello del layer (celle di 1 pixel delle tracce). {@code 0} resta trasparente.
	 */
	static int layerColor(int argb, float layerAlpha, boolean opaque) {
		int a = argb >>> 24;
		if (a == 0) {
			return 0;
		}
		int la = Math.round(layerAlpha * 255);
		int out = opaque ? la : (a * la + 127) / 255;
		return out == 0 ? 0 : (out << 24) | (argb & 0xFFFFFF);
	}

	/**
	 * Quali degli {@code n} pixel di una cella, su un asse, si disegnano con l'{@code inset} dato: la regola dello shader
	 * {@code tile_inset} (il pixel resta se la sua impronta tocca il quadrato centrale).
	 */
	static boolean[] insetPixels(int n, float inset) {
		boolean[] out = new boolean[n];
		for (int i = 0; i < n; i++) {
			float dist = Math.abs((i + 0.5f) / n - 0.5f);
			out[i] = dist - 0.5f / n < inset * 0.5f;
		}
		return out;
	}

	/** Stato di un layer durante la generazione: tabelle dei colori e tile della riga di tile corrente. */
	private static final class LayerState {
		private final DimensionStore store;
		private final DimKey dim;
		private final HiddenMask hidden;
		private final int dataLevel;
		/** Cella dei dati = pixel della griglia della scala {@code >> shift}. */
		private final int shift;
		/** I pixel di una cella da disegnare, su ogni asse; {@code null} = tutti. */
		private final boolean @Nullable [] inset;
		private final int[] colors;
		private final int tileMinX;
		private final TileSnapshot[] tiles;
		/** Le celle nascoste dei tile di {@link #tiles} ({@code null} = nessuna). */
		private final long[][] hiddenCells;
		private final int cellMinX;
		private final int width;
		private int loadedTileZ = Integer.MIN_VALUE;
		private boolean anyTile;

		LayerState(Layer layer, ScreenshotPlan plan, ColorPalette palette, HiddenMask hidden) {
			this.store = layer.store();
			this.dim = layer.dim();
			this.hidden = hidden;
			ChunkLayerStyle style = layer.style();
			this.dataLevel = style.dataLevel(plan.level());
			this.shift = style.scaleShift() + dataLevel - plan.scale();
			this.cellMinX = plan.cellMinX();
			this.width = plan.width();
			boolean thin = style.inset() < 1f;
			// come lo shader: sotto i 3 pixel per cella la traccia è intera e opaca
			this.inset = thin && plan.scale() < 0 && 1 << shift >= 3 ? insetPixels(1 << shift, style.inset()) : null;
			boolean opaque = thin && inset == null;
			if (dataLevel == 0) {
				colors = new int[16];
				for (CellState s : CellState.values()) {
					if (s != CellState.EMPTY) {
						colors[s.id()] = layerColor(palette.colorOf(layer.dim(), s), style.alpha(), opaque);
					}
				}
			} else {
				colors = new int[256];
				for (int m = 1; m < 256; m++) {
					colors[m] = layerColor(palette.colorOfMask(layer.dim(), (byte) m), style.alpha(), opaque);
				}
			}
			this.tileMinX = (plan.cellMinX() >> shift) >> Lod.TILE_SHIFT;
			int tileMaxX = (plan.cellMaxX() >> shift) >> Lod.TILE_SHIFT;
			this.tiles = new TileSnapshot[tileMaxX - tileMinX + 1];
			this.hiddenCells = new long[tiles.length][];
		}

		/** Fonde il layer nelle righe {@code z0..z1} (celle della vista) di {@code buf}. */
		void compose(int[] buf, int z0, int z1) {
			int dataTileZ = (z0 >> shift) >> Lod.TILE_SHIFT; // una striscia tocca una sola riga di tile dei dati
			loadRow(dataTileZ);
			if (!anyTile) {
				return;
			}
			int inCell = (1 << shift) - 1;
			for (int z = z0; z <= z1; z++) {
				if (inset != null && !inset[z & inCell]) {
					continue;
				}
				int rowBase = ((z >> shift) & (Lod.TILE_SIZE - 1)) << Lod.TILE_SHIFT;
				int off = (z - z0) * width;
				for (int px = 0; px < width; px++) {
					if (inset != null && !inset[cellMinX + px & inCell]) {
						continue;
					}
					int dx = (cellMinX + px) >> shift;
					int ti = (dx >> Lod.TILE_SHIFT) - tileMinX;
					TileSnapshot t = tiles[ti];
					if (t == null) {
						continue;
					}
					int i = rowBase | (dx & (Lod.TILE_SIZE - 1));
					if (HiddenMask.isHidden(hiddenCells[ti], i)) {
						continue;
					}
					int c = t instanceof StateTile s ? colors[s.stateId(i)] : colors[((MaskTile) t).mask(i) & 0xFF];
					if (c != 0) {
						buf[off + px] = over(c, buf[off + px]);
					}
				}
			}
		}

		private void loadRow(int dataTileZ) {
			if (dataTileZ == loadedTileZ) {
				return;
			}
			loadedTileZ = dataTileZ;
			anyTile = false;
			for (int i = 0; i < tiles.length; i++) {
				TileKey key = new TileKey(dataLevel, tileMinX + i, dataTileZ);
				TileSnapshot t = null;
				if (store.hasTile(key)) {
					t = store.loadTile(key).join();
					if (t.isEmpty()) {
						t = null;
					}
				}
				tiles[i] = t;
				hiddenCells[i] = t == null ? null : hidden.maskTile(dim, dataLevel, tileMinX + i, dataTileZ);
				anyTile |= t != null;
			}
		}
	}

	/** I blocchi di un layer durante la generazione: un tile dei blocchi alla volta. */
	private static final class BlocksState {
		private final BlockTiles tiles;
		private final DimensionStore store;
		private final DimKey dim;
		private final HiddenMask hidden;
		private final List<CellState> priority;
		private final BlockPixels.Colors colors;
		private final ScreenshotPlan plan;
		private final int level;
		private final int[] pixels = new int[BlockPixels.COUNT];
		/** L'ultimo tile degli stati letto: lo stesso serve a più tile dei blocchi di fila. */
		private @Nullable TileSnapshot states;

		BlocksState(Layer layer, ScreenshotPlan plan, ColorPalette palette, HiddenMask hidden) {
			this.tiles = layer.blocks().tiles();
			this.store = layer.store();
			this.dim = layer.dim();
			this.hidden = hidden;
			this.priority = palette.priority();
			this.colors = BlockPixels.Colors.argb(layer.blocks().mapColors(), palette.colorOf(dim, CellState.NEW));
			this.plan = plan;
			this.level = plan.scale() - ScreenshotPlan.BLOCK_SCALE;
		}

		/** Copia i blocchi nelle righe {@code z0..z1} (nella griglia della scala, una sola riga di tile) di {@code buf}. */
		void compose(int[] buf, int z0, int z1) {
			int minX = plan.cellMinX();
			int maxX = plan.cellMaxX();
			for (int tx = minX >> 8; tx <= maxX >> 8; tx++) {
				BlockTile.Key key = new BlockTile.Key(level, tx, z0 >> 8);
				if (!tiles.hasTile(key)) {
					continue;
				}
				TileKey stateKey = BlockPixels.stateTile(key);
				if (states == null || !states.key().equals(stateKey)) {
					states = store.loadTile(stateKey).join();
				}
				BlockPixels.fill(tiles.loadTile(key).join(), colors, BlockPixels.newCells(key, states, priority),
						BlockPixels.hiddenCells(key, dim, hidden), pixels);
				int x0 = Math.max(minX, tx << 8);
				int x1 = Math.min(maxX, (tx << 8) + BlockTile.SIZE - 1);
				for (int z = z0; z <= z1; z++) {
					int from = (z & 255) << 8;
					int to = (z - z0) * plan.width() - minX;
					for (int x = x0; x <= x1; x++) {
						int c = pixels[from | x & 255];
						if (c != 0) {
							buf[to + x] = over(c, buf[to + x]);
						}
					}
				}
			}
		}
	}
}
