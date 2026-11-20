package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;

import net.minecraft.core.BlockPos;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** WP-42: la memoria del pilota per la diagnostica e le parti pure del dump. */
class ElytraTraceTest {
	private static final List<BlockPos> PATH = List.of(new BlockPos(0, 70, 0), new BlockPos(8, 72, -4));

	@Test
	void keepsTheLastReplacedPathsWithoutTheEmptyOnes() {
		ElytraTrace trace = new ElytraTrace();
		trace.pathReplaced(0, 1, "destinazione", "ricalcolo", 0, List.of());
		assertTrue(trace.paths().isEmpty(), "un percorso vuoto non si tiene");
		for (int i = 0; i < ElytraTrace.MAX_PATHS + 3; i++) {
			trace.pathReplaced(i, i + 1, "p" + i, "p" + (i + 1), i, PATH);
		}
		List<ElytraTrace.PathEntry> paths = trace.paths();
		assertEquals(ElytraTrace.MAX_PATHS, paths.size());
		assertEquals("p3", paths.getFirst().createdBy(), "i più vecchi escono");
		assertEquals("p" + (ElytraTrace.MAX_PATHS + 2), paths.getLast().createdBy());
		assertEquals(PATH, paths.getLast().nodes());
	}

	@Test
	void theCopyOfThePathDoesNotChange() {
		ElytraTrace trace = new ElytraTrace();
		List<BlockPos> nodes = new ArrayList<>(PATH);
		trace.pathReplaced(0, 1, "a", "b", 0, nodes);
		nodes.clear();
		assertEquals(PATH, trace.paths().getFirst().nodes());
	}

	@Test
	void repeatedEventsAreMerged() {
		ElytraTrace trace = new ElytraTrace();
		trace.event(10, "fermo in aria");
		trace.event(20, "fermo in aria");
		trace.event(30, "fermo in aria");
		trace.event(40, "ricalcolo");
		trace.event(50, "fermo in aria");
		List<ElytraTrace.Event> events = trace.events();
		assertEquals(3, events.size());
		assertEquals(new ElytraTrace.Event(10, 30, "fermo in aria", 3), events.get(0));
		assertEquals(new ElytraTrace.Event(40, 40, "ricalcolo", 1), events.get(1));
		assertEquals(1, events.get(2).count());
	}

	@Test
	void keepsTheLastEvents() {
		ElytraTrace trace = new ElytraTrace();
		for (int i = 0; i < ElytraTrace.MAX_EVENTS + 5; i++) {
			trace.event(i, "e" + i);
		}
		assertEquals(ElytraTrace.MAX_EVENTS, trace.events().size());
		assertEquals("e5", trace.events().getFirst().message());
	}

	@Test
	void dumpLinesAreReadable() {
		assertEquals("elytra-20261022-093005.json", ElytraDump.fileName(LocalDateTime.of(2026, 10, 22, 9, 30, 5)));
		assertEquals("1 -2 3 minecraft:twisting_vines[age=3] coll=0 climb=1 pf=S DIFF",
				ElytraDump.blockLine(new BlockPos(1, -2, 3), "minecraft:twisting_vines[age=3]", false, true,
						ElytraDump.Pathfinder.SOLID));
		assertEquals("1 -2 3 minecraft:netherrack coll=1 climb=0 pf=S",
				ElytraDump.blockLine(new BlockPos(1, -2, 3), "minecraft:netherrack", true, false,
						ElytraDump.Pathfinder.SOLID));
		assertEquals("1 -2 3 minecraft:netherrack coll=1 climb=0 pf=A DIFF",
				ElytraDump.blockLine(new BlockPos(1, -2, 3), "minecraft:netherrack", true, false,
						ElytraDump.Pathfinder.AIR));
		assertEquals("1 -2 3 minecraft:fire coll=0 climb=0 pf=nochunk",
				ElytraDump.blockLine(new BlockPos(1, -2, 3), "minecraft:fire", false, false,
						ElytraDump.Pathfinder.NO_CHUNK));

		JsonArray nodes = ElytraDump.nodes(PATH);
		assertEquals("0 70 0", nodes.get(0).getAsString());
		assertEquals("8 72 -4", nodes.get(1).getAsString());
	}

	@Test
	void dumpListsTheNewestFirst() {
		ElytraTrace trace = new ElytraTrace();
		trace.pathReplaced(100, 200, "destinazione", "ricalcolo HOVER", 3, PATH);
		trace.pathReplaced(200, 300, "ricalcolo HOVER", "pilota fermato o ripartito", 0, PATH.subList(0, 1));
		JsonArray paths = ElytraDump.previousPaths(trace.paths(), 1000);
		assertEquals("ricalcolo HOVER", paths.get(0).getAsJsonObject().get("createdBy").getAsString());
		assertEquals(700, paths.get(0).getAsJsonObject().get("replacedAgoMs").getAsLong());
		assertEquals(2, paths.get(1).getAsJsonObject().get("nodes").getAsJsonArray().size());

		trace.event(100, "a");
		trace.event(400, "b");
		trace.event(900, "b");
		JsonArray events = ElytraDump.events(trace.events(), 1000);
		assertEquals("-100 ms ×2 (dal -600 ms) b", events.get(0).getAsString());
		assertEquals("-900 ms a", events.get(1).getAsString());
	}
}
