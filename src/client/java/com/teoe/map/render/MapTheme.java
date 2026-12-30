package com.teoe.map.render;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.style.Palette;

import org.joml.Matrix3x2fStack;

/**
 * Il tema grafico della mappa (WP-70): tavolozza e primitive di disegno condivise da barra, legenda, bottoni, menu,
 * tooltip, selezione e minimappa, al posto dei colori che ogni elemento aveva per conto suo.
 * <p>
 * <b>Stili (WP-153):</b> i colori che cambiano con lo stile e con la vista si leggono a ogni frame dai metodi
 * ({@link #accent()}, {@link #panelColor()}…), mai in un campo {@code static final}; {@code MapStyles} mette la tavolozza
 * del frame ({@link #use}). Le costanti con lo stesso nome sono i colori dello stile classico: servono alle
 * {@code Screen} e a chi disegna fuori dalla mappa.
 * <p>
 * Le primitive disegnano dentro il rettangolo ricevuto (negli stili nuovi i pannelli hanno in più un'ombra di 1 px a
 * destra e in basso): posizioni e misure restano di chi chiama. Colori ARGB; {@link #alpha} e {@link #mix} sono Java
 * puro. Solo render thread (le primitive).
 */
public final class MapTheme {
	/** Fondo dei pannelli: ardesia scuro semitrasparente. */
	public static final int PANEL = 0xD8141921;
	/** Fondo dei pannelli con il cursore sopra. */
	public static final int PANEL_HOVER = 0xE02A3342;
	/** Bordo dei pannelli. */
	public static final int BORDER = 0xFF323C4C;
	/** Riflesso di 1 px sotto il bordo superiore. */
	public static final int HIGHLIGHT = 0x14FFFFFF;
	/** Fondo dei tooltip, quasi opaco. */
	public static final int TOOLTIP = 0xF20E1219;
	/** Colore d'accento: hover, stati attivi, titoli, selezione. */
	public static final int ACCENT = 0xFF5EC8F0;
	/** Testo principale. */
	public static final int TEXT = 0xFFF0F3F7;
	/** Testo secondario (intestazioni, righe di dettaglio). */
	public static final int TEXT_DIM = 0xFF98A4B5;
	/** Testo di una voce disabilitata. */
	public static final int TEXT_DISABLED = 0xFF5D6675;
	/** Fondo delle etichette sopra la mappa (nomi dei checkpoint, numeri dei goal). */
	public static final int LABEL = 0x90000000;
	/** Ombra dei marker, spostata di 1 px in basso a destra. */
	public static final int SHADOW = 0x70000000;
	/**
	 * Freccia degli altri giocatori della stanza (WP-118, {@link OtherPlayersLayer}): arancio, diverso dalla freccia
	 * bianca del giocatore, dall'accento e dai colori di default degli stati.
	 */
	public static final int OTHER_PLAYER = 0xFFFFA23C;
	/** La metà destra della freccia degli altri giocatori, più scura (come {@link PlayerLayer}). */
	public static final int OTHER_PLAYER_SHADE = 0xFFD27A1E;

	/** Ombra dei pannelli negli stili nuovi. */
	private static final int SOFT_SHADOW = 0x50000000;
	/** Lato minimo dei pannelli con i fregi agli angoli: i bottoni non li hanno. */
	private static final int ORNAMENT_FROM = 24;
	private static final int ORNAMENT_LENGTH = 6;

	private static Palette palette = Palette.CLASSIC;

	private MapTheme() {
	}

	/** Mette la tavolozza del frame (WP-153). Render thread. */
	public static void use(Palette p) {
		palette = p;
	}

	/** La tavolozza del frame (WP-153). */
	public static Palette palette() {
		return palette;
	}

	/** Il colore d'accento del frame. */
	public static int accent() {
		return palette.accent();
	}

	/** Il fondo dei pannelli del frame. */
	public static int panelColor() {
		return palette.panel();
	}

	/** Il fondo dei pannelli del frame con il cursore sopra. */
	public static int panelHover() {
		return palette.panelHover();
	}

	/** Il bordo dei pannelli del frame. */
	public static int border() {
		return palette.border();
	}

	/** Il fondo dei tooltip del frame. */
	public static int tooltipColor() {
		return palette.tooltip();
	}

	/** {@code argb} con l'alpha {@code a} (0..255, limitato). */
	public static int alpha(int argb, int a) {
		return (Math.clamp(a, 0, 255) << 24) | (argb & 0xFFFFFF);
	}

	/**
	 * La mescolanza componente per componente (alpha compreso) di {@code from} e {@code to}: {@code t} = 0 dà
	 * {@code from}, 1 dà {@code to} (limitato a 0..1).
	 */
	public static int mix(int from, int to, float t) {
		float k = Math.clamp(t, 0f, 1f);
		int out = 0;
		for (int shift = 0; shift < 32; shift += 8) {
			int a = (from >>> shift) & 0xFF;
			int b = (to >>> shift) & 0xFF;
			out |= Math.round(a + (b - a) * k) << shift;
		}
		return out;
	}

	/** Un pannello del tema in {@code [x0, x1) × [y0, y1)}: fondo {@link #panelColor()}, bordo {@link #border()}. */
	public static void panel(GuiCanvas g, int x0, int y0, int x1, int y1) {
		panel(g, x0, y0, x1, y1, panelColor(), border());
	}

	/**
	 * Un pannello in {@code [x0, x1) × [y0, y1)}: bordo di 1 px senza i quattro pixel d'angolo (angoli smussati), fondo
	 * e riflesso di 1 px in alto. Fondo e bordo non si sovrappongono, così l'alpha resta uniforme.
	 */
	public static void panel(GuiCanvas g, int x0, int y0, int x1, int y1, int background, int border) {
		if (x1 - x0 < 3 || y1 - y0 < 3) {
			g.fill(x0, y0, x1, y1, background);
			return;
		}
		boolean plain = palette.plain();
		if (plain) {
			g.fill(x0 + 1, y0 + 1, x1 - 1, y1 - 1, background);
		} else {
			// WP-153: ombra, e un fondo che si schiarisce verso l'alto col colore d'accento
			g.fill(x0 + 2, y1, x1, y1 + 1, SOFT_SHADOW);
			g.fill(x1, y0 + 2, x1 + 1, y1, SOFT_SHADOW);
			g.fillGradient(x0 + 1, y0 + 1, x1 - 1, y1 - 1,
					alpha(mix(background, accent(), 0.09f), background >>> 24), background);
		}
		g.fill(x0 + 1, y0 + 1, x1 - 1, y0 + 2, HIGHLIGHT);
		g.fill(x0 + 1, y0, x1 - 1, y0 + 1, border);
		g.fill(x0 + 1, y1 - 1, x1 - 1, y1, border);
		g.fill(x0, y0 + 1, x0 + 1, y1 - 1, border);
		g.fill(x1 - 1, y0 + 1, x1, y1 - 1, border);
		if (!plain && x1 - x0 >= ORNAMENT_FROM && y1 - y0 >= ORNAMENT_FROM) {
			brackets(g, x0, y0, x1, y1, ORNAMENT_LENGTH, palette.ornament());
		}
	}

	/** I fregi ai quattro angoli di {@code [x0, x1) × [y0, y1)}, sul bordo smussato: due tratti lunghi {@code len} (WP-153). */
	public static void brackets(GuiCanvas g, int x0, int y0, int x1, int y1, int len, int argb) {
		g.fill(x0 + 1, y0, x0 + 1 + len, y0 + 1, argb);
		g.fill(x0, y0 + 1, x0 + 1, y0 + 1 + len, argb);
		g.fill(x1 - 1 - len, y0, x1 - 1, y0 + 1, argb);
		g.fill(x1 - 1, y0 + 1, x1, y0 + 1 + len, argb);
		g.fill(x0 + 1, y1 - 1, x0 + 1 + len, y1, argb);
		g.fill(x0, y1 - 1 - len, x0 + 1, y1 - 1, argb);
		g.fill(x1 - 1 - len, y1 - 1, x1 - 1, y1, argb);
		g.fill(x1 - 1, y1 - 1 - len, x1, y1 - 1, argb);
	}

	/** Una circonferenza larga un pixel con centro {@code (cx, cy)} e raggio {@code r}, in pixel della GUI (WP-153). */
	public static void ring(GuiCanvas g, double cx, double cy, double r, int argb) {
		int sides = 32;
		double px = cx + r;
		double py = cy;
		for (int i = 1; i <= sides; i++) {
			double a = 2 * Math.PI * i / sides;
			double x = cx + r * Math.cos(a);
			double y = cy + r * Math.sin(a);
			line(g, px, py, x, y, argb);
			px = x;
			py = y;
		}
	}

	/**
	 * La cornice di un tooltip con l'angolo in alto a sinistra in {@code (x, y)} e lato {@code w × h}: pannello quasi
	 * opaco e una riga d'accento sotto il bordo superiore.
	 */
	public static void tooltip(GuiCanvas g, int x, int y, int w, int h) {
		panel(g, x, y, x + w, y + h, tooltipColor(), border());
		g.fill(x + 1, y + 1, x + w - 1, y + 2, alpha(accent(), 0x90));
	}

	/**
	 * Una linea di 1 px (un quad ruotato) da {@code (x0, y0)} a {@code (x1, y1)} in pixel della GUI, già ritagliata
	 * allo schermo da chi chiama (coordinate float: lontano dallo schermo perdono precisione). Linea delle code di
	 * navigazione ({@code NavLayer}) e delle highway (WP-94).
	 */
	public static void line(GuiCanvas g, double x0, double y0, double x1, double y1, int argb) {
		line(g, x0, y0, x1, y1, 1, argb);
	}

	/**
	 * Una linea larga {@code width} pixel della GUI (il quad ruotato di {@link #line(GuiCanvas, double, double, double,
	 * double, int)} alto {@code width} invece di 1, centrato sulla linea; estremi tagliati dritti), già ritagliata allo
	 * schermo da chi chiama. Segmenti e rette disegnati sulla mappa (WP-95).
	 */
	public static void line(GuiCanvas g, double x0, double y0, double x1, double y1, double width, int argb) {
		double dx = x1 - x0;
		double dy = y1 - y0;
		double len = Math.sqrt(dx * dx + dy * dy);
		Matrix3x2fStack pose = g.pose();
		pose.pushMatrix();
		pose.translate((float) x0, (float) y0);
		pose.rotate((float) Math.atan2(dy, dx));
		pose.scale((float) len, (float) width);
		pose.translate(0f, -0.5f);
		g.fill(0, 0, 1, 1, argb);
		pose.popMatrix();
	}
}
