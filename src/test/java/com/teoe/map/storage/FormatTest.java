package com.teoe.map.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.TileKey;
import com.teoe.map.lod.LodPyramid;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link TileFormat}, {@link RegionIndex}, {@link AtomicFiles}. */
class FormatTest {
	@TempDir
	Path dir;

	private static byte[] randomStates(Random r) {
		byte[] states = new byte[LodPyramid.STATE_BYTES];
		for (int i = 0; i < 5000; i++) {
			LodPyramid.setStateId(states, r.nextInt(LodPyramid.CELLS), r.nextInt(4));
		}
		return states;
	}

	@Test
	void tileRoundTripWithHeader() throws IOException {
		Random r = new Random(1);
		TileKey k0 = new TileKey(0, -1, -257);
		byte[] states = randomStates(r);
		TileFormat.write(dir, k0, states);
		Path file = dir.resolve("L0").resolve("-1.-257.bin");
		assertTrue(Files.isRegularFile(file));
		assertFalse(Files.exists(dir.resolve("L0").resolve("-1.-257.bin.tmp")));
		assertArrayEquals(states, TileFormat.read(dir, k0));

		ByteBuffer header = ByteBuffer.wrap(Files.readAllBytes(file));
		assertEquals(0x54454F4D, header.getInt()); // "TEOM"
		assertEquals(1, header.get());
		assertEquals(0, header.get());
		assertEquals(-1, header.getInt());
		assertEquals(-257, header.getInt());

		TileKey k5 = new TileKey(5, 3, -4);
		byte[] masks = new byte[LodPyramid.MASK_BYTES];
		for (int i = 0; i < masks.length; i += 7) {
			masks[i] = (byte) r.nextInt(8);
		}
		TileFormat.write(dir, k5, masks);
		assertArrayEquals(masks, TileFormat.read(dir, k5));
		assertTrue(Files.isRegularFile(dir.resolve("L5").resolve("3.-4.bin")));
	}

	@Test
	void missingTileIsNull() throws IOException {
		assertNull(TileFormat.read(dir, new TileKey(0, 0, 0)));
	}

	@Test
	void invalidFilesAreRejected() {
		TileKey key = new TileKey(0, 2, 3);
		byte[] good = TileFormat.encode(key, randomStates(new Random(2)));

		assertCorrupt(key, new byte[0]);
		assertCorrupt(key, Arrays.copyOf(good, 10));
		assertCorrupt(key, Arrays.copyOf(good, good.length - 3)); // troncato
		assertCorrupt(key, Arrays.copyOf(good, good.length + 5)); // byte in più

		byte[] badMagic = good.clone();
		badMagic[0] = 'X';
		assertCorrupt(key, badMagic);

		byte[] badVersion = good.clone();
		badVersion[4] = 2;
		assertCorrupt(key, badVersion);

		assertCorrupt(new TileKey(0, 2, 4), good); // header di un altro tile
		assertCorrupt(new TileKey(1, 2, 3), good);

		byte[] badPayload = good.clone();
		for (int i = TileFormat.HEADER_BYTES + 2; i < badPayload.length; i++) {
			badPayload[i] ^= 0x5A;
		}
		assertCorrupt(key, badPayload);

	}

	/** Gli id riservati vengono da una versione successiva: il file è valido e il valore si conserva. */
	@Test
	void reservedStateIdsAreKept() throws IOException {
		TileKey key = new TileKey(0, 0, 0);
		byte[] states = new byte[LodPyramid.STATE_BYTES];
		LodPyramid.setStateId(states, 123, 5);
		LodPyramid.setStateId(states, 124, 15);
		byte[] read = TileFormat.decode(key, TileFormat.encode(key, states));
		assertEquals(5, LodPyramid.stateId(read, 123));
		assertEquals(15, LodPyramid.stateId(read, 124));
	}

	private static void assertCorrupt(TileKey key, byte[] file) {
		assertThrows(CorruptFileException.class, () -> TileFormat.decode(key, file));
	}

	@Test
	void indexRoundTripAndDerivedLevels() throws IOException {
		RegionIndex index = new RegionIndex();
		assertTrue(index.addL0(-1, 0));
		assertTrue(index.addL0(1, 0));
		assertFalse(index.addL0(1, 0));
		assertEquals(2, index.size());
		assertTrue(index.contains(new TileKey(0, -1, 0)));
		assertTrue(index.contains(new TileKey(1, -1, 0)));
		assertTrue(index.contains(new TileKey(1, 0, 0)));
		assertFalse(index.contains(new TileKey(1, 1, 0)));
		assertTrue(index.contains(new TileKey(8, -1, 0)));
		assertTrue(index.contains(new TileKey(8, 0, 0)));
		assertFalse(index.contains(new TileKey(0, 0, 0)));

		RegionIndex.write(dir, index.keysAt(0));
		long[] read = RegionIndex.read(dir);
		Arrays.sort(read);
		long[] expected = index.keysAt(0);
		Arrays.sort(expected);
		assertArrayEquals(expected, read);

		ByteBuffer header = ByteBuffer.wrap(Files.readAllBytes(dir.resolve("index.bin")));
		assertEquals(0x54454F49, header.getInt()); // "TEOI"
		assertEquals(1, header.get());
		assertEquals(2, header.getInt());
	}

	@Test
	void indexMissingCorruptAndScan() throws IOException {
		assertNull(RegionIndex.read(dir));
		Files.write(dir.resolve("index.bin"), new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10});
		assertThrows(CorruptFileException.class, () -> RegionIndex.read(dir));

		TileFormat.write(dir, new TileKey(0, -3, 7), new byte[LodPyramid.STATE_BYTES]);
		TileFormat.write(dir, new TileKey(0, 4, -1), new byte[LodPyramid.STATE_BYTES]);
		Files.writeString(dir.resolve("L0").resolve("notes.bin"), "x");
		long[] scanned = RegionIndex.scanL0(dir);
		Arrays.sort(scanned);
		long[] expected = {LongHashSet.pack(-3, 7), LongHashSet.pack(4, -1)};
		Arrays.sort(expected);
		assertArrayEquals(expected, scanned);
	}

	@Test
	void atomicWriteReplaces() throws IOException {
		Path f = dir.resolve("a").resolve("b.json");
		AtomicFiles.write(f, new byte[] {1});
		AtomicFiles.write(f, new byte[] {2, 3});
		assertArrayEquals(new byte[] {2, 3}, Files.readAllBytes(f));
		assertFalse(Files.exists(dir.resolve("a").resolve("b.json.tmp")));
	}
}
