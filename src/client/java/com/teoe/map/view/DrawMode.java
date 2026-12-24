package com.teoe.map.view;

import com.teoe.map.blocks.MappedArea;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.draw.Drawing;
import com.teoe.map.draw.DrawingKind;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * La modalità mappa della mappa aperta (WP-95; fino al WP-126 <i>modalità disegno</i>), in Java puro: accesa o
 * spenta, lo strumento scelto e la forma in
 * costruzione a due click. Le celle sono quelle della vista: l'indice di una cella è {@code floor} della coordinata in
 * chunk dello spazio della vista, quindi nell'overlay sempre i chunk dell'Overworld; a quale vista appartiene la forma
 * (WP-110) lo dice il {@link Target} preso al primo click ({@link #target}).
 * <p>
 * <b>Aree mappate (WP-126):</b> oltre agli strumenti dei disegni ({@link #tool()}) ci sono i due delle aree
 * ({@link #areaTool()}); ne è scelto al più uno in tutto. Il rettangolo si fa a due click come i disegni
 * ({@link #click}), il poligono un vertice alla volta ({@link #clickVertex}, {@link PolygonSelection}). Si usano solo
 * nelle viste Overworld, End e overlay ({@link #mapsAreas}).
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

	/** Gli strumenti delle aree mappate (WP-126), nell'ordine della colonna. */
	public enum AreaTool {
		RECT("teoe_map.blocks.tool.rect"),
		POLYGON("teoe_map.blocks.tool.polygon");

		private final String translationKey;

		AreaTool(String translationKey) {
			this.translationKey = translationKey;
		}

		public String translationKey() {
			return translationKey;
		}
	}

	/** L'esito di un click con uno strumento. */
	enum Click {
		/**
		 * Niente: modalità spenta, nessuno strumento, cella fuori, nessuna vista, o un segmento o una retta con A = B.
		 */
		IGNORED,
		/** Primo punto: inizia la costruzione. */
		FIRST,
		/** Un altro vertice del poligono (WP-126): la costruzione continua. */
		VERTEX,
		/** Secondo punto o poligono chiuso: la forma è finita ({@link #lastShape()}, {@link #lastArea()}). */
		DONE,
		/** Poligono chiuso senza chunk dentro (WP-126): la costruzione è finita senza un'area. */
		EMPTY
	}

	private boolean active;
	private @Nullable DrawingKind tool;
	private @Nullable AreaTool areaTool;
	private final PolygonSelection polygon = new PolygonSelection();
	private @Nullable Target target;
	private int ax;
	private int az;
	private @Nullable Shape lastShape;
	private @Nullable ChunkShape lastArea;
	private @Nullable DimKey lastAreaDim;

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
		areaTool = null;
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
		areaTool = null;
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
		areaTool = null;
		tool = tool == kind ? null : kind;
	}

	/** {@code true} se in {@code target} ci sono le aree mappate (WP-126): viste Overworld, End e overlay. */
	static boolean mapsAreas(@Nullable Target target) {
		return target != null && MappedArea.supports(target.dim());
	}

	/** Lo strumento scelto delle aree mappate (WP-126); {@code null} se nessuno. */
	@Nullable AreaTool areaTool() {
		return areaTool;
	}

	/**
	 * Un click sullo strumento {@code t} delle aree mappate nella vista {@code current}: come {@link #selectTool}. Fuori
	 * dalle viste delle aree ({@link #mapsAreas}) è spento e non fa nulla.
	 */
	void selectAreaTool(AreaTool t, @Nullable Target current) {
		if (!active || !mapsAreas(current)) {
			return;
		}
		cancel();
		tool = null;
		areaTool = areaTool == t ? null : t;
	}

	/** La vista è cambiata: annulla la costruzione e, in una vista senza aree mappate, toglie il loro strumento. */
	void viewChanged(@Nullable Target current) {
		cancel();
		if (!mapsAreas(current)) {
			areaTool = null;
		}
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
		polygon.cancel();
		return was;
	}

	/**
	 * Un click sulla cella {@code (cx, cz)} della vista. Al primo punto la forma prende il {@link Target} di
	 * {@code targetOf} (con {@code null}, nessuna vista, il click non fa nulla); al secondo è finita ({@link #lastShape()}) e lo strumento resta scelto. Una cella oltre
	 * ±{@value Drawing#MAX_INDEX} si ignora; un segmento o una retta con A = B si ignora e la costruzione continua.
	 */
	Click click(long cx, long cz, Supplier<@Nullable Target> targetOf) {
		boolean area = areaTool == AreaTool.RECT;
		if (!active || tool == null && !area || !Drawing.inRange(cx) || !Drawing.inRange(cz)) {
			return Click.IGNORED;
		}
		if (target == null) {
			Target t = targetOf.get();
			if (t == null || area && !mapsAreas(t)) {
				return Click.IGNORED;
			}
			target = t;
			ax = (int) cx;
			az = (int) cz;
			return Click.FIRST;
		}
		if (area) {
			lastArea = ChunkShape.rect(ChunkRect.normalized(ax, az, (int) cx, (int) cz));
			lastAreaDim = target.dim();
			target = null;
			return Click.DONE;
		}
		if (tool.isLine() && cx == ax && cz == az) {
			return Click.IGNORED;
		}
		lastShape = new Shape(tool, target.dim(), target.overlay(), ax, az, (int) cx, (int) cz);
		target = null;
		return Click.DONE;
	}

	/**
	 * Un click con lo strumento del poligono (WP-126) sul vertice {@code (vx, vz)}, un angolo di chunk della vista; gli
	 * altri parametri come in {@link PolygonSelection#click}. Al primo vertice prende il {@link Target} come
	 * {@link #click}.
	 */
	Click clickVertex(int vx, int vz, double sx, double sy, double firstX, double firstY, long now,
			Supplier<@Nullable Target> targetOf) {
		if (!active || areaTool != AreaTool.POLYGON || !Drawing.inRange(vx) || !Drawing.inRange(vz)) {
			return Click.IGNORED;
		}
		boolean first = target == null;
		if (first) {
			Target t = targetOf.get();
			if (!mapsAreas(t)) {
				return Click.IGNORED;
			}
			target = t;
		}
		return switch (polygon.click(vx, vz, sx, sy, firstX, firstY, now)) {
			case ADDED -> first ? Click.FIRST : Click.VERTEX;
			case IGNORED -> {
				if (!polygon.active()) {
					target = null;
				}
				yield Click.IGNORED;
			}
			case CLOSED -> {
				ChunkShape.Polygon p = polygon.closed();
				DimKey dim = target.dim();
				target = null;
				if (p == null || p.chunkCount() == 0) {
					yield Click.EMPTY;
				}
				lastArea = p;
				lastAreaDim = dim;
				yield Click.DONE;
			}
		};
	}

	/**
	 * Toglie l'ultimo vertice del poligono in costruzione (WP-126); tolto il primo la costruzione è annullata.
	 *
	 * @return {@code true} se c'era un vertice
	 */
	boolean removeVertex() {
		if (!polygon.active()) {
			return false;
		}
		if (!polygon.removeLast()) {
			target = null;
		}
		return true;
	}

	/** Il poligono in costruzione (WP-126), da leggere. */
	PolygonSelection polygon() {
		return polygon;
	}

	/** L'area dell'ultimo {@link Click#DONE} di uno strumento delle aree (WP-126), nei chunk di {@link #lastAreaDim}. */
	@Nullable ChunkShape lastArea() {
		return lastArea;
	}

	@Nullable DimKey lastAreaDim() {
		return lastAreaDim;
	}

	/** La forma dell'ultimo {@link Click#DONE} di uno strumento dei disegni. */
	@Nullable Shape lastShape() {
		return lastShape;
	}
}
