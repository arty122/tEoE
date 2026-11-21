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

	/**
	 * Una grandezza nel mondo (WP-86) con cui il pin è grande {@link PinDrawPlan#ICON_SIZE} fino a 4 px per chunk, lo
	 * zoom di default (la regola unica del WP-85).
	 */
	private static final int LOCAL = PinDrawPlan.ICON_SIZE * 4;
	/** Pixel per chunk da cui un pin di {@link #LOCAL} blocchi è grande {@link PinDrawPlan#ICON_SIZE}. */
	private static final double FULL_PPC = 16.0 * PinDrawPlan.ICON_SIZE / LOCAL;

	/** Un pin del giocatore: grandezza senza limite. */
	private static Pin at(DimKey dim, int x, int z) {
		return Pin.ofPlayer(dim, x, z, 0);
	}

	/** Un pin grande al più {@code worldSize} blocchi nel mondo (WP-86). */
	private static Pin sized(DimKey dim, int x, int z, int worldSize) {
		return new Pin(UUID.randomUUID(), dim, x, z, 0, null, null, null, worldSize);
	}

	/** 200 × 200 px, {@code ppc} px per chunk, centro in {@code (cx, cz)}: il chunk c sta in 100 + ppc · (c − cx). */
	private static Camera camera(double ppc, double cx, double cz) {
		Camera cam = new Camera();
		cam.setViewport(200, 200, 1);
		cam.setPixelsPerChunk(ppc);
		cam.centerOn(cx, cz);
		return cam;
	}

	/** 200 × 20000 px, {@code ppc} px per chunk, centro nel chunk (0, 100). */
	private static Camera tall(double ppc) {
		Camera cam = camera(ppc, 0, 0);
		cam.setViewport(200, 20000, 1);
		cam.centerOn(0, 100);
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
		// Più lontano si diradano: resta il più recente, anche molto lontano (grandezza senza limite, WP-86).
		assertEquals(List.of(same), pins(plan.visible(index, OVERWORLD, camera(FULL_PPC / PinDrawPlan.ICON_SIZE, 0, 0))));
		assertEquals(List.of(same), pins(plan.visible(index, OVERWORLD, camera(1 / 4096.0, 0, 0))));
		// Con una grandezza nel mondo (WP-85) da molto lontano l'icona sarebbe sotto mezzo pixel: spariscono.
		PinIndex local = PinIndex.of(List.of(sized(DimKey.OVERWORLD, 0, 0, LOCAL), sized(DimKey.OVERWORLD, 64, 0, LOCAL)));
		double far = FULL_PPC / PinDrawPlan.ICON_SIZE;
		assertEquals(1, PinDrawPlan.iconSize(far, LOCAL));
		assertEquals(1, plan.visible(local, OVERWORLD, camera(far, 0, 0)).size());
		assertEquals(List.of(), plan.visible(local, OVERWORLD, camera(1 / 64.0, 0, 0)));
	}

	@Test
	void keptPinsAreAlwaysAtLeastSixPixelsApart() {
		Random rnd = new Random(7);
		List<Pin> all = new ArrayList<>();
		int[] sizes = {Pin.UNLIMITED_SIZE, LOCAL, 16, 1000};
		for (int i = 0; i < 4000; i++) {
			all.add(sized(i % 3 == 0 ? DimKey.NETHER : DimKey.OVERWORLD, rnd.nextInt(8001) - 4000,
					rnd.nextInt(8001) - 4000, sizes[rnd.nextInt(sizes.length)]));
		}
		PinIndex index = PinIndex.of(all);
		double min2 = PinDrawPlan.MIN_SPACING * PinDrawPlan.MIN_SPACING;
		for (double ppc : new double[] {32, 6, 1, 0.37, 1 / 16.0}) {
			PinDrawPlan plan = new PinDrawPlan(OVERLAY);
			Camera cam = camera(ppc, 0, 0);
			cam.setViewport(2000, 2000, 1);
			cam.centerOn(0, 0);
			// Sullo schermo, allo zoom vero: almeno 6 px tra due pin disegnati, nessuno sotto mezzo pixel (WP-86).
			List<PinDrawPlan.Placed> placed = plan.visible(index, OVERWORLD, cam);
			assertFalse(placed.isEmpty(), "a " + ppc + " px per chunk");
			for (PinDrawPlan.Placed p : placed) {
				assertTrue(p.size() > 0, "a " + ppc + " px per chunk");
			}
			for (int i = 0; i < placed.size(); i++) {
				for (int j = i + 1; j < placed.size(); j++) {
					double dx = placed.get(i).x() - placed.get(j).x();
					double dy = placed.get(i).y() - placed.get(j).y();
					assertTrue(dx * dx + dy * dy >= min2 - 1e-6, "a " + ppc + " px per chunk");
				}
			}
			// Su tutta la vista, alla scala del livello: i tenuti distano almeno 6 px, e ogni pin tolto è sotto mezzo
			// pixel alla scala del livello (WP-86) o ha un pin tenuto più recente a meno di 6 px.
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
				double scale = PinDrawPlan.scaleFor(DimKey.OVERWORLD, p.dim());
				if (kept.contains(p) || PinDrawPlan.iconSize(levelPpc * scale, p.worldSize()) == 0) {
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
		// Icone grandi ICON_SIZE (zoom vicino), sopra la punta, con 1 px di tolleranza.
		int s = PinDrawPlan.ICON_SIZE;
		int aLeft = PinDrawPlan.iconLeft(a, 101, s);
		int bLeft = PinDrawPlan.iconLeft(b, 107, s);
		int top = PinDrawPlan.iconTop(a, 101, s);
		assertSame(a, plan.hitTest(index, OVERWORLD, cam, aLeft, top + 1));
		assertSame(b, plan.hitTest(index, OVERWORLD, cam, bLeft, top + 1), "anche dove si sovrappongono: il più recente");
		assertSame(b, plan.hitTest(index, OVERWORLD, cam, bLeft + s - 1, top));
		assertSame(far, plan.hitTest(index, OVERWORLD, cam, aLeft, PinDrawPlan.iconTop(far, 165, s) + 1));
		assertNull(plan.hitTest(index, OVERWORLD, cam, 101, 104), "sotto la punta");
		assertNull(plan.hitTest(index, OVERWORLD, cam, aLeft - 2, top + 1), "a sinistra dell'asta");
		assertNull(plan.hitTest(index, OVERWORLD, cam, 101, 120));
		assertNull(plan.hitTest(PinIndex.EMPTY, OVERWORLD, cam, 101, 95));
		// Il pin tolto dal diradamento non si colpisce: a 4 px per chunk a e b sono nello stesso punto.
		Camera farCam = camera(4, 0, 0);
		assertEquals(List.of(b, far), pins(plan.visible(index, OVERWORLD, farCam)));
	}

	/** WP-80: l'icona di una mod sta centrata sul blocco, anche quando la texture manca. */
	@Test
	void modIconsAreCenteredOnTheBlock() {
		Pin icon = new Pin(UUID.randomUUID(), DimKey.OVERWORLD, 0, 0, 0, "mymod", "mymod:textures/pin/portal.png",
				null);
		PinIndex index = PinIndex.of(List.of(icon));
		PinDrawPlan plan = new PinDrawPlan(Set.of(DimKey.OVERWORLD));
		Camera cam = camera(32, 0, 0); // punta in (101, 101), icona grande ICON_SIZE
		// Geometria a una grandezza data (12 px): icona da x − 6 a x + 6, bandierina con l'asta a 1 px dal bordo.
		assertEquals(95, PinDrawPlan.iconLeft(icon, 101, 12));
		assertEquals(95, PinDrawPlan.iconTop(icon, 101, 12));
		assertEquals(100, PinDrawPlan.iconLeft(at(DimKey.OVERWORLD, 0, 0), 101, 12), "la bandierina no");
		assertEquals(89, PinDrawPlan.iconTop(at(DimKey.OVERWORLD, 0, 0), 101, 12));
		int s = PinDrawPlan.ICON_SIZE;
		int left = PinDrawPlan.iconLeft(icon, 101, s);
		int top = PinDrawPlan.iconTop(icon, 101, s);
		assertEquals(101 - s / 2, left);
		assertSame(icon, plan.hitTest(index, OVERWORLD, cam, 101, 101), "il blocco sta al centro dell'icona");
		assertSame(icon, plan.hitTest(index, OVERWORLD, cam, left - 1, top + s - 1));
		assertSame(icon, plan.hitTest(index, OVERWORLD, cam, left + s + 0.5, top - 1));
		assertNull(plan.hitTest(index, OVERWORLD, cam, 101, top - 2), "sopra l'icona, dove sarebbe la bandierina");
		assertNull(plan.hitTest(index, OVERWORLD, cam, left - 2, 101));
		assertNull(plan.hitTest(index, OVERWORLD, cam, 101, top + s + 1));
	}

	/**
	 * WP-85 e WP-86: ICON_SIZE finché la grandezza nel mondo la riempie, sotto in proporzione allo zoom (fissa nel
	 * mondo), poi 0; senza limite sempre ICON_SIZE.
	 */
	@Test
	void iconsShrinkWithTheMapAndVanishBelowHalfAPixel() {
		int max = PinDrawPlan.ICON_SIZE;
		double full = FULL_PPC;
		assertEquals(max, PinDrawPlan.iconSize(32, LOCAL));
		assertEquals(max, PinDrawPlan.iconSize(full, LOCAL));
		assertEquals(Math.round(max / 2.0), PinDrawPlan.iconSize(full / 2, LOCAL));
		assertEquals(Math.round(max / 4.0), PinDrawPlan.iconSize(full / 4, LOCAL));
		assertEquals(1, PinDrawPlan.iconSize(full / max, LOCAL));
		assertEquals(0, PinDrawPlan.iconSize(full / max / 2.5, LOCAL), "sotto mezzo pixel");
		assertEquals(0, PinDrawPlan.iconSize(1 / 4096.0, LOCAL));
		assertEquals(0, PinDrawPlan.iconSize(0, LOCAL));
		int previous = Integer.MAX_VALUE;
		for (double ppc = 32; ppc > 1e-4; ppc *= 0.9) {
			int size = PinDrawPlan.iconSize(ppc, LOCAL);
			assertTrue(size <= previous && size >= 0 && size <= max, ppc + "");
			// Fissa nel mondo: al più mezzo pixel dalla grandezza proporzionale.
			assertTrue(Math.abs(size - Math.min(max, max * ppc / full)) <= 0.5, ppc + "");
			previous = size;
			assertEquals(max, PinDrawPlan.iconSize(ppc, Pin.UNLIMITED_SIZE), "senza limite: " + ppc);
		}
		// Il lato è worldSize blocchi sullo schermo: 1 blocco a 32 px per chunk = 2 px; 1000 blocchi pieni a lungo.
		assertEquals(2, PinDrawPlan.iconSize(32, 1));
		assertEquals(max, PinDrawPlan.iconSize(16.0 * max / 1000, 1000));
		assertEquals(Math.round(max / 2.0), PinDrawPlan.iconSize(8.0 * max / 1000, 1000));
		assertEquals(max, PinDrawPlan.iconSize(1e-9, Pin.UNLIMITED_SIZE));
		assertEquals(max, PinDrawPlan.iconSize(0, Pin.UNLIMITED_SIZE));
		// Bandierina di 4 px: la punta dell'asta sul bordo sinistro; icona della mod centrata.
		Pin flag = at(DimKey.OVERWORLD, 0, 0);
		Pin icon = new Pin(UUID.randomUUID(), DimKey.OVERWORLD, 0, 0, 0, "mymod", "mymod:x.png", null);
		assertEquals(101, PinDrawPlan.iconLeft(flag, 101, 4));
		assertEquals(97, PinDrawPlan.iconTop(flag, 101, 4));
		assertEquals(99, PinDrawPlan.iconLeft(icon, 101, 4));
		assertEquals(99, PinDrawPlan.iconTop(icon, 101, 4));
	}

	/** WP-85: a metà zoom disegno e hit-test usano l'icona piccola; da molto lontano niente pin né hit-test. */
	@Test
	void farAwayTheIconIsSmallerAndThenGone() {
		Pin a = sized(DimKey.OVERWORLD, 0, 0, LOCAL);
		PinIndex index = PinIndex.of(List.of(a));
		PinDrawPlan plan = new PinDrawPlan(Set.of(DimKey.OVERWORLD));
		double half = FULL_PPC / 2;
		Camera cam = camera(half, 0, 0);
		int small = PinDrawPlan.iconSize(half, LOCAL);
		assertTrue(small > 0 && small < PinDrawPlan.ICON_SIZE);
		PinDrawPlan.Placed p = plan.visible(index, OVERWORLD, cam).getFirst();
		assertEquals(small, p.size());
		int left = PinDrawPlan.iconLeft(a, p.x(), small);
		int top = PinDrawPlan.iconTop(a, p.y(), small);
		assertSame(a, plan.hitTest(index, OVERWORLD, cam, left + small / 2, top + small / 2));
		assertNull(plan.hitTest(index, OVERWORLD, cam, left + small / 2, top - 3), "sopra l'icona piccola");
		assertNull(plan.hitTest(index, OVERWORLD, cam, left + small + 3, top + small / 2));

		Camera far = camera(1 / 64.0, 0, 0);
		assertEquals(List.of(), plan.visible(index, OVERWORLD, far));
		PinDrawPlan.Placed center = new PinDrawPlan(Set.of(DimKey.OVERWORLD)).visible(index, OVERWORLD, cam).getFirst();
		assertNull(plan.hitTest(index, OVERWORLD, far, center.x(), center.y()), "sparito: la rotellina non lo vede");
	}

	/** WP-86: ogni pin ha la sua grandezza; senza limite resta grande da lontano, gli altri spariscono prima. */
	@Test
	void eachPinHasItsOwnWorldSize() {
		Pin always = at(DimKey.OVERWORLD, 0, 0);
		Pin local = sized(DimKey.OVERWORLD, 0, 1600, LOCAL); // 100 chunk più in basso
		Pin tiny = sized(DimKey.OVERWORLD, 0, 3200, 4);
		PinIndex index = PinIndex.of(List.of(always, local, tiny));
		PinDrawPlan plan = new PinDrawPlan(Set.of(DimKey.OVERWORLD));
		List<PinDrawPlan.Placed> placed = plan.visible(index, OVERWORLD, tall(32));
		assertEquals(List.of(always, local, tiny), pins(placed));
		assertEquals(List.of(PinDrawPlan.ICON_SIZE, PinDrawPlan.ICON_SIZE, 8),
				placed.stream().map(PinDrawPlan.Placed::size).toList(), "4 blocchi a 2 px per blocco");
		placed = plan.visible(index, OVERWORLD, tall(1));
		assertEquals(List.of(always, local), pins(placed), "il pin di 4 blocchi è già sparito");
		assertEquals(List.of(PinDrawPlan.ICON_SIZE, PinDrawPlan.iconSize(1, LOCAL)),
				placed.stream().map(PinDrawPlan.Placed::size).toList());
		assertTrue(placed.get(1).size() < PinDrawPlan.ICON_SIZE);
		Camera far = tall(1 / 1024.0);
		assertEquals(List.of(always), pins(plan.visible(index, OVERWORLD, far)));
		PinDrawPlan.Placed p = plan.visible(index, OVERWORLD, far).getFirst();
		assertSame(always, plan.hitTest(index, OVERWORLD, far, p.x(), p.y() - 2));
	}

	/** WP-86: un pin che da lontano è sotto mezzo pixel non toglie col diradamento un pin più grande lì vicino. */
	@Test
	void aVanishedPinDoesNotThinOutABiggerOne() {
		Pin big = at(DimKey.OVERWORLD, 0, 0);
		Pin small = sized(DimKey.OVERWORLD, 16, 0, 4); // più recente, a un chunk
		PinIndex index = PinIndex.of(List.of(big, small));
		PinDrawPlan plan = new PinDrawPlan(Set.of(DimKey.OVERWORLD));
		assertEquals(List.of(small), pins(plan.visible(index, OVERWORLD, camera(4, 0, 0))), "vicino vince il recente");
		assertEquals(List.of(big), pins(plan.visible(index, OVERWORLD, camera(1 / 16.0, 0, 0))));
		assertSame(big, plan.hitTest(index, OVERWORLD, camera(1 / 16.0, 0, 0), 100, 98));
	}

	/** WP-86: la grandezza è in blocchi della dimensione del pin: nell'overlay un pin del Nether copre 8 volte tanto. */
	@Test
	void theWorldSizeIsInBlocksOfThePinsDimension() {
		Pin nether = sized(DimKey.NETHER, 0, 0, LOCAL);
		Pin ow = sized(DimKey.OVERWORLD, 0, 0, LOCAL);
		PinDrawPlan plan = new PinDrawPlan(OVERLAY);
		double ppc = FULL_PPC / 8;
		List<PinDrawPlan.Placed> placed = plan.visible(PinIndex.of(List.of(nether)), OVERWORLD, camera(ppc, 0, 0));
		assertEquals(PinDrawPlan.ICON_SIZE, placed.getFirst().size());
		placed = plan.visible(PinIndex.of(List.of(ow)), OVERWORLD, camera(ppc, 0, 0));
		assertEquals(PinDrawPlan.iconSize(ppc, LOCAL), placed.getFirst().size());
		assertTrue(placed.getFirst().size() < PinDrawPlan.ICON_SIZE);
	}
}
