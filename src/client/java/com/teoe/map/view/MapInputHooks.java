package com.teoe.map.view;

import com.teoe.map.compat.Client;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;

import org.lwjgl.glfw.GLFW;

/**
 * Ingresso dai mixin su {@code MouseHandler} e {@code KeyboardHandler} (e, dal WP-78, su {@code KeyboardInput} e
 * {@code ToggleKeyMapping}: {@link #filtersMovementKeys()}). Pubblico solo perché lo chiamano i mixin: non
 * va usato da altri WP. Gli eventi vanno alla mappa solo se è aperta e non c'è una {@code Screen} né un overlay
 * (schermata di caricamento).
 */
public final class MapInputHooks {
	private MapInputHooks() {
	}

	private static boolean active(Minecraft mc, long window) {
		return MapController.get().isOpen() && Client.screen() == null && Client.overlay() == null
				&& window == mc.getWindow().handle();
	}

	/**
	 * Un tasto del mouse. I click premuti si annullano per il gioco (niente attacco, uso o scelta del blocco, e il mouse
	 * non viene riagganciato); i rilasci passano anche al gioco, così un tasto premuto prima di aprire la mappa non
	 * resta bloccato.
	 *
	 * @return true se l'evento va annullato
	 */
	public static boolean onMouseButton(long window, int button, int action, int modifiers) {
		Minecraft mc = Minecraft.getInstance();
		if (!active(mc, window)) {
			return false;
		}
		MapController.get().input().onMouseButton(button, action, modifiers, guiX(mc), guiY(mc));
		return action == GLFW.GLFW_PRESS;
	}

	/** La rotellina: zoom invece del cambio di slot. @return true se l'evento va annullato */
	public static boolean onScroll(long window, double yOffset) {
		Minecraft mc = Minecraft.getInstance();
		if (!active(mc, window)) {
			return false;
		}
		MapController.get().input().onScroll(yOffset, guiX(mc), guiY(mc));
		return true;
	}

	/** La rotazione della visuale (di norma non avviene già, perché il mouse è sganciato). */
	public static boolean blockTurnPlayer() {
		return MapController.get().isOpen();
	}

	/**
	 * {@code ESC} premuto: chiude il popup se è aperto, altrimenti annulla la forma in costruzione (WP-95), altrimenti
	 * esce dalla modalità disegno (WP-95), altrimenti annulla il poligono in costruzione (WP-84; non c'è mai insieme alla
	 * modalità disegno), altrimenti chiude la mappa, invece di aprire il menu di pausa.
	 *
	 * @return true se va annullato
	 */
	public static boolean onKeyPress(long window, int action, int key) {
		Minecraft mc = Minecraft.getInstance();
		if (key != GLFW.GLFW_KEY_ESCAPE || action != GLFW.GLFW_PRESS || !active(mc, window)) {
			return false;
		}
		MapController c = MapController.get();
		MapPopup popup = c.popup();
		if (popup != null && popup.isOpen()) {
			popup.close();
		} else if (!c.input().cancelDrawing() && !c.input().exitDrawMode() && !c.input().cancelPolygon()) {
			c.close();
		}
		return true;
	}

	/**
	 * {@code true} se accovacciarsi e scattare non vanno al giocatore (WP-78, {@link MapKeyFilter}): mappa aperta e
	 * nessuna {@code Screen}. Main thread (il tick dell'input).
	 */
	public static boolean filtersMovementKeys() {
		return MapController.get().isOpen() && Client.screen() == null;
	}

	/**
	 * {@code true} se la pressione di {@code key} va ignorata (WP-78, {@link MapKeyFilter#ignoresTogglePress}): mappa
	 * aperta, {@code key} è accovacciarsi o scattare e la sua opzione è <i>interruttore</i>.
	 */
	public static boolean ignoresTogglePress(KeyMapping key, boolean down) {
		if (!down || !filtersMovementKeys()) {
			return false;
		}
		Options o = Minecraft.getInstance().options;
		boolean toggleMode = key == o.keyShift && o.toggleCrouch().get() || key == o.keySprint && o.toggleSprint().get();
		return MapKeyFilter.ignoresTogglePress(true, down, toggleMode);
	}

	static double guiX(Minecraft mc) {
		return mc.mouseHandler.getScaledXPos(mc.getWindow());
	}

	static double guiY(Minecraft mc) {
		return mc.mouseHandler.getScaledYPos(mc.getWindow());
	}
}
