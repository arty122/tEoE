package com.teoe.map.draw;

import com.teoe.map.action.MapMessages;
import com.teoe.map.checkpoint.CheckpointEditScreen;
import com.teoe.map.compat.Client;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.draw.DrawingViews.View;
import com.teoe.map.view.MapController;
import com.teoe.map.view.ViewManager;

//? if >=26.1 {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * La finestra di modifica di una forma (WP-95), sul modello di {@link CheckpointEditScreen}: per segmento e retta il
 * colore della linea e lo spessore (cursore {@value Drawing#MIN_WIDTH}..{@value Drawing#MAX_WIDTH} px), per rettangolo
 * e cerchio il colore del riempimento. Il colore si sceglie dalla palette di 8 colori (cambia RGB e tiene l'alpha del
 * campo hex) o si scrive nel campo hex ({@code #AARRGGBB} o {@code #RRGGBB}). Per tutte le forme la vista (WP-111,
 * {@link DrawingViews}): overlay, Overworld o Nether, spenta per le forme dell'End e delle dimensioni custom; una vista
 * in cui la forma non si può spostare mostra l'errore sotto il bottone e spegne <i>Fatto</i>. <i>Fatto</i> (o Invio)
 * salva, <i>Annulla</i> ed {@code ESC} no. Una forma spostata sparisce dalla vista della mappa, che resta quella di
 * prima, con un avviso nell'action bar.
 * <p>
 * Aprirla chiude la mappa ({@link MapController#openKeepingDrawMode}: la modalità disegno resta); alla chiusura la
 * mappa si riapre com'era con {@link MapController#resume()}. Il gioco non va in pausa.
 */
public final class DrawingEditScreen extends Screen {
	private static final int[] PALETTE = CheckpointEditScreen.PALETTE;
	private static final int TEXT = 0xFFFFFFFF;
	private static final int TEXT_SECONDARY = 0xFFA0A0A0;
	private static final int TEXT_ERROR = 0xFFFF5555;
	private static final int SWATCH = 20;
	private static final int SWATCH_GAP = 4;
	private static final int FIELD_WIDTH = PALETTE.length * SWATCH + (PALETTE.length - 1) * SWATCH_GAP;
	private static final int CHECKER_LIGHT = 0xFFC0C0C0;
	private static final int CHECKER_DARK = 0xFF808080;
	static final String MOVED_KEY = "teoe_map.draw.moved";

	private final Drawing editing;
	private @Nullable Integer argb;
	private int lineWidth;
	private View view;
	private DrawingViews.@Nullable Error viewError;

	private EditBox hexBox;
	private Button doneButton;
	private final List<Button> swatches = new ArrayList<>(PALETTE.length);
	private int top;

	private DrawingEditScreen(Drawing editing) {
		super(Component.translatable("teoe_map.draw.screen.title",
				Component.translatable(editing.kind().translationKey())));
		this.editing = editing;
		this.argb = editing.argb();
		this.lineWidth = editing.kind().isLine() ? editing.width() : Drawing.DEFAULT_WIDTH;
		this.view = DrawingViews.viewOf(editing);
	}

	/** La finestra per modificare {@code d} (posizione e tipo restano; la vista si può cambiare, WP-111). */
	public static DrawingEditScreen edit(Drawing d) {
		return new DrawingEditScreen(d);
	}

	/** Il colore di una tinta della palette con l'alpha di {@code current} ({@code null}: l'alpha della forma). */
	static int withAlphaOf(int paletteRgb, @Nullable Integer current, int fallback) {
		int alpha = (current != null ? current : fallback) >>> 24;
		return alpha << 24 | paletteRgb & 0xFFFFFF;
	}

	/** {@code #RRGGBB} se opaco, altrimenti {@code #AARRGGBB}. */
	static String hexOf(int argb) {
		String s = TeoeMapConfig.formatColor(argb);
		return (argb >>> 24) == 0xFF ? "#" + s.substring(3) : s;
	}

	@Override
	protected void init() {
		swatches.clear();
		int cx = width / 2;
		int left = cx - FIELD_WIDTH / 2;
		boolean line = editing.kind().isLine();
		top = Math.max(8, height / 2 - (line ? 88 : 74));
		int y = top + 20;

		for (int i = 0; i < PALETTE.length; i++) {
			int color = PALETTE[i];
			Button b = Button.builder(Component.empty(), btn -> selectColor(color))
					.bounds(left + i * (SWATCH + SWATCH_GAP), y + 10, SWATCH, SWATCH)
					.build();
			swatches.add(addRenderableWidget(b));
		}
		y += 34;

		hexBox = new EditBox(font, left, y, FIELD_WIDTH, 20, Component.translatable("teoe_map.draw.screen.hex"));
		hexBox.setMaxLength(9);
		hexBox.setValue(argb == null ? "" : hexOf(argb));
		hexBox.setResponder(v -> {
			argb = TeoeMapConfig.parseColor(v);
			hexBox.setTextColor(argb == null ? TEXT_ERROR : EditBox.DEFAULT_TEXT_COLOR);
			updateDone();
		});
		addRenderableWidget(hexBox);
		y += 26;

		if (line) {
			addRenderableWidget(new WidthSlider(left, y, FIELD_WIDTH, 20));
			y += 26;
		}

		List<View> choices = DrawingViews.choices(editing);
		CycleButton<View> viewButton = CycleButton.builder(DrawingEditScreen::viewName, view)
				.withValues(choices.isEmpty() ? List.of(view) : choices)
				.withTooltip(v -> choices.isEmpty()
						? Tooltip.create(Component.translatable("teoe_map.draw.screen.view_fixed")) : null)
				.create(left, y, FIELD_WIDTH, 20, Component.translatable("teoe_map.draw.screen.view"),
						(btn, value) -> selectView(value));
		viewButton.active = !choices.isEmpty();
		addRenderableWidget(viewButton);
		y += 24 + 12; // riga dell'errore della vista, sempre riservata
		y += 4;

		int half = (FIELD_WIDTH - 4) / 2;
		doneButton = addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> save())
				.bounds(left, y, half, 20).build());
		addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
				.bounds(left + FIELD_WIDTH - half, y, half, 20).build());
		updateDone();
		setInitialFocus(hexBox);
	}

	private void selectColor(int paletteRgb) {
		hexBox.setValue(hexOf(withAlphaOf(paletteRgb, argb, editing.argb()))); // il responder aggiorna argb
	}

	private void selectView(View v) {
		view = v;
		viewError = DrawingViews.moveTo(editing, v).error(); // la geometria non dipende da colore e spessore
		updateDone();
	}

	private void updateDone() {
		if (doneButton != null) {
			doneButton.active = argb != null && viewError == null;
		}
	}

	private void save() {
		if (argb == null) {
			return;
		}
		Drawing moved = DrawingViews.moveTo(editing.with(argb, lineWidth), view).drawing();
		if (moved == null) {
			return;
		}
		DrawingStore store = Drawings.current();
		if (store != null) {
			store.update(moved);
			if (!view.equals(DrawingViews.viewOf(editing))) {
				MapMessages.info(MapMessages.withDetail(Component.translatable(MOVED_KEY), viewName(view)));
			}
		}
		onClose();
	}

	/** Il nome della vista {@code v}: quello del bottone delle viste della mappa. */
	static Component viewName(View v) {
		return v.overlay() ? Component.translatable("teoe_map.view.overlay") : ViewManager.dimName(v.dim());
	}

	/** La chiave del messaggio d'errore per una vista in cui la forma non si sposta. */
	static String errorKey(DrawingViews.Error e) {
		return switch (e) {
			case TOO_FAR -> "teoe_map.draw.screen.view_too_far";
			case DEGENERATE -> "teoe_map.draw.screen.view_degenerate";
			case UNRELATED -> "teoe_map.draw.screen.view_fixed";
		};
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		int key = event.key();
		if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) && doneButton != null && doneButton.active) {
			save();
			return true;
		}
		return super.keyPressed(event);
	}

	//? if >=26.1 {
	/*@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		super.extractRenderState(graphics, mouseX, mouseY, delta);
		draw(new GuiCanvas(graphics));
	}
	*///?} else {
	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
		super.render(graphics, mouseX, mouseY, delta);
		draw(new GuiCanvas(graphics));
	}
	//?}

	private void draw(GuiCanvas g) {
		int cx = width / 2;
		int left = cx - FIELD_WIDTH / 2;
		g.drawCenteredString(font, title, cx, top, TEXT);
		String label = editing.kind().isLine() ? "teoe_map.draw.screen.color" : "teoe_map.draw.screen.fill";
		g.drawString(font, Component.translatable(label), left, top + 20, TEXT_SECONDARY);
		for (int i = 0; i < swatches.size(); i++) {
			Button b = swatches.get(i);
			g.fill(b.getX() + 3, b.getY() + 3, b.getX() + b.getWidth() - 3, b.getY() + b.getHeight() - 3, PALETTE[i]);
			if (argb != null && (argb & 0xFFFFFF) == (PALETTE[i] & 0xFFFFFF)) {
				g.renderOutline(b.getX() - 2, b.getY() - 2, b.getWidth() + 4, b.getHeight() + 4, TEXT);
			}
		}
		// Anteprima del colore accanto al campo hex, su una scacchiera per vedere l'alpha.
		if (argb != null) {
			int px = hexBox.getX() + hexBox.getWidth() + 4;
			int py = hexBox.getY() + 2;
			for (int i = 0; i < 4; i++) {
				for (int j = 0; j < 4; j++) {
					g.fill(px + i * 4, py + j * 4, px + i * 4 + 4, py + j * 4 + 4,
							(i + j) % 2 == 0 ? CHECKER_LIGHT : CHECKER_DARK);
				}
			}
			g.fill(px, py, px + 16, py + 16, argb);
		}
		if (viewError != null) {
			g.drawCenteredString(font, Component.translatable(errorKey(viewError)), cx, doneButton.getY() - 16, TEXT_ERROR);
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public void onClose() {
		Client.setScreen(null);
		MapController.get().resume();
	}

	/** La posizione 0..1 del cursore per lo spessore {@code v}. */
	static double sliderPosition(int v) {
		return (double) (v - Drawing.MIN_WIDTH) / (Drawing.MAX_WIDTH - Drawing.MIN_WIDTH);
	}

	/** Lo spessore intero della posizione {@code position} (0..1) del cursore. */
	static int sliderValue(double position) {
		return Drawing.MIN_WIDTH + (int) Math.round(Math.clamp(position, 0, 1) * (Drawing.MAX_WIDTH - Drawing.MIN_WIDTH));
	}

	/** Il cursore dello spessore, a passi interi da {@value Drawing#MIN_WIDTH} a {@value Drawing#MAX_WIDTH}. */
	private final class WidthSlider extends AbstractSliderButton {
		WidthSlider(int x, int y, int w, int h) {
			super(x, y, w, h, Component.empty(), sliderPosition(lineWidth));
			updateMessage();
		}

		@Override
		protected void updateMessage() {
			setMessage(Component.translatable("teoe_map.draw.screen.width", sliderValue(value)));
		}

		@Override
		protected void applyValue() {
			lineWidth = sliderValue(value);
		}
	}
}
