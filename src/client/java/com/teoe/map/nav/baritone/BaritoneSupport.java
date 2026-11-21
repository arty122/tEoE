package com.teoe.map.nav.baritone;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.nav.NavDriver;

import org.jetbrains.annotations.Nullable;

/**
 * Rilevamento di Baritone a runtime (WP-83, ripreso dal WP-15/WP-34). Baritone è facoltativo: questa classe non importa
 * {@code baritone.*} e si può caricare sempre; {@link BaritoneDriver}, che lo importa, si istanzia solo se
 * {@link #isAvailable()} è vero, quindi senza Baritone nessuna classe di Baritone viene risolta e non si lancia
 * {@link NoClassDefFoundError}.
 * <p>
 * Opzione JVM per le prove: {@code -Dteoe_map.baritone=false} fa finta che Baritone non ci sia.
 */
public final class BaritoneSupport {
	/** La classe che deve esistere perché Baritone sia utilizzabile. */
	static final String API_CLASS = "baritone.api.BaritoneAPI";
	/** La proprietà JVM che spegne Baritone ({@code false}). */
	static final String DISABLE_PROPERTY = "teoe_map.baritone";

	private static volatile @Nullable Boolean available;

	private BaritoneSupport() {
	}

	/** {@code true} se Baritone è nel classpath (controllato una volta, con {@code Class.forName} senza inizializzare). */
	public static boolean isAvailable() {
		Boolean a = available;
		if (a == null) {
			a = detect(System.getProperty(DISABLE_PROPERTY), BaritoneSupport.class.getClassLoader());
			available = a;
		}
		return a;
	}

	/**
	 * Il rilevamento vero e proprio, senza memoria (per i test).
	 *
	 * @param property il valore di {@value #DISABLE_PROPERTY} ({@code "false"} = spento), {@code null} se non c'è
	 * @param loader   dove cercare {@value #API_CLASS}
	 */
	static boolean detect(@Nullable String property, ClassLoader loader) {
		if ("false".equalsIgnoreCase(property)) {
			TeoeMapClient.LOGGER.info("Baritone disattivato con -D{}=false", DISABLE_PROPERTY);
			return false;
		}
		try {
			Class.forName(API_CLASS, false, loader);
			TeoeMapClient.LOGGER.info("Baritone trovato: l'elytra del Nether può volare con Baritone (navElytraEngine)");
			return true;
		} catch (ClassNotFoundException | LinkageError e) {
			TeoeMapClient.LOGGER.info("Baritone non trovato: l'elytra del Nether vola con il pilota della mod");
			return false;
		}
	}

	/** Un nuovo driver elytra di Baritone; {@code null} se Baritone non c'è o non si inizializza (errore nel log). */
	public static @Nullable NavDriver createDriver() {
		if (!isAvailable()) {
			return null;
		}
		try {
			return new BaritoneDriver();
		} catch (RuntimeException | LinkageError e) {
			TeoeMapClient.LOGGER.error("Impossibile inizializzare Baritone", e);
			return null;
		}
	}
}
