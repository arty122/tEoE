package com.teoe.map.importer;

import static com.teoe.map.importer.XaeroPlusMerge.G;
import static com.teoe.map.importer.XaeroPlusMerge.I;
import static com.teoe.map.importer.XaeroPlusMerge.N;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.importer.XaeroPlusMerge.Outcome;
import com.teoe.map.importer.XaeroPlusSource.Database;

import org.junit.jupiter.api.Test;

/** Esito per chunk dell'import di XaeroPlus (WP-98): ogni riga della tabella, in ogni combinazione di segnali. */
class XaeroPlusMergeTest {
	@Test
	void everyRowOfTheTable() {
		assertEquals(Outcome.NONE, XaeroPlusMerge.outcome(0));
		// 1. N e G → scartato (anche con I)
		assertEquals(Outcome.DISCARD_NEW_OLD_GEN, XaeroPlusMerge.outcome(N | G));
		assertEquals(Outcome.DISCARD_NEW_OLD_GEN, XaeroPlusMerge.outcome(N | G | I));
		// 2. N e I → scartato
		assertEquals(Outcome.DISCARD_NEW_INVERSE, XaeroPlusMerge.outcome(N | I));
		// 3. N → NEW
		assertEquals(Outcome.NEW, XaeroPlusMerge.outcome(N));
		// 4. G → OLD_GEN, anche con I
		assertEquals(Outcome.OLD_GEN, XaeroPlusMerge.outcome(G));
		assertEquals(Outcome.OLD_GEN, XaeroPlusMerge.outcome(G | I));
		// 5. I → OLD
		assertEquals(Outcome.OLD, XaeroPlusMerge.outcome(I));
	}

	@Test
	void statesAndNeverSoftOld() {
		assertEquals(CellState.NEW, Outcome.NEW.state());
		assertEquals(CellState.OLD, Outcome.OLD.state());
		assertEquals(CellState.OLD_GEN, Outcome.OLD_GEN.state());
		assertNull(Outcome.NONE.state());
		assertNull(Outcome.DISCARD_NEW_OLD_GEN.state());
		assertNull(Outcome.DISCARD_NEW_INVERSE.state());
		for (int s = 0; s < 16; s++) {
			assertFalse(XaeroPlusMerge.outcome(s).state() == CellState.SOFT_OLD, "SOFT_OLD mai prodotto");
			assertEquals(XaeroPlusMerge.outcome(s & 7), XaeroPlusMerge.outcome(s), "bit oltre i tre segnali ignorati");
		}
	}

	@Test
	void databasesGiveTheirSignalInTheirDimensions() {
		assertEquals(N, Database.PALETTE_NEW.signal());
		assertEquals(I, Database.PALETTE_INVERSE.signal());
		assertEquals(G, Database.OLD_CHUNKS.signal());
		assertEquals(G, Database.OLD_BIOMES.signal());
		for (DimKey dim : XaeroPlusSource.DIMS) {
			assertTrue(Database.PALETTE_NEW.appliesTo(dim));
			assertTrue(Database.PALETTE_INVERSE.appliesTo(dim));
			assertTrue(Database.OLD_CHUNKS.appliesTo(dim));
		}
		assertTrue(Database.OLD_BIOMES.appliesTo(DimKey.OVERWORLD));
		assertFalse(Database.OLD_BIOMES.appliesTo(DimKey.NETHER), "OldBiomes solo in Overworld");
		assertFalse(Database.OLD_BIOMES.appliesTo(DimKey.END), "OldBiomes solo in Overworld");
		assertEquals("XaeroPlusPaletteNewChunksInverse.db", Database.PALETTE_INVERSE.fileName());
		assertEquals("OldBiomes", Database.OLD_BIOMES.shortName());
	}
}
