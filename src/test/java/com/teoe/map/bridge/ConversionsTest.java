package com.teoe.map.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.api.BlockPos2;
import com.teoe.map.api.ChunkArea;
import com.teoe.map.api.ChunkState;
import com.teoe.map.api.FollowResult;
import com.teoe.map.api.MapCheckpoint;
import com.teoe.map.api.MapDimension;
import com.teoe.map.api.MapPin;
import com.teoe.map.api.NavAction;
import com.teoe.map.api.PinApi;
import com.teoe.map.api.ResumeResult;
import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;
import com.teoe.map.nav.NavQueues;
import com.teoe.map.nav.NavTask;
import com.teoe.map.nav.follow.TrailFollower;
import com.teoe.map.pin.Pin;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

/** {@link Conversions} (WP-49): ogni stato, ogni tipo di azione, gli esiti. */
class ConversionsTest {
	@Test
	void everyCellStateHasAPublicConstant() {
		assertEquals(ChunkState.UNKNOWN, Conversions.toApi(CellState.EMPTY));
		for (CellState s : CellState.values()) {
			if (s != CellState.EMPTY) {
				assertEquals(s.name(), Conversions.toApi(s).name());
			}
		}
		assertEquals(CellState.values().length, ChunkState.values().length);
	}

	@Test
	void everyKindAndResultHasAPublicConstant() {
		for (NavTask.Kind k : NavTask.Kind.values()) {
			assertEquals(k.name(), Conversions.toApi(k).name());
		}
		for (NavQueues.ResumeResult r : NavQueues.ResumeResult.values()) {
			assertEquals(r.name(), Conversions.toApi(r).name());
		}
		for (TrailFollower.StartError e : TrailFollower.StartError.values()) {
			if (e != TrailFollower.StartError.ALREADY_FOLLOWING && e != TrailFollower.StartError.WRONG_VIEW) {
				assertEquals(e.name(), Conversions.toApi(e).name());
			}
		}
		// WP-58: solo dal menu; l'API non ha una costante nuova.
		assertEquals(FollowResult.QUEUE_NOT_EMPTY, Conversions.toApi(TrailFollower.StartError.ALREADY_FOLLOWING));
		// WP-92: anche WRONG_VIEW solo dal menu; dall'API vale WRONG_DIM.
		assertEquals(FollowResult.WRONG_DIM, Conversions.toApi(TrailFollower.StartError.WRONG_VIEW));
		assertEquals(NavAction.Kind.values().length, NavTask.Kind.values().length);
		assertEquals(ResumeResult.values().length, NavQueues.ResumeResult.values().length + 1, "+ NO_SESSION");
		assertEquals(FollowResult.values().length, TrailFollower.StartError.values().length - 2 + 2,
				"- ALREADY_FOLLOWING, WRONG_VIEW, + STARTED, NO_SESSION");
	}

	@Test
	void dimensionsAndCoordinates() {
		assertSame(MapDimension.NETHER, Conversions.toApi(DimKey.NETHER));
		assertSame(DimKey.END, Conversions.toInternal(MapDimension.END));
		assertEquals(new DimKey("mymod:mining"), Conversions.toInternal(Conversions.toApi(new DimKey("mymod:mining"))));
		assertEquals(new ChunkRect(-3, -4, 5, 6), Conversions.toInternal(new ChunkArea(5, 6, -3, -4)));
		assertEquals(new ChunkArea(-3, -4, 5, 6), Conversions.toApi(new ChunkRect(-3, -4, 5, 6)));
		// Le conversioni dell'API sono quelle della mod (floorDiv).
		for (int v : new int[] {-17, -9, -8, -1, 0, 7, 8, 1601}) {
			BlockXZ n = DimTransform.overworldToNetherBlock(v, -v);
			assertEquals(Conversions.toApi(n), MapDimension.toNether(new BlockPos2(v, -v)));
			assertEquals(Conversions.toApi(DimTransform.netherToOverworldBlock(v, -v)),
					MapDimension.toOverworld(new BlockPos2(v, -v)));
		}
	}

	@Test
	void checkpointsAndTasks() {
		UUID id = UUID.randomUUID();
		assertEquals(new MapCheckpoint(id, "A", 0xFF000001, MapDimension.NETHER, 1, 2, 3, "mymod"),
				Conversions.toApi(new Checkpoint(id, "A", 0xFF000001, DimKey.NETHER, 1, 2, 3, "mymod")));
		assertEquals(null, Conversions.toApi(new Checkpoint(id, "A", 0, DimKey.NETHER, 1, 2, 3)).source());

		NavTask t = new NavTask(id, NavTask.Kind.SPIRAL, DimKey.OVERWORLD, NavTask.Mode.LOOK, "S",
				List.of(new BlockXZ(1, 2), new BlockXZ(3, 4)), 1);
		NavAction a = Conversions.toApi(t, 2);
		assertEquals(new NavAction(id, NavAction.Kind.SPIRAL, MapDimension.OVERWORLD, "S",
				List.of(new BlockPos2(1, 2), new BlockPos2(3, 4)), 1, 2), a);
		assertEquals(new BlockPos2(3, 4), a.currentGoal());
	}

	/** WP-80: tutti i campi del pin passano in tutte e due le direzioni; il giocatore resta senza {@code source}. */
	@Test
	void pinsBothWays() {
		UUID id = UUID.randomUUID();
		Pin mod = new Pin(id, DimKey.NETHER, -5, 7, 9, "mymod", "mymod:textures/pin/portal.png", "Portale");
		MapPin api = Conversions.toApi(mod);
		assertEquals(new MapPin(id, MapDimension.NETHER, -5, 7, "mymod:textures/pin/portal.png", "Portale", "mymod", 9),
				api);
		assertEquals(mod, Conversions.toInternal(api));
		Pin player = Pin.ofPlayer(new DimKey("custom:dim"), 1, 2, 3);
		MapPin p = Conversions.toApi(player);
		assertEquals(new MapDimension("custom:dim"), p.dim());
		assertEquals(true, p.byPlayer());
		assertEquals(null, p.icon());
		assertEquals(player, Conversions.toInternal(p));
		assertEquals(List.of(api, p), Conversions.toApiPins(List.of(mod, player)));
		assertThrows(IllegalArgumentException.class, () -> Conversions.toInternal(new MapPin(id, MapDimension.END, 0,
				0, "Non Valido", null, null, 0)));
		// WP-86: la grandezza nel mondo passa nei due versi; "senza limite" ha lo stesso valore dalle due parti.
		assertEquals(Pin.UNLIMITED_SIZE, PinApi.UNLIMITED_SIZE);
		assertTrue(p.unlimitedSize());
		Pin sized = new Pin(id, DimKey.OVERWORLD, 1, 2, 3, "mymod", null, null, 256);
		MapPin s = Conversions.toApi(sized);
		assertEquals(256, s.worldSize());
		assertFalse(s.unlimitedSize());
		assertEquals(sized, Conversions.toInternal(s));
		assertThrows(IllegalArgumentException.class, () -> Conversions.toInternal(new MapPin(id, MapDimension.END, 0,
				0, null, null, null, 0, 0)));
	}
}
