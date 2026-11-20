package com.teoe.map.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.api.SessionInfo;
import com.teoe.map.api.Subscription;
import com.teoe.map.api.TeoeMapApi;
import com.teoe.map.storage.IoExecutor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** {@link TeoeMapApiImpl} (WP-49): mod id, istanze, plugin, eventi di sessione. */
class TeoeMapApiTest {
	@TempDir
	Path root;

	@Test
	void modIdsAreValidatedAndTeoeMapIsReserved() {
		for (String ok : new String[] {"mymod", "my-mod_2", "ab"}) {
			assertEquals(ok, TeoeMapApiImpl.validateModId(ok));
		}
		for (String bad : new String[] {"", "a", "MyMod", "1mod", "my mod", "my.mod", "a".repeat(65), "teoe_map"}) {
			assertThrows(IllegalArgumentException.class, () -> TeoeMapApiImpl.validateModId(bad), bad);
		}
		assertThrows(NullPointerException.class, () -> TeoeMapApiImpl.validateModId(null));
	}

	@Test
	void forModGivesTheSameInstanceAfterInstall() {
		try (IoExecutor io = new IoExecutor()) {
			// Il runtime si installa una volta in gioco (GameHost); qui uno finto.
			TeoeMapApiImpl.install(new ApiRuntime(new FakeHost(io, root)));
			TeoeMapApi a = TeoeMapApi.forMod("mymod");
			assertSame(a, TeoeMapApi.forMod("mymod"));
			assertNotSame(a, TeoeMapApi.forMod("othermod"));
			assertEquals("mymod", a.modId());
			assertThrows(IllegalArgumentException.class, () -> TeoeMapApi.forMod("teoe_map"));
			assertThrows(IllegalArgumentException.class, () -> TeoeMapApi.forMod("Bad"));
		}
	}

	@Test
	void aFailingPluginIsIgnored() {
		try (IoExecutor io = new IoExecutor()) {
			TeoeMapApiImpl.install(new ApiRuntime(new FakeHost(io, root)));
			List<String> seen = new ArrayList<>();
			assertTrue(TeoeMapApiImpl.callPlugin("goodmod", () -> api -> seen.add(api.modId())));
			assertFalse(TeoeMapApiImpl.callPlugin("brokenmod", () -> api -> {
				throw new IllegalStateException("prova");
			}));
			assertFalse(TeoeMapApiImpl.callPlugin("brokenctor", () -> {
				throw new NoClassDefFoundError("prova");
			}));
			assertFalse(TeoeMapApiImpl.callPlugin("Bad Id", () -> api -> seen.add("mai")));
			assertEquals(List.of("goodmod"), seen);
		}
	}

	@Test
	void sessionEventsFollowTheSession() {
		try (IoExecutor io = new IoExecutor()) {
			FakeHost host = new FakeHost(io, root);
			ApiRuntime runtime = new ApiRuntime(host);
			TeoeMapApi api = new TeoeMapApiImpl("mymod", runtime);
			List<String> events = new ArrayList<>();
			api.onSessionStart(s -> events.add("start " + s.worldId()));
			Subscription end = api.onSessionEnd(s -> events.add("end " + s.worldId()));
			api.onSessionStart(s -> {
				throw new IllegalStateException("listener rotto");
			});

			Object first = new Object();
			runtime.syncSession(first, new SessionInfo("a"));
			runtime.syncSession(first, new SessionInfo("a")); // stesso tick dopo: niente
			Object second = new Object();
			runtime.syncSession(second, new SessionInfo("a")); // DISCONNECT perso, rientro nello stesso mondo
			runtime.syncSession(null, null);
			end.close();
			runtime.syncSession(new Object(), new SessionInfo("b"));
			runtime.syncSession(null, null);
			assertEquals(List.of("start a", "end a", "start a", "end a", "start b"), events);
			assertTrue(api.session().isEmpty());
		}
	}
}
