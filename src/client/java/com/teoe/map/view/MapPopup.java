package com.teoe.map.view;

import com.teoe.map.compat.GuiCanvas;

import net.minecraft.client.gui.Font;

/**
 * Un elemento disegnato sopra la mappa che riceve per primo i click (il menu contestuale del WP08). Si installa con
 * {@link MapController#setPopup}; ce n'è uno solo. Si chiude da solo con {@code ESC}, alla chiusura della mappa, al
 * cambio di vista e alla rotellina (lo zoom sposta i punti sotto al menu). Solo render thread.
 */
public interface MapPopup {
	boolean isOpen();

	void close();

	/** Dopo la mappa, la selezione e la barra informativa; solo se {@link #isOpen()}. */
	void render(GuiCanvas g, Font font, int width, int height, double mouseX, double mouseY);

	/**
	 * Un tasto del mouse premuto mentre il popup è aperto, prima della mappa.
	 *
	 * @return true se il click è consumato; false lo passa alla mappa (es. il click destro apre un nuovo menu)
	 */
	boolean mousePressed(int button, double x, double y);
}
