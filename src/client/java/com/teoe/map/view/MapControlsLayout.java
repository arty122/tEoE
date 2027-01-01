package com.teoe.map.view;

import com.teoe.map.core.DimKey;
import com.teoe.map.minimap.MinimapPosition;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Il blocco dei controlli della mappa aperta (WP-68): la riga dei bottoni (lucchetto della camera,
 * {@link MapCameraLock}, a destra il bottone delle viste, {@link MapViewButton}, e ancora a destra quello di pausa e
 * ripresa della navigazione, {@link MapNavButton}, WP-72, poi quello delle opzioni, {@link MapConfigButton},
 * WP-76, <i>Modalità mappa</i>, WP-95 e WP-126, il Goal Manager, WP-144, e in fondo le statistiche, {@link MapStatsButton}, WP-157) dentro il suo riquadro (WP-96: pannello del tema con {@value #PAD} px di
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
 * WP-95: il layout contiene anche la colonna della modalità mappa ({@link MapDrawToolbar}, dal WP-96 nella stessa
 * posizione della minimappa e con le stesse regole, applicate al suo riquadro), che {@code MapHud} disegna al posto di
 * legenda e bottoni quando la modalità è accesa.
 *
 * <p>
 * WP-125: il riquadro non è mai più largo della larghezza disponibile (la più stretta tra le legende delle viste del
 * ciclo, {@link MapLegend.NarrowestWidth}): i bottoni che non ci stanno vanno a capo, le righe si riempiono da sinistra
 * a destra e anche l'ultima parte da sinistra. Il riquadro cresce in altezza e le regole qui sopra usano la sua altezza
 * vera. Un bottone nuovo è solo un valore in più di {@link Button}.
 *
 * @param legend  il rettangolo della legenda
 * @param buttonsPanel il riquadro attorno ai bottoni (WP-96): un click dentro, fuori dai bottoni, non fa nulla
 * @param buttons i rettangoli dei bottoni, nell'ordine di {@link Button} (WP-125)
 * @param toolbar la colonna della modalità mappa (WP-95)
 * @param goalToolbar la colonna del Goal Manager (WP-144), nello stesso posto: le due modalità non sono mai accese insieme
 */
record MapControlsLayout(Rect legend, Rect buttonsPanel, List<Rect> buttons, MapDrawToolbar toolbar,
		GoalToolbar goalToolbar) {
	/** I bottoni del riquadro, nell'ordine in cui compaiono (WP-125). */
	enum Button {
		/** Il lucchetto della camera. */
		LOCK,
		/** Il bottone delle viste. */
		VIEW,
		/** Pausa e ripresa della navigazione (WP-72). */
		NAV,
		/** Le opzioni (WP-76). */
		CONFIG,
		/** <i>Modalità mappa</i> (WP-95). */
		DRAW,
		/** Il Goal Manager (WP-144). */
		GOALS,
		/** Le statistiche del mondo (WP-157). */
		STATS
	}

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
	/** Lettera del bottone delle viste per l'overlay Nether+Overworld. */
	static final String OVERLAY_LETTER = "+";

	MapControlsLayout {
		Objects.requireNonNull(legend);
		Objects.requireNonNull(buttonsPanel);
		buttons = List.copyOf(buttons);
		Objects.requireNonNull(toolbar);
		Objects.requireNonNull(goalToolbar);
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

	/** Il rettangolo del bottone {@code button} (WP-125). */
	Rect button(Button button) {
		return buttons.get(button.ordinal());
	}

	/** Il bottone del lucchetto. */
	Rect lock() {
		return button(Button.LOCK);
	}

	/** Il bottone delle viste. */
	Rect viewBtn() {
		return button(Button.VIEW);
	}

	/** Il bottone di pausa e ripresa della navigazione (WP-72). */
	Rect navBtn() {
		return button(Button.NAV);
	}

	/** Il bottone delle opzioni (WP-76). */
	Rect configBtn() {
		return button(Button.CONFIG);
	}

	/** Il bottone <i>Modalità mappa</i> (WP-95). */
	Rect drawBtn() {
		return button(Button.DRAW);
	}

	/** Il bottone del Goal Manager (WP-144). */
	Rect goalsBtn() {
		return button(Button.GOALS);
	}

	/** Il bottone delle statistiche (WP-157). */
	Rect statsBtn() {
		return button(Button.STATS);
	}

	/** Come l'altro metodo, con la larghezza della legenda come larghezza disponibile per i bottoni. */
	static MapControlsLayout compute(MinimapPosition position, int legendW, int legendH, int screenW, int screenH,
			int bottomReserved) {
		return compute(position, legendW, legendW, legendH, screenW, screenH, bottomReserved);
	}

	/**
	 * @param position       {@code minimapPosition} della config
	 * @param availableW     larghezza massima del riquadro dei bottoni (WP-125); se non basta per un bottone, il
	 *                       riquadro ha comunque una colonna
	 * @param legendW        larghezza della legenda
	 * @param legendH        altezza della legenda
	 * @param screenW        larghezza dello schermo
	 * @param screenH        altezza dello schermo
	 * @param bottomReserved pixel occupati in basso dalle barre della mappa (contano in basso e, se la legenda non ci
	 *                       sta, al centro)
	 */
	static MapControlsLayout compute(MinimapPosition position, int availableW, int legendW, int legendH, int screenW,
			int screenH, int bottomReserved) {
		return compute(Button.values().length, position, availableW, legendW, legendH, screenW, screenH,
				bottomReserved);
	}

	/** Il layout con {@code count} bottoni (almeno uno): quelli di {@link Button}, o un altro numero nei test. */
	static MapControlsLayout compute(int count, MinimapPosition position, int availableW, int legendW, int legendH,
			int screenW, int screenH, int bottomReserved) {
		Objects.requireNonNull(position);
		int columns = columns(count, availableW);
		int panelW = panelSize(columns);
		int panelH = panelSize(Math.ceilDiv(count, columns));
		int y = verticalPosition(position.vertical(), panelH, panelH + GAP + legendH, screenH, bottomReserved);
		Rect panel = new Rect(horizontalPosition(position, panelW, screenW), y, panelW, panelH);
		List<Rect> buttons = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			buttons.add(new Rect(panel.x() + PAD + i % columns * (BUTTON + BUTTON_GAP),
					panel.y() + PAD + i / columns * (BUTTON + BUTTON_GAP), BUTTON, BUTTON));
		}
		return new MapControlsLayout(
				new Rect(horizontalPosition(position, legendW, screenW), panel.bottom() + GAP, legendW, legendH),
				panel, buttons, MapDrawToolbar.layout(position, screenW, screenH, bottomReserved),
				GoalToolbar.layout(position, screenW, screenH, bottomReserved));
	}

	/** Quanti bottoni per riga, da 1 a {@code count}, in un riquadro largo al più {@code availableW} (WP-125). */
	static int columns(int count, int availableW) {
		return Math.clamp((availableW - 2 * PAD + BUTTON_GAP) / (BUTTON + BUTTON_GAP), 1, count);
	}

	/**
	 * Il lato del riquadro con {@code n} bottoni in fila su quell'asse: i bottoni, i distacchi e il margine interno
	 * (114 px con sette bottoni, 18 con uno).
	 */
	static int panelSize(int n) {
		return n * BUTTON + (n - 1) * BUTTON_GAP + 2 * PAD;
	}

	/**
	 * La x di un riquadro largo {@code width} nella posizione {@code position} (WP-96, comune alla riga dei bottoni e
	 * alla colonna della modalità mappa): a destra allineato al bordo destro, a sinistra al sinistro, a
	 * {@value #MARGIN} px.
	 */
	static int horizontalPosition(MinimapPosition position, int width, int screenW) {
		return position.right() ? screenW - MARGIN - width : MARGIN;
	}

	/**
	 * La y del bordo alto di un blocco alto {@code blockH} che parte con un riquadro alto {@code anchorH} (WP-96,
	 * comune alla riga dei bottoni, con la legenda sotto, e alla colonna della modalità mappa, dove i due coincidono):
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
