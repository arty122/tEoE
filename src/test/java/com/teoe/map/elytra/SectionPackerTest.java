package com.teoe.map.elytra;

import static com.teoe.map.elytra.SectionPacker.AIR;
import static com.teoe.map.elytra.SectionPacker.IGNORED;
import static com.teoe.map.elytra.SectionPacker.SOLID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.elytra.pathfinder.Chunk;

import net.minecraft.util.SimpleBitStorage;

import org.junit.jupiter.api.Test;

import java.util.function.IntUnaryOperator;

/** {@link SectionPacker} (WP-32): dai {@code long} del {@code BitStorage} del gioco ai bit solidi del pathfinder. */
class SectionPackerTest {
	private static final int SIZE = 4096;

	/** I {@code long} di un {@link SimpleBitStorage} vero con il valore {@code value(idx)} in ogni voce. */
	private static long[] raw(int bits, IntUnaryOperator value) {
		SimpleBitStorage s = new SimpleBitStorage(bits, SIZE);
		for (int i = 0; i < SIZE; i++) {
			s.set(i, value.applyAsInt(i));
		}
		return s.getRaw();
	}

	/** Ordine delle voci di una sezione: y, poi z, poi x. */
	private static int index(int x, int y, int z) {
		return (y << 8) | (z << 4) | x;
	}

	@Test
	void aPaletteWithoutAirFillsTheWholeSection() {
		Chunk c = new Chunk();
		// anche i funghi (IGNORED) diventano solidi: senza aria Baritone riempie la sezione
		SectionPacker.pack(c, 2, new byte[] {SOLID, IGNORED}, raw(1, i -> i & 1), 1, SIZE);
		for (int y = 0; y < 16; y++) {
			for (int z = 0; z < 16; z++) {
				for (int x = 0; x < 16; x++) {
					assertTrue(c.isSolid(x, 32 + y, z), x + " " + y + " " + z);
				}
			}
		}
		assertFalse(c.isSolid(0, 31, 0), "la sezione sotto resta vuota");
		assertFalse(c.isSolid(0, 48, 0), "la sezione sopra resta vuota");
	}

	@Test
	void onlyEntriesThatAreNeitherAirNorIgnoredAreSolidAtTheRightCoordinates() {
		// palette: 0 aria, 1 solido, 2 fungo, 3 solido; con 1 bit solo aria e solido
		byte[] kinds = {AIR, SOLID, IGNORED, SOLID};
		for (int bits : new int[] {1, 2, 4, 5, 7, 8, 9, 15}) {
			int values = bits == 1 ? 2 : 4;
			IntUnaryOperator value = i -> Math.floorMod((i & 15) * 31 + (i >> 8) * 7 + ((i >> 4) & 15) * 13, values);
			Chunk c = new Chunk();
			SectionPacker.pack(c, 1, kinds, raw(bits, value), bits, SIZE);
			for (int y = 0; y < 16; y++) {
				for (int z = 0; z < 16; z++) {
					for (int x = 0; x < 16; x++) {
						int v = value.applyAsInt(index(x, y, z));
						assertEquals(v == 1 || v == 3, c.isSolid(x, 16 + y, z),
								"bit " + bits + ", blocco " + x + " " + y + " " + z + ", voce " + v);
					}
				}
			}
		}
	}

	@Test
	void anEntryBeyondThePaletteIsSolid() {
		Chunk c = new Chunk();
		SectionPacker.pack(c, 0, new byte[] {AIR}, raw(4, i -> i == index(3, 4, 5) ? 9 : 0), 4, SIZE);
		assertTrue(c.isSolid(3, 4, 5));
		assertFalse(c.isSolid(3, 4, 6));
	}

	@Test
	void aSingleValueOfAirWritesNothing() {
		Chunk c = new Chunk();
		SectionPacker.pack(c, 0, new byte[] {AIR}, new long[0], 0, SIZE);
		for (int y = 0; y < 16; y++) {
			assertFalse(c.isSolid(7, y, 7));
		}
	}

	@Test
	void theTopSectionOfThePathfinderIsReachable() {
		Chunk c = new Chunk();
		SectionPacker.pack(c, Chunk.SECTIONS - 1, new byte[] {AIR, SOLID},
				raw(1, i -> i == index(15, 15, 15) ? 1 : 0), 1, SIZE);
		assertTrue(c.isSolid(15, Chunk.HEIGHT - 1, 15));
	}
}
