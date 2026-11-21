package com.teoe.map.pin;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.teoe.map.core.DimKey;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;
import com.teoe.map.view.ViewManager;

import net.minecraft.network.chat.Component;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * Il disegno dei pin (WP-79) senza Minecraft: tooltip con e senza coordinate nascoste, posizione nella vista e overlay
 * ×8, diradamento a {@link PinDrawPlan#MIN_SPACING} px (vince il più recente), cache dei livelli, hit-test sull'icona.
 */
class PinLayerTest {
	private static final MapView OVERWORLD = new MapView("ow", Component.literal("OW"), DimKey.OVERWORLD, List.of());
	private static final MapView NETHER = new MapView("nether", Component.literal("N"), DimKey.NETHER, List.of());
	private static final Set<DimKey> OVERLAY = Set.of(DimKey.OVERWORLD, DimKey.NETHER);

	private static Pin at(DimKey dim, int x, int z) {
		return Pin.ofPlayer(dim, x, z, 0);
	}

	/** 200 × 200 px, {@code ppc} px per chunk, centro in {@code (cx, cz)}: il chunk c sta in 100 + ppc · (c − cx). */
	private static Camera camera(double ppc, double cx, double cz) {
		Camera cam = new Camera();
		cam.setViewport(200, 200, 1);
		cam.setPixelsPerChunk(ppc);
		cam.centerOn(cx, cz);
		return cam;
	}

	private static List<Pin> pins(List<PinDrawPlan.Placed> placed) {
		return placed.stream().map(PinDrawPlan.Placed::pin).toList();
	}

	@Test
	void tooltipHasTitleOrLabelAndTheCoordinatesOfItsDimension() {
		Pin nether = at(DimKey.NETHER, 1200, -340);
		List<String> lines = PinLayer.tooltipLines(nether, false, id -> "mai");
		assertEquals(2, lines.size(), "i pin del giocatore non dicono di chi sono");
		assertEquals(Component.translatable("teoe_map.pin.title").getString(), lines.get(0));
		assertEquals(ViewManager.dimName(DimKey.NETHER).getString() + ": X 1200  Z -340", lines.get(1));
		Pin labelled = new Pin(UUID.randomUUID(), DimKey.OVERWORLD, 1, 2, 0, null, null, "Stash");
		assertEquals("Stash", PinLayer.tooltipLines(labelled, false, id -> "mai").get(0));
	}

	/** WP-80: un pin di una mod ha la terza riga "Pin di" e il nome della mod (il mod id se non è caricata). */
	@Test
	void tooltipOfAModPinSaysWhichModPutIt() {
		Pin byMod = new Pin(UUID.randomUUID(), DimKey.OVERWORLD, 1, 2, 0, "mymod", "mymod:textures/pin/portal.png",
				"Portale");
		List<String> lines = PinLayer.tooltipLines(byMod, true, id -> id.equals("mymod") ? "My Mod" : id);
		assertEquals(3, lines.size());
		assertEquals("Portale", lines.get(0));
		assertTrue(lines.get(1).endsWith("X ???  Z ???"), lines.get(1));
		assertEquals(Component.translatable("teoe_map.pin.by_mod", "My Mod").getString(), lines.get(2));
		Pin unlabelled = new Pin(UUID.randomUUID(), DimKey.NETHER, 1, 2, 0, "othermod", null, null);
		List<String> other = PinLayer.tooltipLines(unlabelled, false, id -> id);
		assertEquals(Component.translatable("teoe_map.pin.title").getString(), other.get(0));
		assertEquals(Component.translatable("teoe_map.pin.by_mod", "othermod").getString(), other.get(2));
		// Fuori dal gioco Fabric Loader non conosce la mod: resta il mod id.
		assertEquals("othermod", PinLayer.modName("othermod"));
	}

	/** WP-50: con <i>Nascondi coordinate</i> la riga delle coordinate ha {@code ???}; il titolo resta. */
	@Test
	void tooltipHidesCoordinatesWhenAsked() {
		List<String> lines = PinLayer.tooltipLines(at(DimKey.NETHER, 1200, -340), true, id -> id);
		assertEquals(2, lines.size());
		assertTrue(lines.get(1).endsWith("X ???  Z ???"), lines.get(1));
		assertFalse(lines.get(1).matches(".*\\d.*"), lines.get(1));
	}

	@Test
	void keysAreTranslatedInBothLanguages() throws Exception {
		for (String lang : List.of("it_it", "en_us")) {
			String path = "/assets/teoe_map/lang/" + lang + ".json";
			JsonObject json;
			try (InputStream in = PinLayerTest.class.getResourceAsStream(path)) {
				assertNotNull(in, path);
				json = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
			}
			for (String key : List.of("teoe_map.pin.title", "teoe_map.pin.added", "teoe_map.pin.removed",
					"teoe_map.pin.no_dimension", "teoe_map.pin.no_session", "teoe_map.pin.not_loaded",
					"teoe_map.action.pin_add", "teoe_map.action.pin_remove")) {
				assertTrue(json.has(key), lang + ": " + key);
				assertFalse(json.get(key).getAsString().isBlank(), lang + ": " + key);
			}
		}
	}

	@Test
	void levelIsTheFloorOfLog2() {
		assertEquals(2, PinDrawPlan.levelFor(4));
		assertEquals(2, PinDrawPlan.levelFor(7.99));
		assertEquals(5, PinDrawPlan.levelFor(32));
		assertEquals(0, PinDrawPlan.levelFor(1));
		assertEquals(-2, PinDrawPlan.levelFor(0.3));
		assertEquals(-9, PinDrawPlan.levelFor(1 / 512.0));
		assertEquals(PinDrawPlan.MIN_LEVEL, PinDrawPlan.levelFor(0));
		assertEquals(PinDrawPlan.MIN_LEVEL, PinDrawPlan.levelFor(1e-30));
	}

	@Test
	void theTipOfThePoleIsOnTheBlockAndTheNetherIsTimesEightInTheOverlay() {
		Pin nether = at(DimKey.NETHER, 168, -40);
		assertArrayEquals(new double[] {168.5 / 2, -39.5 / 2}, PinDrawPlan.viewPos(OVERWORLD, nether));
		assertArrayEquals(new double[] {168.5 / 16, -39.5 / 16}, PinDrawPlan.viewPos(NETHER, nether));
		assertArrayEquals(new double[] {168.5 / 16, -39.5 / 16},
				PinDrawPlan.viewPos(OVERWORLD, at(DimKey.OVERWORLD, 168, -40)));
		assertNull(PinDrawPlan.viewPos(OVERWORLD, at(DimKey.END, 0, 0)));

		// Overlay: Nether ×8 con il puntino viola, Overworld normale, End assente; ordine della lista.
		PinDrawPlan plan = new PinDrawPlan(OVERLAY);
		Pin n = at(DimKey.NETHER, 8, 8); // vista (4.25, 4.25) → schermo (117, 117)
		Pin ow = at(DimKey.OVERWORLD, 160, 160); // vista (10.03, 10.03) → schermo (140.1, 140.1)
		Pin end = at(DimKey.END, 8, 8);
		List<PinDrawPlan.Placed> placed = plan.visible(PinIndex.of(List.of(ow, end, n)), OVERWORLD,
				camera(4, 0, 0));
		assertEquals(List.of(ow, n), pins(placed));
		assertFalse(placed.get(0).otherDim());
		assertTrue(placed.get(1).otherDim());
		assertEquals(117, placed.get(1).x(), 1e-9);
		assertEquals(117, placed.get(1).y(), 1e-9);
		assertEquals(100 + 4 * 160.5 / 16, placed.get(0).x(), 1e-9);
	}

	@Test
	void pinsCloserThanSixPixelsAreThinnedAndTheMostRecentWins() {
		Pin a = at(DimKey.OVERWORLD, 0, 0);
		Pin b = at(DimKey.OVERWORLD, 16, 0); // un chunk dopo: 4 px a 4 px per chunk
		Pin c = at(DimKey.OVERWORLD, 64, 0); // 16 px da b
		Pin same = at(DimKey.OVERWORLD, 64, 0); // stesso blocco di c, più recente
		PinIndex index = PinIndex.of(List.of(a, b, c, same));
		PinDrawPlan plan = new PinDrawPlan(Set.of(DimKey.OVERWORLD));
		assertEquals(List.of(b, same), pins(plan.visible(index, OVERWORLD, camera(4, 0, 0))));
		// A 5 px per chunk (stesso livello: 4) la scelta non cambia, anche se a e b distano 5 px.
		assertEquals(List.of(b, same), pins(plan.visible(index, OVERWORLD, camera(5, 0, 0))));
		// Più vicino: a e b distano 8 px e si vedono entrambi; c e same restano uno.
		assertEquals(List.of(a, b, same), pins(plan.visible(index, OVERWORLD, camera(8, 0, 0))));
		// Molto lontano si diradano ma non spariscono: resta il più recente.
		assertEquals(List.of(same), pins(plan.visible(index, OVERWORLD, camera(1 / 64.0, 0, 0))));
	}

	@Test
	void keptPinsAreAlwaysAtLeastSixPixelsApart() {
		Random rnd = new Random(7);
		List<Pin> all = new ArrayList<>();
		for (int i = 0; i < 4000; i++) {
			all.add(at(i % 3 == 0 ? DimKey.NETHER : DimKey.OVERWORLD, rnd.nextInt(8001) - 4000,
					rnd.nextInt(8001) - 4000));
		}
		PinIndex index = PinIndex.of(all);
		double min2 = PinDrawPlan.MIN_SPACING * PinDrawPlan.MIN_SPACING;
		for (double ppc : new double[] {32, 6, 1, 0.37, 1 / 16.0}) {
			PinDrawPlan plan = new PinDrawPlan(OVERLAY);
			Camera cam = camera(ppc, 0, 0);
			cam.setViewport(2000, 2000, 1);
			cam.centerOn(0, 0);
			// Sullo schermo, allo zoom vero: almeno 6 px tra due pin disegnati.
			List<PinDrawPlan.Placed> placed = plan.visible(index, OVERWORLD, cam);
			assertFalse(placed.isEmpty());
			for (int i = 0; i < placed.size(); i++) {
				for (int j = i + 1; j < placed.size(); j++) {
					double dx = placed.get(i).x() - placed.get(j).x();
					double dy = placed.get(i).y() - placed.get(j).y();
					assertTrue(dx * dx + dy * dy >= min2 - 1e-6, "a " + ppc + " px per chunk");
				}
			}
			// Su tutta la vista, alla scala del livello: i tenuti distano almeno 6 px, e ogni pin tolto ha un pin
			// tenuto più recente a meno di 6 px.
			double levelPpc = Math.scalb(1.0, PinDrawPlan.levelFor(ppc));
			List<Pin> keptList = plan.level(index, OVERWORLD, PinDrawPlan.levelFor(ppc)).kept().all();
			Set<Pin> kept = new HashSet<>(keptList);
			for (int i = 0; i < keptList.size(); i++) {
				double[] v = PinDrawPlan.viewPos(OVERWORLD, keptList.get(i));
				for (int j = i + 1; j < keptList.size(); j++) {
					double[] w = PinDrawPlan.viewPos(OVERWORLD, keptList.get(j));
					double dx = (v[0] - w[0]) * levelPpc;
					double dz = (v[1] - w[1]) * levelPpc;
					assertTrue(dx * dx + dz * dz >= min2 - 1e-6, "livello di " + ppc + " px per chunk");
				}
			}
			for (int i = 0; i < all.size(); i++) {
				Pin p = all.get(i);
				if (kept.contains(p)) {
					continue;
				}
				double[] v = PinDrawPlan.viewPos(OVERWORLD, p);
				boolean covered = false;
				for (int j = i + 1; j < all.size() && !covered; j++) {
					if (kept.contains(all.get(j))) {
						double[] w = PinDrawPlan.viewPos(OVERWORLD, all.get(j));
						double dx = (v[0] - w[0]) * levelPpc;
						double dz = (v[1] - w[1]) * levelPpc;
						covered = dx * dx + dz * dz < min2;
					}
				}
				assertTrue(covered, "pin " + i + " tolto senza motivo a " + ppc + " px per chunk");
			}
		}
	}

	@Test
	void panningKeepsTheLevelAndANewIndexRebuildsIt() {
		Pin a = at(DimKey.OVERWORLD, 0, 0);
		PinIndex index = PinIndex.of(List.of(a, at(DimKey.OVERWORLD, 40, 0)));
		PinDrawPlan plan = new PinDrawPlan(Set.of(DimKey.OVERWORLD));
		for (int i = 0; i < 20; i++) {
			plan.visible(index, OVERWORLD, camera(4, i * 0.7, -i * 0.3));
			plan.hitTest(index, OVERWORLD, camera(4, i * 0.7, -i * 0.3), 100, 100);
		}
		assertEquals(1, plan.levelsBuilt(), "il pan non ricalcola");
		plan.visible(index, OVERWORLD, camera(16, 0, 0));
		plan.visible(index, OVERWORLD, camera(4, 0, 0));
		assertEquals(2, plan.levelsBuilt(), "il livello di prima è ancora in cache");
		plan.visible(PinIndex.of(List.of(a)), OVERWORLD, camera(4, 0, 0));
		assertEquals(3, plan.levelsBuilt(), "un indice nuovo (lo store è cambiato) ricalcola");
	}

	@Test
	void hitTestUsesTheIconAndTheMostRecentWins() {
		// A 32 px per chunk (2 px per blocco), centro (0, 0): il blocco (0, 0) ha la punta in (101, 101).
		Pin a = at(DimKey.OVERWORLD, 0, 0);
		Pin b = at(DimKey.OVERWORLD, 3, 0); // punta in (107, 101): icona sovrapposta a quella di a
		Pin far = at(DimKey.OVERWORLD, 0, 32); // punta in (101, 165)
		PinIndex index = PinIndex.of(List.of(a, b, far));
		PinDrawPlan plan = new PinDrawPlan(Set.of(DimKey.OVERWORLD));
		Camera cam = camera(32, 0, 0);
		assertEquals(List.of(a, b, far), pins(plan.visible(index, OVERWORLD, cam)));
		// L'icona va da x − 1 a x + 11 e da y − 12 a y, con 1 px di tolleranza.
		assertSame(a, plan.hitTest(index, OVERWORLD, cam, 101, 95));
		assertSame(b, plan.hitTest(index, OVERWORLD, cam, 107, 95), "sovrapposti: il più recente, disegnato sopra");
		assertSame(b, plan.hitTest(index, OVERWORLD, cam, 116, 90));
		assertSame(far, plan.hitTest(index, OVERWORLD, cam, 101, 165));
		assertNull(plan.hitTest(index, OVERWORLD, cam, 101, 104), "sotto la punta");
		assertNull(plan.hitTest(index, OVERWORLD, cam, 97, 95), "a sinistra dell'asta");
		assertNull(plan.hitTest(index, OVERWORLD, cam, 101, 120));
		assertNull(plan.hitTest(PinIndex.EMPTY, OVERWORLD, cam, 101, 95));
		// Il pin tolto dal diradamento non si colpisce: a 4 px per chunk a e b sono nello stesso punto.
		Camera farCam = camera(4, 0, 0);
		assertEquals(List.of(b, far), pins(plan.visible(index, OVERWORLD, farCam)));
	}

	/** WP-80: l'icona di una mod sta centrata sul blocco (da x − 6 a x + 6), anche quando la texture manca. */
	@Test
	void modIconsAreCenteredOnTheBlock() {
		Pin icon = new Pin(UUID.randomUUID(), DimKey.OVERWORLD, 0, 0, 0, "mymod", "mymod:textures/pin/portal.png",
				null);
		PinIndex index = PinIndex.of(List.of(icon));
		PinDrawPlan plan = new PinDrawPlan(Set.of(DimKey.OVERWORLD));
		Camera cam = camera(32, 0, 0); // punta in (101, 101)
		assertEquals(95, PinDrawPlan.iconLeft(icon, 101, 12));
		assertEquals(95, PinDrawPlan.iconTop(icon, 101, 12));
		assertEquals(100, PinDrawPlan.iconLeft(at(DimKey.OVERWORLD, 0, 0), 101, 12), "la bandierina no");
		assertEquals(89, PinDrawPlan.iconTop(at(DimKey.OVERWORLD, 0, 0), 101, 12));
		assertSame(icon, plan.hitTest(index, OVERWORLD, cam, 101, 101), "il blocco sta al centro dell'icona");
		assertSame(icon, plan.hitTest(index, OVERWORLD, cam, 94, 106));
		assertSame(icon, plan.hitTest(index, OVERWORLD, cam, 107.5, 94));
		assertNull(plan.hitTest(index, OVERWORLD, cam, 101, 90), "sopra l'icona, dove sarebbe la bandierina");
		assertNull(plan.hitTest(index, OVERWORLD, cam, 93, 101));
		assertNull(plan.hitTest(index, OVERWORLD, cam, 101, 108));
	}

	/** WP-85: 12 px dallo zoom di default in su, 1 px in meno per dimezzamento, mai sotto i 4 px. */
	@Test
	void iconsShrinkWhenZoomingOutDownToTheMinimum() {
		assertEquals(12, PinDrawPlan.iconSize(32));
		assertEquals(12, PinDrawPlan.iconSize(PinDrawPlan.FULL_SIZE_PPC));
		assertEquals(11, PinDrawPlan.iconSize(2));
		assertEquals(10, PinDrawPlan.iconSize(1));
		assertEquals(8, PinDrawPlan.iconSize(0.25));
		assertEquals(4, PinDrawPlan.iconSize(1 / 64.0));
		assertEquals(4, PinDrawPlan.iconSize(1 / 4096.0));
		assertEquals(4, PinDrawPlan.iconSize(0));
		int previous = Integer.MAX_VALUE;
		for (double ppc = 32; ppc > 1e-4; ppc *= 0.9) {
			int size = PinDrawPlan.iconSize(ppc);
			assertTrue(size <= previous && size >= PinDrawPlan.MIN_ICON_SIZE && size <= PinDrawPlan.ICON_SIZE, ppc + "");
			previous = size;
		}
		// Bandierina di 4 px: la punta dell'asta sul bordo sinistro; icona della mod centrata.
		Pin flag = at(DimKey.OVERWORLD, 0, 0);
		Pin icon = new Pin(UUID.randomUUID(), DimKey.OVERWORLD, 0, 0, 0, "mymod", "mymod:x.png", null);
		assertEquals(101, PinDrawPlan.iconLeft(flag, 101, 4));
		assertEquals(97, PinDrawPlan.iconTop(flag, 101, 4));
		assertEquals(99, PinDrawPlan.iconLeft(icon, 101, 4));
		assertEquals(99, PinDrawPlan.iconTop(icon, 101, 4));
	}

	/** WP-85: lontano disegno e hit-test usano l'icona piccola. */
	@Test
	void farAwayTheHitAreaIsTheSmallIcon() {
		Pin a = at(DimKey.OVERWORLD, 0, 0);
		PinIndex index = PinIndex.of(List.of(a));
		PinDrawPlan plan = new PinDrawPlan(Set.of(DimKey.OVERWORLD));
		Camera cam = camera(1 / 64.0, 0, 0); // icona di 4 px, punta in (100, 100) circa
		PinDrawPlan.Placed p = plan.visible(index, OVERWORLD, cam).getFirst();
		assertEquals(4, p.size());
		int left = PinDrawPlan.iconLeft(a, p.x(), 4);
		int top = PinDrawPlan.iconTop(a, p.y(), 4);
		assertSame(a, plan.hitTest(index, OVERWORLD, cam, left + 2, top + 2));
		assertNull(plan.hitTest(index, OVERWORLD, cam, left + 2, top - 3), "dove la bandierina grande arriverebbe");
		assertNull(plan.hitTest(index, OVERWORLD, cam, left + 7, top + 2));
	}
}
