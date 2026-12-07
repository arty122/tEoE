package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.draw.DrawingKind;
import com.teoe.map.minimap.MinimapPosition;

import net.minecraft.client.gui.Font;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * Il lucchetto della camera (WP-62): click sul bottone, pan, zoom e selezione col blocco, popup. Il bottone delle viste
 * (WP-68): click con e senza Shift, popup, nessun bottone prima del primo frame; i bottoni stanno nel layout di
 * {@link MapControlsLayout}. La selezione grande (WP-78): angolo fermo sulla mappa dopo uno zoom e uno scorrimento al
 * bordo, rettangolo al rilascio, soglia, lucchetto. Lo zoom fluido (WP-100): la rotellina cambia lo zoom nei frame
 * dopo lo scatto, quindi i test lo lasciano finire con {@link #settleZoom} prima di guardare la camera.
 */
class MapInputControllerTest {
	private static final double EPS = 1e-9;
	private static final int LEFT = GLFW.GLFW_MOUSE_BUTTON_LEFT;
	private static final int RIGHT = GLFW.GLFW_MOUSE_BUTTON_RIGHT;
	private static final int PRESS = GLFW.GLFW_PRESS;
	private static final int RELEASE = GLFW.GLFW_RELEASE;
	private static final int SHIFT = GLFW.GLFW_MOD_SHIFT;
	private static final long MS = 1_000_000L;
	/** Il layout di un frame con la posizione di default (in alto a destra), legenda di 90 × 66 px. */
	private static final MapControlsLayout LAYOUT = MapControlsLayout.compute(MinimapPosition.TOP_RIGHT, 90, 66, 800,
			600, 24);
	private static final double ON_BUTTON_X = LAYOUT.lock().x() + MapCameraLock.SIZE / 2.0;
	private static final double ON_BUTTON_Y = LAYOUT.lock().y() + MapCameraLock.SIZE / 2.0;
	private static final double ON_VIEW_X = LAYOUT.viewBtn().x() + MapControlsLayout.BUTTON / 2.0;
	private static final double ON_VIEW_Y = LAYOUT.viewBtn().y() + MapControlsLayout.BUTTON / 2.0;
	private static final double ON_NAV_X = LAYOUT.navBtn().x() + MapControlsLayout.BUTTON / 2.0;
	private static final double ON_NAV_Y = LAYOUT.navBtn().y() + MapControlsLayout.BUTTON / 2.0;
	private static final double ON_CONFIG_X = LAYOUT.configBtn().x() + MapControlsLayout.BUTTON / 2.0;
	private static final double ON_CONFIG_Y = LAYOUT.configBtn().y() + MapControlsLayout.BUTTON / 2.0;

	private final Camera camera = new Camera();
	private final List<ChunkRect> selections = new ArrayList<>();
	/** Le forme ricevute dal gestore dell'area (WP-84: rettangoli e poligoni). */
	private final List<ChunkShape> shapes = new ArrayList<>();
	private @Nullable FakePopup popup;
	private boolean locked;
	private int toggles;
	private int cycles;
	private int navToggles;
	private int configOpens;
	private @Nullable MapControlsLayout controls = LAYOUT;
	/** L'orologio dell'input (inerzia e scorrimento al bordo): fermo, tranne nei test che lo fanno avanzare. */
	private long now;
	private MapInputController input;

	private static final class FakePopup implements MapPopup {
		final boolean consumes;
		int presses;

		FakePopup(boolean consumes) {
			this.consumes = consumes;
		}

		@Override
		public boolean isOpen() {
			return true;
		}

		@Override
		public void close() {
		}

		@Override
		public void render(GuiCanvas g, Font font, int width, int height, double mouseX, double mouseY) {
		}

		@Override
		public boolean mousePressed(int button, double x, double y) {
			presses++;
			return consumes;
		}
	}

	@BeforeEach
	void setUp() {
		camera.setViewport(800, 600, 1);
		camera.setPixelsPerChunk(4);
		camera.centerOn(100, 200);
		input = new MapInputController(() -> camera, () -> popup, () -> locked, () -> {
			locked = !locked;
			toggles++;
		}, () -> cycles++, () -> navToggles++, () -> controls, () -> now);
		input.setAreaSelectionHandler(s -> {
			shapes.add(s);
			if (s.isRect()) {
				selections.add(s.bounds());
			}
		});
		input.setConfigButtonHandler(() -> configOpens++);
	}

	private void drag(int modifiers, double fromX, double fromY, double toX, double toY) {
		input.onMouseButton(LEFT, PRESS, modifiers, fromX, fromY);
		input.onFrame(toX, toY);
		input.onMouseButton(LEFT, RELEASE, modifiers, toX, toY);
	}

	/** WP-100: lascia finire lo zoom fluido con il cursore in {@code (x, y)}, con un frame di un secondo. */
	private void settleZoom(double x, double y) {
		now += 1000 * MS;
		input.onFrame(x, y);
		assertFalse(input.isZooming());
	}

	private void assertCameraAt(double x, double z) {
		assertEquals(x, camera.centerX(), EPS);
		assertEquals(z, camera.centerZ(), EPS);
	}

	@Test
	void iconsFillTheirGrid() {
		for (String[] icon : new String[][] {MapCameraLock.CLOSED, MapCameraLock.OPEN}) {
			assertEquals(MapCameraLock.ICON_SIZE, icon.length);
			for (String row : icon) {
				assertEquals(MapCameraLock.ICON_SIZE, row.length());
			}
		}
	}

	@Test
	void tooltipNamesTheActionOfTheClick() {
		assertEquals("teoe_map.map.lock", MapCameraLock.tooltipKey(false));
		assertEquals("teoe_map.map.unlock", MapCameraLock.tooltipKey(true));
	}

	@Test
	void clickOnButtonTogglesWithoutPanning() {
		drag(0, ON_BUTTON_X, ON_BUTTON_Y, 300, 300);
		assertTrue(locked);
		assertCameraAt(100, 200);
		drag(0, ON_BUTTON_X, ON_BUTTON_Y, 300, 300);
		assertFalse(locked);
		assertEquals(2, toggles);
		assertCameraAt(100, 200);
	}

	@Test
	void shiftClickOnButtonTogglesWithoutSelecting() {
		input.onMouseButton(LEFT, PRESS, SHIFT, ON_BUTTON_X, ON_BUTTON_Y);
		assertEquals(1, toggles);
		assertFalse(input.isSelecting());
		input.onFrame(300, 300);
		input.onMouseButton(LEFT, RELEASE, SHIFT, 300, 300);
		assertTrue(selections.isEmpty());
	}

	@Test
	void onlyTheLeftPressTogglesTheLock() {
		input.onMouseButton(RIGHT, PRESS, 0, ON_BUTTON_X, ON_BUTTON_Y);
		input.onMouseButton(LEFT, RELEASE, 0, ON_BUTTON_X, ON_BUTTON_Y);
		assertEquals(0, toggles);
	}

	@Test
	void clickOutsideTheButtonDoesNotToggle() {
		drag(0, 400, 300, 400, 300);
		assertEquals(0, toggles);
	}

	@Test
	void panWorksOnlyWhenUnlocked() {
		drag(0, 400, 300, 440, 300);
		assertCameraAt(90, 200);
		camera.centerOn(100, 200);
		locked = true;
		drag(0, 400, 300, 440, 340);
		assertCameraAt(100, 200);
	}

	@Test
	void dragEndingOnTheButtonDoesNotToggle() {
		drag(0, 400, 300, ON_BUTTON_X, ON_BUTTON_Y);
		assertEquals(0, toggles);
	}

	@Test
	void selectionWorksWithTheLockAndStopsTheFollow() {
		locked = true;
		assertTrue(input.followsPlayer());
		input.onMouseButton(LEFT, PRESS, SHIFT, 400, 300);
		assertTrue(input.isSelecting());
		assertFalse(input.followsPlayer());
		input.onFrame(440, 340);
		assertCameraAt(100, 200);
		assertNotNull(input.selectionChunkRect());
		input.onMouseButton(LEFT, RELEASE, SHIFT, 440, 340);
		assertTrue(input.followsPlayer());
		assertEquals(List.of(new ChunkRect(100, 200, 110, 210)), selections);
	}

	@Test
	void unlockedCameraDoesNotFollow() {
		assertFalse(input.followsPlayer());
		input.onFrame(10, 10);
		assertFalse(input.followsPlayer());
	}

	@Test
	void openPopupGetsTheClickFirst() {
		FakePopup consuming = new FakePopup(true);
		popup = consuming;
		input.onMouseButton(LEFT, PRESS, 0, ON_BUTTON_X, ON_BUTTON_Y);
		assertEquals(1, consuming.presses);
		assertEquals(0, toggles);
	}

	@Test
	void clickNotConsumedByThePopupReachesTheButton() {
		FakePopup passing = new FakePopup(false);
		popup = passing;
		input.onMouseButton(LEFT, PRESS, 0, ON_BUTTON_X, ON_BUTTON_Y);
		assertEquals(1, passing.presses);
		assertEquals(1, toggles);
	}

	@Test
	void scrollZoomsOnTheCursorWhenUnlocked() {
		double x = camera.screenToChunkX(100);
		double z = camera.screenToChunkZ(50);
		input.onScroll(1, 100, 50);
		settleZoom(100, 50);
		assertEquals(4 * MapInputController.ZOOM_STEP, camera.pixelsPerChunk(), EPS);
		assertEquals(x, camera.screenToChunkX(100), EPS);
		assertEquals(z, camera.screenToChunkZ(50), EPS);
	}

	@Test
	void scrollKeepsTheCenterWhenLocked() {
		locked = true;
		input.onScroll(1, 100, 50);
		settleZoom(100, 50);
		assertEquals(4 * MapInputController.ZOOM_STEP, camera.pixelsPerChunk(), EPS);
		assertCameraAt(100, 200);
	}

	@Test
	void selectionRectangleIsNullWithoutSelection() {
		locked = true;
		input.onMouseButton(LEFT, PRESS, 0, 400, 300);
		assertNull(input.selectionScreenRect());
		input.onMouseButton(LEFT, RELEASE, 0, 400, 300);
		assertTrue(selections.isEmpty());
	}

	@Test
	void clickOnViewButtonCyclesWithoutPanning() {
		drag(0, ON_VIEW_X, ON_VIEW_Y, 300, 300);
		assertEquals(1, cycles);
		assertEquals(0, toggles);
		assertCameraAt(100, 200);
	}

	@Test
	void shiftClickOnViewButtonCyclesWithoutSelecting() {
		input.onMouseButton(LEFT, PRESS, SHIFT, ON_VIEW_X, ON_VIEW_Y);
		assertEquals(1, cycles);
		assertFalse(input.isSelecting());
		input.onFrame(300, 300);
		input.onMouseButton(LEFT, RELEASE, SHIFT, 300, 300);
		assertTrue(selections.isEmpty());
	}

	@Test
	void onlyTheLeftPressCyclesTheView() {
		input.onMouseButton(RIGHT, PRESS, 0, ON_VIEW_X, ON_VIEW_Y);
		input.onMouseButton(LEFT, RELEASE, 0, ON_VIEW_X, ON_VIEW_Y);
		assertEquals(0, cycles);
	}

	@Test
	void gapBetweenTheButtonsIsInsideThePanelAndDoesNothing() {
		// WP-96: fino al WP-95 il distacco tra i bottoni era mappa (pan); ora è nel riquadro
		double between = LAYOUT.lock().right() + MapControlsLayout.BUTTON_GAP / 2.0;
		drag(0, between, ON_VIEW_Y, between + 40, ON_VIEW_Y);
		assertEquals(0, cycles);
		assertEquals(0, toggles);
		assertCameraAt(100, 200);
	}

	@Test
	void openPopupGetsTheViewButtonClickFirst() {
		FakePopup consuming = new FakePopup(true);
		popup = consuming;
		input.onMouseButton(LEFT, PRESS, 0, ON_VIEW_X, ON_VIEW_Y);
		assertEquals(1, consuming.presses);
		assertEquals(0, cycles);
		popup = new FakePopup(false);
		input.onMouseButton(LEFT, PRESS, 0, ON_VIEW_X, ON_VIEW_Y);
		assertEquals(1, cycles);
	}

	@Test
	void noButtonsBeforeTheFirstFrame() {
		controls = null;
		drag(0, ON_BUTTON_X, ON_BUTTON_Y, ON_BUTTON_X + 40, ON_BUTTON_Y);
		drag(SHIFT, ON_VIEW_X, ON_VIEW_Y, ON_VIEW_X + 40, ON_VIEW_Y + 40);
		assertEquals(0, toggles);
		assertEquals(0, cycles);
		assertEquals(1, selections.size());
	}

	@Test
	void buttonsFollowTheLayoutOfTheLastFrame() {
		controls = MapControlsLayout.compute(MinimapPosition.BOTTOM_LEFT, 90, 66, 800, 600, 24);
		drag(0, ON_VIEW_X, ON_VIEW_Y, ON_VIEW_X, ON_VIEW_Y);
		assertEquals(0, cycles);
		input.onMouseButton(LEFT, PRESS, 0, controls.viewBtn().x() + 1, controls.viewBtn().y() + 1);
		input.onMouseButton(LEFT, PRESS, 0, controls.lock().x() + 1, controls.lock().y() + 1);
		assertEquals(1, cycles);
		assertEquals(1, toggles);
	}

	// ------------------------------------------------------------------ bottone della navigazione (WP-72)

	@Test
	void clickOnNavButtonTogglesWithoutPanning() {
		drag(0, ON_NAV_X, ON_NAV_Y, 300, 300);
		assertEquals(1, navToggles);
		assertEquals(0, cycles);
		assertEquals(0, toggles);
		assertCameraAt(100, 200);
	}

	@Test
	void shiftClickOnNavButtonTogglesWithoutSelecting() {
		input.onMouseButton(LEFT, PRESS, SHIFT, ON_NAV_X, ON_NAV_Y);
		assertEquals(1, navToggles);
		assertFalse(input.isSelecting());
		input.onFrame(300, 300);
		input.onMouseButton(LEFT, RELEASE, SHIFT, 300, 300);
		assertTrue(selections.isEmpty());
	}

	@Test
	void onlyTheLeftPressTogglesTheNavigation() {
		input.onMouseButton(RIGHT, PRESS, 0, ON_NAV_X, ON_NAV_Y);
		input.onMouseButton(LEFT, RELEASE, 0, ON_NAV_X, ON_NAV_Y);
		assertEquals(0, navToggles);
	}

	@Test
	void gapBetweenViewAndNavButtonsIsInsideThePanelAndDoesNothing() {
		double between = LAYOUT.viewBtn().right() + MapControlsLayout.BUTTON_GAP / 2.0;
		drag(0, between, ON_NAV_Y, between + 40, ON_NAV_Y);
		assertEquals(0, navToggles);
		assertEquals(0, cycles);
		assertCameraAt(100, 200);
	}

	@Test
	void openPopupGetsTheNavButtonClickFirst() {
		FakePopup consuming = new FakePopup(true);
		popup = consuming;
		input.onMouseButton(LEFT, PRESS, 0, ON_NAV_X, ON_NAV_Y);
		assertEquals(1, consuming.presses);
		assertEquals(0, navToggles);
		popup = new FakePopup(false);
		input.onMouseButton(LEFT, PRESS, 0, ON_NAV_X, ON_NAV_Y);
		assertEquals(1, navToggles);
	}

	// ------------------------------------------------------------------ bottone delle opzioni (WP-76)

	@Test
	void clickOnConfigButtonOpensTheOptionsWithoutPanning() {
		drag(0, ON_CONFIG_X, ON_CONFIG_Y, 300, 300);
		assertEquals(1, configOpens);
		assertEquals(0, navToggles);
		assertEquals(0, cycles);
		assertEquals(0, toggles);
		assertCameraAt(100, 200);
	}

	@Test
	void shiftClickOnConfigButtonOpensWithoutSelecting() {
		input.onMouseButton(LEFT, PRESS, SHIFT, ON_CONFIG_X, ON_CONFIG_Y);
		assertEquals(1, configOpens);
		assertFalse(input.isSelecting());
		input.onFrame(300, 300);
		input.onMouseButton(LEFT, RELEASE, SHIFT, 300, 300);
		assertTrue(selections.isEmpty());
	}

	@Test
	void onlyTheLeftPressOpensTheOptions() {
		input.onMouseButton(RIGHT, PRESS, 0, ON_CONFIG_X, ON_CONFIG_Y);
		input.onMouseButton(LEFT, RELEASE, 0, ON_CONFIG_X, ON_CONFIG_Y);
		assertEquals(0, configOpens);
	}

	@Test
	void gapBetweenNavAndConfigButtonsIsInsideThePanelAndDoesNothing() {
		double between = LAYOUT.navBtn().right() + MapControlsLayout.BUTTON_GAP / 2.0;
		drag(0, between, ON_CONFIG_Y, between + 40, ON_CONFIG_Y);
		assertEquals(0, configOpens);
		assertEquals(0, navToggles);
		assertCameraAt(100, 200);
	}

	// ------------------------------------------------------------------ riquadro dei bottoni (WP-96)

	/** Punti nel riquadro della riga fuori dai bottoni: angoli del margine interno e distacchi. */
	private static double[][] rowPanelMargins() {
		MapControlsLayout.Rect panel = LAYOUT.buttonsPanel();
		return new double[][] {{panel.x() + 0.5, panel.y() + 0.5}, {panel.right() - 0.5, panel.bottom() - 0.5},
				{ON_VIEW_X, panel.y() + 1}, {ON_NAV_X, panel.bottom() - 1},
				{LAYOUT.configBtn().right() + 1, ON_CONFIG_Y}};
	}

	@Test
	void clickOnTheRowPanelMarginDoesNothing() {
		for (double[] m : rowPanelMargins()) {
			assertTrue(LAYOUT.buttonsPanel().contains(m[0], m[1]));
			drag(0, m[0], m[1], m[0] - 40, m[1] + 40);
			drag(SHIFT, m[0], m[1], m[0] - 40, m[1] + 40);
			ctrlClick(m[0], m[1]);
		}
		assertCameraAt(100, 200);
		assertTrue(selections.isEmpty());
		assertNull(input.polygonDraft());
		assertEquals(0, toggles);
		assertEquals(0, cycles);
		assertEquals(0, navToggles);
		assertEquals(0, configOpens);
		assertFalse(input.isDrawMode());
	}

	@Test
	void rightAndMiddleClickOnTheRowPanelAreAsOnTheButtons() {
		List<double[]> rights = new ArrayList<>();
		List<Integer> middle = new ArrayList<>();
		input.setRightClickHandler((x, y) -> rights.add(new double[] {x, y}));
		input.setMiddleClickHandler((x, y, m) -> middle.add(m));
		MapControlsLayout.Rect panel = LAYOUT.buttonsPanel();
		input.onMouseButton(RIGHT, PRESS, 0, panel.x() + 0.5, panel.y() + 0.5);
		input.onMouseButton(RIGHT, PRESS, 0, ON_VIEW_X, ON_VIEW_Y);
		input.onMouseButton(MIDDLE, PRESS, 0, panel.x() + 0.5, panel.y() + 0.5);
		input.onMouseButton(MIDDLE, PRESS, 0, ON_VIEW_X, ON_VIEW_Y);
		assertEquals(2, rights.size());
		assertEquals(2, middle.size());
	}

	@Test
	void justOutsideTheRowPanelIsMap() {
		MapControlsLayout.Rect panel = LAYOUT.buttonsPanel();
		drag(0, panel.x() - 0.5, panel.y() + 1, panel.x() - 40.5, panel.y() + 1);
		assertCameraAt(110, 200);
	}

	@Test
	void openPopupGetsTheConfigButtonClickFirst() {
		FakePopup consuming = new FakePopup(true);
		popup = consuming;
		input.onMouseButton(LEFT, PRESS, 0, ON_CONFIG_X, ON_CONFIG_Y);
		assertEquals(1, consuming.presses);
		assertEquals(0, configOpens);
		popup = new FakePopup(false);
		input.onMouseButton(LEFT, PRESS, 0, ON_CONFIG_X, ON_CONFIG_Y);
		assertEquals(1, configOpens);
	}

	@Test
	void noConfigButtonBeforeTheFirstFrame() {
		controls = null;
		drag(SHIFT, ON_CONFIG_X, ON_CONFIG_Y, ON_CONFIG_X - 40, ON_CONFIG_Y + 40);
		assertEquals(0, configOpens);
		assertEquals(1, selections.size());
	}

	@Test
	void configButtonWithoutHandlerDoesNothing() {
		MapInputController bare = new MapInputController(() -> camera, () -> null, () -> false, () -> {
		}, () -> {
		}, () -> {
		}, () -> LAYOUT);
		bare.onMouseButton(LEFT, PRESS, 0, ON_CONFIG_X, ON_CONFIG_Y);
		bare.onFrame(300, 300);
		bare.onMouseButton(LEFT, RELEASE, 0, 300, 300);
		assertCameraAt(100, 200); // niente pan
	}

	@Test
	void noNavButtonBeforeTheFirstFrame() {
		controls = null;
		drag(SHIFT, ON_NAV_X, ON_NAV_Y, ON_NAV_X - 40, ON_NAV_Y + 40);
		assertEquals(0, navToggles);
		assertEquals(1, selections.size());
	}

	// ------------------------------------------------------------------ selezione grande (WP-78)

	/** Il rettangolo di chunk dal chunk {@code (ax, az)} al punto dello schermo {@code (x, y)} con la camera di adesso. */
	private ChunkRect rectTo(int ax, int az, double x, double y) {
		return ChunkRect.normalized(ax, az, (int) Math.floor(camera.screenToChunkX(x)),
				(int) Math.floor(camera.screenToChunkZ(y)));
	}

	@Test
	void anchorStaysOnItsChunkAfterAZoom() {
		input.onMouseButton(LEFT, PRESS, SHIFT, 402, 302); // chunk (100.5, 200.5)
		input.onFrame(442, 342);
		assertEquals(new ChunkRect(100, 200, 110, 210), input.selectionChunkRect());
		input.onScroll(-3, 442, 342); // allontana sul cursore
		settleZoom(442, 342);
		assertTrue(camera.pixelsPerChunk() < 4);
		assertEquals(new ChunkRect(100, 200, 110, 210), input.selectionChunkRect()); // nulla si è spostato sulla mappa
		double[] r = input.selectionScreenRect();
		assertNotNull(r);
		assertEquals(camera.chunkToScreenX(100.5), r[0], EPS);
		assertEquals(camera.chunkToScreenZ(200.5), r[1], EPS);
		assertEquals(442, r[2], EPS);
		assertEquals(342, r[3], EPS);
	}

	@Test
	void releaseAfterAZoomSelectsTheLargerArea() {
		input.onMouseButton(LEFT, PRESS, SHIFT, 402, 302);
		input.onFrame(442, 342);
		input.onScroll(-5, 442, 342);
		settleZoom(442, 342);
		input.onFrame(700, 550);
		input.onMouseButton(LEFT, RELEASE, SHIFT, 700, 550);
		assertEquals(1, selections.size());
		ChunkRect sel = selections.get(0);
		assertEquals(rectTo(100, 200, 700, 550), sel);
		assertTrue(sel.width() > 800 / 4); // più larga dello schermo di partenza
		assertTrue(sel.height() > 600 / 4);
	}

	@Test
	void anchorStaysOnItsChunkWhileTheMapScrollsAtTheEdge() {
		input.onMouseButton(LEFT, PRESS, SHIFT, 402, 302);
		input.onFrame(798, 598); // angolo in basso a destra
		ChunkRect before = input.selectionChunkRect();
		assertNotNull(before);
		for (int i = 0; i < 10; i++) {
			now += 16 * MS;
			input.onFrame(798, 598);
		}
		assertTrue(camera.centerX() > 100);
		assertTrue(camera.centerZ() > 200);
		assertEquals(camera.centerX() - 100, camera.centerZ() - 200, EPS); // diagonale
		ChunkRect after = input.selectionChunkRect();
		assertNotNull(after);
		assertEquals(100, after.minX());
		assertEquals(200, after.minZ());
		assertTrue(after.maxX() > before.maxX());
		assertTrue(after.maxZ() > before.maxZ());
		double[] r = input.selectionScreenRect();
		assertNotNull(r);
		assertTrue(r[0] < 402);
		input.onMouseButton(LEFT, RELEASE, SHIFT, 798, 598);
		assertEquals(List.of(rectTo(100, 200, 798, 598)), selections);
	}

	@Test
	void edgePanStopsAtTheReleaseAndAtReset() {
		input.onMouseButton(LEFT, PRESS, SHIFT, 402, 302);
		input.onMouseButton(LEFT, RELEASE, SHIFT, 0, 300);
		double x = camera.centerX();
		now += 100 * MS;
		input.onFrame(0, 300);
		assertEquals(x, camera.centerX(), EPS);

		input.onMouseButton(LEFT, PRESS, SHIFT, 402, 302);
		input.reset();
		now += 100 * MS;
		input.onFrame(0, 300);
		assertEquals(x, camera.centerX(), EPS);
		assertFalse(input.isSelecting());
	}

	@Test
	void noEdgePanWithoutASelection() {
		input.onFrame(0, 0);
		now += 100 * MS;
		input.onFrame(0, 0);
		assertCameraAt(100, 200);
		drag(0, 400, 300, 799, 300); // un pan normale che finisce al bordo: niente scorrimento in più
		now += 100 * MS;
		input.onFrame(799, 300);
		assertCameraAt(100 - 399 / 4.0, 200);
	}

	@Test
	void edgePanAloneMakesTheSelectionLargeEnough() {
		input.onMouseButton(LEFT, PRESS, SHIFT, 790, 300); // già nella fascia, il mouse non si muove
		input.onFrame(790, 300);
		assertNull(input.selectionChunkRect());
		now += 100 * MS;
		input.onFrame(790, 300);
		assertNotNull(input.selectionChunkRect());
		input.onMouseButton(LEFT, RELEASE, SHIFT, 790, 300);
		assertEquals(1, selections.size());
		assertTrue(selections.get(0).width() > 1);
	}

	@Test
	void tinySelectionIsStillIgnored() {
		input.onMouseButton(LEFT, PRESS, SHIFT, 400, 300);
		input.onFrame(401, 300);
		assertNull(input.selectionChunkRect());
		input.onScroll(1, 401, 300); // zoom sul cursore: l'angolo resta a ~1 px
		settleZoom(401, 300);
		assertNull(input.selectionChunkRect());
		input.onMouseButton(LEFT, RELEASE, SHIFT, 401, 300);
		assertTrue(selections.isEmpty());
	}

	@Test
	void lockedSelectionZoomsOnTheCursorAndScrollsAtTheEdge() {
		locked = true;
		input.onMouseButton(LEFT, PRESS, SHIFT, 402, 302);
		assertFalse(input.followsPlayer());
		input.onFrame(442, 342);
		double cx = camera.screenToChunkX(442);
		input.onScroll(-2, 442, 342); // durante la selezione la camera è libera: zoom sul cursore
		settleZoom(442, 342);
		assertEquals(cx, camera.screenToChunkX(442), EPS);
		assertEquals(new ChunkRect(100, 200, 110, 210), input.selectionChunkRect());
		double centerX = camera.centerX();
		input.onFrame(0, 342);
		now += 50 * MS;
		input.onFrame(0, 342);
		assertTrue(camera.centerX() < centerX); // scorre anche col lucchetto
		input.onMouseButton(LEFT, RELEASE, SHIFT, 0, 342);
		assertTrue(input.followsPlayer()); // il lucchetto riprende al rilascio
		assertEquals(100, selections.get(0).maxX());
		assertEquals(1, selections.size());
		// Finita la selezione lo zoom col lucchetto torna sul centro.
		double before = camera.centerX();
		input.onScroll(1, 100, 50);
		settleZoom(100, 50);
		assertEquals(before, camera.centerX(), EPS);
	}

	// ------------------------------------------------------------------ poligono (WP-84)

	private static final int CTRL = GLFW.GLFW_MOD_CONTROL;
	private static final int MIDDLE = GLFW.GLFW_MOUSE_BUTTON_MIDDLE;

	/** Un Ctrl + click sinistro in {@code (x, y)}, un secondo dopo il precedente (niente doppio click). */
	private void ctrlClick(double x, double y) {
		now += 1000 * MS;
		input.onMouseButton(LEFT, PRESS, CTRL, x, y);
		input.onMouseButton(LEFT, RELEASE, CTRL, x, y);
	}

	/** Il triangolo dei chunk (100, 200), (110, 200), (110, 210) con la camera di partenza (4 px per chunk). */
	private void triangle() {
		ctrlClick(400, 300);
		ctrlClick(441, 299); // l'angolo più vicino: (110, 200)
		ctrlClick(440, 340);
	}

	@Test
	void ctrlClickAddsAVertexOnTheNearestCornerWithoutPanning() {
		ctrlClick(401, 301);
		assertCameraAt(100, 200);
		MapInputController.PolygonDraft d = input.polygonDraft();
		assertNotNull(d);
		assertEquals(1, d.xs().length);
		assertEquals(100, d.xs()[0]);
		assertEquals(200, d.zs()[0]);
		assertTrue(input.isBuildingPolygon());
		assertFalse(input.isSelecting());
		assertTrue(shapes.isEmpty());
	}

	@Test
	void ctrlDragIsNeitherAVertexNorAPan() {
		input.onMouseButton(LEFT, PRESS, CTRL, 400, 300);
		input.onFrame(420, 300);
		input.onMouseButton(LEFT, RELEASE, CTRL, 420, 300);
		assertNull(input.polygonDraft());
		assertCameraAt(100, 200);
	}

	@Test
	void panAndZoomBetweenTheClicksKeepTheVerticesOnTheMap() {
		ctrlClick(400, 300); // (100, 200)
		drag(0, 400, 300, 360, 300); // pan normale: la camera va di 10 chunk verso +X
		assertCameraAt(110, 200);
		ctrlClick(400, 300); // ora sotto il cursore c'è (110, 200)
		input.onScroll(-1, 400, 300); // zoom sul cursore
		settleZoom(400, 300);
		double ppc = camera.pixelsPerChunk();
		assertTrue(ppc < 4);
		ctrlClick(400, 300 + 10 * ppc); // (110, 210)
		MapInputController.PolygonDraft d = input.polygonDraft();
		assertNotNull(d);
		assertEquals(List.of(100, 110, 110), List.of(d.xs()[0], d.xs()[1], d.xs()[2]));
		assertEquals(List.of(200, 200, 210), List.of(d.zs()[0], d.zs()[1], d.zs()[2]));
		// click sul primo vertice (entro 6 px): chiude e va al gestore dell'area
		ctrlClick(camera.chunkToScreenX(100) + 3, camera.chunkToScreenZ(200) - 2);
		assertFalse(input.isBuildingPolygon());
		assertEquals(1, shapes.size());
		ChunkShape.Polygon p = (ChunkShape.Polygon) shapes.get(0);
		assertEquals(3, p.size());
		assertEquals(new ChunkRect(100, 200, 109, 209), p.bounds());
		assertEquals(55, p.chunkCount());
		assertTrue(selections.isEmpty(), "nessun rettangolo");
	}

	@Test
	void aDoubleCtrlClickCloses() {
		ctrlClick(400, 300);
		ctrlClick(440, 300);
		ctrlClick(440, 340);
		now += 200 * MS;
		input.onMouseButton(LEFT, PRESS, CTRL, 441, 341);
		input.onMouseButton(LEFT, RELEASE, CTRL, 441, 341);
		assertEquals(1, shapes.size());
		assertEquals(3, ((ChunkShape.Polygon) shapes.get(0)).size());
		assertNull(input.polygonDraft());
	}

	@Test
	void theFirstVertexIsBiggerWhenAClickWouldClose() {
		triangle();
		input.onFrame(402, 301);
		assertTrue(input.polygonDraft().closable());
		input.onFrame(420, 320);
		MapInputController.PolygonDraft d = input.polygonDraft();
		assertFalse(d.closable());
		assertEquals(105, d.cursorX()); // l'angolo sotto il cursore
		assertEquals(205, d.cursorZ());
	}

	@Test
	void ctrlRightRemovesTheLastVertexAndPlainRightOpensTheMenu() {
		List<double[]> menus = new ArrayList<>();
		input.setRightClickHandler((x, y) -> menus.add(new double[] {x, y}));
		triangle();
		input.onMouseButton(RIGHT, PRESS, CTRL, 300, 300);
		assertEquals(2, input.polygonDraft().xs().length);
		assertTrue(menus.isEmpty());
		input.onMouseButton(RIGHT, PRESS, 0, 300, 300); // senza Ctrl: il menu del punto, il poligono resta
		assertEquals(1, menus.size());
		assertEquals(2, input.polygonDraft().xs().length);
		input.onMouseButton(RIGHT, PRESS, CTRL, 300, 300);
		input.onMouseButton(RIGHT, PRESS, CTRL, 300, 300);
		assertNull(input.polygonDraft(), "tolto l'ultimo vertice il poligono è annullato");
		input.onMouseButton(RIGHT, PRESS, CTRL, 300, 300); // senza poligono Ctrl + destro è il menu
		assertEquals(2, menus.size());
	}

	@Test
	void escapeCancelsThePolygonFirst() {
		assertFalse(input.cancelPolygon());
		triangle();
		assertTrue(input.cancelPolygon());
		assertNull(input.polygonDraft());
		assertFalse(input.cancelPolygon(), "il secondo ESC va al popup o alla mappa");
		assertTrue(shapes.isEmpty());
	}

	@Test
	void shiftDragCancelsThePolygonAndSelectsARectangle() {
		ctrlClick(400, 300);
		ctrlClick(440, 300);
		drag(SHIFT, 402, 302, 442, 342);
		assertNull(input.polygonDraft());
		assertEquals(List.of(new ChunkRect(100, 200, 110, 210)), selections);
		assertEquals(1, shapes.size());
		assertTrue(shapes.get(0).isRect());
	}

	@Test
	void resetCancelsThePolygon() {
		triangle();
		input.reset();
		assertNull(input.polygonDraft());
		assertFalse(input.freesCamera());
	}

	@Test
	void whileBuildingTheCameraIsFreeEvenWhenLocked() {
		locked = true;
		ctrlClick(400, 300);
		assertFalse(input.followsPlayer());
		assertTrue(input.freesCamera());
		drag(0, 400, 300, 360, 300); // pan anche col lucchetto
		assertCameraAt(110, 200);
		double cx = camera.screenToChunkX(500);
		input.onScroll(-1, 500, 300); // zoom sul cursore, non sul centro
		settleZoom(500, 300);
		assertEquals(4 / MapInputController.ZOOM_STEP, camera.pixelsPerChunk(), EPS);
		assertEquals(cx, camera.screenToChunkX(500), EPS);
		input.cancelPolygon();
		assertTrue(input.followsPlayer());
	}

	@Test
	void theMapScrollsAtTheEdgeWhileBuilding() {
		input.onFrame(0, 300);
		now += 100 * MS;
		input.onFrame(0, 300);
		assertCameraAt(100, 200); // senza poligono niente
		ctrlClick(400, 300);
		input.onFrame(0, 300);
		now += 50 * MS;
		input.onFrame(0, 300);
		assertTrue(camera.centerX() < 100);
		assertEquals(200, camera.centerZ(), EPS);
		input.cancelPolygon();
		double x = camera.centerX();
		now += 50 * MS;
		input.onFrame(0, 300);
		assertEquals(x, camera.centerX(), EPS);
	}

	@Test
	void ctrlClickOnTheButtonsAndOnTheOpenPopupAddsNoVertex() {
		ctrlClick(ON_BUTTON_X, ON_BUTTON_Y);
		assertTrue(locked);
		ctrlClick(ON_VIEW_X, ON_VIEW_Y);
		assertEquals(1, cycles);
		assertNull(input.polygonDraft());
		popup = new FakePopup(true);
		ctrlClick(400, 300);
		assertEquals(1, popup.presses);
		assertNull(input.polygonDraft());
	}

	@Test
	void theMiddleClickWithCtrlStillGoesToItsHandler() {
		List<Integer> mods = new ArrayList<>();
		input.setMiddleClickHandler((x, y, m) -> mods.add(m));
		triangle();
		input.onMouseButton(MIDDLE, PRESS, CTRL, 300, 300);
		assertEquals(List.of(CTRL), mods);
		assertEquals(3, input.polygonDraft().xs().length, "il poligono non cambia");
	}

	@Test
	void aPolygonWithoutChunksIsDiscarded() {
		ctrlClick(400, 300);
		ctrlClick(440, 300);
		ctrlClick(480, 300); // tutti sulla stessa riga
		ctrlClick(400, 300); // sul primo: chiude, ma senza area
		assertTrue(shapes.isEmpty());
		assertNull(input.polygonDraft());
	}

	@Test
	void popupAndButtonsWorkAsBeforeWithoutAPolygon() {
		popup = new FakePopup(false);
		drag(0, 400, 300, 360, 300); // il popup non consuma: pan come sempre
		assertCameraAt(110, 200);
		assertEquals(1, popup.presses);
		popup = null;
		drag(SHIFT, 402, 302, 442, 342);
		assertEquals(1, selections.size());
		assertNull(input.polygonDraft());
	}

	// ------------------------------------------------------------------ modalità disegno (WP-95)

	private static final double ON_DRAW_X = LAYOUT.drawBtn().x() + MapControlsLayout.BUTTON / 2.0;
	private static final double ON_DRAW_Y = LAYOUT.drawBtn().y() + MapControlsLayout.BUTTON / 2.0;
	private static final DrawMode.Target OW_TARGET = new DrawMode.Target(DimKey.OVERWORLD, 16);

	/** Le forme finite ricevute dal gestore, i "nessuna dimensione" e i click destri sulle forme. */
	private final List<DrawMode.Shape> drawn = new ArrayList<>();
	private int noDimension;
	private int drawRightClicks;
	private DrawMode.@Nullable Target target = OW_TARGET;

	private void enterDrawMode() {
		input.setDrawTarget(() -> target);
		input.setDrawHandler(new MapInputController.DrawHandler() {
			@Override
			public void onDrawn(DrawMode.Shape shape) {
				drawn.add(shape);
			}

			@Override
			public void onNoDimension() {
				noDimension++;
			}
		});
		input.setDrawRightClickHandler((x, y) -> drawRightClicks++);
		input.onMouseButton(LEFT, PRESS, 0, ON_DRAW_X, ON_DRAW_Y);
		input.onMouseButton(LEFT, RELEASE, 0, ON_DRAW_X, ON_DRAW_Y);
	}

	/** Un click sul bottone dello strumento {@code kind} della colonna. */
	private void chooseTool(DrawingKind kind) {
		MapControlsLayout.Rect r = LAYOUT.toolbar().tools().get(kind.ordinal());
		input.onMouseButton(LEFT, PRESS, 0, r.x() + 1, r.y() + 1);
		input.onMouseButton(LEFT, RELEASE, 0, r.x() + 1, r.y() + 1);
	}

	private void click(int modifiers, double x, double y) {
		input.onMouseButton(LEFT, PRESS, modifiers, x, y);
		input.onMouseButton(LEFT, RELEASE, modifiers, x, y);
	}

	@Test
	void drawButtonEntersTheModeWithoutPanningEvenWithShift() {
		input.onMouseButton(LEFT, PRESS, SHIFT, ON_DRAW_X, ON_DRAW_Y);
		input.onFrame(300, 300);
		input.onMouseButton(LEFT, RELEASE, SHIFT, 300, 300);
		assertTrue(input.isDrawMode());
		assertNull(input.drawTool());
		assertCameraAt(100, 200);
		assertTrue(selections.isEmpty());
	}

	@Test
	void inDrawModeLegendAndButtonsDoNotReceiveClicks() {
		enterDrawMode();
		click(0, ON_BUTTON_X, ON_BUTTON_Y);
		click(0, ON_VIEW_X, ON_VIEW_Y);
		click(0, ON_NAV_X, ON_NAV_Y);
		click(0, ON_CONFIG_X, ON_CONFIG_Y);
		assertEquals(0, toggles);
		assertEquals(0, cycles);
		assertEquals(0, navToggles);
		assertEquals(0, configOpens);
		assertTrue(input.isDrawMode());
		assertNull(input.drawTool());
		// WP-96: in alto a destra la colonna sta nell'angolo e il primo strumento prende il posto di Disegna
		click(0, ON_DRAW_X, ON_DRAW_Y);
		assertEquals(DrawingKind.SEGMENT, input.drawTool());
		assertTrue(input.isDrawMode());
	}

	/** Punti nel riquadro della colonna fuori dai bottoni (WP-96). */
	private static double[][] columnPanelMargins() {
		MapDrawToolbar t = LAYOUT.toolbar();
		MapControlsLayout.Rect panel = t.panel();
		MapControlsLayout.Rect exit = t.exit();
		return new double[][] {{panel.x() + 0.5, panel.y() + 0.5}, {panel.right() - 0.5, panel.bottom() - 0.5},
				{exit.x() + 1, t.tools().getFirst().bottom() + 1}, {exit.x() + 1, exit.y() - 2},
				{panel.x() + 0.5, exit.y() + 1}};
	}

	@Test
	void clickOnTheColumnPanelMarginDoesNothing() {
		enterDrawMode();
		chooseTool(DrawingKind.RECT);
		for (double[] m : columnPanelMargins()) {
			assertTrue(LAYOUT.toolbar().contains(m[0], m[1]));
			click(0, m[0], m[1]);
			drag(0, m[0], m[1], m[0] - 40, m[1] + 40);
			drag(SHIFT, m[0], m[1], m[0] - 40, m[1] + 40);
			ctrlClick(m[0], m[1]);
		}
		assertFalse(input.isBuildingDrawing(), "nessun punto");
		assertTrue(drawn.isEmpty());
		assertCameraAt(100, 200);
		assertTrue(selections.isEmpty());
		assertNull(input.polygonDraft());
		assertTrue(input.isDrawMode());
		assertEquals(DrawingKind.RECT, input.drawTool(), "lo strumento resta scelto");
		// durante la costruzione il margine non finisce la forma
		click(0, 400, 300);
		assertTrue(input.isBuildingDrawing());
		double[] m = columnPanelMargins()[0];
		click(0, m[0], m[1]);
		assertTrue(input.isBuildingDrawing());
		assertTrue(drawn.isEmpty());
		// i bottoni della colonna funzionano come prima
		chooseTool(DrawingKind.CIRCLE);
		assertEquals(DrawingKind.CIRCLE, input.drawTool());
		assertFalse(input.isBuildingDrawing());
		MapControlsLayout.Rect exit = LAYOUT.toolbar().exit();
		click(0, exit.x() + 1, exit.y() + 1);
		assertFalse(input.isDrawMode());
	}

	@Test
	void theRowPanelIsMapInDrawModeAndTheColumnPanelIsMapOutside() {
		// in modalità disegno la riga non c'è: il suo margine (fuori dalla colonna) è mappa
		MapControlsLayout.Rect row = LAYOUT.buttonsPanel();
		enterDrawMode();
		assertFalse(LAYOUT.toolbar().contains(row.x() + 0.5, row.y() + 0.5));
		drag(0, row.x() + 0.5, row.y() + 0.5, row.x() - 39.5, row.y() + 0.5);
		assertCameraAt(110, 200);
		input.exitDrawMode();
		// a modalità spenta la colonna non c'è: il suo margine sotto la riga è mappa
		MapControlsLayout.Rect col = LAYOUT.toolbar().panel();
		double y = col.bottom() - 0.5;
		assertFalse(row.contains(col.x() + 1, y));
		drag(0, col.x() + 1, y, col.x() + 41, y);
		assertCameraAt(100, 200);
	}

	@Test
	void theColumnChoosesAndTogglesToolsAndExits() {
		enterDrawMode();
		chooseTool(DrawingKind.RECT);
		assertEquals(DrawingKind.RECT, input.drawTool());
		chooseTool(DrawingKind.CIRCLE);
		assertEquals(DrawingKind.CIRCLE, input.drawTool());
		chooseTool(DrawingKind.CIRCLE);
		assertNull(input.drawTool());
		MapControlsLayout.Rect exit = LAYOUT.toolbar().exit();
		click(0, exit.x() + 1, exit.y() + 1);
		assertFalse(input.isDrawMode());
		assertCameraAt(100, 200);
	}

	@Test
	void dragPansWithoutAShapeEvenWithTheLockAndATool() {
		locked = true;
		enterDrawMode();
		assertTrue(input.freesCamera());
		assertFalse(input.followsPlayer(), "la camera è libera in modalità disegno");
		drag(0, 400, 300, 360, 300);
		assertCameraAt(110, 200);
		chooseTool(DrawingKind.SEGMENT);
		drag(0, 400, 300, 440, 300);
		assertCameraAt(100, 200);
		assertTrue(drawn.isEmpty(), "un trascinamento non mette punti");
		assertFalse(input.isBuildingDrawing());
		input.exitDrawMode();
		assertTrue(input.followsPlayer(), "all'uscita la camera torna a seguire");
	}

	@Test
	void twoClicksMakeAShapeOnTheCellsUnderTheCursorAtThePress() {
		enterDrawMode();
		chooseTool(DrawingKind.SEGMENT);
		click(0, 401, 301); // chunk (100,25; 200,25)
		assertTrue(input.isBuildingDrawing());
		assertCameraAt(100, 200);
		input.onFrame(442, 343);
		assertEquals(new DrawMode.Shape(DrawingKind.SEGMENT, DimKey.OVERWORLD, 16, 100, 200, 110, 210),
				input.drawPreview());
		click(0, 442, 343);
		assertEquals(List.of(new DrawMode.Shape(DrawingKind.SEGMENT, DimKey.OVERWORLD, 16, 100, 200, 110, 210)),
				drawn);
		assertFalse(input.isBuildingDrawing());
		assertEquals(DrawingKind.SEGMENT, input.drawTool(), "lo strumento resta");
		assertNull(input.drawPreview());
	}

	@Test
	void noPanWhileBuildingAndTheMapScrollsAtTheEdge() {
		enterDrawMode();
		chooseTool(DrawingKind.RECT);
		click(0, 400, 300);
		drag(0, 400, 300, 300, 300);
		assertCameraAt(100, 200);
		assertTrue(drawn.isEmpty(), "il trascinamento non è un click");
		assertTrue(input.isBuildingDrawing());
		input.onFrame(0, 300);
		now += 50 * MS;
		input.onFrame(0, 300);
		assertTrue(camera.centerX() < 100, "scorrimento al bordo durante la costruzione");
		double x = camera.centerX();
		input.onMouseButton(RIGHT, PRESS, 0, 300, 300); // annulla la forma
		assertFalse(input.isBuildingDrawing());
		assertEquals(0, drawRightClicks, "il destro ha solo annullato");
		now += 50 * MS;
		input.onFrame(0, 300);
		assertEquals(x, camera.centerX(), EPS, "senza costruzione niente scorrimento");
	}

	@Test
	void scrollZoomsOnTheCursorInDrawMode() {
		locked = true;
		enterDrawMode();
		input.onScroll(1, 500, 300);
		settleZoom(500, 300);
		assertEquals(4 * MapInputController.ZOOM_STEP, camera.pixelsPerChunk(), EPS);
		assertEquals(125, camera.screenToChunkX(500), EPS);
	}

	@Test
	void selectionsPolygonsMiddleClickAndMenusAreOffInDrawMode() {
		List<Integer> middle = new ArrayList<>();
		List<double[]> rights = new ArrayList<>();
		input.setMiddleClickHandler((x, y, m) -> middle.add(m));
		input.setRightClickHandler((x, y) -> rights.add(new double[] {x, y}));
		ctrlClick(400, 300);
		assertNotNull(input.polygonDraft());
		enterDrawMode();
		assertNull(input.polygonDraft(), "entrando il poligono si annulla");
		drag(SHIFT, 400, 300, 360, 300);
		assertTrue(selections.isEmpty());
		assertCameraAt(110, 200);
		ctrlClick(400, 300);
		assertNull(input.polygonDraft());
		input.onMouseButton(MIDDLE, PRESS, 0, 400, 300);
		assertTrue(middle.isEmpty());
		input.onMouseButton(RIGHT, PRESS, 0, 400, 300);
		assertTrue(rights.isEmpty(), "niente menu del punto");
		assertEquals(1, drawRightClicks, "il destro va alle forme");
	}

	@Test
	void escapeOrderCancelThenExit() {
		enterDrawMode();
		chooseTool(DrawingKind.LINE);
		click(0, 400, 300);
		assertTrue(input.cancelDrawing());
		assertTrue(input.isDrawMode());
		assertFalse(input.cancelDrawing());
		assertTrue(input.exitDrawMode());
		assertFalse(input.exitDrawMode());
		assertNull(input.drawTool());
	}

	@Test
	void resetCancelsTheShapeButKeepsTheMode() {
		enterDrawMode();
		chooseTool(DrawingKind.CIRCLE);
		click(0, 400, 300);
		input.reset();
		assertFalse(input.isBuildingDrawing());
		assertTrue(input.isDrawMode());
		assertEquals(DrawingKind.CIRCLE, input.drawTool());
	}

	@Test
	void noDimensionIsReportedAndNoShapeStarts() {
		target = null;
		enterDrawMode();
		chooseTool(DrawingKind.RECT);
		click(0, 400, 300);
		assertEquals(1, noDimension);
		assertFalse(input.isBuildingDrawing());
	}

	@Test
	void theOpenPopupGetsTheClickFirstInDrawMode() {
		enterDrawMode();
		chooseTool(DrawingKind.RECT);
		popup = new FakePopup(true);
		click(0, 400, 300);
		assertEquals(1, popup.presses);
		assertFalse(input.isBuildingDrawing());
	}

	// ------------------------------------------------------------------ zoom fluido (WP-100)

	private static final double STEP = MapInputController.ZOOM_STEP;

	@Test
	void scrollZoomIsAnimatedOnTheCursor() {
		double x = camera.screenToChunkX(100);
		double z = camera.screenToChunkZ(50);
		input.onScroll(1, 100, 50);
		assertEquals(4, camera.pixelsPerChunk(), EPS, "lo scatto non salta subito");
		assertTrue(input.isZooming());
		double prev = 4;
		for (int i = 0; i < 5; i++) {
			now += 16 * MS;
			input.onFrame(300, 300); // il cursore si sposta: il punto fermo resta quello dello scatto
			assertTrue(camera.pixelsPerChunk() > prev);
			assertTrue(camera.pixelsPerChunk() < 4 * STEP);
			assertEquals(x, camera.screenToChunkX(100), 1e-9);
			assertEquals(z, camera.screenToChunkZ(50), 1e-9);
			prev = camera.pixelsPerChunk();
		}
		settleZoom(300, 300);
		assertEquals(4 * STEP, camera.pixelsPerChunk(), 0);
		assertEquals(x, camera.screenToChunkX(100), 1e-9);
	}

	@Test
	void fastScrollsAddUpLikeBefore() {
		input.onScroll(1, 100, 50);
		now += 16 * MS;
		input.onFrame(100, 50);
		input.onScroll(1, 100, 50); // dal bersaglio, non dallo zoom a metà
		input.onScroll(1, 100, 50);
		now += 16 * MS;
		input.onFrame(100, 50);
		input.onScroll(-1, 100, 50);
		settleZoom(100, 50);
		assertEquals(4 * STEP * STEP, camera.pixelsPerChunk(), 1e-12);
	}

	@Test
	void animatedZoomStaysOnTheCenterWhenLocked() {
		locked = true;
		input.onScroll(-2, 100, 50);
		for (int i = 0; i < 5; i++) {
			now += 16 * MS;
			input.onFrame(100, 50);
			assertCameraAt(100, 200);
		}
		settleZoom(100, 50);
		assertEquals(4 / STEP / STEP, camera.pixelsPerChunk(), 1e-12);
		assertCameraAt(100, 200);
	}

	@Test
	void lockTurnedOnDuringTheZoomMovesThePivotToTheCenter() {
		input.onScroll(1, 100, 50);
		now += 16 * MS;
		input.onFrame(100, 50);
		assertTrue(camera.centerX() != 100, "prima del lucchetto lo zoom è sul cursore");
		double cx = camera.centerX();
		double cz = camera.centerZ();
		locked = true;
		for (int i = 0; i < 5; i++) {
			now += 16 * MS;
			input.onFrame(100, 50);
			assertCameraAt(cx, cz);
		}
		settleZoom(100, 50);
		assertEquals(4 * STEP, camera.pixelsPerChunk(), 0);
		assertCameraAt(cx, cz);
	}

	@Test
	void resetFinishesTheZoomOnThePreviousCamera() {
		Camera other = new Camera();
		other.setViewport(800, 600, 1);
		other.setPixelsPerChunk(2);
		Camera[] current = {camera};
		MapInputController in = new MapInputController(() -> current[0], () -> null, () -> false, () -> {
		}, () -> {
		}, () -> {
		}, () -> null, () -> now);
		double x = camera.screenToChunkX(100);
		in.onScroll(3, 100, 50);
		now += 16 * MS;
		in.onFrame(100, 50);
		current[0] = other; // MapController.setView cambia la vista prima di reset
		in.reset();
		assertEquals(4 * STEP * STEP * STEP, camera.pixelsPerChunk(), 1e-12);
		assertEquals(x, camera.screenToChunkX(100), 1e-9);
		assertEquals(2, other.pixelsPerChunk(), 0, "la camera della vista nuova non cambia");
		now += 1000 * MS;
		in.onFrame(100, 50);
		assertEquals(2, other.pixelsPerChunk(), 0);
	}

	@Test
	void resetFinishesTheZoomOnTheSameCamera() {
		input.onScroll(-1, 100, 50);
		input.reset();
		assertFalse(input.isZooming());
		assertEquals(4 / STEP, camera.pixelsPerChunk(), 1e-12);
	}

	@Test
	void zoomChangedFromOutsideCancelsTheAnimation() {
		input.onScroll(2, 100, 50);
		now += 16 * MS;
		input.onFrame(100, 50);
		camera.setPixelsPerChunk(camera.minPixelsPerChunk()); // come il bench di MapController
		settleZoom(100, 50);
		assertEquals(camera.minPixelsPerChunk(), camera.pixelsPerChunk(), 0);
	}

	@Test
	void selectionAnchorStaysStillDuringTheAnimatedZoom() {
		input.onMouseButton(LEFT, PRESS, SHIFT, 402, 302); // chunk (100.5, 200.5)
		input.onFrame(442, 342);
		input.onScroll(-3, 442, 342);
		double prev = camera.pixelsPerChunk();
		for (int i = 0; i < 10; i++) {
			now += 16 * MS;
			input.onFrame(442, 342);
			assertTrue(camera.pixelsPerChunk() < prev);
			prev = camera.pixelsPerChunk();
			ChunkRect sel = input.selectionChunkRect();
			assertNotNull(sel);
			assertEquals(100, sel.minX());
			assertEquals(200, sel.minZ());
			double[] r = input.selectionScreenRect();
			assertNotNull(r);
			assertEquals(camera.chunkToScreenX(100.5), r[0], EPS);
			assertEquals(camera.chunkToScreenZ(200.5), r[1], EPS);
			assertEquals(new ChunkRect(100, 200, 110, 210), sel, "il cursore è il punto fermo");
		}
		input.onMouseButton(LEFT, RELEASE, SHIFT, 442, 342);
		assertEquals(List.of(new ChunkRect(100, 200, 110, 210)), selections);
	}

	@Test
	void panContinuesDuringTheZoom() {
		input.onScroll(1, 400, 300); // sul centro: lo zoom non sposta il centro
		input.onMouseButton(LEFT, PRESS, 0, 400, 300);
		double x = 400;
		for (int i = 0; i < 4; i++) {
			now += 16 * MS;
			x -= 10;
			input.onFrame(x, 300);
		}
		input.onMouseButton(LEFT, RELEASE, 0, x, 300);
		assertTrue(input.isZooming());
		assertTrue(camera.centerX() > 100 + 40 / (4 * STEP));
		assertTrue(camera.centerX() < 100 + 40 / 4.0);
		assertEquals(200, camera.centerZ(), EPS);
		double cx = camera.centerX();
		input.onMouseButton(RIGHT, PRESS, 0, x, 300); // niente scivolata: solo lo zoom
		settleZoom(x, 300);
		assertEquals(4 * STEP, camera.pixelsPerChunk(), 0);
		assertEquals(cx, camera.centerX(), EPS);
	}
}
