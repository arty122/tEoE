package com.teoe.map.nav;

import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * La geometria dell'elenco del Goal Manager (WP-144), in Java puro: il riquadro, le sezioni (una per coda) e le righe,
 * tutte alte {@value #ROW} px, con lo scorrimento. Ogni sezione ha un'intestazione e poi, se la coda ha azioni, il posto
 * <i>all'inizio</i> e una riga per azione; se è vuota, una riga che lo dice. Si calcola dal numero di azioni di ogni coda,
 * mai dai goal, e chi disegna scorre solo {@link #firstVisible()}..{@link #lastVisible()}. Coordinate in pixel della GUI.
 *
 * @param x         bordo sinistro del riquadro
 * @param y         bordo alto
 * @param w         larghezza
 * @param h         altezza
 * @param scroll    lo scorrimento in pixel, da 0 a {@link #maxScroll()}
 * @param sections  le sezioni, dall'alto
 * @param lineCount le righe in tutto, visibili o no
 */
record GoalListLayout(int x, int y, int w, int h, int scroll, List<Section> sections, int lineCount, boolean omitted) {
	/** Altezza di una riga. */
	static final int ROW = 12;
	/** Margine interno del riquadro. */
	static final int PAD = 3;
	/** Distanza dai bordi dello schermo e dalle barre, come il blocco dei controlli. */
	static final int MARGIN = 4;
	static final int MIN_WIDTH = 90;
	static final int MAX_WIDTH = 180;
	/** Larghezza del bottone per annullare un'azione, in fondo alla sua riga. */
	static final int REMOVE_WIDTH = 9;
	/** Lo spazio lasciato alla colonna degli strumenti e al suo margine sul lato opposto. */
	private static final int COLUMN_RESERVED = 18 + 2 * MARGIN;
	/** Fascia ai bordi del riquadro in cui un trascinamento fa scorrere l'elenco. */
	static final int EDGE = ROW;

	/** La sezione della coda di {@code dim}, con {@code tasks} azioni, dalla riga {@code firstLine}. */
	record Section(DimKey dim, int tasks, int firstLine) {
		int lines() {
			return tasks == 0 ? 2 : 2 + tasks;
		}

		/** La riga dell'azione {@code index} (da 0); con -1 quella di <i>all'inizio</i>. */
		int lineOf(int index) {
			return firstLine + 2 + index;
		}
	}

	enum Kind {
		/** Il nome della coda e il numero di azioni. */
		HEADER,
		/** La coda è vuota. */
		EMPTY,
		/** Il posto <i>all'inizio</i>. */
		START,
		/** Un'azione. */
		TASK,
		/** In fondo all'elenco di un'altra istanza: le azioni che la condivisione non manda (WP-146). */
		OMITTED
	}

	/**
	 * Una riga.
	 *
	 * @param index il posto dell'azione nella coda, da 0; -1 per le altre righe
	 */
	record Line(Kind kind, Section section, int index) {
	}

	GoalListLayout {
		sections = List.copyOf(sections);
	}

	/**
	 * @param left           {@code true} se l'elenco sta a sinistra (la colonna degli strumenti è a destra)
	 * @param bottomReserved pixel occupati in basso dalle barre della mappa
	 * @param dims           le code da mostrare, dall'alto
	 * @param tasks          quante azioni ha ciascuna, nello stesso ordine
	 * @param scroll         lo scorrimento voluto, portato nei limiti
	 */
	static GoalListLayout compute(boolean left, int screenW, int screenH, int bottomReserved, List<DimKey> dims,
			List<Integer> tasks, double scroll) {
		return compute(left, screenW, screenH, MARGIN, bottomReserved, dims, tasks, false, scroll);
	}

	/**
	 * Come l'altro {@code compute}, sotto la lista dei giocatori (WP-146).
	 *
	 * @param top     la y del riquadro
	 * @param omitted in fondo c'è la riga delle azioni omesse
	 */
	static GoalListLayout compute(boolean left, int screenW, int screenH, int top, int bottomReserved,
			List<DimKey> dims, List<Integer> tasks, boolean omitted, double scroll) {
		List<Section> sections = new ArrayList<>(dims.size());
		int lines = 0;
		for (int i = 0; i < dims.size(); i++) {
			Section s = new Section(dims.get(i), tasks.get(i), lines);
			sections.add(s);
			lines += s.lines();
		}
		if (omitted) {
			lines++;
		}
		int w = width(screenW);
		int available = Math.max(ROW + 2 * PAD, screenH - bottomReserved - top - MARGIN);
		int h = (int) Math.min(available, (long) lines * ROW + 2 * PAD);
		int max = maxScroll(lines, h);
		return new GoalListLayout(left ? MARGIN : screenW - MARGIN - w, top, w, h,
				(int) Math.round(Math.clamp(scroll, 0.0, (double) max)), sections, lines, omitted);
	}

	/** La larghezza del riquadro, uguale per la lista dei giocatori. */
	static int width(int screenW) {
		return Math.max(1, Math.min(Math.clamp(screenW * 3L / 10, MIN_WIDTH, MAX_WIDTH),
				screenW - COLUMN_RESERVED - 2 * MARGIN));
	}

	private static int maxScroll(int lines, int h) {
		return Math.max(0, lines * ROW - (h - 2 * PAD));
	}

	int maxScroll() {
		return maxScroll(lineCount, h);
	}

	int right() {
		return x + w;
	}

	int bottom() {
		return y + h;
	}

	boolean contains(double px, double py) {
		return px >= x && px < right() && py >= y && py < bottom();
	}

	/** La y sullo schermo del bordo alto della riga {@code line}. */
	int lineY(int line) {
		return y + PAD + line * ROW - scroll;
	}

	/** La prima riga almeno in parte visibile. */
	int firstVisible() {
		return scroll / ROW;
	}

	/** L'ultima riga almeno in parte visibile; minore di {@link #firstVisible()} se non ce ne sono. */
	int lastVisible() {
		return Math.min(lineCount, Math.ceilDiv(scroll + h - 2 * PAD, ROW)) - 1;
	}

	/** La riga {@code line}, {@code 0..lineCount - 1}. */
	Line line(int line) {
		if (omitted && line == lineCount - 1) {
			return new Line(Kind.OMITTED, sections.getLast(), -1);
		}
		Section s = sections.getFirst();
		for (Section o : sections) {
			if (o.firstLine() <= line) {
				s = o;
			}
		}
		int i = line - s.firstLine();
		if (i == 0) {
			return new Line(Kind.HEADER, s, -1);
		}
		if (i == 1) {
			return new Line(s.tasks() == 0 ? Kind.EMPTY : Kind.START, s, -1);
		}
		return new Line(Kind.TASK, s, i - 2);
	}

	/** La riga sotto il punto; {@code null} fuori dal riquadro o sotto l'ultima. */
	@Nullable Line lineAt(double px, double py) {
		if (!contains(px, py) || py < y + PAD || py >= bottom() - PAD) {
			return null;
		}
		int line = (int) Math.floor((py - y - PAD + scroll) / ROW);
		return line >= 0 && line < lineCount ? line(line) : null;
	}

	/** {@code true} se {@code px} è sul bottone in fondo alla riga di un'azione. */
	boolean onRemove(double px) {
		return px >= right() - PAD - REMOVE_WIDTH && px < right() - PAD;
	}

	/** La sezione di {@code dim}; {@code null} se non si mostra. */
	@Nullable Section section(DimKey dim) {
		for (Section s : sections) {
			if (s.dim().equals(dim)) {
				return s;
			}
		}
		return null;
	}

	/**
	 * Dove cadrebbe un'azione trascinata fino a {@code py} nella sezione {@code s}: quante azioni della sezione restano
	 * sopra, da 0 (all'inizio) a {@code s.tasks()} (in fondo). Fuori dalla sezione vale il suo estremo più vicino.
	 */
	int dropIndex(Section s, double py) {
		double line = (py - y - PAD + scroll) / ROW - s.lineOf(0);
		return (int) Math.clamp(Math.round(line), 0L, (long) s.tasks());
	}

	/** La y della linea tra le prime {@code index} azioni della sezione e le altre. */
	int gapY(Section s, int index) {
		return lineY(s.lineOf(index));
	}

	/**
	 * La velocità dello scorrimento durante un trascinamento in {@code py}, da -1 (verso l'alto) a 1: diversa da 0 solo
	 * nella fascia di {@value #EDGE} px ai bordi del riquadro, al massimo oltre il bordo.
	 */
	double edgeSpeed(double py) {
		double up = (y + EDGE - py) / EDGE;
		double down = (py - (bottom() - EDGE)) / EDGE;
		return Math.clamp(Math.max(0, down) - Math.max(0, up), -1.0, 1.0);
	}
}
