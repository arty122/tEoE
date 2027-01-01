# tEoE Map — the Eye of Everything

A client-side Fabric mod that helps you **find bases** on anarchy servers.

It is meant to be minimal and efficient: it gathers and processes only the information that matters for base hunting,
while still offering useful tools: a built-in trail follower, an overlay view that shows the Overworld on top of the
Nether at the ×8 scale, a general navigation and automation system, and a few graphical extras such as drawings, pins
and checkpoints.

Supported versions:

- Minecraft **1.21.11**, **26.1.2** and **26.2**. The source code in this repository covers all of them from a single
  tree, with [Stonecutter](https://stonecutter.kikugie.dev).

## Contents

- [Installation](#installation)
- [Getting started](#getting-started)
- [How to read the map](#how-to-read-the-map)
- [Features](#features)
- [Configuration](#configuration)
- [For developers](#for-developers)
- [License](#license)

## Installation

Download the jar for your Minecraft version from the latest release and put it in the `mods` folder, together with:

| Minecraft | Fabric Loader | Fabric API | Java |
|---|---|---|---|
| 1.21.11 | 0.19.5 or newer | for 1.21.11 | 21 |
| 26.1.2 | 0.20.1 or newer | for 26.1.2 | 25 |
| 26.2 | 0.20.1 or newer | for 26.2 | 25 |

Optional:

- **Baritone**: not needed, since the Nether elytra pilot is part of the mod, but if Baritone is installed you can let
  it fly instead (*Elytra engine*, see [Configuration](#elytra-engine)).

The mod keeps its data in the game folder:

| Path | Content |
|---|---|
| `teoe_map/<world>/` | the map of each server or world, checkpoints, pins, drawings, hidden areas (`hidden-areas.json`), mapped areas (`mapped-areas.json`), navigation queues, [statistics](#statistics) (`stats.json`, `chunk-counts.bin`) |
| `teoe_map/session.lock` | an empty file that keeps two clients from writing the map at the same time (see below); don't delete it |
| `config/teoe_map.json` | settings |
| `config/teoe_map_console.p12` | certificate and private key of the [web console](#web-console), created the first time it opens; don't share it |
| `config/teoe_map_highways.json` | highway lines (see [Highways file](#highways-file)) |
| `screenshots/teoe_map/` | screenshots |

**Two clients on the same game folder.** Only one Minecraft client at a time can use the `teoe_map` folder: the first
one to join a world takes it and keeps it until it closes (also after a crash, the system frees it). A second client
opened on the same `.minecraft` (for example the same launcher instance started twice) plays normally, but the mod
saves nothing there: a chat message says so at every join, the minimap isn't shown and the map key doesn't open the
map but shows the reason in the action bar. Close the other client and rejoin the world to use the map again, with everything
the first client saved. Separate launcher instances have separate game folders and don't affect each other.

## Getting started

### Keys

Once the mod is installed you can use it right away with these default keys, which you can change in *Options →
Controls → Key Binds* under **tEoE Map**:

| Key | Action |
|---|---|
| `M` | Open/close map |
| `V` | Next map view (Overworld, Nether, Overlay OW+Nether, End) |
| `C` | Navigation: pause/resume |

With the map open you can use these buttons:

- **Lock**: keeps the camera on the player while you move.
- **View**: the letter of the current view (`O` Overworld, `N` Nether, `E` End, `+` overlay, `C` custom dimension);
  click for the next one, like `V`.
- **Navigation**: pause and resume the navigation, like `C`.
- **Options** (gear): opens the settings; closing them brings the map back.
- **Map editing mode** (pencil): [drawings](#drawings) and [mapped areas](#mapped-areas).
- **Goal Manager** (flag): reorder, add and delete the goals of your queues (see [Goal Manager](#goal-manager)).
- **Statistics** (bars): the numbers of the current world (see [Statistics](#statistics)).

### Mouse on the map

| Input | What it does |
|---|---|
| Right click | Opens the actions menu |
| Middle click | Shortcut for *Go here*; on a queued goal, removes it (*Skip this goal*) |
| Shift + middle click | Shortcut for *Spiral from here*; on a queued goal, removes its whole action (*Cancel this action*) |
| Ctrl + middle click | Shortcut for adding a pin |
| Shift + drag | Selects an area |
| Ctrl + click | Adds a corner of a custom selection; Ctrl + right click removes the last corner |

### Commands

| Command | What it does |
|---|---|
| `/teoemap debug` | Shows or hides the debug overlay: zoom level, map frame time, visible and loading tiles, cache, memory |
| `/teoemap elytra dump [radius]` | Writes a snapshot of the Nether elytra pilot to `teoe_map/diagnostics/` in the game folder, to attach to a bug report; `radius` (0–8, default 4) is the size of the block cube around you that it records |
| `/teoemap show <name>` | Shows a [hidden area](#hidden-areas) again (suggests the hidden ones) |
| `/teoemap hide <name>` | Hides a shown area again (suggests the shown ones) |
| `/teoemap delete <name>` | Deletes a hidden area for good, without asking: its chunks are visible again (suggests all of them) |

## How to read the map

Each cell you see is one chunk, colored by its state. The colors below are the defaults; the ones of the first four
states can be changed in the *Colors* tab of the settings.

| State | Default color | Meaning |
|---|---|---|
| **New** | red | Generated when it was sent to you: no player had loaded it before. |
| **Old** | green | It already existed: some player loaded it before you. |
| **Old (pre-1.12)** | yellow | Old terrain generated by an old version of Minecraft (before the 1.16 Nether update and the 1.17/1.18 cave update). On old servers these are the oldest parts of the world. |
| **Old (recently loaded)** | blue | Nether only: an old chunk where liquids were still flowing when you arrived, so someone loaded it not long ago. |
| **Presumed old / old (pre-1.12) / new** | teal / orange / magenta | Only while a *Load the Nether trails in the OW* action is queued: never-seen chunks filled in from their neighbours (see [Fill the trail gaps](#fill-the-trail-gaps)). Never saved. |

**Views.** The Overworld, the Nether and the End each have their own view. The **Overlay OW+Nether** view draws the
Nether scaled ×8 under the Overworld, with the Overworld chunks as smaller squares on top. Switching view keeps the
same place of the world at the same scale (in the Nether view a chunk is 8 times bigger), so you can compare the views;
the End and custom dimensions keep their own position. Opening the map centers it on you, with the zoom you left. The
minimap uses the same scale.

**Players.** You are the white arrow, pointing where you look. With
[sharing between instances](#sharing-between-instances), the players of the other instances are orange arrows with
their name above.

## Features

- **Map and minimap** of every chunk you have seen, with Overworld, Nether, End and overlay views.
- **Checkpoints**: named, colored markers (*Create checkpoint* from the right-click menu), editable and deletable from
  their menu.
- **Pins**: quick flags with no name, `Ctrl + middle click` to add and `middle click` to remove. Other mods can add pins
  with their own icons (see [API.md](API.md)).
- **Navigation queues**, one per dimension, saved per world: you place goals on the map and, once you start the
  navigator (`C`), it reaches them in order. The goal types are:
  - *Go here*: the basic goal, the navigator just takes you there. *Spiral from here*, *Load the area* and *Load the
    Nether trails in the OW* place several *Go here* goals in specific patterns.
  - *Finish here*: when it is reached, the navigation pauses and you are disconnected from the server.
  - *Follow the trail*: from the old chunks you loaded recently, it works out where to go and follows a trail by itself
    (see [Trail follower](#trail-follower)).

  When the last goal of the queue is reached, the navigation pauses. If it had been running for at least 15 minutes
  (*Disconnect when the queue ends after*, 1–1440 minutes), you are also **disconnected from the server**, as with
  *Finish here*, even in flight. It can't be turned off, only delayed. Pausing restarts the count; changing dimension,
  dying or being kicked doesn't, and the time spent out of the world isn't counted. Emptying the queue yourself never
  disconnects you.

  The navigator behaves differently depending on where you are:
  - In the **Nether** goals are flown by the **elytra pilot**, with path finding ported from Baritone, automatic
    takeoff, fireworks, elytra swap and emergency landing.
  - In the **Overworld** and the **End** the mod turns your view towards the goal and you do the flying.
- <a name="goal-manager"></a>**Goal Manager** (flag button): a mode to edit the queues of the view you are in.
  - The **list** shows the actions in order. Drag a row to move it; the `×`, or `Delete` over the row, cancels it; a
    double click centers the map on its goal. Click a row to choose where new actions go: right after it. Click it again
    to go back to the end of the queue, or click *At the start* to put them before everything.
  - The **tools** are the actions of the right-click menu. With *Go here*, *Finish here*, *Spiral* and *Follow the trail*
    a preview follows the cursor and each left click places one; with the spiral, `Ctrl` + wheel changes the number of
    turns. *Load the area*, *Load the Nether trails in the OW* and *Delete goals* start as soon as you select an area
    (`Shift + drag` or `Ctrl + click`).
  - *Delete goals* removes only the goals inside the area, not whole actions, from the queues shown by the view. It can't
    be undone.
  - *Follow the trail* is always the last action: anything added or moved after it removes it.
  - With [sharing](#sharing-between-instances) on, the **players** of the linked instances are listed above the queue.
    Click one to work on their queues instead of yours, with the same tools and clicks (see
    [Goals for the other instances](#goals-other-instances)), and to center the map on that player. If the view doesn't
    show their dimension, the map switches to the view that does.
  - While the Goal Manager is on, the right-click menus (point and area) have only the navigation entries.
  - The **Pause / Resume** button above the list stops and restarts the navigation of the queues you are looking at, like
    `C`.
  - `Esc` goes back one step at a time: tool, Goal Manager, map.
- **Highways**: thin lines on the map and minimap for the axes and the diagonals of every
  dimension, plus your own lines from `config/teoe_map_highways.json` (see [Highways file](#highways-file)).
- <a name="drawings"></a>**Drawings** (*Map editing mode* button): segments, infinite lines, rectangles and circles on the
  chunk grid, two clicks each; between the clicks you can drag the map. Right click a shape to change its color, width or fill, or to delete it. Shapes are saved per
  world, and each view has its own: a shape drawn in the Overlay is shown only in the Overlay, one drawn in the
  Overworld view only there (the minimap shows the shapes of the view it shows). *Edit* can also move a shape to
  another view (Overworld, Nether or Overlay; shapes in the End and in custom dimensions stay where they are): it
  keeps its place in the world (×8 or ÷8 between Overworld and Nether, so a shape moved to the Nether loses detail
  below 8 chunks) and disappears from the view you are in. A line shorter than one Nether cell can't be moved to the
  Nether.
- <a name="mapped-areas"></a>**Mapped areas** (*Map editing mode* button): the chunks of the Overworld and the End
  you want to map with their blocks. Choose *Mapped area: rectangle* and click two opposite corners; you can drag the map in between. It works in
  the Overworld, End and Overlay views. The areas are shown only in this mode, below the drawings: right click one to
  delete it. Deleting an area loses the blocks saved for the chunks that no other area covers; the new/old state of
  the chunks never changes. Areas are saved per world in `teoe_map/<world>/mapped-areas.json`.
  Chunks inside an area are drawn block by block from above, with the colors and shading of a Minecraft map, as soon as
  your client receives them: chunks you explored before creating the area keep their normal cell until you pass by
  again. Passing by again also updates the blocks. New chunks have a veil in your *new chunks* color (half its opacity),
  old ones have none. In the Overlay they are drawn at full size over the Nether, whatever the size of the Overworld
  cells. Zooming out, blocks lose detail but stay visible down to 4 × 4 chunks per screen pixel; from 8 × 8 the map
  shows only cells. A screenshot of an area with mapped chunks shows their blocks too, 1 pixel per block; if the image
  would be over 32768 pixels per side it uses fewer pixels, with the same limit of 4 × 4 chunks per pixel for the blocks
  (see [Screenshot detail](#screenshot-detail)).
- **Styles** (setting, *Style* in the *Visuals* group of the *Map* tab), for the map and the minimap. *Dimensions*, the
  default: every view has its own colors and backdrop, with contour lines in the Overworld, embers in the Nether and stars
  in the End. *Atlas*: leather, gold and verdigris in every view. *Classic*: the plain look of the previous versions.
  With *Animations* on, the backdrop of the open map slowly shifts, the stars of the End twinkle and newly discovered
  chunks glow for a moment. The first two also show a scale in the bottom bar and the cardinal points on the minimap. The
  colors of the chunks and the mod's screenshots don't change with the style.
- **Hide coordinates** (setting): every coordinate shown by the map becomes `???`, for streaming or recording. The scale
  and the detail level (`L1`) in the bottom bar are hidden too.
  *Copy coordinates* still copies the real ones. F3, other mods and old chat messages are not hidden.
- <a name="hidden-areas"></a>**Hidden areas**, for screenshots and screen sharing (your base, for example): select an
  area (`Shift + drag` or `Ctrl + click`), choose *Hide area* and give it a name (letters, digits, `_ - .`, up to 32,
  unique in the world whatever the case). From then on the map, the minimap and the mod's screenshots no longer show,
  inside the area, the chunks, the presumed trail cells, the checkpoints and the pins (also those of other mods).
  Overworld and Nether are linked: an Overworld area also hides the Nether chunks above it (÷8), a Nether area the
  Overworld chunks below it (×8). Zoomed out, a whole map cell that touches the area is hidden, so the hole can be a
  bit larger than the area. Only the drawing changes: chunks inside are still classified and saved, the API still
  sees them, and drawings, navigation goals, the player arrow, highways and the grid stay visible. Nothing marks
  where the area is. Use `/teoemap show`, `hide` and `delete` (see [Commands](#commands)) to manage the areas; they
  are saved per world in `teoe_map/<world>/hidden-areas.json`.
- **Import from XaeroPlus**: adds the chunks XaeroPlus already classified (see
  [Import from XaeroPlus](#import-from-xaeroplus)).
- **Sharing between instances**: several instances of the mod on the same server, on one PC or on the LAN, see each
  other's chunks and players in real time (see [Sharing between instances](#sharing-between-instances)).
- **Web console**: the map and the linked players in a browser, also from a phone on the LAN, to
  command the navigation queues of your players (see [Web console](#web-console)).
- <a name="statistics"></a>**Statistics** (bars button): the numbers of the current world, separate for every server or
  world. Closing the screen brings the map back.
  - **Chunks**: the chunks on your map for each dimension (click one to see them by type) and the chunks drawn block by
    block inside [mapped areas](#mapped-areas). They are counted from the map files, so worlds you explored before this
    version are right too, and chunks received through [sharing](#sharing-between-instances) or
    [imported from XaeroPlus](#import-from-xaeroplus) are included. The first count runs in the background and
    can take a while on a large map; the counts are then saved in `teoe_map/<world>/chunk-counts.bin` and only the
    parts of the map that changed are counted again. You can delete that file: everything is counted again.
  - **Navigation**: goals added and reached. Every point of a spiral or of an area counts as one; skipped goals are not
    reached. The goals of the trail follower are on their own row, created / reached.
  - **Flight**: distance flown with the elytra pilot and by you towards a goal, the part of it made following a trail,
    flight time, longest uninterrupted flight and setbacks. Distances are horizontal, in blocks of the dimension you are
    in.
  - Navigation and flight are counted from the date shown under the title, and saved in `teoe_map/<world>/stats.json`.
- **API** for other client mods (see [For developers](#api)).

## Configuration

The settings open from the gear button of the map. Every option has a short tooltip on its name; this section explains
the ones that need more than that.

### Screenshot detail

*Full quality screenshots* (on by default, *Map* tab) chooses how much detail an area screenshot has:

- **On**: the most detail possible, whatever the zoom: 1 pixel per block if the area has mapped chunks, otherwise 1 pixel
  per chunk.
- **Off**: the detail you see on the map at that moment. Zoom out before taking the screenshot of a very large area to
  get a smaller file in less time; zoom in to see the blocks of the mapped chunks.

In both cases an image never has more than 32768 pixels per side: larger areas use fewer pixels per chunk.

### Elytra engine

Who flies the Nether actions:

- **tEoE Map** (default): the mod's own pilot, with all the options of the *Elytra* group in the *Navigation* tab. It
  has three flight modes, see [Flight mode](#flight-mode).
- **Baritone**: Baritone's elytra process. Available only if Baritone is in the `mods` folder.

A new engine is used from the next start of the navigation: to switch while flying, pause and resume.

### Flight mode

- **Legit** (default): flies like a player, gliding and using fireworks. The one to use on servers with an anticheat.
- **Vanilla**: sets the speed directly towards the path, at *Flight speed*, without fireworks. The elytra stays open and
  wears out.
- **Packet**: like Vanilla, but opens and closes the elytra every tick, so it doesn't wear out.

With the mod's pilot, *Flight speed* is shown only in Vanilla and Packet, *Minimum fireworks before landing* and *Save
fireworks* only in Legit.

Anticheats notice Vanilla and Packet at once: use them only on servers without movement checks. In these two modes the
pilot waits in the air until the chunks ahead are loaded (*Distance from unloaded chunks* keeps it further away from
them), so a speed higher than the server can send chunks doesn't help.

In every mode, if the pilot stays in the same place in the air for about 15 seconds, for example because the server
doesn't send the chunks ahead or rejects the flight, it starts again from there; after three attempts the navigation is
paused.

### Trail follower

To start, the follower needs some trail chunks you have already seen (*Direction window*): fly a little along the trail
first. It has two navigators (the *Navigator* option): **Skeleton**, the default, and **Falena**, which is newer.

- **Skeleton** (default): looks at the shape of the trail around you and chooses the branch that best continues your
  flight, with the goal always beyond your render distance (*Goal distance*). A turn of the trail doesn't renew the
  current goal: the next one follows the new direction. **It doesn't detect the end of a trail**: with no trail around it keeps going straight and
  never disconnects, so stop it yourself.
- **Falena** (experimental): works out the direction and the width of the trail by touching its two edges, follows the
  outer edge in turns and goes back to the last good point when it loses the trail. In simulated flights it completed
  more trails than Skeleton, but it can still take the wrong way where narrow trails cross. Its goals are always beyond
  your render distance. It doesn't detect the end of a trail either: it keeps searching around, so stop it yourself.

### Nether trails in the Overworld

*Load the Nether trails in the OW* (on a selection in the overlay) estimates the direction of the trails in the
selection and plans an Overworld route across them every *Row gap* chunks. Related options in the *Navigation* tab
(the *Nether trail states* group and, for the others, the *Mirrorer* group):

- **Nether trail states**: which Nether chunks count as trail (none chosen: Old and Old (pre-1.12)). You can use it to
  follow only old or only pre-1.12 chunks; the default values are recommended.
- **Trail edge exclusion**: trail chunks this close to a new chunk are skipped, so the route stays on the middle of
  the trail.
- <a name="fill-the-trail-gaps"></a>**Fill the trail gaps** (on by default): before placing the goals, the mod guesses
  the state of the chunks that were never loaded. It finds the general direction of the trails in the selected area and
  marks each missing chunk as presumed new, presumed old or presumed old (pre-1.12). The guess is not 100% accurate, so
  presumed chunks are never saved to disk: they are shown only while the action is queued, and the chunks you actually
  load are classified as usual. Thanks to this you don't have to load the whole trail in the Nether for the *Mirrorer*
  to work well.
- **Skip areas already loaded in OW** (off by default): the route leaves out the stretches where the map already has
  Overworld chunks, and plans the rest. Useful to continue an interrupted scan. It is checked when the action is
  queued, not during the flight.

### Highways file

`config/teoe_map_highways.json` is created at the first start with the two axes and the two diagonals, from border to
border, in every dimension. To add a line, add an entry with its points. Points are in **Overworld blocks** when the
line is drawn in the Overworld too (the default): the Nether view divides them by 8, so the line stays on the same road
in both views (the default axes and diagonals reach ±3,750,000 in the Nether). A line drawn only in the Nether uses
Nether blocks, for example this ring:

```json
{"name": "Ring 1k", "dims": ["the_nether"], "points": [[-1000,-1000],[1000,-1000],[1000,1000],[-1000,1000],[-1000,-1000]], "color": "#C0FF8000"}
```

`dims` is optional (default: every dimension), `color` too (default: *Color* in the *Highways* group of the *Map* tab).
The file is read again when you join a world; if it is not valid, an error appears in chat and the file is left as it
is.

### Import from XaeroPlus

*Import from XaeroPlus…*, in the *Import* tab, adds to the map of the current world the chunks classified by XaeroPlus.
It reads the databases that XaeroPlus writes when *Save/Load … to Disk* is on. Select the Xaero folder of the world you
are in, `xaero/world-map/<world>/` (for example `Multiplayer_2b2t.org` on 2b2t). *Browse…* opens the system folder
dialog (on Linux it needs `zenity` or `kdialog`).

Chunks already on the tEoE map don't change: the import only fills empty cells. The import can be stopped at any time.

**Backup.** Before writing, the mod copies the map of the dimensions it will touch to
`teoe_map/<world>/backup/pre-import-<date>-<time>/<dimension>/`. To restore it, close the game and replace the
dimension folders in `teoe_map/<world>/` with the ones from the backup. The backup doesn't include `trail-log.bin` (the
trail follower's memory) or `blocks/` (the blocks of mapped areas): copy them over from the old folders to keep them.

### Sharing between instances

Several tEoE Map instances connected to the same server can share what they classify: the chunks loaded by one show
up on the map of the others in less than a second, and an instance that joins the server later receives what the
others collected in the meantime. Every instance keeps its own full copy of the map, so nothing is lost when one of
them closes. Only these are shared: chunks (old, new, pre-1.12 and the Nether's recently loaded ones), player
positions and what each player is doing (the current navigation action with its goal, the goals left, distance and
estimated time; the [web console](#web-console) shows it), and the complete navigation queues, with every goal of every
action. Whoever has the token can therefore see where your players are and all the destinations they have in their
queues, even the ones inside hidden areas. Checkpoints, pins, drawings and hidden areas stay on each instance. An
instance never adds the queues of the others to its own, but it can be told to add goals (see
[Goals for the other instances](#goals-other-instances)).

**Other players.** The players of the other instances on the same server show up on the map and on the minimap as
orange arrows with their name, a few times per second (your alts while they fly, for example). An arrow appears only
in the views that show that player's dimension: a player in the Nether is in the Nether view and in the overlay (×8),
not in the Overworld view. Hover over an arrow to see the name and coordinates (`???` with *Hide coordinates*). The
arrow of an instance that closes or leaves the server disappears within a few seconds. Like your own arrow, these
arrows are not hidden by hidden areas and are not in the screenshots of the mod.

<a name="goals-other-instances"></a>**Goals for the other instances.** With sharing on, every linked instance can control
the navigation queues of the others from the [Goal Manager](#goal-manager) and from the
[web console](#web-console). There is no option to refuse it: **whoever has the token can make your player move**. They
can add any action, including *Finish here*, which disconnects you from the server when it is reached. They can also
move and cancel your actions, empty your queues, and pause your navigation, even in flight, or resume it. They can't use
chat and commands. Share the token only with instances you want to give this control to, or turn sharing off. From each
instance at most 10 new goals or actions and 30 other changes are accepted every 10 seconds, and the game shows a chat
message for every change they make.

In the Goal Manager, click a player in the list to work on their queues:

- The map, the list and the preview show their queues, with their name; your own are not shown and nothing you do can
  change them. The map moves to where they are, but doesn't follow them. Click *You* to go back to your queues and
  your position. Outside the Goal Manager and on the minimap you always see only your own goals.
- Everything works as on your own queues: the tools, dragging, `×` and `Delete` in the list, middle click, and the
  right-click menu, which shows their name at the top. Pins added or removed with the middle click are still yours. There
  is no confirmation and no undo.
- The other instance works out the action with its own copy of the map and its player's dimension. The number of turns and
  the distances are yours; the other options of *Load the Nether trails in the OW* are theirs.
- Adding an action doesn't start a paused navigation: use the *Pause / Resume* button above the list.
- The answer tells whether the command was carried out. The list changes when the updated queue arrives, within a couple
  of seconds; until then the row you acted on is dimmed. If an action or goal was finished in the meantime, nothing
  happens and a message says so. After *No answer* the command may have run anyway: look at the list before trying
  again.
- An area that would give more than 20,000 goals is refused, and so is any action for a player who already has 60,000
  goals or 1,000 actions in the queues.
- Update **all the instances**: one with an older version of the mod gives no answer.

To turn it on, use the *Sharing* tab of the settings:

1. Turn on *Share between instances* on all the instances: the other options of the tab appear only when it is on.
2. On one instance press *Generate a token*: it fills the *Token* field and copies the token to the clipboard.
3. On every other instance paste the same token in *Token* (at least 16 characters; the field shows it only while you
   edit it).
4. Press *Done* on all of them: the options apply when you save.

The line at the top of the tab tells the state of the saved settings: which instance is the **hub** (the one that
relays the data: the first instance started takes the role, and if it closes another one takes over by itself) and,
on a server, how many instances are in the same room (hover over the line for their names). Problems are shown there
and in chat: a different token, a different version of the mod, a port used by another program, no network.

- **This PC only** (default): instances on the same computer, each one in its own launcher instance (its own game
  folder, see [Installation](#installation)).
- **Open to LAN** (on all the instances): also instances on other computers of the local network. The system firewall
  of every computer must let through the TCP *Port* (default 47321) and the next UDP port (47322), used to find the
  hub; with ufw on Linux, for example, `sudo ufw allow 47321/tcp` and `sudo ufw allow 47322/udp`. Instances in LAN mode
  and instances in this-PC-only mode on the same computer don't see each other: use the same mode everywhere. If the
  chat says that another hub was found on the LAN but can't be reached, check on the computer with that address that
  the firewall lets the TCP port through, and that every computer has the same version of the mod; until then each
  instance keeps sharing only with the ones it can reach.
- **Addresses in LAN mode.** Only private IPv4 addresses are accepted (`10.x.x.x`, `172.16.x.x` to `172.31.x.x`,
  `192.168.x.x`, `169.254.x.x`). IPv6 connections and connections from the internet are refused. VPNs such as Tailscale
  don't carry the multicast used to find the hub, and their addresses are refused.

**Private, trusted networks only.** *Open to LAN* and *Console open to LAN* are designed only for a private and secure
local network, such as your home network, where you trust every device and every person connected. Don't turn them on in
public or shared networks (school, university, office, hotel, café, public Wi-Fi) and **never expose their ports to the
internet** (no port forwarding on the router). The connections are encrypted and need the token, but they are not
designed to withstand attacks from an untrusted network.

Sharing works only on servers, not in singleplayer, and only between instances that joined the server with the same
address (`2b2t.org` and `connect.2b2t.org` are two different rooms). The token is stored in plain text in
`config/teoe_map.json`.

### Web console

The map of the server you are on, the players of the linked instances and their navigation queues, live in a browser on
the same computer or on another device of the LAN (a phone, for example). From the page you can also change the
navigation queues of the players; nothing else in the game can be changed. It needs *Share between instances* turned on,
and it is open only while the instance is on a server.

In the *Sharing* tab of the settings, open the *Web console* group (it appears only with *Share between instances* on):

- **Console open to LAN** (off by default) turns it on, for this computer and for every device of the local network.
  It doesn't depend on *Open to LAN* of the sharing. Only this computer and the IPv4 addresses of a local network are accepted
  (`10.x.x.x`, `172.16.x.x`–`172.31.x.x`, `192.168.x.x`, `169.254.x.x`): IPv6, the internet and VPNs that use other
  addresses (Tailscale, for example, with `100.64.0.0/10`) are refused, and the first refusal is written in the log.
- **Console port** (default 47323, TCP).

After *Done* the line at the top of the group shows the address, for example `https://192.168.1.5:47323`. Open it and
type the sharing token. The token itself is never sent or saved by the page: the browser only proves that it knows it.

**The browser warning.** The console uses HTTPS with a certificate made by the mod, so the first time the browser says
that the connection is not private. Before going on, compare the SHA-256 fingerprint of the certificate shown by the
browser with the one in the tooltip of the status line. The warning comes back when the address of the computer changes
or when another instance answers. The certificate and its private key are in `config/teoe_map_console.p12`: don't share
that file.

**The page.** Drag to move, scroll or pinch to zoom; the buttons at the top switch between Overworld, Nether, Overlay
OW+Nether and End. The overlay is the one of the game, with the opacity and the cell size of the *Overlay* group
(*Colors* tab): players and goals of the Nether are drawn at ×8, and the coordinates under the pointer are given for
both dimensions. Switching between Overworld, overlay and Nether keeps the same place of the world. Click a player in
the list to select and follow them: in the overlay the view stays the same when they go through a Nether portal. Click
again, or drag the map, to stop following; the player stays selected. The list also
tells what every player is doing: running, paused, waiting (actions only in another dimension) or no actions, with the
current action, the goals left, the distance and the estimated time. The current goal is a circle on the map, joined to
its player by a dashed line. *Unknown activity* means that the other instance has an older version of the mod. *Log out*
closes the login of that browser; *Close all logins* in the settings closes all of them at once (whoever knows the token
can log in again: change it to keep someone out). A login expires after 12 hours without use.

**Navigation queues.** The page always shows the queues of the selected player; at first, and when the selected player
leaves, that is the player of this instance. Below the players there is one list for each dimension with the color, the
name and the goals left of every action, and a border around the current one; click an action to move the map to its
first goal. On the map every action is a line of its color through its goals, and the current goal of each queue is
bigger, with a white border. In the overlay the goals of the Nether are drawn at ×8. Everything moves on while the player
flies, and a change made in the game shows up within a few seconds. With more than 60,000 goals or 1,000 actions the last
ones are missing and the page tells how many. *Queues not available* means that they have not arrived yet, or that the
player's instance or the hub has an older version of the mod. On a phone the list is a panel at the bottom: touch its
title to close or open it.

**New goals.** Every command goes to the player selected in the list, the one of this instance included. Pick a tool, then
click or tap the map; the tool stays selected until you press it again or press Esc, and dragging still moves the map.

- **Go here**, **Finish here** (the player disconnects from the server when they arrive) and **Follow the trail** do the
  same as in the game. **Spiral** starts from the turns and the spacing in the settings of the instance that answers; you
  can change them next to the tool.
- **Where** says where the new action goes in the queue: at the end, at the start or after an action (click the action in
  the list, then *Insert after*). After every new action it goes back to the end. *Follow the trail* always goes at the
  end, and an action after it stops it: the page warns you before you click.
- The action goes to the queue of the dimension you are looking at; from the overlay it goes to the queue of the
  dimension the player is in, and the coordinates are divided by 8 in the Nether.
- To type exact coordinates, right-click the map, touch and hold for half a second, or press Enter with the map focused:
  a form opens with X and Z to correct (from far away a pixel is hundreds of blocks). A goal added from the form always
  goes at the end.

**Changing the queues.** Nothing asks for confirmation, and there is no undo.

- With no tool selected, click or tap a goal on the map for *Skip this goal* and *Cancel this action*.
- In the list, `×` (or the Delete key with the action focused) cancels an action. Drag the handle on its left to move
  it, or click the action and use the `▲` and `▼` buttons. *Clear the queue* empties the queue of that dimension.
- *Pause* and *Resume* stop and restart the navigation of the player. A new goal never starts a paused navigation:
  the page tells you that it is paused, and you press *Resume*.

The page tells the result of every command, or why it was refused; the game of that player shows a chat message for every
change. An action with a command still running is dimmed and takes no other command for a few seconds. After *No answer*
the command may have been carried out anyway: look at the queues before trying again. Commands are always accepted:
whoever has the token can send them (see [Goals for the other instances](#goals-other-instances)). Update **all the
instances**: if the player's instance or the hub runs an older version of the mod, commands get no answer. Everything
else keeps working.

**Area tools.** *Load the area*, *Load the Nether trails in the OW* and *Delete goals* work on the queues of the player
chosen in the list, like in the game but only with a rectangle. The first two also use **Where**, like the other tools. Pick the tool, click or tap one corner, then the
opposite one: the command starts right away, **without asking, also for *Delete goals***. Between the two corners you can
move and zoom the map; the size in chunks is written next to the rectangle, which follows the mouse, or the center of the
map on a touch screen. `Esc` or a right click cancels the first corner, then the tool; choosing the tool again turns it
off.

- *Load the Nether trails in the OW* works only in the overlay; elsewhere it is gray, and clicking it tells why.
- *Distance between the rows* starts from the option of the instance that answers (*Navigation* tab) and goes from 1 to 64
  chunks. The size limits are the ones of the player's instance.
- The path over the trails takes a while: the page first says that it is being computed, then how it ended.
- From the keyboard, with the map focused: arrows move it (faster with `Shift`), `+` and `-` zoom, `Enter` puts a corner
  at the center.
- *Delete goals* also removes the goals inside hidden areas, which the page cannot show. The number of removed goals can
  therefore tell that there were some.
- For a player in a hidden area the tools are off.

**Hidden areas** of the instance that answers are removed before anything is sent: no chunks and, unlike in the game,
no players either (they stay in the list as *position hidden*, without goal, distance or time). A current goal inside a
hidden area is shown only as *goal hidden*. The queues of a hidden player are not shown at all; of the other players, the
goals inside a hidden area are left out and the line stops there, but they still count in the goals left. The visible
goals on the two sides of such a gap can tell where the border of the area is. Hidden areas are not shared, so every instance hides
only its own. An empty rectangle among explored chunks, or an arrow that disappears, can still tell that something is
there. For a hidden player only the form for a new goal and *Pause* / *Resume* are left, and the page only tells whether
the command was accepted, not where the player is. A goal inside a hidden area is accepted without saying so, but once it is the current one the page shows *goal hidden*: whoever sends goals by
trial and error can find the borders of the area.

**Several instances on one computer** use the same port: the first one on the server opens the console, and when it
leaves another one takes over within a few seconds (with its own certificate, so with a new warning).

For the LAN, the firewall of the computer must let the port through; with ufw, for your local network only (use your
own range): `sudo ufw allow from 192.168.1.0/24 to any port 47323 proto tcp`. Like the sharing,
the console is only for [private, trusted networks](#sharing-between-instances): **never expose the port to the
internet** (no port forwarding on the router).

## For developers

### Building

Requirements: **JDK 25** to run Gradle (the 1.21.11 jar still targets Java 21). The Gradle wrapper is included.

The project builds one jar per Minecraft version from a single source tree, with
[Stonecutter](https://stonecutter.kikugie.dev). The versions are Gradle subprojects named after Minecraft:
`:1.21.11`, `:26.1.2`, `:26.2`.

```sh
./gradlew build                 # every version: compile, jars
./gradlew :26.2:build           # one version only
./gradlew :1.21.11:runClient    # development client of a version
./gradlew :1.21.11:runClient -PwithBaritone   # the same, with Baritone (from Meteor's maven)
./gradlew publishToMavenLocal   # com.teoe.map:teoe_map:<version>+<minecraft>, one per Minecraft version
```

Jars end up in `versions/<minecraft>/build/libs/teoe_map-<version>+<minecraft>.jar` (plus a `-sources.jar`). Library
versions for each Minecraft version are in `versions/<minecraft>/gradle.properties`.

Version-specific code lives in `//? if` blocks handled by Stonecutter. To work on another version in the IDE, run
`./gradlew "Set active project to 26.2"`; before committing, go back to the version stored in git with
`./gradlew "Reset active project"`. The pre-commit hook checks it: enable it once per clone with
`git config core.hooksPath .githooks`.

### API

Other client mods can use tEoE Map through a small, stable API in the package **`com.teoe.map.api`** (no Minecraft
classes, same API in every Minecraft version). It offers:

- **checkpoints**: read all of them; create, edit and delete your own;
- **pins**: mark positions on the map with your own icon, even thousands of them;
- **navigation queues**: queue goals, spirals, area and trail scans, start the trail follower, pause and resume;
- **chunk classification**: events for every classified chunk, and the saved state of a chunk or an area.

Add an entrypoint to your `fabric.mod.json` (with `suggests`, tEoE Map stays optional):

```json
{
  "entrypoints": { "teoe_map": ["com.example.teoemap.ExamplePlugin"] },
  "suggests": { "teoe_map": "*" }
}
```

```java
public class ExamplePlugin implements TeoeMapPlugin {
	@Override
	public void onInitialize(TeoeMapApi api) {
		// Main thread, when joining a server or world; checkpoints are read from disk in the background.
		api.onSessionStart(session -> api.checkpoints().loaded().thenRun(() -> {
			if (api.checkpoints().own().isEmpty()) {
				api.checkpoints().add(MapDimension.OVERWORLD, 0, 0, "Spawn", 0xFFFFD54F);
			}
		}));
	}
}
```

The full guide (Gradle setup for every version, threading rules, every method, a complete example) is in
**[API.md](API.md)**. Everything outside `com.teoe.map.api` is internal and may change at any time.

## License

tEoE Map is free software, copyright © arty122, released under the **GNU GPL-3.0-or-later** ([`LICENSE`](LICENSE)).
Two parts are under the **GNU LGPL-3.0-or-later** instead ([`LICENSE-LGPL`](LICENSE-LGPL)):

- the public API, package `com.teoe.map.api` (`src/client/java/com/teoe/map/api/`), so that other mods can build
  against it (see [API.md](API.md));
- the Nether elytra code derived from [Baritone](https://github.com/cabaletta/baritone) (branch `1.21.4`, commit
  `62297706`) and modified for this mod: every file in `src/client/java/com/teoe/map/elytra/` and its sub-folders
  (package `com.teoe.map.elytra`), and the pilot mixins `ClientCommonPacketListenerImplMixin`, `KeyboardInputMixin`,
  `LivingEntityMixin`, `LocalPlayerMixin` and `MinecraftMixin` in `src/client/java/com/teoe/map/mixin/`.

Every LGPL file says so in its header. The plugin examples in this README and in [API.md](API.md) (`ExamplePlugin` and
its `fabric.mod.json`) are dedicated to the public domain under
[CC0-1.0](https://creativecommons.org/publicdomain/zero/1.0/): copy them freely. The sources are in this repository
and in the `-sources.jar`.

Baritone itself is optional: it is used only through its API when installed, and it is not included in the jar.
