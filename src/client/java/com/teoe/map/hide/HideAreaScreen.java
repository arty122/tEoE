package com.teoe.map.hide;

import com.teoe.map.action.MapMessages;
import com.teoe.map.compat.Client;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.compat.Widgets;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.view.MapController;

//? if >=26.1 {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * La schermata per nascondere un'area (WP-108, modello {@code CheckpointEditScreen}): il nome dell'area (solo i
 * caratteri di {@link HiddenArea#isValidId}, al massimo {@value HiddenArea#MAX_ID_LENGTH}), una riga d'errore (nome
 * vuoto o già usato, anche con maiuscole diverse), <i>Nascondi</i> e <i>Annulla</i>. Con <i>Nascondi</i> l'area si
 * crea già nascosta e l'action bar lo conferma.
 * <p>
 * Aprire la schermata chiude la mappa; alla chiusura la mappa si riapre com'era ({@link MapController#resume()}). Il
 * gioco non va in pausa.
 */
public final class HideAreaScreen extends Screen {
	private static final int TEXT = 0xFFFFFFFF;
	private static final int TEXT_SECONDARY = 0xFFA0A0A0;
	private static final int TEXT_ERROR = 0xFFFF5555;
	private static final int FIELD_WIDTH = 200;

	private final DimKey dim;
	private final ChunkShape shape;
	private String name = "";

	private EditBox nameBox;
	private Button hideButton;
	private int top;

	/**
	 * @param dim   la dimensione dell'area (lo spazio della vista)
	 * @param shape la forma, in chunk di {@code dim}
	 */
	public HideAreaScreen(DimKey dim, ChunkShape shape) {
		super(Component.translatable("teoe_map.hide.screen.title"));
		this.dim = dim;
		this.shape = shape;
	}

	/**
	 * L'errore del nome {@code name} con le aree di {@code store}: vuoto, non valido o già usato; {@code null} se il nome
	 * va bene.
	 */
	static @Nullable Component error(String name, @Nullable HiddenAreaStore store) {
		if (name.isEmpty()) {
			return Component.translatable("teoe_map.hide.error.empty");
		}
		if (!HiddenArea.isValidId(name)) {
			return Component.translatable("teoe_map.hide.error.invalid");
		}
		if (store != null && store.get(name) != null) {
			return Component.translatable("teoe_map.hide.error.taken", store.get(name).id());
		}
		return null;
	}

	@Override
	protected void init() {
		int cx = width / 2;
		int left = cx - FIELD_WIDTH / 2;
		top = Math.max(8, height / 2 - 50);

		nameBox = Widgets.filteredBox(font, left, top + 30, FIELD_WIDTH, 20,
				Component.translatable("teoe_map.hide.screen.name"), HiddenArea::isIdChar);
		nameBox.setMaxLength(HiddenArea.MAX_ID_LENGTH);
		nameBox.setValue(name);
		nameBox.setResponder(v -> {
			name = v;
			updateButton();
		});
		addRenderableWidget(nameBox);

		int y = top + 76;
		int half = (FIELD_WIDTH - 4) / 2;
		hideButton = addRenderableWidget(Button.builder(Component.translatable("teoe_map.hide.screen.confirm"),
				b -> save()).bounds(left, y, half, 20).build());
		addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
				.bounds(left + FIELD_WIDTH - half, y, half, 20).build());
		updateButton();
		setInitialFocus(nameBox);
	}

	private void updateButton() {
		if (hideButton != null) {
			hideButton.active = error(name, HiddenAreas.current()) == null;
		}
	}

	private void save() {
		HiddenAreaStore store = HiddenAreas.current();
		if (store == null || !store.isLoaded()) {
			MapMessages.error(Component.translatable("teoe_map.hide.no_world"));
			onClose();
			return;
		}
		if (error(name, store) != null) {
			return;
		}
		if (store.add(new HiddenArea(name, dim, shape, true, System.currentTimeMillis()))) {
			MapMessages.info(Component.translatable("teoe_map.hide.created", name));
		}
		onClose();
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		int key = event.key();
		if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) && hideButton != null && hideButton.active) {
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
		g.drawString(font, Component.translatable("teoe_map.hide.screen.name"), left, top + 20, TEXT_SECONDARY);
		Component error = error(name, HiddenAreas.current());
		if (error != null && !name.isEmpty()) {
			g.drawString(font, error, left, top + 56, TEXT_ERROR);
		} else {
			g.drawString(font, Component.translatable("teoe_map.hide.screen.hint"), left, top + 56, TEXT_SECONDARY);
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
}
