package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.view.MapControlsLayout.Rect;

import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * La barra informativa della mappa: solo blocco e livello (WP-69), con <i>Nascondi coordinate</i> (WP-50). WP-97: la
 * regola dell'evidenziazione delle forme in modalità disegno.
 */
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

	/**
	 * WP-97: la forma sotto il cursore si evidenzia solo in modalità disegno, senza forma in costruzione, senza popup e
	 * col cursore fuori dalla colonna degli strumenti (spazi tra i bottoni compresi); lo strumento scelto non conta.
	 */
	@Test
	void drawingHighlightOnlyInDrawModeOffTheToolbar() {
		Rect tool0 = new Rect(4, 10, 14, 14);
		Rect tool1 = new Rect(4, 26, 14, 14);
		Rect exit = new Rect(4, 46, 14, 14);
		Rect column = MapHud.toolbarBounds(new MapDrawToolbar(List.of(tool0, tool1), exit));
		assertEquals(new Rect(4, 10, 14, 50), column);

		assertTrue(MapHud.highlightsDrawing(true, false, false, column, 100, 100), "modalità accesa, fuori dalla colonna");
		assertTrue(MapHud.highlightsDrawing(true, false, false, null, 10, 12), "nessuna zona esclusa");
		assertFalse(MapHud.highlightsDrawing(false, false, false, column, 100, 100), "modalità spenta");
		assertFalse(MapHud.highlightsDrawing(true, true, false, column, 100, 100), "forma in costruzione");
		assertFalse(MapHud.highlightsDrawing(true, false, true, column, 100, 100), "popup aperto");
		assertFalse(MapHud.highlightsDrawing(true, false, false, column, 10, 12), "sul bottone di uno strumento");
		assertFalse(MapHud.highlightsDrawing(true, false, false, column, 10, 43), "tra due bottoni della colonna");
		assertFalse(MapHud.highlightsDrawing(true, false, false, column, 17.9, 59.9), "su Esci");
		assertTrue(MapHud.highlightsDrawing(true, false, false, column, 18, 30), "appena a destra della colonna");
	}

	@Test
	void overlayHidesAllCoordinates() {
		assertEquals("Overworld: ???,???   Nether: ???,???   L1",
				MapHud.overlayInfoText("Overworld", "Nether", 1234, -567, 1, true));
	}
}
