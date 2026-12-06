package com.teoe.map.draw;

import com.teoe.map.action.ContextMenu;
import com.teoe.map.action.MapActions;
import com.teoe.map.action.MapMessages;
import com.teoe.map.select.AreaSelection;
import com.teoe.map.view.MapController;

import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Il menu del tasto destro su una forma in modalità disegno (WP-95): il {@link ContextMenu} della mappa con
 * l'intestazione del tipo ({@link DrawingKind#translationKey()}) e due voci, <i>Modifica…</i> (apre
 * {@link DrawingEditScreen}, la modalità disegno resta) ed <i>Elimina</i> (toglie subito la forma, conferma nell'action
 * bar, senza {@code Screen} né annullamento, come <i>Elimina</i> dei checkpoint). Solo render thread.
 */
public final class DrawingMenu {
	static final String EDIT_KEY = "teoe_map.draw.edit";
	static final String DELETE_KEY = "teoe_map.draw.delete";
	static final String DELETED_KEY = "teoe_map.draw.deleted";

	private DrawingMenu() {
	}

	/** Apre il menu di {@code d} all'angolo {@code (x, y)}, in pixel della GUI. */
	static void open(Drawing d, double x, double y) {
		AreaSelection.clear(); // come il menu del punto: niente selezione tenuta sotto questo menu
		MapActions.menu().open(Component.translatable(d.kind().translationKey()),
				entries(() -> edit(d), () -> delete(d)), x, y);
	}

	/** Le voci del menu: <i>Modifica…</i>, poi <i>Elimina</i>. */
	static List<ContextMenu.Entry> entries(Runnable edit, Runnable delete) {
		return List.of(new ContextMenu.Entry(Component.translatable(EDIT_KEY), edit),
				new ContextMenu.Entry(Component.translatable(DELETE_KEY), delete));
	}

	private static void edit(Drawing d) {
		MapController.get().openKeepingDrawMode(DrawingEditScreen.edit(d));
	}

	private static void delete(Drawing d) {
		DrawingStore store = Drawings.current();
		if (store != null && store.remove(d.id())) {
			MapMessages.info(MapMessages.withDetail(Component.translatable(DELETED_KEY),
					Component.translatable(d.kind().translationKey())));
		}
	}
}
