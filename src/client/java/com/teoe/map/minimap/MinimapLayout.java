package com.teoe.map.minimap;

import com.teoe.map.config.TeoeMapConfig;

import java.util.Objects;

/**
 * Il rettangolo della minimappa sullo schermo (WP-14), in pixel della GUI. Java puro, testabile senza Minecraft.
 * <p>
 * Il lato è {@code minimapSize} riportato in {@link TeoeMapConfig#MIN_MINIMAP_SIZE}..{@link
 * TeoeMapConfig#MAX_MINIMAP_SIZE} e poi ridotto, se serve, finché la minimappa sta nello schermo con il margine di
 * {@link #MARGIN} px da ogni bordo. In alto a destra la minimappa scende sotto le icone degli effetti di stato vanilla
 * ({@code topRightReserved}); se così uscirebbe dallo schermo si ferma sul margine in basso.
 */
public final class MinimapLayout {
	/** Distanza dal bordo dello schermo, in pixel della GUI. */
	public static final int MARGIN = 4;

	private MinimapLayout() {
	}

	/**
	 * Un quadrato di lato {@code size} con l'angolo in alto a sinistra in {@code (x, y)}; il bordo di 1 px è compreso.
	 */
	public record Rect(int x, int y, int size) {
		public int right() {
			return x + size;
		}

		public int bottom() {
			return y + size;
		}
	}

	/**
	 * @param position         una delle 6 posizioni
	 * @param size             {@code minimapSize} della config (viene riportato nell'intervallo valido)
	 * @param screenW          larghezza dello schermo in pixel della GUI
	 * @param screenH          altezza dello schermo in pixel della GUI
	 * @param topRightReserved pixel occupati in alto a destra dalle icone degli effetti di stato (0 se non ce ne sono);
	 *                         contano solo per {@link MinimapPosition#TOP_RIGHT}
	 * @return il rettangolo; il lato è almeno 1 anche su uno schermo minuscolo
	 */
	public static Rect rect(MinimapPosition position, int size, int screenW, int screenH, int topRightReserved) {
		Objects.requireNonNull(position);
		int s = Math.clamp(size, TeoeMapConfig.MIN_MINIMAP_SIZE, TeoeMapConfig.MAX_MINIMAP_SIZE);
		s = Math.max(1, Math.min(s, Math.min(screenW, screenH) - 2 * MARGIN));
		int x = position.right() ? screenW - MARGIN - s : MARGIN;
		int y = switch (position.vertical()) {
			case TOP -> MARGIN;
			case MIDDLE -> (screenH - s) / 2;
			case BOTTOM -> screenH - MARGIN - s;
		};
		if (position == MinimapPosition.TOP_RIGHT && topRightReserved > 0) {
			y = Math.max(MARGIN, Math.min(topRightReserved + MARGIN, screenH - MARGIN - s));
		}
		return new Rect(x, y, s);
	}
}
