package com.teoe.map.style;

import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.DimKey;
import com.teoe.map.render.MapTheme;

/**
 * I colori di uno stile in una vista (WP-153). Java puro, immutabile. I testi sono chiari in tutti gli stili, quindi
 * restano le costanti di {@code MapTheme}; qui ci sono i colori che cambiano.
 *
 * @param background  colore del fondo della mappa, senza alpha (l'opacità è quella della config)
 * @param panel       fondo dei pannelli, ARGB
 * @param panelHover  fondo dei bottoni col cursore sopra
 * @param border      bordo dei pannelli
 * @param tooltip     fondo di tooltip e menu
 * @param accent      hover, stati attivi, titoli, selezione
 * @param ornament    fregi di pannelli e cornici; 0 = nessuno
 * @param gridRegion  griglia: bordi delle regioni
 * @param gridChunk   griglia: bordi dei chunk
 * @param patternTint colore dei motivi dello sfondo, senza alpha
 * @param contours    opacità delle curve di livello, 0..1
 * @param stars       opacità del cielo stellato, 0..1
 * @param paper       opacità delle macchie della carta, 0..1
 * @param embers      intensità delle braci, 0..1
 * @param vignette    opacità dell'ombra ai bordi, 0..1
 */
public record Palette(int background, int panel, int panelHover, int border, int tooltip, int accent, int ornament,
		int gridRegion, int gridChunk, int patternTint, float contours, float stars, float paper, float embers,
		float vignette) {
	/** L'aspetto di prima del WP-153: gli stessi valori delle costanti di {@code MapTheme}. */
	public static final Palette CLASSIC = new Palette(TeoeMapConfig.BACKGROUND_RGB, MapTheme.PANEL,
			MapTheme.PANEL_HOVER, MapTheme.BORDER, MapTheme.TOOLTIP, MapTheme.ACCENT, 0, 0x40C8DCFF,
			0x14FFFFFF, 0xFFFFFF, 0, 0, 0, 0, 0);
	static final Palette OVERWORLD = new Palette(0x0E1D36, 0xDC121A26, 0xE8223247, 0xFF2F4257, 0xF40C131D,
			0xFF5EC8F0, 0xFF5EC8F0, 0x3CA8D4F0, 0x14C8E4FF, 0x9CCBE6, 0.13f, 0, 0, 0, 0.55f);
	static final Palette NETHER = new Palette(0x300E10, 0xDC1F1213, 0xE83B2224, 0xFF4F2E2E, 0xF4170C0D,
			0xFFFF7A66, 0xFFFF7A66, 0x38FFB09A, 0x12FFD0C0, 0xFF8A5C, 0.13f, 0, 0, 1, 0.6f);
	/** Rosa di chorus: diverso dal viola delle aree mappate e dei marker dell'altra dimensione. */
	static final Palette END = new Palette(0x1D1038, 0xDC191326, 0xE8302547, 0xFF443553, 0xF4120D1C,
			0xFFF29BE8, 0xFFF29BE8, 0x34E0C8F8, 0x12F0E0FF, 0xE6D4FF, 0, 0.9f, 0, 0, 0.6f);
	static final Palette OVERLAY = new Palette(0x0C2428, 0xDC121C1F, 0xE8213639, 0xFF2C4A4A, 0xF40C1416,
			0xFF6FE0CF, 0xFF6FE0CF, 0x3CB0E8E0, 0x14D0F8F0, 0x8FD8CC, 0.13f, 0, 0, 0.35f, 0.55f);
	/** Fregi d'oro e accento verderame: un accento dorato si perderebbe sui disegni, gialli di default. */
	static final Palette ATLAS = new Palette(0x352210, 0xE4231810, 0xF03F2D1D, 0xFF5E4528, 0xF61B120B,
			0xFF7FD1B9, 0xFFC9A05A, 0x40E2C48C, 0x14F0DCB0, 0xD9B777, 0.14f, 0, 0.2f, 0, 0.75f);

	/** La tavolozza di {@code style} per la vista con lo spazio di {@code spaceDim} ({@code overlay}: OW+Nether). */
	public static Palette of(MapStyle style, DimKey spaceDim, boolean overlay) {
		return switch (style) {
			case CLASSIC -> CLASSIC;
			case ATLAS -> ATLAS;
			case DIMENSIONS -> overlay ? OVERLAY : spaceDim.isNether() ? NETHER
					: spaceDim.equals(DimKey.END) ? END : OVERWORLD;
		};
	}

	/** {@code true} se è l'aspetto di prima: niente gradienti, ombre e fregi. */
	public boolean plain() {
		return ornament == 0;
	}

	/** La tavolozza a {@code t} (0..1) tra {@code a} e {@code b}; agli estremi sono proprio {@code a} e {@code b}. */
	static Palette mix(Palette a, Palette b, float t) {
		if (t <= 0 || a.equals(b)) {
			return a;
		}
		if (t >= 1) {
			return b;
		}
		return new Palette(mix(a.background, b.background, t), mix(a.panel, b.panel, t),
				mix(a.panelHover, b.panelHover, t), mix(a.border, b.border, t), mix(a.tooltip, b.tooltip, t),
				mix(a.accent, b.accent, t), mix(a.ornament, b.ornament, t), mix(a.gridRegion, b.gridRegion, t),
				mix(a.gridChunk, b.gridChunk, t), mix(a.patternTint, b.patternTint, t), lerp(a.contours, b.contours, t),
				lerp(a.stars, b.stars, t), lerp(a.paper, b.paper, t), lerp(a.embers, b.embers, t),
				lerp(a.vignette, b.vignette, t));
	}

	private static int mix(int from, int to, float t) {
		return MapTheme.mix(from, to, t);
	}

	private static float lerp(float a, float b, float t) {
		return a + (b - a) * t;
	}
}
