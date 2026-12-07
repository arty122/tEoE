package com.teoe.map.view;

import com.teoe.map.core.DimKey;
import com.teoe.map.minimap.MinimapPosition;

import java.util.Objects;

/**
 * Il blocco dei controlli della mappa aperta (WP-68): la riga dei bottoni (lucchetto della camera,
 * {@link MapCameraLock}, a destra il bottone delle viste, {@link MapViewButton}, e ancora a destra quello di pausa e
 * ripresa della navigazione, {@link MapNavButton}, WP-72, poi quello delle opzioni, {@link MapConfigButton},
 * WP-76, e in fondo <i>Disegna</i>, WP-95) dentro il suo riquadro (WP-96: pannello del tema con {@value #PAD} px di
 * margine interno) e, staccata di {@value #GAP} px sotto il riquadro, la legenda. Il blocco sta nella posizione scelta
 * per la minimappa ({@code minimapPosition}): con la mappa aperta la minimappa è nascosta, quindi non si sovrappongono.
 * Java puro, coordinate in pixel della GUI.
 * <p>
 * Regole (scelta dell'operatore dopo le prove: i bottoni non si muovono quando la legenda cambia altezza, tranne in
 * basso), applicate al riquadro dei bottoni (WP-96: prima alla riga): margine di {@value #MARGIN} px dai bordi; a
 * destra legenda e riquadro allineati al bordo destro, a sinistra al bordo sinistro (i bottoni restano sul lato del
 * bordo, così non si spostano in orizzontale quando cambia la larghezza della legenda). In alto il riquadro parte dal
 * margine e la legenda cresce verso il basso. Al centro il riquadro è centrato sull'altezza dello schermo, con la
 * legenda sotto. In basso il blocco finisce {@value #MARGIN} px sopra le barre della mappa ({@code bottomReserved}:
 * barra informativa e riga di stato delle code, riservate anche quando la riga non c'è, così il blocco non salta) e si
 * alza quando la legenda si allunga; lo stesso al centro se la legenda non sta sopra le barre. Il blocco non sale mai
 * oltre il margine superiore. Le icone degli effetti non contano.
 * <p>
 * WP-95: il layout contiene anche la colonna della modalità disegno ({@link MapDrawToolbar}, dal WP-96 nella stessa
 * posizione della minimappa e con le stesse regole, applicate al suo riquadro), che {@code MapHud} disegna al posto di
 * legenda e bottoni quando la modalità è accesa.
 *
 * @param legend  il rettangolo della legenda
 * @param buttonsPanel il riquadro attorno alla riga dei bottoni (WP-96): un click dentro, fuori dai bottoni, non fa
 *                nulla
 * @param lock    il bottone del lucchetto
 * @param viewBtn il bottone delle viste
 * @param navBtn  il bottone di pausa e ripresa della navigazione (WP-72)
 * @param configBtn il bottone delle opzioni (WP-76)
 * @param drawBtn il bottone <i>Disegna</i> (WP-95), l'ultimo a destra
 * @param toolbar la colonna della modalità disegno (WP-95)
 */
record MapControlsLayout(Rect legend, Rect buttonsPanel, Rect lock, Rect viewBtn, Rect navBtn, Rect configBtn,
		Rect drawBtn, MapDrawToolbar toolbar) {
	/** Distanza del blocco dai bordi dello schermo (e dalle barre in basso). */
	static final int MARGIN = 4;
	/** Distanza tra il riquadro dei bottoni e la legenda. */
	static final int GAP = 2;
	/** Margine interno dei riquadri dei bottoni, tra il bordo del riquadro e i bottoni (WP-96). */
	static final int PAD = 2;
	/** Lato dei bottoni. */
	static final int BUTTON = 14;
	/** Distanza tra due bottoni vicini. */
	static final int BUTTON_GAP = 2;
	/** Numero dei bottoni della riga (tre dal WP-72, quattro dal WP-76, cinque dal WP-95). */
	static final int BUTTONS = 5;
	/** Larghezza della riga dei bottoni (62 px dal WP-76, 78 dal WP-95). */
	static final int BUTTONS_WIDTH = BUTTONS * BUTTON + (BUTTONS - 1) * BUTTON_GAP;
	/** Larghezza del riquadro dei bottoni (WP-96): la riga più il margine interno, 82 px. */
	static final int PANEL_WIDTH = BUTTONS_WIDTH + 2 * PAD;
	/** Altezza del riquadro dei bottoni (WP-96): un bottone più il margine interno, 18 px. */
	static final int PANEL_HEIGHT = BUTTON + 2 * PAD;

	/** Lettera del bottone delle viste per l'overlay Nether+Overworld. */
	static final String OVERLAY_LETTER = "+";

	MapControlsLayout {
		Objects.requireNonNull(legend);
		Objects.requireNonNull(buttonsPanel);
		Objects.requireNonNull(lock);
		Objects.requireNonNull(viewBtn);
		Objects.requireNonNull(navBtn);
		Objects.requireNonNull(configBtn);
		Objects.requireNonNull(drawBtn);
		Objects.requireNonNull(toolbar);
	}

	/** Un rettangolo con l'angolo in alto a sinistra in {@code (x, y)}. */
	record Rect(int x, int y, int w, int h) {
		int right() {
			return x + w;
		}

		int bottom() {
			return y + h;
		}

		/** {@code true} se il punto {@code (px, py)} è dentro: bordo sinistro e alto compresi, destro e basso no. */
		boolean contains(double px, double py) {
			return px >= x && px < x + w && py >= y && py < y + h;
		}
	}

	/**
	 * @param position       {@code minimapPosition} della config
	 * @param legendW        larghezza della legenda
	 * @param legendH        altezza della legenda
	 * @param screenW        larghezza dello schermo
	 * @param screenH        altezza dello schermo
	 * @param bottomReserved pixel occupati in basso dalle barre della mappa (contano in basso e, se la legenda non ci
	 *                       sta, al centro)
	 */
	static MapControlsLayout compute(MinimapPosition position, int legendW, int legendH, int screenW, int screenH,
			int bottomReserved) {
		Objects.requireNonNull(position);
		int blockH = PANEL_HEIGHT + GAP + legendH;
		int y = verticalPosition(position.vertical(), PANEL_HEIGHT, blockH, screenH, bottomReserved);
		int legendX = horizontalPosition(position, legendW, screenW);
		Rect panel = new Rect(horizontalPosition(position, PANEL_WIDTH, screenW), y, PANEL_WIDTH, PANEL_HEIGHT);
		int buttonsX = panel.x() + PAD;
		int buttonsY = panel.y() + PAD;
		return new MapControlsLayout(
				new Rect(legendX, panel.bottom() + GAP, legendW, legendH),
				panel,
				new Rect(buttonsX, buttonsY, BUTTON, BUTTON),
				new Rect(buttonsX + BUTTON + BUTTON_GAP, buttonsY, BUTTON, BUTTON),
				new Rect(buttonsX + 2 * (BUTTON + BUTTON_GAP), buttonsY, BUTTON, BUTTON),
				new Rect(buttonsX + 3 * (BUTTON + BUTTON_GAP), buttonsY, BUTTON, BUTTON),
				new Rect(buttonsX + 4 * (BUTTON + BUTTON_GAP), buttonsY, BUTTON, BUTTON),
				MapDrawToolbar.layout(position, screenW, screenH, bottomReserved));
	}

	/**
	 * La x di un riquadro largo {@code width} nella posizione {@code position} (WP-96, comune alla riga dei bottoni e
	 * alla colonna della modalità disegno): a destra allineato al bordo destro, a sinistra al sinistro, a
	 * {@value #MARGIN} px.
	 */
	static int horizontalPosition(MinimapPosition position, int width, int screenW) {
		return position.right() ? screenW - MARGIN - width : MARGIN;
	}

	/**
	 * La y del bordo alto di un blocco alto {@code blockH} che parte con un riquadro alto {@code anchorH} (WP-96,
	 * comune alla riga dei bottoni, con la legenda sotto, e alla colonna della modalità disegno, dove i due coincidono):
	 * in alto dal margine; al centro il riquadro centrato sull'altezza dello schermo; in basso il blocco finisce
	 * {@value #MARGIN} px sopra le barre ({@code bottomReserved}), e così anche al centro se non ci sta; mai oltre il
	 * margine superiore.
	 */
	static int verticalPosition(MinimapPosition.Vertical vertical, int anchorH, int blockH, int screenH,
			int bottomReserved) {
		int highest = screenH - bottomReserved - MARGIN - blockH; // il blocco finisce sopra le barre
		int y = switch (vertical) {
			case TOP -> MARGIN;
			case MIDDLE -> Math.min((screenH - anchorH) / 2, highest);
			case BOTTOM -> highest;
		};
		return Math.max(MARGIN, y);
	}

	/**
	 * La lettera del bottone delle viste per la vista {@code viewId} con lo spazio {@code spaceDim}: {@code O}
	 * Overworld, {@code N} Nether, {@code E} End, {@code +} overlay, {@code C} dimensione custom.
	 */
	static String viewLetter(String viewId, DimKey spaceDim) {
		if (ViewManager.OVERLAY_ID.equals(viewId)) {
			return OVERLAY_LETTER;
		}
		if (spaceDim.equals(DimKey.OVERWORLD)) {
			return "O";
		}
		if (spaceDim.equals(DimKey.NETHER)) {
			return "N";
		}
		if (spaceDim.equals(DimKey.END)) {
			return "E";
		}
		return "C";
	}
}
