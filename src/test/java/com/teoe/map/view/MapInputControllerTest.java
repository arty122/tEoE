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
 * {@link MapControlsLayout}.
 */
class MapInputControllerTest {
	private static final double EPS = 1e-9;
	private static final int LEFT = GLFW.GLFW_MOUSE_BUTTON_LEFT;
	private static final int RIGHT = GLFW.GLFW_MOUSE_BUTTON_RIGHT;
	private static final int PRESS = GLFW.GLFW_PRESS;
	private static final int RELEASE = GLFW.GLFW_RELEASE;
	private static final int SHIFT = GLFW.GLFW_MOD_SHIFT;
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
		}, () -> cycles++, () -> navToggles++, () -> controls);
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
}
