package com.teoe.map.compat;

import com.mojang.blaze3d.pipeline.RenderPipeline;

import net.minecraft.client.gui.Font;
//? if >=26.1 {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;

import org.joml.Matrix3x2fStack;

/**
 * Disegno nella GUI con i nomi dei metodi della 1.21.11 (WP-55).
 * <p>
 * Avvolge {@code GuiGraphics} (1.21.11) o {@code GuiGraphicsExtractor} (dalla 26.1, dove testo e bordi hanno nomi
 * nuovi: {@code text}, {@code centeredText}, {@code outline}). Ogni metodo delega e basta. Si crea dove Minecraft passa
 * l'oggetto (elementi dell'HUD, {@code Screen}) e si passa ai layer al posto dell'originale.
 */
public final class GuiCanvas {
	//? if >=26.1 {
	/*private final GuiGraphicsExtractor g;

	public GuiCanvas(GuiGraphicsExtractor g) {
		this.g = g;
	}

	// L'oggetto di Minecraft avvolto.
	public GuiGraphicsExtractor raw() {
		return g;
	}
	*///?} else {
	private final GuiGraphics g;

	public GuiCanvas(GuiGraphics g) {
		this.g = g;
	}

	// L'oggetto di Minecraft avvolto.
	public GuiGraphics raw() {
		return g;
	}
	//?}

	public int guiWidth() {
		return g.guiWidth();
	}

	public int guiHeight() {
		return g.guiHeight();
	}

	public Matrix3x2fStack pose() {
		return g.pose();
	}

	public void enableScissor(int x0, int y0, int x1, int y1) {
		g.enableScissor(x0, y0, x1, y1);
	}

	public void disableScissor() {
		g.disableScissor();
	}

	public void fill(int x0, int y0, int x1, int y1, int argb) {
		g.fill(x0, y0, x1, y1, argb);
	}

	/** Sfumatura verticale da {@code top} a {@code bottom} (WP-153). */
	public void fillGradient(int x0, int y0, int x1, int y1, int top, int bottom) {
		g.fillGradient(x0, y0, x1, y1, top, bottom);
	}

	public void renderOutline(int x, int y, int width, int height, int argb) {
		//? if >=26.1 {
		/*g.outline(x, y, width, height, argb);
		*///?} else
		g.renderOutline(x, y, width, height, argb);
	}

	public void drawString(Font font, String text, int x, int y, int argb) {
		//? if >=26.1 {
		/*g.text(font, text, x, y, argb);
		*///?} else
		g.drawString(font, text, x, y, argb);
	}

	public void drawString(Font font, String text, int x, int y, int argb, boolean shadow) {
		//? if >=26.1 {
		/*g.text(font, text, x, y, argb, shadow);
		*///?} else
		g.drawString(font, text, x, y, argb, shadow);
	}

	public void drawString(Font font, Component text, int x, int y, int argb) {
		//? if >=26.1 {
		/*g.text(font, text, x, y, argb);
		*///?} else
		g.drawString(font, text, x, y, argb);
	}

	public void drawString(Font font, Component text, int x, int y, int argb, boolean shadow) {
		//? if >=26.1 {
		/*g.text(font, text, x, y, argb, shadow);
		*///?} else
		g.drawString(font, text, x, y, argb, shadow);
	}

	public void drawString(Font font, FormattedCharSequence text, int x, int y, int argb) {
		//? if >=26.1 {
		/*g.text(font, text, x, y, argb);
		*///?} else
		g.drawString(font, text, x, y, argb);
	}

	public void drawString(Font font, FormattedCharSequence text, int x, int y, int argb, boolean shadow) {
		//? if >=26.1 {
		/*g.text(font, text, x, y, argb, shadow);
		*///?} else
		g.drawString(font, text, x, y, argb, shadow);
	}

	public void drawCenteredString(Font font, String text, int x, int y, int argb) {
		//? if >=26.1 {
		/*g.centeredText(font, text, x, y, argb);
		*///?} else
		g.drawCenteredString(font, text, x, y, argb);
	}

	public void drawCenteredString(Font font, Component text, int x, int y, int argb) {
		//? if >=26.1 {
		/*g.centeredText(font, text, x, y, argb);
		*///?} else
		g.drawCenteredString(font, text, x, y, argb);
	}

	/** Regione {@code (u, v)}–{@code (u + regionW, v + regionH)} della texture, disegnata in {@code width × height}. */
	public void blit(RenderPipeline pipeline, Identifier texture, int x, int y, float u, float v, int width,
			int height, int regionW, int regionH, int textureW, int textureH, int argb) {
		g.blit(pipeline, texture, x, y, u, v, width, height, regionW, regionH, textureW, textureH, argb);
	}
}
