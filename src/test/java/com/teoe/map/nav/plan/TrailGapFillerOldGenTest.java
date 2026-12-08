package com.teoe.map.nav.plan;

import com.teoe.map.nav.plan.TrailGapFiller.Cells;
import com.teoe.map.nav.plan.TrailGapFiller.Mode;
import com.teoe.map.nav.plan.TrailGapFiller.Result;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Le OLD presunte pre-1.12 (WP-104): le sorgenti {@link TrailGapFiller#OLD_GEN} contano come OLD per angolo, distanza e
 * ponte (OLD e NEW presunte uguali a prima, in entrambe le modalità) e danno l'etichetta pre-1.12 alle OLD presunte di
 * cui sono la cella nota più vicina (riferimento: il confronto con tutte le celle note).
 */
class TrailGapFillerOldGenTest {
	private static final int H = 100;

	@Test
	void cellsKeepTheOldGenClass() {
		Cells cells = new Cells(4, 3);
		cells.set(1, 2, TrailGapFiller.OLD_GEN);
		assertEquals(TrailGapFiller.OLD_GEN, cells.get(1, 2));
		cells.set(1, 2, TrailGapFiller.OLD);
		assertEquals(TrailGapFiller.OLD, cells.get(1, 2), "una OLD scritta sopra toglie il pre-1.12");
		cells.set(1, 2, TrailGapFiller.OLD_GEN);
		cells.set(1, 2, TrailGapFiller.EMPTY);
		assertEquals(TrailGapFiller.EMPTY, cells.get(1, 2));
		assertThrows(IllegalArgumentException.class, () -> cells.set(0, 0, (byte) 4));
	}

	/** OLD e NEW presunte, angolo e ponte uguali a quelli di prima, quando OLD_GEN entrava come OLD. */
	@Test
	void theOldNewSplitIsTheSameAsWithOldGenAsOld() {
		Random rnd = new Random(104);
		for (int round = 0; round < 16; round++) {
			int w = 20 + rnd.nextInt(70);
			int h = 20 + rnd.nextInt(70);
			Cells asOld = TrailGapFillerTest.randomBlobs(rnd, w, h);
			Cells withGen = withOldGen(asOld);
			int radius = 1 + rnd.nextInt(20);
			for (Mode mode : Mode.values()) {
				String at = "giro " + round + " " + mode + " raggio " + radius;
				Result before = TrailGapFiller.fill(asOld, radius, mode);
				Result after = TrailGapFiller.fill(withGen, radius, mode);
				assertEquals(before.angle(), after.angle(), at);
				assertArrayEquals(before.oldBits(), after.oldBits(), at);
				assertArrayEquals(before.newBits(), after.newBits(), at);
				assertEquals(before.oldCount(), after.oldCount(), at);
				assertEquals(before.newCount(), after.newCount(), at);
				assertEquals(before.bridged(), after.bridged(), at);
				assertEquals(0, before.genCount(), at + ": senza OLD_GEN niente pre-1.12");
				long genCount = 0;
				for (int i = 0; i < after.genBits().length; i++) {
					assertEquals(0, after.genBits()[i] & ~after.oldBits()[i], at + ": pre-1.12 solo tra le OLD presunte");
					genCount += Long.bitCount(after.genBits()[i]);
				}
				assertEquals(genCount, after.genCount(), at);
				if (after.angle() != null) {
					assertLabelsMatchTheReference(withGen, radius, after, at);
				}
			}
		}
	}

	/** Due trail verticali, una OLD e una pre-1.12, con un buco a metà: ognuna riempie il suo pezzo con la sua etichetta. */
	@Test
	void eachTrailFillsItsGapWithItsOwnLabel() {
		for (Mode mode : Mode.values()) {
			Result r = TrailGapFiller.fill(twoTrails(), TrailGapFiller.DEFAULT_RADIUS, mode);
			assertNotNull(r.angle(), mode.toString());
			assertEquals(90, r.angle().degrees(), mode.toString());
			for (int z = 40; z < 50; z++) {
				for (int x = 10; x <= 15; x++) {
					assertTrue(r.isOld(x, z), mode + " OLD presunta " + x + "," + z);
					assertFalse(r.isOldGen(x, z), mode + " non pre-1.12 " + x + "," + z);
				}
				for (int x = 30; x <= 35; x++) {
					assertTrue(r.isOld(x, z), mode + " OLD presunta " + x + "," + z);
					assertTrue(r.isOldGen(x, z), mode + " pre-1.12 " + x + "," + z);
				}
				assertTrue(r.isNew(22, z), mode + " NEW presunta 22," + z);
				assertFalse(r.isOldGen(22, z), mode.toString());
			}
			assertEquals(10 * 6, r.genCount(), mode.toString());
			assertEquals(2 * 10 * 6, r.oldCount(), mode.toString());
		}
	}

	/** Una trail metà OLD e metà pre-1.12 (righe 0..39 e 50..99): ogni lato porta la sua etichetta fino al centro del buco. */
	@Test
	void aMixedTrailSplitsTheGapAtTheMiddle() {
		Cells cells = new Cells(50, H);
		for (int z = 0; z < H; z++) {
			if (z >= 40 && z < 50) {
				continue;
			}
			for (int x = 0; x < 50; x++) {
				boolean trail = x >= 20 && x <= 25;
				cells.set(x, z, !trail ? TrailGapFiller.NEW : z < 40 ? TrailGapFiller.OLD : TrailGapFiller.OLD_GEN);
			}
		}
		Result r = TrailGapFiller.fill(cells, TrailGapFiller.DEFAULT_RADIUS, Mode.PER_HOLE);
		for (int z = 40; z < 50; z++) {
			assertTrue(r.isOld(22, z), "OLD presunta 22," + z);
			// la riga 39 (OLD) e la riga 50 (pre-1.12) sono le celle note più vicine: fino alla 44 vince la prima
			assertEquals(z >= 45, r.isOldGen(22, z), "riga " + z);
		}
	}

	// ---------------------------------------------------------------------------------------------------------------

	/** Ogni OLD presunta è pre-1.12 se e solo se la cella nota più vicina con la metrica del suo buco è OLD_GEN. */
	private static void assertLabelsMatchTheReference(Cells cells, int radius, Result r, String at) {
		int w = cells.width();
		int h = cells.height();
		byte[] cls = new byte[w * h];
		boolean[] gen = new boolean[w * h];
		for (int z = 0; z < h; z++) {
			for (int x = 0; x < w; x++) {
				byte c = cells.get(x, z);
				gen[z * w + x] = c == TrailGapFiller.OLD_GEN;
				cls[z * w + x] = c == TrailGapFiller.OLD_GEN ? TrailGapFiller.OLD : c;
			}
		}
		int global = r.angle().degrees() / TrailGapFiller.ANGLE_STEP;
		byte[] angles = null;
		if (r.mode() == Mode.PER_HOLE) {
			angles = TrailGapFiller.holeAngles(cls, w, h, TrailGapFiller.area(cells, radius), global);
		}
		for (int z = 0; z < h; z++) {
			for (int x = 0; x < w; x++) {
				if (!r.isOld(x, z)) {
					assertFalse(r.isOldGen(x, z), at);
					continue;
				}
				int a = angles == null ? global : angles[z * w + x];
				int best = TrailGapFiller.nearestFull(cls, w, h, x, z,
						new TrailGapFiller.Metric(a * TrailGapFiller.ANGLE_STEP));
				assertEquals(gen[best], r.isOldGen(x, z), at + " cella " + x + "," + z);
			}
		}
	}

	/** Le stesse celle con le OLD a scacchiera di riquadri 7 × 5 diventate OLD_GEN. */
	private static Cells withOldGen(Cells in) {
		Cells out = new Cells(in.width(), in.height());
		for (int z = 0; z < in.height(); z++) {
			for (int x = 0; x < in.width(); x++) {
				byte c = in.get(x, z);
				out.set(x, z, c == TrailGapFiller.OLD && (x / 7 + z / 5) % 2 == 0 ? TrailGapFiller.OLD_GEN : c);
			}
		}
		return out;
	}

	/** Trail OLD nelle colonne 10..15 e pre-1.12 nelle colonne 30..35, NEW attorno, buco nelle righe 40..49. */
	private static Cells twoTrails() {
		Cells cells = new Cells(50, H);
		for (int z = 0; z < H; z++) {
			if (z >= 40 && z < 50) {
				continue;
			}
			for (int x = 0; x < 50; x++) {
				byte c = x >= 10 && x <= 15 ? TrailGapFiller.OLD
						: x >= 30 && x <= 35 ? TrailGapFiller.OLD_GEN : TrailGapFiller.NEW;
				cells.set(x, z, c);
			}
		}
		return cells;
	}
}
