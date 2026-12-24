package com.teoe.map.blocks;

import com.teoe.map.action.ContextMenu;
import com.teoe.map.action.MapActions;
import com.teoe.map.action.MapMessages;
import com.teoe.map.select.AreaSelection;

import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Il menu del tasto destro su un'area mappata nella modalità mappa (WP-126), come {@code DrawingMenu}: una voce
 * <i>Elimina l'area mappata (N chunk)</i> e, sotto, l'avviso che i blocchi salvati si perdono. Solo render thread.
 */
final class MappedAreaMenu {
	static final String TITLE_KEY = "teoe_map.blocks.area";
	static final String DELETE_KEY = "teoe_map.blocks.delete";
	static final String WARNING_KEY = "teoe_map.blocks.delete.warning";
	static final String DELETED_KEY = "teoe_map.blocks.deleted";

	private MappedAreaMenu() {
	}

	/** Apre il menu di {@code a} all'angolo {@code (x, y)}, in pixel della GUI. */
	static void open(MappedArea a, double x, double y) {
		AreaSelection.clear(); // come il menu del punto: niente selezione tenuta sotto questo menu
		MapActions.menu().open(Component.translatable(TITLE_KEY), entries(a, () -> delete(a)), x, y);
	}

	/** Le voci del menu: <i>Elimina</i> coi chunk dell'area, poi l'avviso (una voce spenta). */
	static List<ContextMenu.Entry> entries(MappedArea a, Runnable delete) {
		return List.of(new ContextMenu.Entry(Component.translatable(DELETE_KEY, a.shape().chunkCount()), delete),
				new ContextMenu.Entry(Component.translatable(WARNING_KEY), null));
	}

	private static void delete(MappedArea a) {
		MappedAreaStore store = MappedAreas.get().current();
		if (store != null && store.remove(a.id())) {
			MapMessages.info(Component.translatable(DELETED_KEY));
		}
	}
}
