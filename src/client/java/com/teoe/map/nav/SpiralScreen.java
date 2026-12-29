package com.teoe.map.nav;

import com.teoe.map.action.MapMessages;
import com.teoe.map.compat.Client;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.compat.Widgets;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CoordText;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.plan.SpiralPlanner;
import com.teoe.map.view.MapController;
import com.teoe.map.view.ViewManager;

import net.minecraft.client.Minecraft;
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

import java.util.Locale;
import java.util.function.Consumer;

/**
 * La schermata di <i>Spirale da qui</i> (WP-17): numero di giri ({@value TeoeMapConfig#MIN_NAV_SPIRAL_TURNS}..
 * {@value TeoeMapConfig#MAX_NAV_SPIRAL_TURNS}, default {@code navSpiralTurns}) e distanza tra i giri in chunk della
 * dimensione della coda ({@value TeoeMapConfig#MIN_NAV_GAP}..{@value TeoeMapConfig#MAX_NAV_GAP}, default
 * {@code navSpiralGap} per entrambe), con la stima della lunghezza della spirale. Titolo ed etichetta del gap indicano
 * la dimensione (Overworld, Nether o End, scelta da {@link NavActions#destination}). <i>Avvia</i> accoda
 * una spirale nella coda di quella dimensione ({@link GoalTarget#spiral}) e conferma come le altre azioni; la coda non parte
 * da sola. Le code sono quelle di quando si è aperta (WP-147): il nome dell'altro giocatore è nel titolo. Con
 * <i>Nascondi coordinate</i> il centro mostra {@code ???} (WP-50).
 * <p>
 * Come {@code checkpoint.CheckpointEditScreen}: aprirla chiude la mappa, alla chiusura (Avvia, Annulla o {@code ESC})
 * la mappa si riapre com'era ({@link MapController#resume()}); il gioco non va in pausa.
 */
public final class SpiralScreen extends Screen {
	private static final int TEXT = 0xFFFFFFFF;
	private static final int TEXT_SECONDARY = 0xFFA0A0A0;
	private static final int TEXT_ERROR = 0xFFFF5555;
	private static final int FIELD_WIDTH = 200;

	private final GoalTarget target;
	private final DimKey dim;
	private final BlockXZ center;
	private @Nullable Integer turns;
	private @Nullable Integer gap;

	private EditBox turnsBox;
	private EditBox gapBox;
	private Button startButton;
	private int top;

	private SpiralScreen(GoalTarget target, DimKey dim, BlockXZ center, int turns, int gap) {
		super(title(target.name(), dim));
		this.target = target;
		this.dim = dim;
		this.center = center;
		this.turns = turns;
		this.gap = gap;
	}

	/** @param name l'altro giocatore, {@code null} per le proprie code */
	static Component title(@Nullable String name, DimKey dim) {
		Component title = Component.translatable("teoe_map.nav.spiral.title", ViewManager.dimName(dim));
		return name == null ? title : Component.translatable("teoe_map.goals.other.status", name, title);
	}

	/**
	 * Una spirale nella coda di {@code dim} (Overworld, Nether o End) di {@code target}, centrata in {@code center}
	 * (blocchi di {@code dim}), con giri e gap della config.
	 */
	static SpiralScreen create(GoalTarget target, DimKey dim, BlockXZ center) {
		TeoeMapConfig c = TeoeMapConfig.get();
		return new SpiralScreen(target, dim, center, c.navSpiralTurns, c.navSpiralGap);
	}

	/** Il numero in {@code text} se è un intero in {@code min..max}, altrimenti {@code null}. */
	static @Nullable Integer parse(String text, int min, int max) {
		try {
			int v = Integer.parseInt(text.strip());
			return v >= min && v <= max ? v : null;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** "Centro (Nether): X 120  Z -45"; con {@code hidden} (<i>Nascondi coordinate</i>, WP-50) "X ???  Z ???". */
	static Component centerText(DimKey dim, BlockXZ center, boolean hidden) {
		return Component.translatable("teoe_map.nav.spiral.center", ViewManager.dimName(dim),
				CoordText.of(center.x(), hidden), CoordText.of(center.z(), hidden));
	}

	/** La stima della lunghezza: "Distanza stimata: 21120 blocchi (21.1 km), 21 goal". */
	static Component estimate(int turns, int gap) {
		long blocks = SpiralPlanner.length(turns, gap);
		return Component.translatable("teoe_map.nav.spiral.estimate", blocks,
				String.format(Locale.ROOT, "%.1f", blocks / 1000.0), 1 + 4 * turns);
	}

	@Override
	protected void init() {
		int cx = width / 2;
		int left = cx - FIELD_WIDTH / 2;
		top = Math.max(8, height / 2 - 70);
		int y = top + 34;

		turnsBox = numberBox(left, y + 10, "teoe_map.nav.spiral.turns", turns, v -> turns = parse(v,
				TeoeMapConfig.MIN_NAV_SPIRAL_TURNS, TeoeMapConfig.MAX_NAV_SPIRAL_TURNS));
		y += 40;
		gapBox = numberBox(left, y + 10, "teoe_map.nav.spiral.gap", gap,
				v -> gap = parse(v, TeoeMapConfig.MIN_NAV_GAP, TeoeMapConfig.MAX_NAV_GAP));
		y += 40 + 14; // riga della stima

		int half = (FIELD_WIDTH - 4) / 2;
		startButton = addRenderableWidget(Button.builder(Component.translatable("teoe_map.nav.spiral.start"),
				b -> start()).bounds(left, y, half, 20).build());
		addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
				.bounds(left + FIELD_WIDTH - half, y, half, 20).build());
		updateStart();
		setInitialFocus(turnsBox);
	}

	/** Un campo numerico; {@code onChange} aggiorna il valore (o {@code null} se non è valido). */
	private EditBox numberBox(int x, int y, String key, @Nullable Integer value,
			Consumer<String> onChange) {
		EditBox box = Widgets.digitBox(font, x, y, FIELD_WIDTH, 20, Component.translatable(key));
		box.setMaxLength(3);
		box.setValue(value == null ? "" : Integer.toString(value));
		box.setResponder(v -> {
			onChange.accept(v);
			updateStart();
		});
		return addRenderableWidget(box);
	}

	private void updateStart() {
		if (turnsBox != null) {
			turnsBox.setTextColor(turns == null ? TEXT_ERROR : EditBox.DEFAULT_TEXT_COLOR);
		}
		if (gapBox != null) {
			gapBox.setTextColor(gap == null ? TEXT_ERROR : EditBox.DEFAULT_TEXT_COLOR);
		}
		if (startButton != null) {
			startButton.active = turns != null && gap != null;
		}
	}

	private void start() {
		if (turns == null || gap == null) {
			return;
		}
		target.spiral(dim, center, turns, gap);
		onClose();
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		int key = event.key();
		if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) && startButton != null
				&& startButton.active) {
			start();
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
		g.drawCenteredString(font, centerText(dim, center, MapMessages.coordsHidden()), cx, top + 14, TEXT_SECONDARY);
		g.drawString(font, Component.translatable("teoe_map.nav.spiral.turns", TeoeMapConfig.MIN_NAV_SPIRAL_TURNS,
				TeoeMapConfig.MAX_NAV_SPIRAL_TURNS), left, turnsBox.getY() - 10, TEXT_SECONDARY);
		g.drawString(font, Component.translatable("teoe_map.nav.spiral.gap", ViewManager.dimName(dim),
				TeoeMapConfig.MIN_NAV_GAP, TeoeMapConfig.MAX_NAV_GAP), left, gapBox.getY() - 10, TEXT_SECONDARY);
		Component estimate = turns != null && gap != null ? estimate(turns, gap)
				: Component.translatable("teoe_map.nav.spiral.invalid");
		g.drawCenteredString(font, estimate, cx, startButton.getY() - 12,
				turns != null && gap != null ? TEXT_SECONDARY : TEXT_ERROR);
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
