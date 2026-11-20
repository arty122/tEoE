package com.teoe.map.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class KeysAndStatesTest {
	private static final List<CellState> DEFAULT_PRIORITY = List.of(CellState.NEW, CellState.OLD_GEN, CellState.OLD_RECENT,
			CellState.OLD);

	@Test
	void cellStateIdsAndBits() {
		for (CellState s : CellState.values()) {
			assertEquals(s, CellState.fromId(s.id()));
		}
		assertEquals(0, CellState.EMPTY.bit());
		assertEquals(1, CellState.NEW.bit());
		assertEquals(2, CellState.OLD.bit());
		assertEquals(4, CellState.OLD_GEN.bit());
		assertEquals(4, CellState.OLD_RECENT.id());
		assertEquals(0x08, CellState.OLD_RECENT.bit());
		assertEquals(CellState.OLD_RECENT, CellState.fromId(4));
		assertThrows(IllegalArgumentException.class, () -> CellState.fromId(5));
		assertThrows(IllegalArgumentException.class, () -> CellState.fromId(15));
		assertThrows(IllegalArgumentException.class, () -> CellState.fromId(-1));
		for (CellState s : CellState.values()) {
			assertEquals(s, CellState.fromIdOrEmpty(s.id()));
		}
		assertEquals(CellState.OLD_RECENT, CellState.fromIdOrEmpty(4));
		assertEquals(CellState.EMPTY, CellState.fromIdOrEmpty(5));
		assertEquals(CellState.EMPTY, CellState.fromIdOrEmpty(15));
		assertThrows(IllegalArgumentException.class, () -> CellState.fromIdOrEmpty(16));
		assertThrows(IllegalArgumentException.class, () -> CellState.fromIdOrEmpty(-1));
	}

	@Test
	void pickFollowsPriority() {
		byte all = (byte) (CellState.NEW.bit() | CellState.OLD.bit() | CellState.OLD_GEN.bit());
		assertEquals(CellState.NEW, CellState.pick(all, DEFAULT_PRIORITY));
		assertEquals(CellState.OLD_GEN, CellState.pick((byte) (CellState.OLD.bit() | CellState.OLD_GEN.bit()), DEFAULT_PRIORITY));
		assertEquals(CellState.OLD, CellState.pick((byte) CellState.OLD.bit(), DEFAULT_PRIORITY));
		assertEquals(CellState.OLD_RECENT, CellState.pick((byte) (CellState.OLD.bit() | CellState.OLD_RECENT.bit()), DEFAULT_PRIORITY));
		assertEquals(CellState.OLD_GEN, CellState.pick((byte) (CellState.OLD_GEN.bit() | CellState.OLD_RECENT.bit()), DEFAULT_PRIORITY));
		assertEquals(CellState.EMPTY, CellState.pick((byte) 0, DEFAULT_PRIORITY));
		assertEquals(CellState.OLD, CellState.pick(all, List.of(CellState.OLD, CellState.NEW)));
		// Bit presenti ma assenti dalla priorità: nessuno stato da mostrare.
		assertEquals(CellState.EMPTY, CellState.pick((byte) CellState.OLD.bit(), List.of(CellState.NEW)));
		// Bit alti (stati riservati) non disturbano.
		assertEquals(CellState.NEW, CellState.pick((byte) 0x81, DEFAULT_PRIORITY));
	}

	@Test
	void dimKey() {
		assertEquals("minecraft_the_nether", DimKey.NETHER.folderName());
		assertEquals("minecraft_overworld", DimKey.OVERWORLD.folderName());
		assertEquals("minecraft_the_end", DimKey.END.folderName());
		assertTrue(DimKey.NETHER.isNether());
		assertTrue(new DimKey("minecraft:the_nether").isNether());
		assertFalse(DimKey.OVERWORLD.isNether());
		DimKey custom = new DimKey("mymod:Deep/Caves");
		assertEquals("mymod_deep_caves", custom.folderName());
		assertFalse(custom.isNether());
		assertThrows(IllegalArgumentException.class, () -> new DimKey(" "));
	}

	@Test
	void worldIdServer() {
		assertEquals("play.example.org_25565", WorldId.ofServer("Play.Example.ORG").id());
		assertEquals("2b2t.org_25566", WorldId.ofServer("2b2t.org:25566").id());
		assertEquals("play.example.org_25565", WorldId.ofServer("  play.example.org:25565 ").id());
		assertEquals("127.0.0.1_25565", WorldId.ofServer("127.0.0.1").id());
		assertEquals("___1__25570", WorldId.ofServer("[::1]:25570").id());
		assertEquals("___1__25565", WorldId.ofServer("[::1]").id());
		assertEquals("__1_25565", WorldId.ofServer("::1").id());
		assertEquals("my_server.net_25565", WorldId.ofServer("my server.net").id());
		assertEquals(WorldId.ofServer("Play.Example.ORG").id(), WorldId.ofServer("Play.Example.ORG").folderName());
		assertThrows(IllegalArgumentException.class, () -> WorldId.ofServer(""));
	}

	@Test
	void worldIdSingleplayer() {
		assertEquals("sp_new_world", WorldId.ofSingleplayer("New World").id());
		assertEquals("sp_mondo__1_", WorldId.ofSingleplayer("Mondo (1)").id());
		assertThrows(IllegalArgumentException.class, () -> WorldId.ofSingleplayer(" "));
	}

	@Test
	void worldIdRejectsUnsanitized() {
		assertThrows(IllegalArgumentException.class, () -> new WorldId("a:b"));
		assertThrows(IllegalArgumentException.class, () -> new WorldId("Upper"));
		assertThrows(IllegalArgumentException.class, () -> new WorldId(""));
		assertEquals("ok.server_1", new WorldId("ok.server_1").id());
	}
}
