package com.teoe.map.draw;

import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Lo spostamento di una forma in un'altra vista (WP-111), Java puro. Le viste con le coordinate collegate sono
 * l'overlay, la vista dell'Overworld e quella del Nether: tra overlay e vista OW gli indici restano (stesse celle, i
 * chunk OW), tra Overworld e Nether si passa per ×8 o ÷8 ({@link DimTransform#SCALE}). Le forme dell'End e delle
 * dimensioni custom non si spostano (il loro spazio non ha un corrispondente nelle altre viste).
 * <p>
 * <b>Nether → Overworld:</b> la cella {@code n} del Nether copre i chunk OW {@code 8n .. 8n+7}; il rettangolo tiene
 * esattamente la sua area ({@code 8·min .. 8·max + 7}), segmento, retta e cerchio vanno al chunk al centro della cella
 * ({@code 8n + 4}, mezzo chunk OW dal centro vero; il raggio del cerchio è esattamente ×8). Oltre ±{@link
 * Drawing#MAX_INDEX} → {@link Error#TOO_FAR}.
 * <p>
 * <b>Overworld → Nether:</b> ogni cella va a {@code floorDiv(c, 8)}: il rettangolo si arrotonda verso l'esterno, un
 * cerchio piccolo diventa la sola cella del centro, un segmento o una retta coi due punti nella stessa cella →
 * {@link Error#DEGENERATE}. Non è reversibile (OW → Nether → OW perde la precisione sotto gli 8 chunk).
 */
public final class DrawingViews {
	/** La vista di una forma: l'overlay ({@code overlay}, con {@code dim} Overworld) o la vista di {@code dim}. */
	public record View(DimKey dim, boolean overlay) {
		public static final View OVERWORLD = new View(DimKey.OVERWORLD, false);
		public static final View NETHER = new View(DimKey.NETHER, false);
		public static final View OVERLAY = new View(DimKey.OVERWORLD, true);

		public View {
			Objects.requireNonNull(dim, "dim");
			if (overlay && !DimKey.OVERWORLD.equals(dim)) {
				throw new IllegalArgumentException("l'overlay è nello spazio dell'Overworld, non in " + dim.id());
			}
		}
	}

	/** Perché una forma non si può spostare in una vista. */
	public enum Error {
		/** Dopo il ×8 una cella sarebbe oltre ±{@link Drawing#MAX_INDEX}. */
		TOO_FAR,
		/** Dopo il ÷8 i due punti di un segmento o di una retta cadono nella stessa cella. */
		DEGENERATE,
		/** La vista non è collegata a quella della forma (End, dimensioni custom). */
		UNRELATED
	}

	/** La forma spostata, oppure l'errore (esattamente uno dei due è non {@code null}). */
	public record Result(@Nullable Drawing drawing, @Nullable Error error) {
		static Result ok(Drawing d) {
			return new Result(d, null);
		}

		static Result fail(Error e) {
			return new Result(null, e);
		}
	}

	/** Le viste nell'ordine del ciclo del tasto vista. */
	private static final List<View> LINKED = List.of(View.OVERWORLD, View.NETHER, View.OVERLAY);

	private DrawingViews() {
	}

	/** La vista di {@code d}. */
	public static View viewOf(Drawing d) {
		return new View(d.dim(), d.overlay());
	}

	/**
	 * Le viste in cui {@code d} si può spostare, compresa la sua, nell'ordine del ciclo del tasto vista (Overworld,
	 * Nether, overlay); vuota per le forme dell'End e delle dimensioni custom.
	 */
	public static List<View> choices(Drawing d) {
		return linked(viewOf(d)) ? LINKED : List.of();
	}

	private static boolean linked(View v) {
		return LINKED.contains(v);
	}

	/** {@code d} nella vista {@code to}: id, tipo, colore, spessore e creazione restano. */
	public static Result moveTo(Drawing d, View to) {
		Objects.requireNonNull(to, "to");
		View from = viewOf(d);
		if (from.equals(to)) {
			return Result.ok(d);
		}
		if (!linked(from) || !linked(to)) {
			return Result.fail(Error.UNRELATED);
		}
		boolean fromNether = from.dim().isNether();
		boolean toNether = to.dim().isNether();
		if (fromNether == toNether) { // overlay ↔ vista OW: stesse celle
			return Result.ok(with(d, to, d.x1(), d.z1(), d.x2(), d.z2()));
		}
		return toNether ? toNether(d, to) : toOverworld(d, to);
	}

	private static Result toOverworld(Drawing d, View to) {
		long x1;
		long z1;
		long x2;
		long z2;
		if (d.kind() == DrawingKind.RECT) {
			// A e B restano al loro posto: il minore va al primo chunk OW della cella, il maggiore all'ultimo
			boolean xUp = d.x1() <= d.x2();
			boolean zUp = d.z1() <= d.z2();
			x1 = rectEnd(d.x1(), !xUp);
			x2 = rectEnd(d.x2(), xUp);
			z1 = rectEnd(d.z1(), !zUp);
			z2 = rectEnd(d.z2(), zUp);
		} else {
			x1 = center(d.x1());
			z1 = center(d.z1());
			x2 = center(d.x2());
			z2 = center(d.z2());
		}
		if (!Drawing.inRange(x1) || !Drawing.inRange(z1) || !Drawing.inRange(x2) || !Drawing.inRange(z2)) {
			return Result.fail(Error.TOO_FAR);
		}
		return Result.ok(with(d, to, (int) x1, (int) z1, (int) x2, (int) z2));
	}

	/**
	 * L'estremo {@code c} di un rettangolo dal Nether all'Overworld: il primo chunk OW della cella, l'ultimo se
	 * {@code max}.
	 */
	private static long rectEnd(int c, boolean max) {
		long first = (long) c * DimTransform.SCALE;
		return max ? first + DimTransform.SCALE - 1 : first;
	}

	/** Il chunk OW al centro della cella {@code c} del Nether. */
	private static long center(int c) {
		return (long) c * DimTransform.SCALE + DimTransform.SCALE / 2;
	}

	private static Result toNether(Drawing d, View to) {
		int x1 = Math.floorDiv(d.x1(), DimTransform.SCALE);
		int z1 = Math.floorDiv(d.z1(), DimTransform.SCALE);
		int x2 = Math.floorDiv(d.x2(), DimTransform.SCALE);
		int z2 = Math.floorDiv(d.z2(), DimTransform.SCALE);
		Drawing moved = with(d, to, x1, z1, x2, z2);
		return moved.degenerate() ? Result.fail(Error.DEGENERATE) : Result.ok(moved);
	}

	private static Drawing with(Drawing d, View to, int x1, int z1, int x2, int z2) {
		return new Drawing(d.id(), d.kind(), to.dim(), to.overlay(), x1, z1, x2, z2, d.argb(), d.width(),
				d.createdAt());
	}
}
