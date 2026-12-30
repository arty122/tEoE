package com.teoe.map.console;

import com.teoe.map.core.DimKey;
import com.teoe.map.hide.HiddenMask;
import com.teoe.map.link.PlayerActivity;
import com.teoe.map.render.TilePixels;

import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Che cosa togliere dalla console per le aree nascoste (WP-134), sull'istanza e prima dell'invio: la pagina non riceve
 * mai il dato da nascondere. A differenza della mappa del gioco, qui le aree nascondono anche i giocatori.
 * <p>
 * <b>Tile cambiati:</b> un tile tutto nascosto non si segnala mai. Di uno nascosto in parte si ricorda l'impronta dei
 * pixel già mascherati e si segnala solo se cambia: altrimenti la segnalazione direbbe che dentro l'area è cambiato
 * qualcosa. L'impronta la aggiorna solo {@link #report}, non l'invio: con due pagine aperte il cambiamento va detto a
 * entrambe.
 * <p>
 * Un oggetto vale per una maschera e una palette: a ogni cambio se ne crea uno nuovo. Thread-safe.
 */
public final class HiddenFilter {
	/** Impronte al massimo: oltre si dimentica il tile usato da più tempo. */
	private static final int MAX_KNOWN = 8192;

	/** Un intero di un'etichetta, con o senza il punto delle migliaia. */
	private static final Pattern COORD = Pattern.compile("-?\\d{1,3}(?:\\.\\d{3})+(?!\\d)|-?\\d+");

	private final HiddenMask mask;
	/** Tile nascosti in parte già mandati → impronta dei pixel visibili. */
	private final Map<TileRef, Long> known = new LinkedHashMap<>(16, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<TileRef, Long> eldest) {
			return size() > MAX_KNOWN;
		}
	};

	public HiddenFilter(HiddenMask mask) {
		this.mask = mask;
	}

	/** Le celle nascoste del tile, {@code null} se nessuna. */
	public long @Nullable [] bits(TileRef t) {
		return mask.maskTile(t.dim(), t.key().level(), t.key().x(), t.key().z());
	}

	/** {@code true} se {@code bits} nasconde tutto il tile. */
	public static boolean hidesAll(long @Nullable [] bits) {
		if (bits == null) {
			return false;
		}
		for (long w : bits) {
			if (w != -1L) {
				return false;
			}
		}
		return true;
	}

	/** {@code true} se il punto (in blocchi di {@code dim}) sta in un'area nascosta, anche collegata. */
	public boolean hides(DimKey dim, double x, double z) {
		return mask.hidesBlock(dim, (int) Math.floor(x), (int) Math.floor(z));
	}

	/**
	 * {@code true} se l'etichetta dell'azione dice un punto in un'area nascosta (WP-135): una spirale ha nell'etichetta il
	 * suo centro, che può stare nella base anche quando il goal corrente ne è già fuori. Vale per i tipi con le coordinate
	 * nell'etichetta ({@code CoordText.label}: i primi due numeri, X e Z) e per quelli sconosciuti.
	 */
	boolean hidesLabel(DimKey dim, PlayerActivity.Kind kind, String label) {
		return switch (kind) {
			case AREA_SCAN, TRAIL_SCAN, TRAIL_FOLLOW -> false;
			case GOTO, FINISH, SPIRAL, OTHER -> {
				Matcher m = COORD.matcher(label);
				Double x = m.find() ? number(m.group()) : null;
				yield x != null && m.find() && hides(dim, x, number(m.group()));
			}
		};
	}

	private static double number(String grouped) {
		return Double.parseDouble(grouped.replace(".", ""));
	}

	/**
	 * Un tile cambiato si può segnalare? {@code pixels} dà i suoi pixel già mascherati e si chiama solo per un tile
	 * nascosto in parte e già mandato; {@code null} = non leggibile adesso, non si segnala.
	 */
	public boolean report(TileRef t, Supplier<int @Nullable []> pixels) {
		long[] bits = bits(t);
		if (bits == null) {
			return true;
		}
		if (hidesAll(bits)) {
			return false;
		}
		synchronized (known) {
			if (!known.containsKey(t)) {
				return false; // mai chiesto: chi lo chiederà avrà già i dati nuovi
			}
		}
		int[] visible = pixels.get();
		if (visible == null) {
			return false;
		}
		long now = fingerprint(visible);
		synchronized (known) {
			Long before = known.put(t, now);
			return before == null || before != now;
		}
	}

	/** Un tile nascosto in parte sta per essere mandato, anche come vuoto. */
	void sent(TileRef t, int[] pixels) {
		long f = fingerprint(pixels);
		synchronized (known) {
			known.putIfAbsent(t, f);
		}
	}

	private static long fingerprint(int[] pixels) {
		if (pixels.length != TilePixels.COUNT) {
			throw new IllegalArgumentException("pixel: " + pixels.length);
		}
		long h = 0xCBF29CE484222325L;
		for (int p : pixels) {
			h = (h ^ p) * 0x100000001B3L;
			h ^= h >>> 29;
		}
		return h;
	}

	@Override
	public String toString() {
		return "HiddenFilter[" + mask.areas().size() + " aree]";
	}
}
