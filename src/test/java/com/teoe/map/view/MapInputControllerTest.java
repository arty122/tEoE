package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.ChunkRect;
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
 * bordo, rettangolo al rilascio, soglia, lucchetto.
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
		input.setAreaSelectionHandler(selections::add);
		input.setConfigButtonHandler(() -> configOpens++);
	}

	private void drag(int modifiers, double fromX, double fromY, double toX, double toY) {
		input.onMouseButton(LEFT, PRESS, modifiers, fromX, fromY);
		input.onFrame(toX, toY);
		input.onMouseButton(LEFT, RELEASE, modifiers, toX, toY);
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
		assertEquals(4 * MapInputController.ZOOM_STEP, camera.pixelsPerChunk(), EPS);
		assertEquals(x, camera.screenToChunkX(100), EPS);
		assertEquals(z, camera.screenToChunkZ(50), EPS);
	}

	@Test
	void scrollKeepsTheCenterWhenLocked() {
		locked = true;
		input.onScroll(1, 100, 50);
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
	void gapBetweenTheButtonsIsMap() {
		double between = LAYOUT.lock().right() + MapControlsLayout.BUTTON_GAP / 2.0;
		drag(0, between, ON_VIEW_Y, between + 40, ON_VIEW_Y);
		assertEquals(0, cycles);
		assertEquals(0, toggles);
		assertCameraAt(90, 200);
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
	void gapBetweenViewAndNavButtonsIsMap() {
		double between = LAYOUT.viewBtn().right() + MapControlsLayout.BUTTON_GAP / 2.0;
		drag(0, between, ON_NAV_Y, between + 40, ON_NAV_Y);
		assertEquals(0, navToggles);
		assertEquals(0, cycles);
		assertCameraAt(90, 200);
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
	void gapBetweenNavAndConfigButtonsIsMap() {
		double between = LAYOUT.navBtn().right() + MapControlsLayout.BUTTON_GAP / 2.0;
		drag(0, between, ON_CONFIG_Y, between + 40, ON_CONFIG_Y);
		assertEquals(0, configOpens);
		assertEquals(0, navToggles);
		assertCameraAt(90, 200);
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
		assertEquals(before, camera.centerX(), EPS);
	}
}
