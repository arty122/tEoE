package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** La barra informativa della mappa: solo blocco e livello (WP-69), con <i>Nascondi coordinate</i> (WP-50). */
class MapHudTest {
	@Test
	void coordsTextIsNameAndBlockWithoutSpaceAfterComma() {
		assertEquals("Nether: 1234,-567", MapHud.coordsText("Nether", 1234, -567, false));
		assertEquals("Nether: ???,???", MapHud.coordsText("Nether", 1234, -567, true));
	}

	@Test
	void singleViewShowsBlockAndLevel() {
		assertEquals("Nether: 1234,-567   L1", MapHud.infoText("Nether", 1234, -567, 1, false));
		assertEquals("Overworld: 0,0   L0", MapHud.infoText("Overworld", 0, 0, 0, false));
		assertEquals("End: -20,300   L8", MapHud.infoText("End", -20, 300, 8, false));
		assertEquals("custom:dim: 5,6   L3", MapHud.infoText("custom:dim", 5, 6, 3, false));
	}

	@Test
	void singleViewHidesCoordinatesButNotLevel() {
		assertEquals("Nether: ???,???   L1", MapHud.infoText("Nether", 1234, -567, 1, true));
	}

	@Test
	void overlayShowsNetherInBlocksWithFloorDiv() {
		assertEquals("Overworld: 1234,-567   Nether: 154,-71   L2",
				MapHud.overlayInfoText("Overworld", "Nether", 1234, -567, 2, false));
		assertEquals("Overworld: 16,8   Nether: 2,1   L0",
				MapHud.overlayInfoText("Overworld", "Nether", 16, 8, 0, false));
		// Negative non multiple di 8: floorDiv, non la divisione troncata.
		assertEquals("Overworld: -1,-9   Nether: -1,-2   L1",
				MapHud.overlayInfoText("Overworld", "Nether", -1, -9, 1, false));
		assertEquals("Overworld: -8,7   Nether: -1,0   L1",
				MapHud.overlayInfoText("Overworld", "Nether", -8, 7, 1, false));
	}

	@Test
	void overlayHidesAllCoordinates() {
		assertEquals("Overworld: ???,???   Nether: ???,???   L1",
				MapHud.overlayInfoText("Overworld", "Nether", 1234, -567, 1, true));
	}
}
