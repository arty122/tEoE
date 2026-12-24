package com.teoe.map.blocks;

/**
 * Le ombre delle mappe di Minecraft a scala 1:1 (WP-127, Java puro): dal colore di base di una colonna, dal suo
 * dislivello verso nord o dalla profondità dell'acqua al byte del pixel, come {@code MapColor.getPackedId}
 * ({@code id del colore · 4 + ombra}).
 * <p>
 * I conti sono in {@code double} con le stesse operazioni di vanilla: con un dislivello di un blocco il risultato sta
 * appena oltre la soglia, e un arrotondamento diverso cambierebbe l'ombra.
 */
public final class MapShade {
	/** Le ombre, con gli id di {@code MapColor.Brightness}: il colore si moltiplica per 180, 220 e 255 (su 255). */
	public static final int LOW = 0;
	public static final int NORMAL = 1;
	public static final int HIGH = 2;

	/** L'id di {@code MapColor.WATER}. */
	public static final int WATER = 12;

	/** Il pixel di un blocco mai catturato. */
	public static final byte NOT_CAPTURED = 0;
	/** Il pixel di una colonna catturata senza colore ({@code MapColor.NONE}, id 0): mai {@link #NOT_CAPTURED}. */
	public static final byte NO_COLOR = 1;

	/** Da questa profondità in poi l'acqua è sempre {@link #LOW}: contare altri blocchi non cambia nulla. */
	public static final int MAX_DEPTH = 10;

	private MapShade() {
	}

	/** L'ombra dell'acqua profonda {@code depth} blocchi nella colonna {@code (x, z)} (coordinate di blocco). */
	public static int water(int depth, int x, int z) {
		double v = depth * 0.1 + ((x + z) & 1) * 0.2;
		return v < 0.5 ? HIGH : v > 0.9 ? LOW : NORMAL;
	}

	/** L'ombra di ogni altro colore: altezza della colonna {@code (x, z)} e di quella subito a nord ({@code z − 1}). */
	public static int relief(int height, int northHeight, int x, int z) {
		double v = ((double) height - northHeight) * 4.0 / 5.0 + (((x + z) & 1) - 0.5) * 0.4;
		return v > 0.6 ? HIGH : v < -0.6 ? LOW : NORMAL;
	}

	/** Il byte del pixel: colore di base {@code colorId} (0..63) e ombra. */
	public static byte pack(int colorId, int shade) {
		return colorId == 0 ? NO_COLOR : (byte) (colorId << 2 | shade);
	}

	/** Il colore di base di un pixel (0..63). */
	public static int colorId(byte pixel) {
		return (pixel & 0xFF) >> 2;
	}
}
