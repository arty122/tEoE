package com.teoe.map.checkpoint;

import com.teoe.map.action.MapMessages;
import com.teoe.map.action.PointContext;
import com.teoe.map.compat.Client;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CoordText;
import com.teoe.map.core.DimKey;
import com.teoe.map.view.MapController;
import com.teoe.map.view.ViewManager;

//? if >=26.1 {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * La schermata per creare o modificare un checkpoint (WP09): nome, colore (una palette di 8 colori più un campo hex
 * {@code #RRGGBB} o {@code #AARRGGBB}) e, solo quando si crea dall'overlay, la dimensione (Overworld o Nether; di
 * default quella del giocatore). La posizione è quella del punto cliccato, convertita nella dimensione scelta.
 * <p>
 * Aprire la schermata chiude la mappa; alla chiusura (Fatto, Annulla o {@code ESC}) la mappa si riapre con la stessa
 * vista e la stessa camera ({@link MapController#resume()}). Il gioco non va in pausa.
 */
public final class CheckpointEditScreen extends Screen {
	/** La palette: rosso, arancione, giallo, verde, ciano, blu, magenta, bianco. */
	public static final int[] PALETTE = {
			0xFFE53935, 0xFFFB8C00, 0xFFFDD835, 0xFF43A047, 0xFF00ACC1, 0xFF1E88E5, 0xFFD81B60, 0xFFFFFFFF};
	private static final int TEXT = 0xFFFFFFFF;
	private static final int TEXT_SECONDARY = 0xFFA0A0A0;
	private static final int TEXT_ERROR = 0xFFFF5555;
	private static final int SWATCH = 20;
	private static final int SWATCH_GAP = 4;
	private static final int FIELD_WIDTH = PALETTE.length * SWATCH + (PALETTE.length - 1) * SWATCH_GAP;

	private final @Nullable PointContext point;
	private final @Nullable Checkpoint editing;
	private final List<DimKey> dimChoices;
	private DimKey dim;
	private String name;
	private @Nullable Integer argb;

	private EditBox nameBox;
	private EditBox hexBox;
	private Button doneButton;
	private final List<Button> swatches = new ArrayList<>(PALETTE.length);
	private int top;

	private CheckpointEditScreen(Component title, @Nullable PointContext point, @Nullable Checkpoint editing,
			List<DimKey> dimChoices, DimKey dim, String name, int argb) {
		super(title);
		this.point = point;
		this.editing = editing;
		this.dimChoices = List.copyOf(dimChoices);
		this.dim = dim;
		this.name = name;
		this.argb = argb;
	}

	/**
	 * Nuovo checkpoint nel punto {@code ctx}. Nell'overlay si sceglie tra Overworld e Nether (default
	 * {@code playerDim} se è una delle due, altrimenti l'Overworld); nelle altre viste la dimensione è quella della
	 * vista.
	 */
	public static CheckpointEditScreen create(PointContext ctx, @Nullable DimKey playerDim, String defaultName) {
		List<DimKey> choices = dimChoices(ctx);
		DimKey dim = playerDim != null && choices.contains(playerDim) ? playerDim : choices.getFirst();
		return new CheckpointEditScreen(Component.translatable("teoe_map.checkpoint.title.create"), ctx, null, choices,
				dim, defaultName, PALETTE[0]);
	}

	/** Modifica nome e colore di {@code c} (posizione e dimensione restano). */
	public static CheckpointEditScreen edit(Checkpoint c) {
		return new CheckpointEditScreen(Component.translatable("teoe_map.checkpoint.title.edit"), null, c,
				List.of(c.dim()), c.dim(), c.name(), c.argb());
	}

	/** Le dimensioni in cui si può creare un checkpoint dal punto {@code ctx}: overlay → Overworld e Nether. */
	static List<DimKey> dimChoices(PointContext ctx) {
		if (ctx.viewDim().equals(DimKey.OVERWORLD) && ctx.shows(DimKey.NETHER)) {
			return List.of(DimKey.OVERWORLD, DimKey.NETHER);
		}
		return List.of(ctx.viewDim());
	}

	/** Il checkpoint che la schermata crea (o la versione modificata), senza salvarlo. */
	static Checkpoint build(@Nullable PointContext point, @Nullable Checkpoint editing, DimKey dim, String name,
			int argb, UUID newId, long now) {
		String n = CheckpointStore.sanitizeName(name);
		if (editing != null) {
			return editing.with(n, argb, editing.blockX(), editing.blockZ()); // source resta (WP-49)
		}
		BlockXZ p = point.in(dim);
		return new Checkpoint(newId, n, argb, dim, p.x(), p.z(), now);
	}

	@Override
	protected void init() {
		swatches.clear();
		int cx = width / 2;
		int left = cx - FIELD_WIDTH / 2;
		top = Math.max(8, height / 2 - (dimChoices.size() > 1 ? 92 : 80));
		int y = top + 20;

		nameBox = new EditBox(font, left, y + 10, FIELD_WIDTH, 20, Component.translatable("teoe_map.checkpoint.name"));
		nameBox.setMaxLength(CheckpointStore.MAX_NAME_LENGTH);
		nameBox.setValue(name);
		nameBox.setResponder(v -> {
			name = v;
			updateDone();
		});
		addRenderableWidget(nameBox);
		y += 40;

		for (int i = 0; i < PALETTE.length; i++) {
			int color = PALETTE[i];
			Button b = Button.builder(Component.empty(), btn -> selectColor(color))
					.bounds(left + i * (SWATCH + SWATCH_GAP), y + 10, SWATCH, SWATCH)
					.build();
			swatches.add(addRenderableWidget(b));
		}
		y += 34;

		hexBox = new EditBox(font, left, y, FIELD_WIDTH, 20, Component.translatable("teoe_map.checkpoint.hex"));
		hexBox.setMaxLength(9);
		hexBox.setValue(argb == null ? "" : hexOf(argb));
		hexBox.setResponder(v -> {
			argb = TeoeMapConfig.parseColor(v);
			hexBox.setTextColor(argb == null ? TEXT_ERROR : EditBox.DEFAULT_TEXT_COLOR);
			updateDone();
		});
		addRenderableWidget(hexBox);
		y += 26;

		if (dimChoices.size() > 1) {
			addRenderableWidget(CycleButton.builder(ViewManager::dimName, dim)
					.withValues(dimChoices)
					.create(left, y, FIELD_WIDTH, 20, Component.translatable("teoe_map.checkpoint.dimension"),
							(btn, value) -> dim = value));
			y += 24;
		}
		y += 14; // riga della posizione

		int half = (FIELD_WIDTH - 4) / 2;
		doneButton = addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> save())
				.bounds(left, y, half, 20).build());
		addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
				.bounds(left + FIELD_WIDTH - half, y, half, 20).build());
		updateDone();
		setInitialFocus(nameBox);
	}

	private void selectColor(int color) {
		hexBox.setValue(hexOf(color)); // il responder aggiorna argb
	}

	/** {@code #RRGGBB} se opaco, altrimenti {@code #AARRGGBB}. */
	static String hexOf(int argb) {
		String s = TeoeMapConfig.formatColor(argb);
		return (argb >>> 24) == 0xFF ? "#" + s.substring(3) : s;
	}

	private void updateDone() {
		if (doneButton != null) {
			doneButton.active = argb != null && !name.isBlank();
		}
	}

	private void save() {
		if (argb == null || name.isBlank()) {
			return;
		}
		CheckpointStore store = Checkpoints.current();
		if (store == null) {
			MapMessages.error(Component.translatable("teoe_map.checkpoint.no_session"));
			onClose();
			return;
		}
		Checkpoint c = build(point, editing, dim, name, argb, UUID.randomUUID(), System.currentTimeMillis());
		if (editing != null) {
			store.update(c);
		} else {
			store.add(c);
			MapMessages.info(MapMessages.withDetail(Component.translatable("teoe_map.checkpoint.created"),
					Component.literal(c.name())));
		}
		onClose();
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
		g.drawString(font, Component.translatable("teoe_map.checkpoint.name"), left, top + 20, TEXT_SECONDARY);
		g.drawString(font, Component.translatable("teoe_map.checkpoint.color"), left, top + 60, TEXT_SECONDARY);
		for (int i = 0; i < swatches.size(); i++) {
			Button b = swatches.get(i);
			g.fill(b.getX() + 3, b.getY() + 3, b.getX() + b.getWidth() - 3, b.getY() + b.getHeight() - 3, PALETTE[i]);
			if (argb != null && argb == PALETTE[i]) {
				g.renderOutline(b.getX() - 2, b.getY() - 2, b.getWidth() + 4, b.getHeight() + 4, TEXT);
			}
		}
		// Anteprima del colore accanto al campo hex.
		if (argb != null) {
			int px = hexBox.getX() + hexBox.getWidth() + 4;
			g.fill(px, hexBox.getY() + 2, px + 16, hexBox.getY() + 18, argb);
		}
		g.drawCenteredString(font, positionText(), cx, doneButton.getY() - 12, TEXT_SECONDARY);
	}

	private Component positionText() {
		int x;
		int z;
		if (editing != null) {
			x = editing.blockX();
			z = editing.blockZ();
		} else {
			BlockXZ p = point.in(dim);
			x = p.x();
			z = p.z();
		}
		return positionText(dim, x, z, MapMessages.coordsHidden());
	}

	/** La riga della posizione, "Overworld: X 120  Z -45"; con <i>Nascondi coordinate</i> "X ???  Z ???" (WP-50). */
	static Component positionText(DimKey dim, int x, int z, boolean hidden) {
		return Component.translatable("teoe_map.checkpoint.position", ViewManager.dimName(dim),
				CoordText.of(x, hidden), CoordText.of(z, hidden));
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public void onClose() {
		closeAndResumeMap();
	}

	/** Chiude la {@code Screen} attuale e riapre la mappa com'era. */
	static void closeAndResumeMap() {
		Client.setScreen(null);
		MapController.get().resume();
	}
}
