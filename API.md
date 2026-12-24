# tEoE Map — API for other mods

tEoE Map offers other client mods (Fabric; Minecraft 1.21.11, 26.1.2 and 26.2, with the same API in all of them) four
things:

- **checkpoints**: read every checkpoint of the world; create, edit and delete your own;
- **pins** (since 4.0.0): mark positions on the map with your own icon, even thousands of them; read every pin, edit and
  remove your own;
- **navigation queues**: queue goals, *Finish here*, spirals, area and trail scans, start the trail follower; remove or
  skip actions and goals; pause and resume the navigation;
- **chunk classification**: receive the classification events (NEW, OLD, OLD_GEN and the later SOFT_OLD changes) and
  read the saved state of a chunk or an area, without classifying again.

The public, stable API is entirely in the package **`com.teoe.map.api`** and uses no Minecraft classes: it has its own
types (`MapDimension`, `BlockPos2`, `ChunkArea`, `ChunkState`, …). The rest of the mod (`com.teoe.map.*` outside
`api`) is internal and may change without notice.

> **Since 2.0.0** the API no longer adds entries to the map's context menu: `MapAction`, `ActionRegistry`,
> `PointContext`, `AreaContext` and `ActionContext` are not part of the API anymore, and `TeoeMapPlugin.register` became
> `onInitialize`. A plugin written for the 1.x API doesn't compile anymore.

> **Since 4.0.0** `ChunkState.OLD_RECENT` is called **`ChunkState.SOFT_OLD`** (same meaning: an old Nether chunk loaded
> recently). There is no deprecated constant with the old name. Coming from 2.0.0, replace `OLD_RECENT` with `SOFT_OLD`
> and recompile: a mod compiled against 2.0.0 that uses the constant fails with `NoSuchFieldError` when it touches it;
> one that never names it keeps working.

## Contents

- [Getting the API](#getting-the-api)
- [Using it from a Gradle project](#using-it-from-a-gradle-project)
- [Common rules](#common-rules)
- [Checkpoints](#checkpoints-apicheckpoints)
- [Pins](#pins-apipins)
- [Navigation queues](#navigation-queues-apinavigation)
- [Chunk classification](#chunk-classification-apichunks)
- [Complete example](#complete-example)
- [Trying it without a mod](#trying-it-without-a-mod)
- [License](#license)

## Getting the API

**With the entrypoint** (tEoE Map required or optional). In your mod's `fabric.mod.json`:

```json
{
  "entrypoints": {
    "teoe_map": ["com.example.teoemap.ExamplePlugin"]
  },
  "suggests": {
    "teoe_map": "*"
  }
}
```

The class implements `TeoeMapPlugin` and has a public no-argument constructor. tEoE Map creates it and calls
`onInitialize(TeoeMapApi api)` once, on the main thread, at the end of its own initialization; `api` is already bound to
your mod id. Without tEoE Map installed the entrypoint is simply never called (with `"suggests"`; with `"depends"`
tEoE Map is required). An exception in `onInitialize` is logged and the plugin ignored, without a crash.

**With `TeoeMapApi.forMod("yourmod")`**, for example when you decide at runtime whether to use tEoE Map
(`FabricLoader.getInstance().isModLoaded("teoe_map")`). The mod id must be your mod's Fabric id
(`[a-z][a-z0-9_-]{1,63}`); `"teoe_map"` is reserved. Before tEoE Map has finished its initialization it throws
`IllegalStateException`: call it after the client has started (for example when joining a world), not from your
`onInitializeClient`. The same mod id always gives the same instance.

Your mod compiles against the tEoE Map jar (`modCompileOnly` with Loom, see below). `TeoeMapApi` and the other
interfaces are implemented by tEoE Map: new versions may add methods, so don't implement them in your mod.

## Using it from a Gradle project

tEoE Map is not published on a public Maven repository: your mod compiles against the tEoE Map **jar for its Minecraft
version** (1.21.11, 26.1.2 or 26.2: one jar per version, the API is the same in all of them). There are two ways to get
it. The steps below were tested for 1.21.11 with a test project (Loom `net.fabricmc.fabric-loom-remap`, Mojmap,
Java 21) that compiles `ExamplePlugin` both ways; the steps for 26.x (end of point 2) follow Loom's rules without
remapping and were not tested with a separate project.

### 1. The tEoE Map jar

**From the local Maven repository** (recommended: it brings its runtime dependencies along). From the tEoE Map
repository:

```sh
./gradlew publishToMavenLocal
```

publishes one version per Minecraft version, `com.teoe.map:teoe_map:<version>+<minecraft>` (for example
`4.0.0+1.21.11`, `4.0.0+26.1.2`, `4.0.0+26.2`), in `~/.m2/repository/com/teoe/map/teoe_map/`, with the jar for Loom and
the sources jar (Javadoc in the IDE). `<version>` is the one in tEoE Map's `gradle.properties`; for a single Minecraft
version: `./gradlew :1.21.11:publishToMavenLocal`.

**From the jar alone**: copy `teoe_map-<version>+<minecraft>.jar` (from a
[GitHub release](https://github.com/arty122/tEoE/releases), or built in `versions/<minecraft>/build/libs/`; not the
`-sources.jar`) into a folder of your project, for example `libs/`.

> **Version.** The API described here is the one of 4.0.0: pins (`api.pins()`) are not in 2.0.0, which has the rest.
> The 1.x releases have the old menu-actions API: use 4.0.0 or a jar built from `main`.

### 2. Your mod's `build.gradle`

With the local Maven repository:

```groovy
repositories {
	mavenLocal()
}

dependencies {
	minecraft "com.mojang:minecraft:1.21.11"
	mappings loom.officialMojangMappings()            // Yarn works too: the API uses no Minecraft classes
	modImplementation "net.fabricmc:fabric-loader:0.19.5"
	modImplementation "net.fabricmc.fabric-api:fabric-api:0.141.6+1.21.11"

	modCompileOnly "com.teoe.map:teoe_map:4.0.0+1.21.11"   // to compile
	modLocalRuntime "com.teoe.map:teoe_map:4.0.0+1.21.11"  // only in the development client, not in your jar
}
```

The published tEoE Map depends only on Fabric Loader and Fabric API, which your project already has. With the jar in
`libs/` only the two tEoE Map lines change:

```groovy
dependencies {
	// …
	modCompileOnly files("libs/teoe_map-4.0.0+1.21.11.jar")
	modLocalRuntime files("libs/teoe_map-4.0.0+1.21.11.jar")
}
```

- **`modCompileOnly`, not `modImplementation`:** tEoE Map must not end up inside your mod (no `include`); players
  install it themselves. `modLocalRuntime` loads it only in `./gradlew runClient`, so you can try your mod with the
  real map; remove it to try your mod without tEoE Map.
- **Loom remaps the jar** to your project's mappings (Mojmap or Yarn): the API contains no Minecraft classes, so
  nothing changes for your code.
- **Gradle and Java:** Loom runs Gradle on JDK 25; for 1.21.11 the code still targets Java 21
  (`options.release = 21`), like tEoE Map. Minecraft, Loader and Fabric API versions: the ones tEoE Map uses for the
  same Minecraft version, in [`versions/<minecraft>/gradle.properties`](versions/).

**Minecraft 26.1.2 and 26.2.** Since 26.1 Minecraft is not obfuscated: the `net.fabricmc.fabric-loom` plugin (1.19,
Gradle 9.8 or newer) instead of `fabric-loom-remap`, no `mappings`, configurations without `mod` (Loom remaps
nothing), Java 25. With the local Maven repository, for 26.2:

```groovy
dependencies {
	minecraft "com.mojang:minecraft:26.2"
	implementation "net.fabricmc:fabric-loader:0.20.1"
	implementation "net.fabricmc.fabric-api:fabric-api:0.161.0+26.2"

	compileOnly "com.teoe.map:teoe_map:4.0.0+26.2"   // to compile
	localRuntime "com.teoe.map:teoe_map:4.0.0+26.2"  // only in the development client
}

tasks.withType(JavaCompile).configureEach {
	it.options.release = 25
}
```

For 26.1.2 the versions change (`26.1.2`, Fabric API `0.155.3+26.1.2`, tEoE Map `4.0.0+26.1.2`). Your mod's
`fabric.mod.json` declares its Minecraft version (`"~26.2"`) and `"fabricloader": ">=0.20.1"`.

### 3. Your mod's `fabric.mod.json`

```json
{
  "schemaVersion": 1,
  "id": "example_mod",
  "version": "${version}",
  "environment": "client",
  "entrypoints": {
    "teoe_map": ["com.example.teoemap.ExamplePlugin"]
  },
  "depends": {
    "fabricloader": ">=0.19.5",
    "minecraft": "~1.21.11"
  },
  "suggests": {
    "teoe_map": "*"
  }
}
```

- `"suggests"`: tEoE Map is optional; without it the `teoe_map` entrypoint is not called and the plugin class is not
  loaded. With `"depends": {"teoe_map": "*"}` Fabric doesn't start the game without tEoE Map.
- Your mod id (`"id"`) is what tEoE Map binds your checkpoints and pins to: don't change it, or the ones already created
  won't be "yours" anymore.

### 4. Optional tEoE Map without the entrypoint

If you use `TeoeMapApi.forMod` instead of the entrypoint, keep **every** reference to the API in a separate class and
touch it only when tEoE Map is there: this way, without tEoE Map, the JVM never tries to load `com.teoe.map.api`
(otherwise `NoClassDefFoundError`).

```java
// In your mod: no import of com.teoe.map.api here.
public final class MyMod implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		if (FabricLoader.getInstance().isModLoaded("teoe_map")) {
			// forMod throws IllegalStateException before tEoE Map has finished starting: call it later,
			// for example when joining a world.
			ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> TeoeMapBridge.onJoin());
		}
	}
}

// Only this class imports the API.
final class TeoeMapBridge {
	static void onJoin() {
		TeoeMapApi api = TeoeMapApi.forMod("example_mod");
		// …
	}
}
```

With the entrypoint this is not needed: tEoE Map calls the plugin only when it is installed.

### 5. Trying it

`./gradlew runClient` with `modLocalRuntime` starts the game with your mod and tEoE Map. To see what the API does
without writing code there is tEoE Map's debug command `/teoemap api …` (see
[the end of this page](#trying-it-without-a-mod)), enabled by adding the JVM option in `build.gradle`:

```groovy
loom {
	runs {
		client {
			vmArg "-Dteoe_map.debugCommands=true"
		}
	}
}
```

In the real game, put your mod's jar in the `mods` folder next to tEoE Map's (and Fabric API, which tEoE Map requires).

## Common rules

- **Threads:** reads can be done from any thread (they return immutable snapshots). **Changes only from the client's
  main thread**, otherwise `IllegalStateException` (tEoE Map doesn't move them by itself). Every listener is called on
  the main thread.
- **Session:** a session goes from joining a server or world to leaving it (`api.session()`, `onSessionStart`,
  `onSessionEnd`; `SessionInfo.worldId()` is the name of the data folder, e.g. `play.example.org_25565` or
  `sp_new_world`). Without a session, reads return empty lists and `Optional`s and `false`; changes throw
  `IllegalStateException`, except `navigation().resume()` and `navigation().followTrail()`, which return
  `NO_SESSION`.
- **Silent:** API calls show no toasts and no messages in chat or in the action bar: refusals come back as results
  (`ResumeResult`, `FollowResult`, `boolean`) or exceptions. The navigation's own messages (for example "queue
  finished") stay.
- **Listeners:** every `on…` returns a `Subscription`; `close()` removes the listener (calling it again does nothing).
  Listeners stay registered in later sessions too. An exception in a listener is logged (at most once a minute per
  listener) and stops neither the other listeners nor tEoE Map.
- **Invalid arguments** (dimension without a queue, turns or distances out of range, area too large, empty name,
  coordinates outside the world, invalid icon id): `IllegalArgumentException` with a message.
- **Enum compatibility:** `ChunkState`, `NavAction.Kind`, `ResumeResult` and `FollowResult` may get new constants in
  future versions: a `switch` must have a `default` branch.

## Checkpoints (`api.checkpoints()`)

| Method | What it does |
|---|---|
| `all()`, `in(dim)`, `get(id)` | All checkpoints (the player's and every mod's), those of a dimension, one by id |
| `own()`, `isMine(c)` | Your mod's checkpoints |
| `loaded()` | Completes (on the main thread) when the session's checkpoints have been read from disk: before that, the lists may be incomplete |
| `add(dim, x, z, name, argb)` | Creates a checkpoint of your mod (name up to 64 characters, color `0xAARRGGBB`) |
| `update(id, name, argb, x, z)` | Changes name, color and position of one of your checkpoints (the dimension doesn't change: delete and create again) |
| `remove(id)`, `removeAllOwn()` | Deletes one of your checkpoints (`false` if it isn't there) or all of them |
| `onChange(listener)` | After every change, also by the player and other mods, and when loading ends |

**Ownership:** every checkpoint created with `add` remembers your mod id (`MapCheckpoint.source()`, saved in the
checkpoints file; `null` = created by the player). A mod reads every checkpoint but edits and deletes **only its own**:
`update` and `remove` on a checkpoint of another mod or of the player throw `IllegalArgumentException`. The player, from
the map, can edit and delete every checkpoint, yours included (when edited they stay yours).

Changes made before `loaded()` are merged with the data read from disk. A tEoE Map version older than this API, if it
rewrites the file, loses the ownership of the checkpoints (they become the player's).

## Pins (`api.pins()`)

A pin is a position marked on the map, simpler than a checkpoint: no name or color, but an **icon** chosen by your mod
(a portal, a chest for stashes…) and an optional tooltip text. The player places their own with Ctrl + middle click
(tEoE Map's flag); mods provide the icons.

| Method | What it does |
|---|---|
| `all()`, `in(dim)`, `get(id)` | All pins (the player's and every mod's), those of a dimension, one by id |
| `in(dim, area)` | The pins of a dimension in the chunks of an area (`ChunkArea`, bounds included), from the map's spatial index: cheap even with tens of thousands of pins |
| `own()`, `isMine(p)` | Your mod's pins |
| `loaded()` | Completes (on the main thread) when the session's pins have been read from disk: before that, the lists may be incomplete |
| `add(dim, x, z, icon, label)`, `add(dim, x, z, icon, label, worldSize)` | Places a pin of your mod → `MapPin`; without `worldSize` the same size at every zoom |
| `addAll(requests)` | Places many pins at once (`PinRequest(dim, x, z, icon, label)` or `PinRequest(dim, x, z, icon, label, worldSize)`), with **one** notification and one disk write → the `MapPin`s in the order of the requests. All or nothing |
| `update(id, x, z, icon, label)`, `update(id, x, z, icon, label, worldSize)` | Changes position, icon and text (and size) of one of your pins; without `worldSize` the size stays the same (the dimension doesn't change: remove and add again) |
| `remove(id)`, `removeAll(ids)`, `removeAllOwn()` | Removes one of your pins (`false` if it isn't there), many at once (all or nothing), all of yours |
| `onChange(listener)` | After every change, also by the player and other mods, and when loading ends; only once for `addAll`, `removeAll` and `removeAllOwn` |

- **Icon:** `icon` is the id of a texture in the form `namespace:path`, which you put in your mod's jar:
  `"example_mod:textures/pin/portal.png"` is the file `assets/example_mod/textures/pin/portal.png`. The rules are those
  of Minecraft resource ids (lowercase letters, digits and `_ - .`, plus `/` in the path); an invalid id →
  `IllegalArgumentException`. The texture must be a **square PNG from 8 × 8 to 64 × 64 px**; it is drawn up to
  12 × 12 GUI pixels without smoothing (pixel art: 16 × 16 is the natural choice), **centered on the block**, with a
  1 px shadow. A pin with a size in the world (below) shrinks with the map when zoomed out: the icon should stay
  recognizable at a few pixels (simple shapes, strong colors). If the texture is missing or invalid (mod removed, wrong
  file) the pin is drawn with the flag and a warning goes to the log, once per icon. `icon = null` → tEoE Map's flag,
  with the tip of the pole on the block. Minecraft's textures work too (`"minecraft:textures/item/ender_eye.png"`).
- **Size** (`worldSize`): the largest side of the icon **in the world**, in blocks of the pin's dimension (at least 1,
  otherwise `IllegalArgumentException`). On screen the icon is as large as `worldSize` blocks, at most 12 GUI pixels:
  zooming out, once `worldSize` blocks are smaller than 12 px the pin shrinks with the map, and below half a pixel it
  is neither drawn nor clickable. Meant for "local" pins (a chest, an entrance) that shouldn't cover the map from far
  away. With `PinApi.UNLIMITED_SIZE` (the **default**, also for the player's pins) the pin stays 12 px at every zoom:
  for positions to see at all times (a base, an important portal). For example with `worldSize` = 48 the pin is 12 px
  down to the map's default zoom (4 px per chunk), 6 px at 2 px per chunk, and disappears below 1/6 px per chunk; with
  1000 it is full size down to ~0.2 px per chunk. `MapPin.worldSize()` and `unlimitedSize()` read it. Far away, two
  pins closer than 6 px thin out (the most recent is drawn) whatever their size; a pin too small to be seen there
  doesn't hide the others.
- **Text:** `label` is the first line of the tooltip (without it, "Pin"); trimmed and at most 64 characters (longer is
  cut, empty = none). The tooltip also shows the coordinates and "Pin by *your mod's name*" (the name from
  `fabric.mod.json`).
- **Limits:** at most `PinApi.MAX_PINS_PER_MOD` = 20,000 pins per mod: beyond that, `add` and `addAll` throw
  `IllegalStateException` without placing anything. Coordinates in blocks of the pin's dimension, within ±30,000,000
  (`PinApi.MAX_COORDINATE`).
- **Cost:** for many pins use `addAll` (20,000 pins in ~25 ms, one notification). Repeated `add` calls are fine too
  (~6 µs each with 20,000 pins), but each call notifies the listeners of every mod. Disk writes are grouped: one second
  after the last change.

### Where to put the icons

tEoE Map looks for icons in the resources loaded by the game, the way Minecraft looks for its textures (not in a folder
on disk): `"<namespace>:<path>"` is the file `assets/<namespace>/<path>` in the mods' jars, in Minecraft itself and in
the active resource packs, which take precedence.

**In your mod** the texture goes in the project resources, under your mod id:

```
src/main/resources/assets/example_mod/textures/pin/portal.png   →   "example_mod:textures/pin/portal.png"
```

Gradle puts it in the jar. The path after `assets/<mod id>/` is free (`textures/pin/` is just a convention).

**Without a mod** (to try an icon or to replace one) a resource pack in the game's `resourcepacks` folder is enough:

```
resourcepacks/pin-icons/
  pack.mcmeta
  assets/icons/textures/pin/portal.png                            →   "icons:textures/pin/portal.png"
```

with this `pack.mcmeta` (75, 84 and 88 are the resource formats of 1.21.11, 26.1.2 and 26.2: the same pack works for
all three):

```json
{
  "pack": {
    "description": "Pin icons",
    "min_format": 75,
    "max_format": 88
  }
}
```

Enable the pack in *Options → Resource Packs* and try it with `/teoemap api pin add icons:textures/pin/portal.png`
(debug commands, [at the end](#trying-it-without-a-mod)). A resource pack with the same path as a mod
(`assets/example_mod/textures/pin/portal.png`) replaces its icon.

- Folder and file names in lowercase only, with digits and `_ - .`: no spaces or capitals, otherwise the id is rejected
  (`IllegalArgumentException`).
- Square PNG from 8 × 8 to 64 × 64 px (16 × 16 is best), otherwise the flag.
- Each icon is read **once**, the first time it is drawn, and stays in memory while the client is open: a file added or
  changed with the game open (also by changing resource packs) shows up after a client restart.

**Ownership:** every pin remembers the mod id of the mod that placed it (`MapPin.source()`, saved in the pins file;
`null` = placed by the player). A mod reads every pin but edits and removes **only its own**: `update`, `remove` and
`removeAll` with a pin of another mod or of the player throw `IllegalArgumentException` (`removeAll` without removing
anything). The player, from the map (middle click or *Remove the pin*), can remove **every** pin, yours included: you
learn it from `onChange`.

**Persistence:** pins are saved on disk with the player's and stay in later sessions (also after a restart), until your
mod or the player removes them: don't place them again at every join (check first with `own()` or `in(dim, area)`,
after `loaded()`). Changes made before `loaded()` are merged with the data read from disk.

```java
// Marks a portal with your mod's icon, unless one of yours is already nearby (main thread, in a session).
PinApi pins = api.pins();
boolean known = pins.in(dim, ChunkArea.around(x >> 4, z >> 4, 1)).stream().anyMatch(pins::isMine);
if (!known) {
	pins.add(dim, x, z, "example_mod:textures/pin/portal.png", "Portal");
}
```

## Navigation queues (`api.navigation()`)

Every world has one queue for the Overworld, the Nether and the End (custom dimensions have none) and a single state,
**running** or **paused**. While running, the queue of the player's dimension is executed; the others wait for the
player to enter their dimension. In the Nether goals are reached with tEoE Map's elytra pilot; in the Overworld and the
End tEoE Map turns the player's view towards the goal and the player flies.

**Full freedom:** a mod sees and changes every action, also those queued by the player or by other mods. Every action
(`NavAction`) has a stable UUID, also after a restart; `position()` is its place in the queue (0 = head, the one being
executed), `goals()` the goals from first to last and `index()` the current goal.

| Method | What it does |
|---|---|
| `tasks(dim)`, `task(id)`, `isRunning()`, `hasQueue(dim)` | Reads |
| `addGoal(dim, x, z[, label])` | A goal at the end of the queue (like *Go here*) |
| `finishAt(dim, x, z)` | *Finish here*: once the goal is reached, pause and **disconnect from the server** |
| `spiral(dim, x, z, turns, gapChunks)` | A spiral (turns 1..100, gap 1..64 chunks; also in the End, which threw `IllegalArgumentException` up to 2.0.0) |
| `scanArea(dim, area, gapChunks)` | The row scan of an area (Overworld and End only; starts from the corner nearest to the player) |
| `scanNetherTrails(netherArea)` | The trails of old chunks of a Nether area, flown ×8 in the Overworld queue (with tEoE Map's settings). Returns a `CompletableFuture<UUID>`: reading and planning run in the background; it fails if there are no trails, if a scan is already running or if the session ends; with the *Skip areas already loaded in OW* setting also if the trails are all loaded already or there are too many tiles to read |
| `followTrail()` | Starts the trail follower in the queue of the player's dimension (Overworld or Nether), only if the queue is empty (`QUEUE_NOT_EMPTY` otherwise): the navigator computes the first goal from the player's position → `FollowResult` |
| `cancel(id)`, `skipGoal(id)`, `removeGoal(id, i)`, `clear(dim)` | Removes an action, skips its current goal (an action with a single goal is removed), removes a goal, empties a queue |
| `pause()`, `resume()` | Pause (`true` if it was running); resume like the *pause/resume* key: only if the queue of the player's dimension is not empty → `ResumeResult` |
| `onChange(listener)` | After every change of a queue (progress included) and at every pause or resume |

**Labels on screen:** tEoE Map shows goal labels (tooltips, confirmations, messages) with the **first two integers**
written like every other coordinate on screen: with a dot every three digits, in every language ("Base 12000 -3400
level 3000" → "Base 12.000 -3.400 level 3000"), or replaced by `???` with the player's *Hide coordinates* setting
("Base ??? ??? level 3000"). This also applies to the label you pass to `addGoal`. The saved label doesn't change and
`NavAction.label()` returns it as it is.

Coordinates are in blocks of the queue's dimension. Queuing doesn't start anything by itself: while the navigation is
running an action in the queue of the player's dimension starts when it reaches the head; while paused it needs
`resume()` (or the player's key). If your mod empties the running queue, the navigation pauses as when the player does
it. The trail follower stops if anyone queues into its queue.

When the last goal of the queue is reached the navigation pauses and, if it had been running for at least the time in
the player's settings (15 minutes by default), the player is **disconnected from the server** as with `finishAt`. A mod
that feeds the queue one goal at a time should add the next goal before the last one is reached.

When joining a world the queues are read from disk asynchronously: queuing in the meantime works (the new actions end
up after the ones read), while `cancel`, `skipGoal`, `removeGoal`, `clear` and `pause` throw `IllegalStateException`
until the queues are loaded (and `resume` returns `NO_SESSION`). `onChange` is also called when loading ends.

## Chunk classification (`api.chunks()`)

On the map **the first classification** of a chunk **wins**, forever; the only later change is `OLD` → `SOFT_OLD` in
the Nether (an old chunk recently loaded by someone else).

| Method | What it does |
|---|---|
| `onClassified(listener)` | Every chunk classified when it arrives from the server, in every dimension: `ChunkClassified(dim, cx, cz, verdict, firstOnMap)` |
| `onReclassified(listener)` | Every later change: `ChunkReclassified(dim, cx, cz, from, to)` |
| `stateAt(dim, cx, cz)` | The saved state, from in-memory data only (no disk read): empty if the data of that area isn't in memory, `UNKNOWN` if it is in memory and the chunk isn't classified |
| `query(dim, area)` | The saved states of an area up to 1024 × 1024 chunks, read from disk in the background → `CompletableFuture<ChunkGrid>`, completed on the main thread |

- `verdict` is the classifier's result for that arrival, even when the map keeps the state of an earlier time;
  `firstOnMap` says whether this classification wrote the cell. **Limit:** if the saved data of that area wasn't in
  memory yet, `firstOnMap` can be `true` and the write be undone shortly after, when the data arrives from disk. Read
  the saved state with `stateAt` or `query`.
- No events for chunks the server is still updating, nor for chunks the client already has.
- **Cost:** when joining a world thousands of events per second arrive. The listener must be fast (a counter, adding to
  a queue) and move heavy work to its own thread.

## Complete example

In every session it creates its own "Spawn" checkpoint (only once), queues a goal to the spawn if the Overworld queue is
empty and counts the classified NEW chunks, logged when leaving. It marks portals with a pin and the mod's icon
(`markPortal`, to call from the mod's code, for example when the player goes through a portal) and keeps count of its
pins, also when the player removes one from the map.

```java
package com.example.teoemap;

import com.teoe.map.api.ChunkArea;
import com.teoe.map.api.ChunkState;
import com.teoe.map.api.MapCheckpoint;
import com.teoe.map.api.MapDimension;
import com.teoe.map.api.SessionInfo;
import com.teoe.map.api.Subscription;
import com.teoe.map.api.TeoeMapApi;
import com.teoe.map.api.TeoeMapPlugin;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ExamplePlugin implements TeoeMapPlugin {
	private static final Logger LOGGER = LoggerFactory.getLogger("example");
	/** The portal icon: {@code assets/example_mod/textures/pin/portal.png} in the mod's jar (16 × 16). */
	private static final String PORTAL_ICON = "example_mod:textures/pin/portal.png";

	private TeoeMapApi api;
	private @Nullable Subscription counter;
	private int newChunks;
	private int portals;

	@Override
	public void onInitialize(TeoeMapApi api) {
		this.api = api;
		api.onSessionStart(this::onJoin);
		api.onSessionEnd(this::onLeave);
		// After every change to the pins, also by the player (who can remove ours from the map), and when loading ends.
		api.pins().onChange(() -> portals = api.pins().own().size());
	}

	/** Main thread, when joining a server or world. */
	private void onJoin(SessionInfo session) {
		newChunks = 0;
		// Events arrive on the main thread, thousands of them at login: the listener only counts.
		counter = api.chunks().onClassified(e -> {
			if (e.verdict() == ChunkState.NEW) {
				newChunks++;
			}
		});
		// Checkpoints are read from disk in the background: wait for loading (it completes on the main thread).
		api.checkpoints().loaded().thenRun(this::markSpawn);
	}

	private void markSpawn() {
		boolean hasSpawn = api.checkpoints().own().stream().map(MapCheckpoint::name).anyMatch("Spawn"::equals);
		if (!hasSpawn) {
			api.checkpoints().add(MapDimension.OVERWORLD, 0, 0, "Spawn", 0xFFFFD54F);
		}
		if (api.navigation().tasks(MapDimension.OVERWORLD).isEmpty()) {
			api.navigation().addGoal(MapDimension.OVERWORLD, 0, 0, "Back to spawn");
		}
	}

	/**
	 * Marks a portal in {@code dim} (for example when the player goes through one), unless one of ours is already
	 * nearby. Main thread, in a session. Pins stay saved in later sessions.
	 */
	public void markPortal(MapDimension dim, int x, int z) {
		// in(dim, area) uses the map's index: cheap even with thousands of pins.
		boolean known = api.pins().in(dim, ChunkArea.around(x >> 4, z >> 4, 1)).stream().anyMatch(api.pins()::isMine);
		if (!known) {
			api.pins().add(dim, x, z, PORTAL_ICON, "Portal");
		}
	}

	/** Main thread, when leaving. */
	private void onLeave(SessionInfo session) {
		if (counter != null) {
			counter.close();
			counter = null;
		}
		LOGGER.info("{}: {} NEW chunks in this session", session.worldId(), newChunks);
	}

	/** The NEW chunks of the current session. */
	public int newChunks() {
		return newChunks;
	}

	/** The portals marked by this mod. */
	public int portals() {
		return portals;
	}
}
```

tEoE Map's own tests run this same file on the API with a fake session.

## Trying it without a mod

The debug command `/teoemap api …` (available only when the game is started with `-Dteoe_map.debugCommands=true`) uses
the API with the mod id `teoemap_debug`: `checkpoint add <name>`, `checkpoint list`, `checkpoint removeown`,
`pin add [icon]`, `pin list`, `pin removeown`, `pin fill <n> <radius> [icon]` (n random pins around the player with a
single `addAll`), `pin size <blocks> add|fill …` (the same with a size in the world), `goal <x> <z>`, `cancel <uuid>`,
`pause`, `resume`, `events on|off` (counts in the log every 5 s), `query <radius>`.

## License

The package `com.teoe.map.api` is under the **GNU LGPL-3.0-or-later** ([`LICENSE-LGPL`](LICENSE-LGPL)); the rest of
tEoE Map is under the GNU GPL-3.0-or-later ([`LICENSE`](LICENSE)). The examples on this page (`ExamplePlugin`, the
`build.gradle` and `fabric.mod.json` snippets) are dedicated to the public domain under
[CC0-1.0](https://creativecommons.org/publicdomain/zero/1.0/): copy them into your mod freely, whatever its license.
