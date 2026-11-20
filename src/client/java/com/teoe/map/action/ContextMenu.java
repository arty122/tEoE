package com.teoe.map.action;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.MapPopup;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.Objects;

/**
 * Il menu contestuale della mappa (SPEC §8), disegnato dentro la mappa e non come {@code Screen}: una riga di
 * intestazione facoltativa e una lista verticale di voci. Hover evidenziato, click sinistro su una voce la esegue,
 * click fuori o {@code ESC} chiudono, click destro chiude e lascia che la mappa apra un nuovo menu. Il menu si apre
 * all'angolo del cursore e, se non ci sta, si ribalta verso sinistra o verso l'alto; non esce mai dallo schermo.
 * <p>
 * Lo stesso componente serve per i punti e per le aree. Solo render thread.
 * <p>
 * WP-70: pannello del tema ({@link MapTheme}); la voce sotto il cursore ha un fondo d'accento leggero e una barretta
 * d'accento a sinistra.
 */
public final class ContextMenu implements MapPopup {
	static final int PADDING = 3;
	static final int ROW_HEIGHT = 12;
	private static final int HEADER_GAP = 3;
	private static final int BACKGROUND = MapTheme.TOOLTIP;
	private static final int BORDER = MapTheme.BORDER;
	private static final int HOVER = MapTheme.alpha(MapTheme.ACCENT, 0x30);
	private static final int HOVER_BAR = MapTheme.ACCENT;
	private static final int TEXT = MapTheme.TEXT;
	private static final int TEXT_DISABLED = MapTheme.TEXT_DISABLED;
	private static final int TEXT_HEADER = MapTheme.TEXT_DIM;

	/** Una voce; {@code action == null} è una voce disabilitata (es. "Nessuna azione"). */
	public record Entry(Component label, @Nullable Runnable action) {
		public Entry {
			Objects.requireNonNull(label, "label");
		}
	}

	private boolean open;
	private double anchorX;
	private double anchorY;
	private @Nullable Component header;
	private List<Entry> entries = List.of();
	/** Riquadro dell'ultimo frame disegnato: {@code x, y, larghezza, altezza}. */
	private int[] box;

	/**
	 * Apre il menu (o lo sostituisce, se è già aperto) all'angolo {@code (x, y)} in pixel della GUI.
	 *
	 * @param header una riga grigia sopra le voci (es. le coordinate), o {@code null}
	 */
	public void open(@Nullable Component header, List<Entry> entries, double x, double y) {
		this.header = header;
		this.entries = List.copyOf(entries);
		this.anchorX = x;
		this.anchorY = y;
		this.box = null;
		this.open = true;
	}

	@Override
	public boolean isOpen() {
		return open;
	}

	@Override
	public void close() {
		open = false;
		box = null;
	}

	/** Le voci del menu aperto. */
	public List<Entry> entries() {
		return entries;
	}

	@Override
	public void render(GuiCanvas g, Font font, int width, int height, double mouseX, double mouseY) {
		int[] b = layout(font, width, height);
		int x = b[0];
		int y = b[1];
		MapTheme.panel(g, x, y, x + b[2], y + b[3], BACKGROUND, BORDER);
		int rowsTop = rowsTop(b);
		if (header != null) {
			g.drawString(font, header, x + PADDING + 1, y + PADDING + 2, TEXT_HEADER, false);
			g.fill(x + 1, rowsTop - HEADER_GAP + 1, x + b[2] - 1, rowsTop - HEADER_GAP + 2, BORDER);
		}
		int hovered = rowAt(b, mouseX, mouseY);
		for (int i = 0; i < entries.size(); i++) {
			Entry e = entries.get(i);
			int ry = rowsTop + i * ROW_HEIGHT;
			if (i == hovered && e.action() != null) {
				g.fill(x + 1, ry, x + b[2] - 1, ry + ROW_HEIGHT, HOVER);
				g.fill(x + 1, ry, x + 3, ry + ROW_HEIGHT, HOVER_BAR);
			}
			g.drawString(font, e.label(), x + PADDING + 1, ry + 2, e.action() != null ? TEXT : TEXT_DISABLED, false);
		}
	}

	@Override
	public boolean mousePressed(int button, double x, double y) {
		int[] b = box;
		if (b == null || !inside(b, x, y)) {
			close();
			// Il click destro fuori dal menu ne apre uno nuovo; gli altri chiudono e basta.
			return button != GLFW.GLFW_MOUSE_BUTTON_RIGHT;
		}
		if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
			return true;
		}
		int row = rowAt(b, x, y);
		if (row >= 0 && entries.get(row).action() != null) {
			Runnable action = entries.get(row).action();
			close();
			action.run();
		}
		return true;
	}

	private int[] layout(Font font, int screenW, int screenH) {
		int textW = header == null ? 0 : font.width(header);
		for (Entry e : entries) {
			textW = Math.max(textW, font.width(e.label()));
		}
		int w = textW + 2 * (PADDING + 1);
		int h = entries.size() * ROW_HEIGHT + 2 * PADDING + (header == null ? 0 : ROW_HEIGHT + HEADER_GAP);
		int[] pos = place(anchorX, anchorY, w, h, screenW, screenH);
		box = new int[] {pos[0], pos[1], w, h};
		return box;
	}

	/**
	 * Posizione dell'angolo in alto a sinistra di un riquadro {@code w × h} aperto in {@code (anchorX, anchorY)}: a
	 * destra e sotto il cursore; se sfora si ribalta a sinistra o in alto; se non ci sta neanche così si appoggia al
	 * bordo destro o inferiore dello schermo (a 0 se è più grande dello schermo).
	 */
	static int[] place(double anchorX, double anchorY, int w, int h, int screenW, int screenH) {
		return new int[] {placeAxis(anchorX, w, screenW), placeAxis(anchorY, h, screenH)};
	}

	private static int placeAxis(double anchor, int size, int screen) {
		int a = (int) Math.floor(anchor);
		if (a + size <= screen) {
			return Math.max(0, a);
		}
		return a - size >= 0 ? a - size : Math.max(0, screen - size);
	}

	private int rowsTop(int[] b) {
		return b[1] + PADDING + (header == null ? 0 : ROW_HEIGHT + HEADER_GAP);
	}

	private int rowAt(int[] b, double x, double y) {
		if (!inside(b, x, y)) {
			return -1;
		}
		int row = (int) Math.floor((y - rowsTop(b)) / ROW_HEIGHT);
		return row >= 0 && row < entries.size() ? row : -1;
	}

	private static boolean inside(int[] b, double x, double y) {
		return x >= b[0] && x < b[0] + b[2] && y >= b[1] && y < b[1] + b[3];
	}
}
