package com.teoe.map.draw;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParseException;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.view.DrawMode;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lo store dei disegni (WP-95): round-trip con celle di 16 e di 2 blocchi, una forma per riga, voci e campi non validi,
 * {@code .corrupt}, unione col caricamento, listener prima di {@code loaded()}; la forma nuova con lo stile della config.
 */
class DrawingStoreTest {
	private static final WorldId WORLD = WorldId.ofSingleplayer("mondo dei disegni");

	@TempDir
	Path root;
	private IoExecutor io;

	@BeforeEach
	void setUp() {
		io = new IoExecutor();
	}

	@AfterEach
	void tearDown() {
		io.close();
	}

	private Path dir() {
		return root.resolve("teoe_map").resolve(WORLD.folderName());
	}

	private static Drawing d(DrawingKind kind, DimKey dim, int cell, int x1, int z1, int x2, int z2, int argb,
			int width) {
		return new Drawing(UUID.randomUUID(), kind, dim, cell, x1, z1, x2, z2, argb, width, 1_765_000_000_000L + x1);
	}

	private DrawingStore openLoaded() throws Exception {
		DrawingStore s = DrawingStore.open(WORLD, dir(), io, Runnable::run);
		s.loaded().get(5, TimeUnit.SECONDS);
		return s;
	}

	@Test
	void jsonRoundTripOneShapePerLine() {
		List<Drawing> list = List.of(
				d(DrawingKind.SEGMENT, DimKey.OVERWORLD, 16, -5, 7, 10, 20, 0xFFFFD54F, 2),
				d(DrawingKind.LINE, DimKey.NETHER, 2, Drawing.MAX_INDEX, -Drawing.MAX_INDEX, 0, 0, 0x80123456, 16),
				d(DrawingKind.RECT, DimKey.END, 16, 3, 3, 3, 3, 0x50FFD54F, 0),
				d(DrawingKind.CIRCLE, new DimKey("mod:moon"), 16, 0, 0, 100, -100, 0x00000000, 0));
		String json = DrawingStore.toJson(list);
		assertEquals(list, DrawingStore.fromJson(json));
		assertTrue(json.contains("\"version\": 1"), json);
		String[] lines = json.split("\n");
		assertEquals(list.size() + 5, lines.length, json); // {, version, drawings: [, 4 forme, ], }
		for (int i = 0; i < list.size(); i++) {
			String line = lines[3 + i];
			assertTrue(line.contains("\"id\":\"" + list.get(i).id() + "\""), line);
		}
		// cell solo se non è 16, width solo per le linee
		assertEquals(1, json.split("\"cell\"", -1).length - 1, json);
		assertTrue(lines[4].contains("\"cell\":2"), lines[4]);
		assertEquals(2, json.split("\"width\"", -1).length - 1, json);
		assertTrue(lines[3].contains("\"color\":\"#FFFFD54F\""), lines[3]);
		assertEquals(List.of(), DrawingStore.fromJson(DrawingStore.toJson(List.of())));
	}

	@Test
	void invalidEntriesAreSkippedAndBadWidthsGetTheDefault() {
		UUID ok = UUID.randomUUID();
		UUID noWidth = UUID.randomUUID();
		UUID bigWidth = UUID.randomUUID();
		String json = """
				{"version": 1, "drawings": [
				  {"id": "%s", "type": "rect", "dim": "minecraft:overworld", "x1": 1, "z1": 2, "x2": 3, "z2": 4, "color": "#FF0000", "createdAt": 9},
				  {"id": "%s", "type": "triangle", "dim": "minecraft:overworld", "x1": 1, "z1": 2, "x2": 3, "z2": 4, "color": "#FF0000"},
				  {"id": "%s", "type": "rect", "dim": "minecraft:overworld", "cell": 4, "x1": 1, "z1": 2, "x2": 3, "z2": 4, "color": "#FF0000"},
				  {"id": "%s", "type": "rect", "dim": "minecraft:overworld", "cell": 2, "x1": 1, "z1": 2, "x2": 3, "z2": 4, "color": "#FF0000"},
				  {"id": "%s", "type": "rect", "dim": "minecraft:overworld", "x1": 1875001, "z1": 2, "x2": 3, "z2": 4, "color": "#FF0000"},
				  {"id": "%s", "type": "segment", "dim": "minecraft:overworld", "x1": 1, "z1": 2, "x2": 1, "z2": 2, "color": "#FF0000", "width": 2},
				  {"id": "%s", "type": "circle", "dim": "minecraft:overworld", "x1": 1, "z1": 2, "x2": 3, "z2": 4, "color": "rosso"},
				  {"id": "%s", "type": "rect", "dim": "minecraft:overworld", "x1": 1.5, "z1": 2, "x2": 3, "z2": 4, "color": "#FF0000"},
				  {"id": "%s", "type": "segment", "dim": "minecraft:the_nether", "x1": 1, "z1": 2, "x2": 3, "z2": 4, "color": "#FF0000"},
				  {"id": "%s", "type": "line", "dim": "minecraft:the_nether", "cell": 2, "x1": 1, "z1": 2, "x2": 3, "z2": 4, "color": "#FF0000", "width": 40},
				  {"id": "%s", "type": "rect", "dim": "minecraft:overworld", "x1": 9, "z1": 9, "x2": 9, "z2": 9, "color": "#00FF00"}
				]}""".formatted(ok, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
				UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), noWidth, bigWidth, ok);
		assertEquals(List.of(
				new Drawing(ok, DrawingKind.RECT, DimKey.OVERWORLD, 16, 1, 2, 3, 4, 0xFFFF0000, 0, 9),
				new Drawing(noWidth, DrawingKind.SEGMENT, DimKey.NETHER, 16, 1, 2, 3, 4, 0xFFFF0000,
						Drawing.DEFAULT_WIDTH, 0),
				new Drawing(bigWidth, DrawingKind.LINE, DimKey.NETHER, 2, 1, 2, 3, 4, 0xFFFF0000,
						Drawing.DEFAULT_WIDTH, 0)), DrawingStore.fromJson(json));

		assertThrows(JsonParseException.class, () -> DrawingStore.fromJson("{\"version\": 2, \"drawings\": []}"));
		assertThrows(JsonParseException.class, () -> DrawingStore.fromJson("{\"drawings\": []}"));
		assertThrows(JsonParseException.class, () -> DrawingStore.fromJson("[]"));
		assertThrows(RuntimeException.class, () -> DrawingStore.fromJson("{non json"));
	}

	@Test
	void unreadableFileIsRenamedAndTheStoreStartsEmpty() throws Exception {
		Files.createDirectories(dir());
		Path file = dir().resolve(DrawingStore.FILE_NAME);
		Files.writeString(file, "{\"version\": 7, \"drawings\": []}", StandardCharsets.UTF_8);
		DrawingStore s = openLoaded();
		assertTrue(s.all().isEmpty());
		assertFalse(Files.exists(file));
		assertTrue(Files.exists(dir().resolve(DrawingStore.FILE_NAME + ".corrupt")));
	}

	@Test
	void changesAreWrittenAndReadBack() throws Exception {
		DrawingStore s = openLoaded();
		Drawing a = d(DrawingKind.RECT, DimKey.OVERWORLD, 16, 0, 0, 2, 2, 0x50FFD54F, 0);
		Drawing b = d(DrawingKind.SEGMENT, DimKey.NETHER, 2, 0, 0, 5, 5, 0xFFFFD54F, 3);
		s.add(a);
		s.add(b);
		s.update(b.with(0xFF00FF00, 8));
		assertTrue(s.remove(a.id()));
		assertFalse(s.remove(a.id()), "già tolta");
		s.update(a.with(0xFF000000, 1)); // tolta: niente
		s.flush().get(5, TimeUnit.SECONDS);
		DrawingStore reopened = openLoaded();
		assertEquals(List.of(b.with(0xFF00FF00, 8)), reopened.all());
		assertEquals(b.id(), reopened.get(b.id()).id());
		assertNull(reopened.get(a.id()));
	}

	@Test
	void changesDuringTheLoadAreMergedAndListenersRunBeforeLoaded() throws Exception {
		Drawing onDisk = d(DrawingKind.CIRCLE, DimKey.OVERWORLD, 16, 1, 1, 4, 1, 0x50FFD54F, 0);
		Drawing removedMeanwhile = d(DrawingKind.RECT, DimKey.OVERWORLD, 16, 9, 9, 9, 9, 0x50FFD54F, 0);
		Files.createDirectories(dir());
		Files.writeString(dir().resolve(DrawingStore.FILE_NAME), DrawingStore.toJson(List.of(onDisk, removedMeanwhile)),
				StandardCharsets.UTF_8);
		List<Runnable> pending = new ArrayList<>();
		DrawingStore s = DrawingStore.open(WORLD, dir(), io, pending::add); // caricamento applicato a mano
		AtomicInteger notified = new AtomicInteger();
		List<Boolean> loadedWhenNotified = new ArrayList<>();
		s.addListener(() -> {
			notified.incrementAndGet();
			loadedWhenNotified.add(s.loaded().isDone());
		});
		Drawing added = d(DrawingKind.SEGMENT, DimKey.OVERWORLD, 16, 0, 0, 1, 1, 0xFFFFD54F, 2);
		s.add(added);
		s.remove(removedMeanwhile.id()); // solo sul disco: nessuna notifica, ma resta tolta
		assertEquals(1, notified.get());
		io.drain().get(5, TimeUnit.SECONDS);
		assertEquals(1, pending.size());
		pending.getFirst().run();
		assertTrue(s.loaded().isDone());
		assertEquals(2, notified.get(), "una notifica a fine caricamento");
		assertFalse(loadedWhenNotified.getLast(), "prima i listener, poi loaded()");
		assertEquals(List.of(onDisk, added), s.all(), "prima il disco, poi le aggiunte; le rimosse restano rimosse");
		s.flush().get(5, TimeUnit.SECONDS);
		assertEquals(List.of(onDisk, added), openLoaded().all(), "riscritto dopo il caricamento");
	}

	@Test
	void newShapesTakeTheConfigStyle() {
		TeoeMapConfig c = new TeoeMapConfig();
		c.drawingLineColor = "#FF112233";
		c.drawingFillColor = "#40445566";
		c.drawingLineWidth = 5;
		UUID id = UUID.randomUUID();
		Drawing line = Drawings.create(new DrawMode.Shape(DrawingKind.LINE, DimKey.NETHER, 2, 1, 2, 3, 4), c, id, 7);
		assertEquals(new Drawing(id, DrawingKind.LINE, DimKey.NETHER, 2, 1, 2, 3, 4, 0xFF112233, 5, 7), line);
		Drawing rect = Drawings.create(new DrawMode.Shape(DrawingKind.RECT, DimKey.OVERWORLD, 16, 1, 2, 3, 4), c, id,
				7);
		assertEquals(0x40445566, rect.argb());
		assertEquals(0, rect.width(), "le aree non hanno spessore");
	}

	@Test
	void drawingRejectsInvalidValues() {
		assertThrows(IllegalArgumentException.class, () -> d(DrawingKind.RECT, DimKey.OVERWORLD, 2, 0, 0, 1, 1, 0, 0),
				"celle di 2 blocchi fuori dal Nether");
		assertThrows(IllegalArgumentException.class, () -> d(DrawingKind.RECT, DimKey.NETHER, 8, 0, 0, 1, 1, 0, 0));
		assertThrows(IllegalArgumentException.class,
				() -> d(DrawingKind.RECT, DimKey.OVERWORLD, 16, Drawing.MAX_INDEX + 1, 0, 1, 1, 0, 0));
		assertThrows(IllegalArgumentException.class, () -> d(DrawingKind.SEGMENT, DimKey.OVERWORLD, 16, 0, 0, 1, 1, 0,
				Drawing.MAX_WIDTH + 1));
		assertTrue(d(DrawingKind.LINE, DimKey.OVERWORLD, 16, 0, 0, 0, 0, 0, 2).degenerate());
		assertFalse(d(DrawingKind.CIRCLE, DimKey.OVERWORLD, 16, 0, 0, 0, 0, 0, 0).degenerate());
	}
}
