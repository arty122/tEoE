package com.teoe.map.nav.follow;

import com.teoe.map.core.CellState;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link GoalSelector} (WP-47): la direzione con i 5 gradi e il verso dall'ordine di arrivo, la frontiera sul registro,
 * la penalità vicino ai NEW e all'altro tipo di old, i vincoli di distanza e le esclusioni; WP-63: la trail
 * {@code BOTH}, con le due code fuse per numero di arrivo.
 */
class GoalSelectorTest {
	/** Raggio visivo delle trail sintetiche: più di metà della trail più larga, così i NEW ai lati si vedono. */
	static final int RADIUS = 32;

	// ------------------------------------------------------------------ direzione

	@Test
	void axisIsExactOnStraightTrailsOfEveryWidth() {
		for (int degrees : new int[]{0, 45, 90, 135}) {
			for (int width : new int[]{1, 3, 9, 20, 40}) {
				TrailChunkLog log = TrailScenes.log(65_536,
						TrailScenes.straight(degrees, width, 300, RADIUS, 1, CellState.OLD));
				double[] dir = GoalSelector.computeDirection(log, GoalSelector.TrailType.OLD, 256);
				assertNotNull(dir, degrees + "° larga " + width);
				double rad = Math.toRadians(degrees);
				assertEquals(Math.cos(rad), dir[0], 1e-9, degrees + "° larga " + width + ": x");
				assertEquals(-Math.sin(rad), dir[1], 1e-9, degrees + "° larga " + width + ": z");
			}
		}
	}

	/**
	 * Il caso della prova del 2026-10-24: trail larga 20 lungo Z, ultimi 256 arrivi a righe. La PCA del prototipo dà
	 * un asse quasi orizzontale; la continuità per direzione dà 90°.
	 */
	@Test
	void wideTrailAlongZWhereThePcaFails() {
		TrailChunkLog log = TrailScenes.log(65_536, TrailScenes.straight(90, 20, 300, RADIUS, 1, CellState.OLD));
		double[] dir = GoalSelector.computeDirection(log, GoalSelector.TrailType.OLD, 256);
		assertArrayEquals(new double[]{Math.cos(Math.toRadians(90)), -1}, dir, 1e-9);
		double[] pca = ReferenceNavigators.pcaDirection(log, CellState.OLD, 256);
		assertNotNull(pca);
		double pcaDegrees = Math.toDegrees(Math.atan2(-pca[1], pca[0]));
		pcaDegrees = ((pcaDegrees % 180) + 180) % 180;
		assertTrue(Math.min(pcaDegrees, 180 - pcaDegrees) < 10, "la PCA qui sbaglia di ~90°: " + pcaDegrees);
	}

	@Test
	void senseFollowsTheArrivalOrder() {
		for (int degrees : new int[]{0, 45, 90, 135}) {
			TrailChunkLog forward = TrailScenes.log(65_536,
					TrailScenes.straight(degrees, 3, 200, RADIUS, 1, CellState.OLD));
			TrailChunkLog backward = TrailScenes.log(65_536,
					TrailScenes.straight(degrees, 3, 200, RADIUS, -1, CellState.OLD));
			double[] f = GoalSelector.computeDirection(forward, GoalSelector.TrailType.OLD, 256);
			double[] b = GoalSelector.computeDirection(backward, GoalSelector.TrailType.OLD, 256);
			assertNotNull(f);
			assertNotNull(b);
			assertEquals(-f[0], b[0], 1e-9, degrees + "°");
			assertEquals(-f[1], b[1], 1e-9, degrees + "°");
		}
	}

	@Test
	void oldGenTrailUsesItsOwnQueueAndTreatsOldAsKnown() {
		TrailChunkLog log = TrailScenes.log(65_536, TrailScenes.straight(0, 3, 200, RADIUS, 1, CellState.OLD_GEN));
		assertArrayEquals(new double[]{1, -0.0}, GoalSelector.computeDirection(log, GoalSelector.TrailType.OLD_GEN,
				256), 1e-9);
		assertNull(GoalSelector.computeDirection(log, GoalSelector.TrailType.OLD, 256), "nessun OLD");
	}

	@Test
	void noKnownPairMeansNoDirection() {
		TrailChunkLog log = new TrailChunkLog(1024);
		log.add(CellState.OLD, 0, 0);
		log.add(CellState.OLD, 100, 100);
		assertNull(GoalSelector.computeDirection(log, GoalSelector.TrailType.OLD, 256));
		assertNull(GoalSelector.computeDirection(new TrailChunkLog(1024), GoalSelector.TrailType.OLD, 256));
	}

	@Test
	void zeroTrendFallsBackToDisplacementThenGivesUp() {
		// Tre punti su X: il trend dell'indice è nullo solo se il percorso torna indietro in modo simmetrico.
		TrailChunkLog log = new TrailChunkLog(1024);
		log.add(CellState.OLD, 0, 0);
		log.add(CellState.OLD, 6, 0);
		log.add(CellState.OLD, 0, 1); // fuori asse di 1: proiezione 0 come il primo
		double[] dir = GoalSelector.computeDirection(log, GoalSelector.TrailType.OLD, 256);
		// Con l'asse X: proiezioni −2, 4, −2 → trend 0 → spostamento dal primo all'ultimo 0 → nessuna direzione.
		assertNull(dir);
	}

	@Test
	void windowUsesOnlyTheLatestTrailChunks() {
		// Prima una trail lungo X, poi una lungo Z: con una finestra corta conta solo la seconda.
		List<TrailScenes.Arrival> a = new ArrayList<>(TrailScenes.straight(0, 1, 100, 8, 1, CellState.OLD));
		for (TrailScenes.Arrival r : TrailScenes.straight(90, 1, 100, 8, 1, CellState.OLD)) {
			a.add(new TrailScenes.Arrival(r.state(), r.cx() + 1000, r.cz()));
		}
		TrailChunkLog log = TrailScenes.log(65_536, a);
		double[] dir = GoalSelector.computeDirection(log, GoalSelector.TrailType.OLD, 64);
		assertNotNull(dir);
		assertEquals(-1, dir[1], 1e-9);
	}

	// ------------------------------------------------------------------ frontiera e punteggio

	@Test
	void frontierIsATrailChunkWithAnUnknownCardinalNeighbour() {
		TrailChunkLog log = new TrailChunkLog(1024);
		// Blocco 5×5 di OLD tutto circondato di NEW tranne il lato est della riga centrale.
		for (int z = -1; z <= 5; z++) {
			for (int x = -1; x <= 5; x++) {
				boolean inside = x >= 0 && x <= 4 && z >= 0 && z <= 4;
				if (!inside && !(x == 5 && z == 2)) {
					log.add(CellState.NEW, x, z);
				}
			}
		}
		for (int z = 0; z <= 4; z++) {
			for (int x = 0; x <= 4; x++) {
				log.add(CellState.OLD, x, z);
			}
		}
		GoalSelector sel = new GoalSelector();
		GoalSelector.Goal g = sel.selectNextGoal(log, -50, 2, 25, 1, 1.5, 0.5, GoalSelector.TrailType.OLD, null);
		assertNotNull(g);
		assertEquals(1, sel.candidates().size());
		assertEquals(4, g.chunkX());
		assertEquals(2, g.chunkZ());
		// Un vicino diagonale non noto non fa frontiera.
		log.add(CellState.NEW, 5, 2);
		assertNull(sel.selectNextGoal(log, -50, 2, 25, 1, 1.5, 0.5, GoalSelector.TrailType.OLD, null));
	}

	@Test
	void frontierMatchesFourLookupsOnRandomLogs() {
		java.util.Random rnd = new java.util.Random(47);
		for (int round = 0; round < 30; round++) {
			TrailChunkLog log = new TrailChunkLog(1 + rnd.nextInt(3000));
			int span = 5 + rnd.nextInt(80);
			int ox = rnd.nextInt(200) - 100;
			int oz = rnd.nextInt(200) - 100;
			for (int i = 0; i < 6000; i++) {
				CellState s = TrailChunkLog.STATES.get(rnd.nextInt(3));
				log.add(s, ox + rnd.nextInt(span) - span / 2, oz + rnd.nextInt(span) - span / 2);
			}
			for (GoalSelector.TrailType t : GoalSelector.TrailType.values()) {
				// Il rango atteso è il posto nella fusione fatta a mano (TrailChunkLogTest.merged).
				long[] all = TrailChunkLogTest.merged(log, t);
				List<Long> expected = new ArrayList<>();
				for (int i = 0; i < all.length; i++) {
					int x = TrailChunkLog.unpackX(all[i]);
					int z = TrailChunkLog.unpackZ(all[i]);
					if (!log.isKnown(x, z - 1) || !log.isKnown(x + 1, z) || !log.isKnown(x, z + 1)
							|| !log.isKnown(x - 1, z)) {
						expected.add(all[i]);
						expected.add((long) i);
					}
				}
				List<Long> got = new ArrayList<>();
				log.forEachFrontier(t, (pos, rank) -> {
					got.add(pos);
					got.add((long) rank);
				});
				assertEquals(expected, got, "giro " + round + " " + t);
			}
		}
	}

	@Test
	void penaltySteersAwayFromNewAndTheOtherOld() {
		// Due candidati simmetrici rispetto al giocatore; il primo della coda (che vincerebbe a pari punteggio) ha un
		// NEW (o un OLD_GEN) a 2 chunk.
		for (CellState avoided : new CellState[]{CellState.NEW, CellState.OLD_GEN}) {
			TrailChunkLog log = new TrailChunkLog(1024);
			log.add(CellState.OLD, 10, 0);
			log.add(avoided, 12, 0);
			log.add(CellState.OLD, -10, 0);
			GoalSelector sel = new GoalSelector();
			GoalSelector.Goal g = sel.selectNextGoal(log, 0, 0, 25, 0, 0, 1, GoalSelector.TrailType.OLD, null);
			assertNotNull(g);
			assertEquals(-10, g.chunkX(), "evita " + avoided);
			assertEquals(0, g.score(), 1e-12);
			assertEquals(10, sel.selectNextGoal(log, 0, 0, 25, 0, 0, 0, GoalSelector.TrailType.OLD, null).chunkX(),
					"senza penalità vince il primo");
		}
		// Con la trail OLD_GEN l'OLD si evita come un NEW.
		TrailChunkLog log = new TrailChunkLog(1024);
		log.add(CellState.OLD_GEN, 10, 0);
		log.add(CellState.OLD, 11, 0);
		log.add(CellState.OLD_GEN, -10, 0);
		GoalSelector.Goal g = new GoalSelector().selectNextGoal(log, 0, 0, 25, 0, 0, 1,
				GoalSelector.TrailType.OLD_GEN, null);
		assertEquals(-10, g.chunkX());
	}

	// ------------------------------------------------------------------ BOTH (WP-63)

	/** Con {@code BOTH} nessun tipo di old è un ostacolo per l'altro: si evitano solo i NEW. */
	@Test
	void bothAvoidsOnlyNew() {
		TrailChunkLog log = new TrailChunkLog(1024);
		log.add(CellState.OLD, 10, 0);
		log.add(CellState.OLD_GEN, 12, 0);
		log.add(CellState.OLD, -10, 0);
		GoalSelector sel = new GoalSelector();
		GoalSelector.Goal g = sel.selectNextGoal(log, 0, 0, 25, 0, 0, 1, GoalSelector.TrailType.BOTH, null);
		assertEquals(10, g.chunkX(), "nessuna penalità: vince il primo");
		assertEquals(0, g.score());
		assertEquals(-10, sel.selectNextGoal(log, 0, 0, 25, 0, 0, 1, GoalSelector.TrailType.OLD, null).chunkX(),
				"con OLD l'OLD_GEN si evita ancora");

		TrailChunkLog fresh = new TrailChunkLog(1024);
		fresh.add(CellState.OLD_GEN, 10, 0);
		fresh.add(CellState.NEW, 12, 0);
		fresh.add(CellState.OLD, -10, 0);
		assertEquals(-10, sel.selectNextGoal(fresh, 0, 0, 25, 0, 0, 1, GoalSelector.TrailType.BOTH, null).chunkX(),
				"il NEW si evita anche con BOTH");

		assertFalse(GoalSelector.TrailType.BOTH.avoids(CellState.OLD));
		assertFalse(GoalSelector.TrailType.BOTH.avoids(CellState.OLD_GEN));
		assertFalse(GoalSelector.TrailType.BOTH.avoids(CellState.OLD_RECENT), "conta come OLD");
		assertFalse(GoalSelector.TrailType.BOTH.avoids(null));
		assertTrue(GoalSelector.TrailType.BOTH.avoids(CellState.NEW));
	}

	/** I candidati vengono dalle due code, nell'ordine di arrivo, con la recency sul rango nella fusione. */
	@Test
	void bothTakesTheCandidatesOfBothQueuesRankedByArrival() {
		TrailChunkLog log = new TrailChunkLog(1024);
		log.add(CellState.OLD, 20, 0);
		log.add(CellState.OLD_GEN, 0, 20);
		log.add(CellState.OLD_RECENT, -20, 0);
		log.add(CellState.OLD_GEN, 0, -20);
		log.add(CellState.NEW, 40, 40);
		GoalSelector sel = new GoalSelector();
		GoalSelector.Goal g = sel.selectNextGoal(log, 0, 0, 25, 1, 0, 0, GoalSelector.TrailType.BOTH, null);
		assertEquals(0, g.chunkX());
		assertEquals(-20, g.chunkZ(), "il più recente delle due code");
		assertEquals(1.0, g.score());
		assertEquals(List.of(new GoalSelector.Candidate(20, 0, 0, 4), new GoalSelector.Candidate(0, 20, 1, 4),
				new GoalSelector.Candidate(-20, 0, 2, 4), new GoalSelector.Candidate(0, -20, 3, 4)), sel.candidates());
		// Il più recente non è l'ultimo della coda più lunga: nella fusione vince l'OLD arrivato per ultimo.
		log.add(CellState.OLD, 30, 30);
		assertEquals(30, sel.selectNextGoal(log, 0, 0, 25, 1, 0, 0, GoalSelector.TrailType.BOTH, null).chunkX());
	}

	/** Trail a tratti OLD e OLD_GEN alternati: asse esatto e verso giusto sulla fusione, con ogni larghezza. */
	@Test
	void bothFollowsAMixedTrailOfAlternatingTracts() {
		for (int degrees : new int[]{0, 45, 90, 135}) {
			for (int width : new int[]{1, 3, 9, 20}) {
				for (int tract : new int[]{5, 40}) {
					TrailChunkLog log = TrailScenes.log(65_536,
							TrailScenes.alternatingWalk(degrees, width, 300, RADIUS, tract).arrivals());
					String what = degrees + "° larga " + width + " tratti " + tract;
					assertTrue(log.size(CellState.OLD) > 0 && log.size(CellState.OLD_GEN) > 0, what);
					double[] dir = GoalSelector.computeDirection(log, GoalSelector.TrailType.BOTH, 256);
					assertNotNull(dir, what);
					double rad = Math.toRadians(degrees);
					assertEquals(Math.cos(rad), dir[0], 1e-9, what + ": x");
					assertEquals(-Math.sin(rad), dir[1], 1e-9, what + ": z");
				}
			}
		}
	}

	/**
	 * Il verso viene dal numero di arrivo, non dall'ordine delle code: il tratto OLD_GEN è arrivato prima, ma nelle code
	 * viene dopo; leggendole una dopo l'altra la trail andrebbe all'indietro.
	 */
	@Test
	void bothTakesTheSenseFromTheArrivalOrderAcrossTheQueues() {
		TrailChunkLog log = new TrailChunkLog(1024);
		for (int x = 0; x < 100; x++) {
			log.add(x < 50 ? CellState.OLD_GEN : CellState.OLD, x, 0);
		}
		double[] dir = GoalSelector.computeDirection(log, GoalSelector.TrailType.BOTH, 256);
		assertNotNull(dir);
		assertEquals(1, dir[0], 1e-9, "verso +X");
		// La finestra sono gli ultimi della fusione: qui tutti OLD_GEN, arrivati dopo, verso −X.
		for (int x = -1; x >= -40; x--) {
			log.add(CellState.OLD_GEN, x, 0);
		}
		assertEquals(-1, GoalSelector.computeDirection(log, GoalSelector.TrailType.BOTH, 30)[0], 1e-9);
		// La direzione memorizzata è per tipo: stesso registro e stessa finestra, altra trail.
		assertEquals(1, GoalSelector.computeDirection(log, GoalSelector.TrailType.OLD, 30)[0], 1e-9);
	}

	/** La stima dell'angolo conta come trail entrambe le code: un tratto dell'altro tipo non è "fuori dalla trail". */
	@Test
	void bothCountsBothQueuesAsTrailInTheAngleEstimate() {
		// Croce: lungo X un OLD (i sorgenti, recenti), lungo Z una striscia OLD_GEN arrivata prima, con molti chunk.
		TrailChunkLog log = new TrailChunkLog(4096);
		for (int z = -60; z <= 60; z++) {
			if (z != 0) {
				log.add(CellState.OLD_GEN, 0, z);
			}
		}
		for (int x = -60; x <= 60; x++) {
			log.add(CellState.OLD, x, 0);
		}
		double[] alone = GoalSelector.computeDirection(log, GoalSelector.TrailType.OLD, 121);
		assertEquals(1, alone[0], 1e-9, "con OLD la striscia OLD_GEN è un altro stato");
		TrailChunkLog bits = new TrailChunkLog(4096);
		for (int z = -60; z <= 60; z++) {
			bits.add(z % 2 == 0 ? CellState.OLD : CellState.OLD_GEN, 0, z);
		}
		assertEquals(1, GoalSelector.computeDirection(bits, GoalSelector.TrailType.BOTH, 121)[1], 1e-9,
				"linea di tipi alternati: una trail sola");
		assertNull(GoalSelector.computeDirection(new TrailChunkLog(16), GoalSelector.TrailType.BOTH, 121));
	}

	@Test
	void distanceConstraintsAndExclusions() {
		TrailChunkLog log = new TrailChunkLog(1024);
		log.add(CellState.OLD, 4, 0); // troppo vicino
		log.add(CellState.OLD, 30, 0);
		log.add(CellState.OLD, 100, 0); // troppo lontano (il più recente)
		GoalSelector sel = new GoalSelector();
		LongOpenHashSet excluded = new LongOpenHashSet();
		GoalSelector.Constraints c = new GoalSelector.Constraints(8, 64, excluded);
		assertEquals(30, sel.selectNextGoal(log, 0, 0, 25, 1, 0, 0, GoalSelector.TrailType.OLD, c).chunkX());
		assertEquals(100, sel.selectNextGoal(log, 0, 0, 25, 1, 0, 0, GoalSelector.TrailType.OLD, null).chunkX());
		excluded.add(TrailChunkLog.pack(30, 0));
		assertNull(sel.selectNextGoal(log, 0, 0, 25, 1, 0, 0, GoalSelector.TrailType.OLD, c));
	}

	@Test
	void recencyPrefersTheLatestArrivalAndTiesKeepTheFirst() {
		TrailChunkLog log = new TrailChunkLog(1024);
		log.add(CellState.OLD, 20, 0);
		log.add(CellState.OLD, 0, 20);
		log.add(CellState.OLD, -20, 0);
		GoalSelector sel = new GoalSelector();
		assertEquals(-20, sel.selectNextGoal(log, 0, 0, 25, 1, 0, 0, GoalSelector.TrailType.OLD, null).chunkX());
		// Senza pesi tutti i punteggi sono 0: vince il primo della coda.
		assertEquals(20, sel.selectNextGoal(log, 0, 0, 25, 0, 0, 0, GoalSelector.TrailType.OLD, null).chunkX());
	}
}
