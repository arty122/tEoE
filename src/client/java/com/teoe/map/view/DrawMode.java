package com.teoe.map.view;

import com.teoe.map.core.DimKey;
import com.teoe.map.draw.Drawing;
import com.teoe.map.draw.DrawingKind;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * La modalità disegno della mappa aperta (WP-95), in Java puro: accesa o spenta, lo strumento scelto e la forma in
 * costruzione a due click. Le celle sono quelle della vista: l'indice di una cella è {@code floor} della coordinata in
 * chunk dello spazio della vista, quindi nell'overlay sempre i chunk dell'Overworld; a quale vista appartiene la forma
 * (WP-110) lo dice il {@link Target} preso al primo click ({@link #target}).
 * <p>
 * Lo stato è in RAM (lo tiene {@link MapInputController}), non in config. Solo render thread.
 */
public final class DrawMode {
	/**
	 * Dove va una forma (WP-110): la vista in cui si disegna, cioè l'overlay ({@code overlay}, con {@code dim}
	 * l'Overworld) o la vista della dimensione {@code dim}.
	 */
	public record Target(DimKey dim, boolean overlay) {
		public Target {
			Objects.requireNonNull(dim, "dim");
			if (overlay && !DimKey.OVERWORLD.equals(dim)) {
				throw new IllegalArgumentException("l'overlay è nello spazio dell'Overworld, non in " + dim.id());
			}
		}
	}

	/** Una forma finita, da salvare: tipo, {@link Target} e celle A e B. */
	public record Shape(DrawingKind kind, DimKey dim, boolean overlay, int x1, int z1, int x2, int z2) {
	}

	/** L'esito di un click con uno strumento. */
	enum Click {
		/**
		 * Niente: modalità spenta, nessuno strumento, cella fuori, nessuna vista, o un segmento o una retta con A = B.
		 */
		IGNORED,
		/** Primo punto: inizia la costruzione. */
		FIRST,
		/** Secondo punto: la forma è finita ({@link #lastShape()}). */
		DONE
	}

	private boolean active;
	private @Nullable DrawingKind tool;
	private @Nullable Target target;
	private int ax;
	private int az;
	private @Nullable Shape lastShape;

	/**
	 * La vista di una forma disegnata nella vista con lo spazio {@code spaceDim} (WP-110): l'overlay ({@code overlay},
	 * lo spazio è l'Overworld) o la vista della dimensione. Si disegna in ogni vista, l'overlay compreso da qualsiasi
	 * dimensione: le celle sono sempre i chunk della vista.
	 */
	static Target target(DimKey spaceDim, boolean overlay) {
		return new Target(spaceDim, overlay);
	}

	/** L'indice della cella della vista alla coordinata {@code c} (chunk dello spazio della vista). */
	static long cellIndex(double c) {
		double f = Math.floor(c);
		return f >= Long.MAX_VALUE ? Long.MAX_VALUE : f <= Long.MIN_VALUE ? Long.MIN_VALUE : (long) f;
	}

	boolean active() {
		return active;
	}

	/** Accende la modalità, senza strumento. */
	void enter() {
		active = true;
		tool = null;
		cancel();
	}

	/**
	 * Spegne la modalità (strumento e costruzione compresi).
	 *
	 * @return {@code true} se era accesa
	 */
	boolean exit() {
		boolean was = active;
		active = false;
		tool = null;
		cancel();
		return was;
	}

	@Nullable DrawingKind tool() {
		return tool;
	}

	/**
	 * Un click sullo strumento {@code kind}: lo sceglie, o lo toglie se era già scelto. Annulla la forma in costruzione.
	 */
	void selectTool(DrawingKind kind) {
		if (!active) {
			return;
		}
		cancel();
		tool = tool == kind ? null : kind;
	}

	/** {@code true} mentre si costruisce una forma (dopo il primo punto). */
	boolean building() {
		return target != null;
	}

	/** Il {@link Target} della forma in costruzione; {@code null} se non se ne costruisce una. */
	@Nullable Target target() {
		return target;
	}

	/** La cella del primo punto (valida solo durante la costruzione). */
	int firstX() {
		return ax;
	}

	int firstZ() {
		return az;
	}

	/**
	 * Annulla la forma in costruzione.
	 *
	 * @return {@code true} se ce n'era una
	 */
	boolean cancel() {
		boolean was = target != null;
		target = null;
		return was;
	}

	/**
	 * Un click sulla cella {@code (cx, cz)} della vista. Al primo punto la forma prende il {@link Target} di
	 * {@code targetOf} (con {@code null}, nessuna vista, il click non fa nulla); al secondo è finita ({@link #lastShape()}) e lo strumento resta scelto. Una cella oltre
	 * ±{@value Drawing#MAX_INDEX} si ignora; un segmento o una retta con A = B si ignora e la costruzione continua.
	 */
	Click click(long cx, long cz, Supplier<@Nullable Target> targetOf) {
		if (!active || tool == null || !Drawing.inRange(cx) || !Drawing.inRange(cz)) {
			return Click.IGNORED;
		}
		if (target == null) {
			Target t = targetOf.get();
			if (t == null) {
				return Click.IGNORED;
			}
			target = t;
			ax = (int) cx;
			az = (int) cz;
			return Click.FIRST;
		}
		if (tool.isLine() && cx == ax && cz == az) {
			return Click.IGNORED;
		}
		lastShape = new Shape(tool, target.dim(), target.overlay(), ax, az, (int) cx, (int) cz);
		target = null;
		return Click.DONE;
	}

	/** La forma dell'ultimo {@link Click#DONE}. */
	@Nullable Shape lastShape() {
		return lastShape;
	}
}
