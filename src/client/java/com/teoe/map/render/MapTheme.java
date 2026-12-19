package com.teoe.map.render;

import com.teoe.map.compat.GuiCanvas;

import org.joml.Matrix3x2fStack;

/**
 * Il tema grafico della mappa (WP-70): tavolozza e primitive di disegno condivise da barra, legenda, bottoni, menu,
 * tooltip, selezione e minimappa, al posto dei colori che ogni elemento aveva per conto suo.
 * <p>
 * Le primitive disegnano solo dentro il rettangolo ricevuto: posizioni e misure restano di chi chiama. Colori ARGB;
 * {@link #alpha} e {@link #mix} sono Java puro. Solo render thread (le primitive).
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

	private MapTheme() {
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

	/** Un pannello del tema in {@code [x0, x1) × [y0, y1)}: fondo {@link #PANEL}, bordo {@link #BORDER}. */
	public static void panel(GuiCanvas g, int x0, int y0, int x1, int y1) {
		panel(g, x0, y0, x1, y1, PANEL, BORDER);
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
		g.fill(x0 + 1, y0 + 1, x1 - 1, y1 - 1, background);
		g.fill(x0 + 1, y0 + 1, x1 - 1, y0 + 2, HIGHLIGHT);
		g.fill(x0 + 1, y0, x1 - 1, y0 + 1, border);
		g.fill(x0 + 1, y1 - 1, x1 - 1, y1, border);
		g.fill(x0, y0 + 1, x0 + 1, y1 - 1, border);
		g.fill(x1 - 1, y0 + 1, x1, y1 - 1, border);
	}

	/**
	 * La cornice di un tooltip con l'angolo in alto a sinistra in {@code (x, y)} e lato {@code w × h}: pannello quasi
	 * opaco e una riga d'accento sotto il bordo superiore.
	 */
	public static void tooltip(GuiCanvas g, int x, int y, int w, int h) {
		panel(g, x, y, x + w, y + h, TOOLTIP, BORDER);
		g.fill(x + 1, y + 1, x + w - 1, y + 2, alpha(ACCENT, 0x90));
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
