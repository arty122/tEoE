package com.teoe.map.view;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;

import org.jetbrains.annotations.Nullable;

/**
 * Evidenziazione della cella sotto il cursore nella mappa grande (WP-24, SPEC §7.4): riempimento bianco semitrasparente
 * e bordo bianco di 1 px con un contorno scuro esterno di 1 px (WP-70: si legge anche sopra le celle chiare), disegnati
 * sopra i chunk e sotto marker, giocatore, selezione, popup e HUD.
 * <p>
 * <b>Quale cella</b>: nella vista di una dimensione il chunk di quella dimensione; nell'<b>overlay</b> il chunk del
 * Nether (8×8 chunk OW, allineato ai multipli di 8) se il giocatore è nel Nether, altrimenti il chunk OW. Il chunk
 * sotto il cursore viene dalle conversioni della {@link Camera} con {@code floor}, come la barra informativa e il menu
 * contestuale; il chunk del Nether da {@link DimTransform#overworldToNether} (la barra, dal WP-69, ci calcola il blocco).
 * In modalità disegno (WP-95) nell'overlay è sempre il chunk OW: si disegna sulle celle dei chunk dell'Overworld.
 * <p>
 * <b>Quando</b>: sempre (dal WP-45 non è più un'opzione), con il cursore dentro il viewport, nessuna selezione
 * trascinata e nessun popup aperto. Sotto {@value #MIN_SIZE_PX} px della GUI per lato si disegna un quadrato di {@value #MIN_SIZE_PX} px
 * centrato sulla cella.
 * <p>
 * Logica in Java puro ({@link #cellAt}, {@link #compute}); {@link #render} disegna. Solo render thread.
 */
public final class HoverHighlight {
	/** Lato minimo sullo schermo, in pixel della GUI. */
	public static final int MIN_SIZE_PX = 3;
	private static final int FILL = 0x40FFFFFF;
	private static final int BORDER = 0xF0FFFFFF;
	private static final int OUTER = 0x90000000;

	/**
	 * La cella da evidenziare.
	 *
	 * @param chunks i chunk della cella nello spazio della vista (1×1, oppure 8×8 per il chunk del Nether nell'overlay)
	 * @param x0     bordo sinistro sullo schermo (pixel della GUI, incluso)
	 * @param y0     bordo superiore (incluso)
	 * @param x1     bordo destro (escluso), almeno {@code x0 + MIN_SIZE_PX}
	 * @param y1     bordo inferiore (escluso), almeno {@code y0 + MIN_SIZE_PX}
	 */
	public record Cell(ChunkRect chunks, int x0, int y0, int x1, int y1) {
		public int width() {
			return x1 - x0;
		}

		public int height() {
			return y1 - y0;
		}
	}

	private HoverHighlight() {
	}

	/** {@code true} se {@code view} è l'overlay OW+Nether (stesso criterio della barra informativa). */
	static boolean isOverlay(MapView view) {
		return view.spaceDim().equals(DimKey.OVERWORLD) && view.shows(DimKey.NETHER);
	}

	/**
	 * La cella sotto il punto {@code (screenX, screenY)} (pixel della GUI), nello spazio della vista.
	 *
	 * @param playerDim la dimensione del giocatore (conta solo nell'overlay); {@code null} se non nota = non nel Nether
	 */
	public static ChunkRect cellAt(Camera cam, MapView view, @Nullable DimKey playerDim, double screenX,
			double screenY) {
		return cellAt(cam, view, playerDim, false, screenX, screenY);
	}

	/**
	 * Come {@link #cellAt(Camera, MapView, DimKey, double, double)}; con {@code drawMode} (WP-95) nell'overlay sempre il
	 * chunk OW.
	 */
	public static ChunkRect cellAt(Camera cam, MapView view, @Nullable DimKey playerDim, boolean drawMode,
			double screenX, double screenY) {
		int cx = (int) Math.floor(cam.screenToChunkX(screenX));
		int cz = (int) Math.floor(cam.screenToChunkZ(screenY));
		if (!drawMode && isOverlay(view) && playerDim != null && playerDim.isNether()) {
			int x0 = DimTransform.netherToOverworld(DimTransform.overworldToNether(cx));
			int z0 = DimTransform.netherToOverworld(DimTransform.overworldToNether(cz));
			return new ChunkRect(x0, z0, x0 + DimTransform.SCALE - 1, z0 + DimTransform.SCALE - 1);
		}
		return new ChunkRect(cx, cz, cx, cz);
	}

	/**
	 * La cella da evidenziare con il cursore in {@code (mouseX, mouseY)}, sul viewport attuale di {@code cam}.
	 *
	 * @param dragging  è in corso uno {@code Shift} + trascinamento (selezione d'area)
	 * @param popupOpen è aperto un popup o un menu sopra la mappa
	 * @return {@code null} se non c'è niente da evidenziare
	 */
	public static @Nullable Cell compute(boolean dragging, boolean popupOpen, Camera cam, MapView view,
			@Nullable DimKey playerDim, double mouseX, double mouseY) {
		return compute(dragging, popupOpen, false, cam, view, playerDim, mouseX, mouseY);
	}

	/** Come l'altro {@code compute}; con {@code drawMode} (WP-95) nell'overlay il chunk OW anche nel Nether. */
	public static @Nullable Cell compute(boolean dragging, boolean popupOpen, boolean drawMode, Camera cam,
			MapView view, @Nullable DimKey playerDim, double mouseX, double mouseY) {
		if (dragging || popupOpen) {
			return null;
		}
		// Scritto così anche i NaN restano fuori.
		if (!(mouseX >= 0 && mouseY >= 0 && mouseX < cam.width() && mouseY < cam.height())) {
			return null;
		}
		ChunkRect r = cellAt(cam, view, playerDim, drawMode, mouseX, mouseY);
		int[] xs = span(cam.chunkToScreenX(r.minX()), cam.chunkToScreenX(r.maxX() + 1.0));
		int[] zs = span(cam.chunkToScreenZ(r.minZ()), cam.chunkToScreenZ(r.maxZ() + 1.0));
		return new Cell(r, xs[0], zs[0], xs[1], zs[1]);
	}

	/**
	 * I bordi interi {@code {a, b}} di un lato della cella, da {@code s0} a {@code s1} sullo schermo: arrotondati al
	 * pixel più vicino (come i bordi dei chunk disegnati), oppure {@value #MIN_SIZE_PX} px centrati se più piccolo.
	 */
	private static int[] span(double s0, double s1) {
		int a = (int) Math.round(s0);
		int b = (int) Math.round(s1);
		if (b - a < MIN_SIZE_PX) {
			a = (int) Math.round((s0 + s1) / 2 - MIN_SIZE_PX / 2.0);
			b = a + MIN_SIZE_PX;
		}
		return new int[] {a, b};
	}

	/** Disegna la cella: riempimento semitrasparente, bordo di 1 px e contorno scuro fuori dal bordo. */
	static void render(GuiCanvas g, Cell c) {
		g.renderOutline(c.x0() - 1, c.y0() - 1, c.width() + 2, c.height() + 2, OUTER);
		g.fill(c.x0(), c.y0(), c.x1(), c.y1(), FILL);
		g.renderOutline(c.x0(), c.y0(), c.width(), c.height(), BORDER);
	}
}
