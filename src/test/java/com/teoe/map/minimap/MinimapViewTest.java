package com.teoe.map.minimap;

import static org.junit.jupiter.api.Assertions.assertSame;

import com.teoe.map.core.DimKey;
import com.teoe.map.view.ViewManager;

import org.junit.jupiter.api.Test;

/** La vista della minimappa segue quella della mappa grande se contiene la dimensione del giocatore (WP-14). */
class MinimapViewTest {
	private final ViewManager views = new ViewManager();

	@Test
	void mapNeverOpenedUsesThePlayerDimension() {
		assertSame(views.viewFor(DimKey.OVERWORLD), Minimap.viewFor(null, DimKey.OVERWORLD, views));
		assertSame(views.viewFor(DimKey.NETHER), Minimap.viewFor(null, DimKey.NETHER, views));
	}

	@Test
	void overlayIsKeptInOverworldAndNetherButNotInTheEnd() {
		assertSame(views.overlay(), Minimap.viewFor(views.overlay(), DimKey.OVERWORLD, views));
		assertSame(views.overlay(), Minimap.viewFor(views.overlay(), DimKey.NETHER, views));
		assertSame(views.viewFor(DimKey.END), Minimap.viewFor(views.overlay(), DimKey.END, views));
	}

	@Test
	void dimensionViewSwitchesWhenThePlayerChangesDimension() {
		assertSame(views.viewFor(DimKey.OVERWORLD), Minimap.viewFor(views.viewFor(DimKey.OVERWORLD), DimKey.OVERWORLD,
				views));
		assertSame(views.viewFor(DimKey.NETHER), Minimap.viewFor(views.viewFor(DimKey.OVERWORLD), DimKey.NETHER,
				views));
		// Vista End selezionata a mano mentre si è nell'Overworld: la minimappa mostra l'Overworld.
		assertSame(views.viewFor(DimKey.OVERWORLD), Minimap.viewFor(views.viewFor(DimKey.END), DimKey.OVERWORLD,
				views));
	}
}
