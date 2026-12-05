package com.teoe.map.nav.follow;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.storage.IoExecutor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Il file del registro ({@link TrailLogFile}) e i registri della sessione ({@link TrailLogs}), WP-47, WP-63 e WP-92. */
class TrailLogFileTest {
	@TempDir
	Path tmp;
	private IoExecutor io;

	@BeforeEach
	void setUp() {
		io = new IoExecutor();
	}

	@AfterEach
	void tearDown() {
		io.close();
	}

	private static TrailChunkLog.Snapshot sample() {
		return new TrailChunkLog.Snapshot(new long[][]{
				{TrailChunkLog.pack(1, 2), TrailChunkLog.pack(-3, -4)},
				{TrailChunkLog.pack(Integer.MAX_VALUE, Integer.MIN_VALUE)},
				{}}, new long[][]{{0, 7}, {3}, {}});
	}

	private static void assertSameQueues(TrailChunkLog.Snapshot expected, TrailChunkLog.Snapshot actual) {
		for (int s = 0; s < 3; s++) {
			assertArrayEquals(expected.entries()[s], actual.entries()[s], "voci, coda " + s);
			assertArrayEquals(expected.arrivals()[s], actual.arrivals()[s], "numeri, coda " + s);
		}
	}

	/**
	 * Un file versione 1 con i byte del vecchio formato, scritti a mano: NEW (5, −6); OLD (1, 0), (2, 0); OLD_GEN (3, 0).
	 */
	private static final String V1_FILE = "54454F4C" + "01"
			+ "00000001" + "00000005" + "FFFFFFFA"
			+ "00000002" + "00000001" + "00000000" + "00000002" + "00000000"
			+ "00000001" + "00000003" + "00000000";

	private static byte[] v1File() {
		return HexFormat.of().parseHex(V1_FILE.toLowerCase(java.util.Locale.ROOT));
	}

	@Test
	void roundTripAndFormat() throws IOException {
		byte[] data = TrailLogFile.encode(sample());
		assertEquals(5 + 3 * 4 + 3 * 16, data.length);
		assertEquals('T', data[0]);
		assertEquals('L', data[3]);
		assertEquals(2, data[4]);
		ByteBuffer b = ByteBuffer.wrap(data, 5, data.length - 5);
		assertEquals(2, b.getInt());
		assertEquals(1, b.getInt());
		assertEquals(2, b.getInt());
		assertEquals(0, b.getLong());
		assertEquals(-3, b.getInt());
		assertEquals(-4, b.getInt());
		assertEquals(7, b.getLong());
		assertSameQueues(sample(), TrailLogFile.decode(data));
		Path f = tmp.resolve("d").resolve(TrailLogFile.FILE_NAME);
		TrailLogFile.write(f, sample());
		assertSameQueues(sample(), TrailLogFile.read(f));
		assertNull(TrailLogFile.read(tmp.resolve("manca.bin")));
	}

	/** WP-63: la versione 1 si legge, con i numeri di arrivo assegnati nell'ordine del file. */
	@Test
	void aVersion1FileIsReadWithTheNumbersInFileOrder() throws IOException {
		TrailChunkLog.Snapshot back = TrailLogFile.decode(v1File());
		assertSameQueues(new TrailChunkLog.Snapshot(new long[][]{
				{TrailChunkLog.pack(5, -6)},
				{TrailChunkLog.pack(1, 0), TrailChunkLog.pack(2, 0)},
				{TrailChunkLog.pack(3, 0)}}, new long[][]{{0}, {1, 2}, {3}}), back);
		// Le regole del vecchio formato restano: lunghezza esatta.
		byte[] good = v1File();
		assertThrows(IOException.class, () -> TrailLogFile.decode(java.util.Arrays.copyOf(good, good.length - 1)));
		assertThrows(IOException.class, () -> TrailLogFile.decode(java.util.Arrays.copyOf(good, good.length + 1)));
	}

	/**
	 * WP-63: un registro versione 1 si carica senza {@code .corrupt}, non si riscrive finché non cambia e poi si scrive in
	 * versione 2, con l'ordine e i numeri che aveva; al caricamento dopo il contatore riparte dopo il massimo.
	 */
	@Test
	void aLoadedVersion1LogIsRewrittenAsVersion2() throws Exception {
		GoalSelector.TrailType both = GoalSelector.TrailType.BOTH;
		TrailLogs logs = new TrailLogs(tmp, io, 8, Runnable::run);
		Path file = logs.file(DimKey.NETHER);
		Files.createDirectories(file.getParent());
		Files.write(file, v1File());
		logs.load().join();
		TrailChunkLog log = logs.log(DimKey.NETHER);
		assertEquals(4, log.size());
		assertFalse(Files.exists(file.resolveSibling(TrailLogFile.FILE_NAME + ".corrupt")));
		assertArrayEquals(new long[]{TrailChunkLog.pack(1, 0), TrailChunkLog.pack(2, 0), TrailChunkLog.pack(3, 0)},
				log.lastEntries(both, 9));
		logs.flush().join();
		assertArrayEquals(v1File(), Files.readAllBytes(file), "non cambiato: resta com'è");

		logs.add(DimKey.NETHER, 4, 0, CellState.OLD);
		logs.flush().join();
		byte[] rewritten = Files.readAllBytes(file);
		assertEquals(TrailLogFile.VERSION, rewritten[4]);
		assertArrayEquals(new long[]{1, 2, 4}, TrailLogFile.decode(rewritten).arrivals()[1]);

		TrailLogs again = new TrailLogs(tmp, io, 8, Runnable::run);
		again.load().join();
		assertArrayEquals(new long[]{TrailChunkLog.pack(1, 0), TrailChunkLog.pack(2, 0), TrailChunkLog.pack(3, 0),
				TrailChunkLog.pack(4, 0)}, again.log(DimKey.NETHER).lastEntries(both, 9));
		again.add(DimKey.NETHER, 5, 0, CellState.OLD_GEN);
		assertArrayEquals(new long[]{3, 5}, again.log(DimKey.NETHER).snapshot().arrivals()[2]);
	}

	/** WP-63: salvataggio e rilettura tengono l'ordine tra le code, anche con le voci arrivate durante la lettura. */
	@Test
	void savingAndReloadingKeepsTheOrderAcrossTheQueues() throws Exception {
		GoalSelector.TrailType both = GoalSelector.TrailType.BOTH;
		TrailLogs logs = new TrailLogs(tmp, io, 64, Runnable::run);
		logs.load().join();
		for (int x = 0; x < 40; x++) {
			logs.add(DimKey.OVERWORLD, x, 0, x / 5 % 2 == 0 ? CellState.OLD : CellState.OLD_GEN);
		}
		logs.flush().join();
		TrailChunkLog before = logs.log(DimKey.OVERWORLD);

		TrailLogs again = new TrailLogs(tmp, io, 64, Runnable::run);
		again.add(DimKey.OVERWORLD, 40, 0, CellState.OLD_GEN); // durante la lettura
		again.add(DimKey.OVERWORLD, 41, 0, CellState.OLD);
		again.load().join();
		TrailChunkLog after = again.log(DimKey.OVERWORLD);
		long[] expected = java.util.Arrays.copyOf(before.lastEntries(both, 40), 42);
		expected[40] = TrailChunkLog.pack(40, 0);
		expected[41] = TrailChunkLog.pack(41, 0);
		assertArrayEquals(expected, after.lastEntries(both, 100));

		// Un altro giro: i numeri scritti sono quelli del registro.
		again.flush().join();
		assertSameQueues(after.snapshot(), TrailLogFile.read(again.file(DimKey.OVERWORLD)));
	}

	@Test
	void corruptOrUnknownVersionBecomesCorruptAndEmpty() throws IOException {
		byte[] good = TrailLogFile.encode(sample());
		byte[] badMagic = good.clone();
		badMagic[0] = 'X';
		byte[] badVersion = good.clone();
		badVersion[4] = 3;
		byte[] noVersion = good.clone();
		noVersion[4] = 0;
		byte[] truncated = java.util.Arrays.copyOf(good, good.length - 3);
		byte[] trailing = java.util.Arrays.copyOf(good, good.length + 1);
		// Numeri di arrivo: le due voci di NEW hanno il numero ai byte 17 e 33.
		byte[] notIncreasing = good.clone();
		ByteBuffer.wrap(notIncreasing).putLong(33, 0);
		byte[] negative = good.clone();
		ByteBuffer.wrap(negative).putLong(17, -1);
		byte[] tooBig = good.clone();
		ByteBuffer.wrap(tooBig).putLong(33, TrailLogFile.MAX_ARRIVAL);
		// Un file versione 2 con il numero di versione 1: la lunghezza non torna.
		byte[] wrongVersion = good.clone();
		wrongVersion[4] = 1;
		int i = 0;
		for (byte[] bad : new byte[][]{badMagic, badVersion, noVersion, truncated, trailing, new byte[2], notIncreasing,
				negative, tooBig, wrongVersion}) {
			assertThrows(IOException.class, () -> TrailLogFile.decode(bad));
			Path f = tmp.resolve("c" + i++).resolve(TrailLogFile.FILE_NAME);
			Files.createDirectories(f.getParent());
			Files.write(f, bad);
			assertNull(TrailLogFile.read(f));
			assertFalse(Files.exists(f));
			assertArrayEquals(bad, Files.readAllBytes(f.resolveSibling(TrailLogFile.FILE_NAME + ".corrupt")));
		}
	}

	/** WP-92: Overworld, Nether ed End hanno un registro; le dimensioni custom no. */
	@Test
	void overworldNetherAndEndHaveALog() {
		TrailLogs logs = new TrailLogs(tmp, io, 16, Runnable::run);
		logs.add(DimKey.OVERWORLD, 1, 1, CellState.OLD);
		logs.add(DimKey.NETHER, 1, 1, CellState.NEW);
		logs.add(DimKey.END, 1, 1, CellState.OLD_GEN);
		logs.add(new DimKey("custom:dim"), 1, 1, CellState.OLD);
		assertEquals(CellState.OLD, logs.log(DimKey.OVERWORLD).typeAt(1, 1));
		assertEquals(CellState.NEW, logs.log(DimKey.NETHER).typeAt(1, 1));
		assertEquals(CellState.OLD_GEN, logs.log(DimKey.END).typeAt(1, 1));
		assertEquals(16, logs.log(DimKey.END).capacity(), "stessa capacità per stato degli altri");
		assertNull(logs.log(new DimKey("custom:dim")));
		assertTrue(TrailLogs.tracks(DimKey.OVERWORLD));
		assertTrue(TrailLogs.tracks(DimKey.NETHER));
		assertTrue(TrailLogs.tracks(DimKey.END));
		assertFalse(TrailLogs.tracks(new DimKey("custom:dim")));
		assertFalse(TrailLogs.tracks(null));
		assertFalse(logs.isLoaded(DimKey.END));
		assertFalse(logs.isLoaded(new DimKey("custom:dim")));
		assertEquals(tmp.resolve(DimKey.END.folderName()).resolve(TrailLogFile.FILE_NAME), logs.file(DimKey.END));
	}

	/**
	 * WP-92: il registro dell'End si salva in {@code <cartella dell'End>/trail-log.bin}, con lo stesso formato degli
	 * altri, e si rilegge con lo stesso contenuto; un mondo senza il file dell'End ha il registro vuoto, senza
	 * {@code .corrupt}.
	 */
	@Test
	void theEndLogIsSavedAndReloadedWithTheSameContent() throws Exception {
		Path end = tmp.resolve(DimKey.END.folderName()).resolve(TrailLogFile.FILE_NAME);
		TrailLogs logs = new TrailLogs(tmp, io, 8, Runnable::run);
		logs.load().join();
		assertTrue(logs.isLoaded(DimKey.END), "file mancante: caricato e vuoto");
		assertEquals(0, logs.log(DimKey.END).size());
		assertFalse(Files.exists(end.resolveSibling(TrailLogFile.FILE_NAME + ".corrupt")));
		logs.flush().join();
		assertFalse(Files.exists(end), "vuoto e invariato: non si scrive");

		logs.add(DimKey.END, 100, -200, CellState.OLD);
		logs.add(DimKey.END, -5, 7, CellState.NEW);
		logs.add(DimKey.END, 101, -200, CellState.OLD_GEN);
		logs.add(DimKey.END, 102, -200, CellState.OLD);
		logs.add(DimKey.OVERWORLD, 100, -200, CellState.NEW); // stesse coordinate, altra dimensione
		logs.flush().join();
		assertTrue(Files.exists(end));
		TrailChunkLog.Snapshot written = logs.log(DimKey.END).snapshot();
		assertSameQueues(written, TrailLogFile.read(end));
		assertArrayEquals(TrailLogFile.encode(written), Files.readAllBytes(end), "stesso formato degli altri");

		TrailLogs again = new TrailLogs(tmp, io, 8, Runnable::run);
		again.load().join();
		TrailChunkLog back = again.log(DimKey.END);
		assertSameQueues(written, back.snapshot());
		assertEquals(CellState.OLD, back.typeAt(100, -200));
		assertEquals(CellState.NEW, back.typeAt(-5, 7));
		assertEquals(CellState.OLD_GEN, back.typeAt(101, -200));
		assertEquals(CellState.NEW, again.log(DimKey.OVERWORLD).typeAt(100, -200));
		assertNull(again.log(DimKey.NETHER).typeAt(100, -200));
	}

	@Test
	void loadPutsTheFileBeforeTheChunksArrivedMeanwhile() throws IOException {
		Path file = tmp.resolve(DimKey.NETHER.folderName()).resolve(TrailLogFile.FILE_NAME);
		TrailLogFile.write(file, TrailChunkLog.Snapshot.inOrder(new long[][]{{}, {TrailChunkLog.pack(0, 0),
				TrailChunkLog.pack(1, 0), TrailChunkLog.pack(2, 0), TrailChunkLog.pack(3, 0)}, {}}));
		TrailLogs logs = new TrailLogs(tmp, io, 3, Runnable::run);
		assertFalse(logs.isLoaded(DimKey.NETHER));
		logs.add(DimKey.NETHER, 50, 0, CellState.OLD); // arrivato durante la lettura
		logs.add(DimKey.NETHER, 3, 0, CellState.OLD); // già nel file
		logs.load().join();
		assertTrue(logs.isLoaded(DimKey.NETHER));
		assertTrue(logs.isLoaded(DimKey.OVERWORLD), "file mancante: caricato e vuoto");
		TrailChunkLog log = logs.log(DimKey.NETHER);
		// Capacità 3 < 4 voci del file: le più nuove (1, 2, 3), poi (50, 0) espelle (1, 0).
		assertArrayEquals(new long[]{TrailChunkLog.pack(2, 0), TrailChunkLog.pack(3, 0), TrailChunkLog.pack(50, 0)},
				log.snapshot().entries()[1]);
	}

	@Test
	void flushWritesOnlyChangedLoadedLogs() throws Exception {
		TrailLogs logs = new TrailLogs(tmp, io, 8, Runnable::run);
		logs.add(DimKey.OVERWORLD, 1, 1, CellState.OLD);
		logs.flush().join();
		Path ow = logs.file(DimKey.OVERWORLD);
		assertFalse(Files.exists(ow), "non ancora caricato: non si scrive");
		logs.load().join();
		logs.flush().join();
		assertTrue(Files.exists(ow));
		assertFalse(Files.exists(logs.file(DimKey.NETHER)), "Nether vuoto e invariato");
		Files.delete(ow);
		logs.flush().join();
		assertFalse(Files.exists(ow), "invariato: non si riscrive");
		logs.add(DimKey.OVERWORLD, 2, 2, CellState.NEW);
		logs.flush().join();
		long[][] back = TrailLogFile.read(ow).entries();
		assertArrayEquals(new long[]{TrailChunkLog.pack(2, 2)}, back[0]);
		assertArrayEquals(new long[]{TrailChunkLog.pack(1, 1)}, back[1]);

		// Un registro letto dal file non si riscrive finché non cambia.
		TrailLogs again = new TrailLogs(tmp, io, 8, Runnable::run);
		again.load().join();
		Files.delete(ow);
		again.flush().join();
		assertFalse(Files.exists(ow));
		assertEquals(CellState.NEW, again.log(DimKey.OVERWORLD).typeAt(2, 2));
	}

	@Test
	void wipeEmptiesTheLogWithoutRewritingIt() throws Exception {
		TrailLogs logs = new TrailLogs(tmp, io, 8, Runnable::run);
		logs.load().join();
		logs.add(DimKey.NETHER, 1, 1, CellState.OLD);
		logs.flush().join();
		Path nether = logs.file(DimKey.NETHER);
		Files.delete(nether); // come MapStorage.wipe, che cancella la cartella della dimensione
		logs.wipe(DimKey.NETHER);
		assertEquals(0, logs.log(DimKey.NETHER).size());
		logs.flush().join();
		assertFalse(Files.exists(nether));
		logs.add(DimKey.NETHER, 2, 2, CellState.OLD);
		logs.flush().join();
		assertArrayEquals(new long[]{TrailChunkLog.pack(2, 2)}, TrailLogFile.read(nether).entries()[1]);
	}

	@Test
	void closedLogsIgnoreALateRead() throws Exception {
		TrailLogFile.write(tmp.resolve(DimKey.OVERWORLD.folderName()).resolve(TrailLogFile.FILE_NAME),
				TrailChunkLog.Snapshot.inOrder(new long[][]{{}, {TrailChunkLog.pack(7, 7)}, {}}));
		TrailLogs logs = new TrailLogs(tmp, io, 8, Runnable::run);
		logs.close();
		logs.load().join();
		assertNull(logs.log(DimKey.OVERWORLD).typeAt(7, 7));
		assertFalse(logs.isLoaded(DimKey.OVERWORLD));
	}
}
