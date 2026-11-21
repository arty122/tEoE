package com.teoe.map.select;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;
import com.teoe.map.render.ChunkLayerStyle;
import com.teoe.map.render.ColorPalette;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;
import com.teoe.map.storage.StorageOptions;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.imageio.ImageIO;

import org.jetbrains.annotations.Nullable;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Composizione dello screenshot dai dati (SPEC §10): colori, allineamento e overlay Nether + tracce OW. */
class ScreenshotRendererTest {
	private static final ColorPalette PALETTE = ColorPalette.defaults();
	private static final ChunkLayerStyle NETHER_IN_OW = new ChunkLayerStyle(0.45f, 1f, DimTransform.SCALE);
	private static final ChunkLayerStyle OW_TRACE = new ChunkLayerStyle(1f, 0.4f, 1);

	@TempDir
	Path tmp;
	private IoExecutor io;
	private MapStorage storage;
	private DimensionStore ow;
	private DimensionStore nether;

	@BeforeEach
	void setUp() {
		io = new IoExecutor();
		storage = new MapStorage(tmp, io, StorageOptions.forTests());
		ow = storage.dimension(DimKey.OVERWORLD);
		nether = storage.dimension(DimKey.NETHER);
		ow.reportInitial(0, 0, CellState.NEW);
		ow.reportInitial(5, 3, CellState.OLD);
		ow.reportInitial(-300, 2, CellState.OLD_GEN); // in un altro tile
		nether.reportInitial(0, 0, CellState.OLD_GEN); // OW 0..7 × 0..7
		nether.reportInitial(-1, 0, CellState.NEW); // OW -8..-1 × 0..7
	}

	@AfterEach
	void tearDown() {
		storage.close();
		io.close();
	}

	@Test
	void singleDimensionAtLevelZeroUsesPaletteColors() throws IOException {
		ChunkRect area = new ChunkRect(-301, -1, 9, 4);
		BufferedImage img = render(area, 16384, List.of(new ScreenshotRenderer.Layer(DimKey.OVERWORLD,
				ChunkLayerStyle.DEFAULT, ow)));
		assertEquals(311, img.getWidth());
		assertEquals(6, img.getHeight());
		// pixel (x - minX, z - minZ) = chunk (x, z): allineato con la mappa.
		assertEquals(PALETTE.colorOf(DimKey.OVERWORLD, CellState.NEW), img.getRGB(301, 1));
		assertEquals(PALETTE.colorOf(DimKey.OVERWORLD, CellState.OLD), img.getRGB(306, 4));
		assertEquals(PALETTE.colorOf(DimKey.OVERWORLD, CellState.OLD_GEN), img.getRGB(1, 3));
		assertEquals(0, img.getRGB(302, 1) >>> 24); // vuoto = trasparente
		assertEquals(0, img.getRGB(0, 0) >>> 24);
	}

	@Test
	void overlayDrawsNetherTimesEightAndOverworldTracesOnTop() throws IOException {
		ChunkRect area = new ChunkRect(-10, -2, 12, 9);
		BufferedImage img = render(area, 16384, overlay());
		int netherOldGen = ScreenshotRenderer.layerColor(PALETTE.colorOf(DimKey.NETHER, CellState.OLD_GEN), 0.45f, false);
		int netherNew = ScreenshotRenderer.layerColor(PALETTE.colorOf(DimKey.NETHER, CellState.NEW), 0.45f, false);
		int owNew = 0xFF000000 | (PALETTE.colorOf(DimKey.OVERWORLD, CellState.NEW) & 0xFFFFFF);
		int owOld = 0xFF000000 | (PALETTE.colorOf(DimKey.OVERWORLD, CellState.OLD) & 0xFFFFFF);
		// Il chunk Nether (0, 0) copre i chunk OW 0..7 × 0..7.
		for (int z = 0; z <= 7; z++) {
			for (int x = 0; x <= 7; x++) {
				int expected = x == 0 && z == 0 ? owNew : x == 5 && z == 3 ? owOld : netherOldGen;
				assertEquals(expected, px(img, area, x, z), "chunk " + x + "," + z);
			}
		}
		// Nether (-1, 0) → OW -8..-1.
		assertEquals(netherNew, px(img, area, -8, 0));
		assertEquals(netherNew, px(img, area, -1, 7));
		// Fuori dai blocchi 8×8: trasparente.
		assertEquals(0, px(img, area, 8, 0) >>> 24);
		assertEquals(0, px(img, area, -9, 0) >>> 24);
		assertEquals(0, px(img, area, 0, 8) >>> 24);
		assertEquals(0, px(img, area, 0, -1) >>> 24);
	}

	@Test
	void overlayAtHigherLevelsUsesTheSameGeometry() throws IOException {
		// 4096 chunk con limite 512 → L3: 1 px = 8×8 chunk OW = 1 cella Nether di livello 0.
		ChunkRect area = new ChunkRect(-2048, -2048, 2047, 2047);
		ScreenshotPlan plan = ScreenshotPlan.of(area, 512);
		assertEquals(3, plan.level());
		BufferedImage img = render(area, 512, overlay());
		int ox = -plan.cellMinX();
		int oz = -plan.cellMinZ();
		int owNew = 0xFF000000 | (PALETTE.colorOf(DimKey.OVERWORLD, CellState.NEW) & 0xFFFFFF);
		int netherNew = ScreenshotRenderer.layerColor(PALETTE.colorOf(DimKey.NETHER, CellState.NEW), 0.45f, false);
		// Cella OW L3 (0, 0) contiene NEW e OLD: la priorità dà NEW, opaco sopra il Nether.
		assertEquals(owNew, img.getRGB(ox, oz));
		assertEquals(netherNew, img.getRGB(ox - 1, oz));
		assertEquals(0, img.getRGB(ox + 1, oz) >>> 24);
	}

	@Test
	void overComposesNonPremultipliedColors() {
		assertEquals(0xFF0000FF, ScreenshotRenderer.over(0, 0xFF0000FF));
		assertEquals(0x80FF0000, ScreenshotRenderer.over(0x80FF0000, 0));
		assertEquals(0xFF00FF00, ScreenshotRenderer.over(0xFF00FF00, 0x80FF0000));
		int c = ScreenshotRenderer.over(0x80FF0000, 0xFF0000FF);
		assertEquals(0xFF, c >>> 24);
		assertEquals(0x80, (c >>> 16) & 0xFF, 1);
		assertEquals(0x7F, c & 0xFF, 1);
		assertEquals(0, ScreenshotRenderer.layerColor(0, 1f, true));
		assertEquals(0x73FF3030, ScreenshotRenderer.layerColor(0xFFFF3030, 0.45f, true));
	}

	private List<ScreenshotRenderer.Layer> overlay() {
		return List.of(new ScreenshotRenderer.Layer(DimKey.NETHER, NETHER_IN_OW, nether),
				new ScreenshotRenderer.Layer(DimKey.OVERWORLD, OW_TRACE, ow));
	}

	private static int px(BufferedImage img, ChunkRect area, int cx, int cz) {
		return img.getRGB(cx - area.minX(), cz - area.minZ());
	}

	// ------------------------------------------------------------------ maschera del poligono (WP-84)

	@Test
	void polygonMaskMakesTheCellsOutsideTransparent() throws IOException {
		// triangolo x + z ≤ 6 (chunk con cx + cz ≤ 5): (0, 0) NEW dentro, (5, 3) OLD fuori
		ChunkShape.Polygon tri = ChunkShape.polygon(new int[] {0, 6, 0}, new int[] {0, 0, 6});
		ChunkRect area = tri.bounds();
		List<ScreenshotRenderer.Layer> layers = List.of(new ScreenshotRenderer.Layer(DimKey.OVERWORLD,
				ChunkLayerStyle.DEFAULT, ow));
		BufferedImage plain = render(area, 16384, layers, null);
		BufferedImage masked = render(area, 16384, layers, tri);
		assertEquals(PALETTE.colorOf(DimKey.OVERWORLD, CellState.OLD), plain.getRGB(5, 3));
		assertEquals(0, masked.getRGB(5, 3) >>> 24, "OLD fuori dal triangolo: trasparente");
		assertEquals(PALETTE.colorOf(DimKey.OVERWORLD, CellState.NEW), masked.getRGB(0, 0));
		for (int z = 0; z < area.height(); z++) {
			for (int x = 0; x < area.width(); x++) {
				int expected = tri.contains(x, z) ? plain.getRGB(x, z) : 0;
				assertEquals(expected, masked.getRGB(x, z), x + "," + z);
			}
		}
	}

	@Test
	void aPolygonWithTheCornersOfTheRectangleGivesTheSameImage() throws IOException {
		ChunkRect area = new ChunkRect(-301, -1, 9, 4);
		ChunkShape.Polygon same = ChunkShape.polygon(new int[] {-301, 10, 10, -301}, new int[] {-1, -1, 5, 5});
		assertEquals(area, same.bounds());
		BufferedImage plain = render(area, 16384, overlay(), null);
		BufferedImage masked = render(area, 16384, overlay(), same);
		for (int z = 0; z < plain.getHeight(); z++) {
			for (int x = 0; x < plain.getWidth(); x++) {
				assertEquals(plain.getRGB(x, z), masked.getRGB(x, z), x + "," + z);
			}
		}
	}

	@Test
	void polygonMaskAtHigherLevelsUsesTheCellCenters() throws IOException {
		// un rombo di 4096 chunk di lato, letto a L3 (1 px = 8 × 8 chunk)
		ChunkShape.Polygon diamond = ChunkShape.polygon(new int[] {0, 2048, 0, -2048},
				new int[] {-2048, 0, 2048, 0});
		ChunkRect area = diamond.bounds();
		ScreenshotPlan plan = ScreenshotPlan.of(area, 512);
		assertNotNull(plan);
		assertEquals(3, plan.level());
		BufferedImage plain = render(area, 512, overlay(), null);
		BufferedImage masked = render(area, 512, overlay(), diamond);
		int inside = 0;
		for (int py = 0; py < plan.height(); py++) {
			for (int px = 0; px < plan.width(); px++) {
				boolean in = diamond.cellContains(plan.cellMinX() + px, plan.cellMinZ() + py, plan.level());
				inside += in ? 1 : 0;
				assertEquals(in ? plain.getRGB(px, py) : 0, masked.getRGB(px, py), px + "," + py);
			}
		}
		assertTrue(inside > plan.width() * plan.height() / 3);
		// i dati di setUp stanno vicino all'origine, al centro del rombo: visibili anche con la maschera
		assertEquals(plain.getRGB(-plan.cellMinX(), -plan.cellMinZ()),
				masked.getRGB(-plan.cellMinX(), -plan.cellMinZ()));
		assertTrue(masked.getRGB(-plan.cellMinX(), -plan.cellMinZ()) >>> 24 != 0);
	}

	// ------------------------------------------------------------------ marker (WP-81)

	@Test
	void markersAreDrawnOverTheChunksOfTheStrip() throws IOException {
		ChunkRect area = new ChunkRect(-301, -1, 9, 4);
		List<ScreenshotRenderer.Layer> layers = List.of(new ScreenshotRenderer.Layer(DimKey.OVERWORLD,
				ChunkLayerStyle.DEFAULT, ow));
		ScreenshotPlan plan = ScreenshotPlan.of(area, 16384);
		assertNotNull(plan);
		// un checkpoint sul chunk (5, 3), OLD: rombo al pixel (306, 4)
		Checkpoint cp = new Checkpoint(UUID.randomUUID(), "base", 0xFF2060FF, DimKey.OVERWORLD, 5 * 16 + 3, 3 * 16 + 9,
				1);
		ScreenshotMarkers markers = ScreenshotMarkers.of(plan, ChunkShape.rect(area),
				ScreenshotMarkers.scaleShifts(layers), List.of(), List.of(cp), new MarkerSprites(null, Map.of()));
		assertEquals(1, markers.size());
		BufferedImage plain = render(plan, layers, null, ScreenshotMarkers.EMPTY);
		BufferedImage marked = render(plan, layers, null, markers);
		assertEquals(PALETTE.colorOf(DimKey.OVERWORLD, CellState.OLD), plain.getRGB(306, 4));
		assertEquals(0xFF2060FF, marked.getRGB(306, 4), "il centro del rombo copre il chunk");
		assertEquals(MarkerSprites.BORDER, marked.getRGB(306, 0), "bordo in alto");
		assertEquals(PALETTE.colorOf(DimKey.OVERWORLD, CellState.NEW), marked.getRGB(301, 1), "lontano: i chunk");
		// il rombo sporge sotto l'immagine (6 righe): tagliato, le altre righe sono quelle dello sprite
		for (int z = 0; z < plan.height(); z++) {
			for (int x = 0; x < plan.width(); x++) {
				if (Math.abs(x - 306) > 5 || Math.abs(z - 4) > 5) {
					assertEquals(plain.getRGB(x, z), marked.getRGB(x, z), x + "," + z);
				}
			}
		}
	}

	private static BufferedImage render(ChunkRect area, int maxPx, List<ScreenshotRenderer.Layer> layers)
			throws IOException {
		return render(area, maxPx, layers, null);
	}

	private static BufferedImage render(ChunkRect area, int maxPx, List<ScreenshotRenderer.Layer> layers,
			ChunkShape.@Nullable Polygon mask) throws IOException {
		ScreenshotPlan plan = ScreenshotPlan.of(area, maxPx);
		assertNotNull(plan);
		return render(plan, layers, mask, ScreenshotMarkers.EMPTY);
	}

	private static BufferedImage render(ScreenshotPlan plan, List<ScreenshotRenderer.Layer> layers,
			ChunkShape.@Nullable Polygon mask, ScreenshotMarkers markers) throws IOException {
		ScreenshotRenderer r = new ScreenshotRenderer(plan, layers, PALETTE, mask, markers);
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (StreamingPngWriter w = new StreamingPngWriter(bytes, plan.width(), plan.height())) {
			for (int i = 0; i < r.strips(); i++) {
				r.renderStrip(i, w);
			}
		}
		BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes.toByteArray()));
		assertNotNull(img);
		assertEquals(plan.width(), img.getWidth());
		assertEquals(plan.height(), img.getHeight());
		return img;
	}
}
