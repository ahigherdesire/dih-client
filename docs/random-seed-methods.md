# Random-seed (RSG) methods: how runners find things, and how `#beat` could too

This doc is research for the **random seed** mode of `#beat`. In that mode the bot may only use what a human
player could legitimately see or hear in game. It may not use the world seed, a seed map, seed-cracking output,
`/locate`, or the integrated server's structure data. It covers how human Minecraft Java speedrunners find each
structure on a random seed (RSG, any% glitchless), the vanilla mechanics behind each method, and how a client-side
bot could do the same using only data the client legitimately has. It ends with a prioritised implementation plan.

Scope and honesty notes:

- "Legitimate" here means information a human playing RSG under speedrun.com rules could get. That includes the
  F3 debug screen and the profiler pie chart, sounds and subtitles, what is rendered, maps held in hand, and the
  eye of ender's flight. Stronghold calculators such as Ninjabrain Bot have been allowed since 9 December 2021.
  It excludes seed derivation, `/locate`, server-side state, and x-raying blocks the player cannot see.
- Most competitive RSG is still run on 1.16.1. Many tricks below (pie-chart key paths, exact eye targets) were
  worked out there. Where 26.2 differs or might differ, it says so. Numbers marked *(verify on 26.2)* come from
  vanilla generation data and long-standing community knowledge, not from a 26.2 data dump: the Minecraft Wiki
  could not be reached from the research environment. They should be checked against the 26.2 `structure_set`
  and `structure` JSONs before they are hard-coded.
- **One finding affects everything below.** DIH Client's existing "in view" scans (Baritone's
  `WorldScanner.scanChunkRadius`, `NearestBlock`, `BaritoneWorldView`) look through every loaded block, walls
  included. A human sees surfaces, plus block entities through the pie chart. The random-seed mode needs an
  explicit *fairness level* (section 0) so it is clear which scans it may use.

---

## 0. Fairness levels (decide first)

Each method below says which level it needs.

| Level | What the bot may read | Human analogue |
|---|---|---|
| **L0 strict** | Blocks with line of sight to the camera (raycast or rendered faces), entities in view, sounds with their direction, F3 text (own coordinates, facing, biome, light), maps in hand, eye flight | A player with F3 and no pie chart |
| **L1 pie** | L0, plus *which block-entity types are rendered* in the camera frustum, by type, without positions | F3 + pie chart, exactly as runners use it |
| **L2 loaded-BE** | L1, plus *positions* of block entities in chunks the client has loaded (`LevelChunk.getBlockEntities()`) | What a perfect pie-ray player converges to after a few seconds of turning and changing render distance |
| **L3 loaded-blocks** | Any block in loaded chunks (Baritone's scanner, today's behaviour) | None. This is client-side x-ray |

The recommendation is **L2 by default**, with L1 as a "strict" option. L3 should be allowed only for path
safety, never for finding structures. L2 is defensible because a human with the pie chart, render-distance
changes and camera turns can locate any rendered block entity to within a chunk or so. L2 only skips the
time that takes. If runs are meant to be comparable to human RSG, add a time cost when L2 data is used
(section 1.4).

---

## 1. The F3 profiler pie chart ("pie ray")

### 1.1 What it is

The debug profiler chart is a pie chart of where the client spent frame time. Runners open it with Shift+F3 on
1.16; it is bound to F3+1 in current versions (see version caveats). They drill into
`root › gameRenderer › level › entities › blockentities` (the key presses are given as "1, 1, 2" or similar,
and `0` goes back up a level). That node has one slice per **block-entity type rendered this frame**: `chest`,
`mob_spawner`, `bed`, `sign`, `banner`, `ender_chest`, and so on. Each slice's size is the render time of that
type. A spawner slice stands out because the spinning mob inside the cage is expensive to render.

Sources: [speedrun.com thread on chart navigation](https://www.speedrun.com/posts/1h8es),
[speedrun.com "e ray for fortress"](https://www.speedrun.com/post/v1kiu),
[MCSR beginner guide, Nether](https://piglinblaze.github.io/MCSR_Beginner_Guide_School_Project/HTML/TheNether.html),
[NeoForge profiler docs (shows the `blockEntities` node)](https://docs.neoforged.net/docs/misc/debugprofiler),
[Debug screen wiki mirror](https://wiki.ronlab.site/content/minecraftwiki_en_all_maxi_2025-11/F3).

### 1.2 Mechanics: why it reveals location

A block entity with a renderer is drawn when all of these hold:

1. its chunk is loaded on the client, so it is within render or view distance;
2. its chunk section survives the section visibility (cave culling) graph walk from the camera's section;
3. it is inside the view frustum.

Walls do **not** hide it, as long as the section is reachable through air or translucent paths in the
visibility graph. Buried chests and underground spawners often still render. That is the whole trick:

- **Direction:** turn the camera slowly. The slice appears when the block entity enters the frustum and drops
  out when it leaves, so the bearing is the middle of the yaw interval where the slice shows. Narrowing the FOV
  narrows the interval.
- **Distance:** lower the render distance until the slice disappears. The block entity is then about one chunk
  past the last distance that showed it. Runners also strafe 16 blocks (one chunk) and watch whether the slice
  returns. See the [speedrun.com beginner thread](https://www.speedrun.com/posts/2uo5x), which gives the
  "lower render distance until the blue disappears, then step 16 blocks" method.
- **Type:** the slice label names the type, so a `mob_spawner` is told apart from a `chest`. The spawner's
  *mob* is not shown in the chart. Runners tell spawners apart by context: a spawner in the Nether is a blaze
  spawner, or a bastion's magma cube spawner.

### 1.3 Uses in RSG

| Target | Slice | False positives | Notes |
|---|---|---|---|
| Fortress blaze spawner ("pie ray") | `mob_spawner` | Treasure-bastion magma cube spawner | Runners often mine the bastion spawner so it does not confuse pie ray later ([source](https://www.speedrun.com/posts/2uo5x)) |
| Buried treasure | `chest` | Shipwreck, ruined portal, mineshaft and dungeon chests | Render distance about 5, then look for the chest slice ([source](https://www.speedrun.com/posts/hy41n)). Combine with the chunk (9, 9) rule |
| Stronghold portal room | `mob_spawner` (silverfish), or `entities` for silverfish | Mineshaft cave-spider spawners, dungeons | "Preemptive navigation": take the spike's bearing from the staircase and dig straight toward it. If a mineshaft crosses the stronghold, distrust the spike ([community stronghold doc](https://docs.google.com/document/d/1NEJ_BaQOqyDlt-h2GiUg4zXlqBHv8YfMVdGpQhDLD8U/export?format=pdf)) |
| Bastion chests | `chest` | None that matter | Shows which bastion chest is nearest while routing |
| Monument / dungeon | `mob_spawner` (dungeon) | Mineshaft | Not on any% route; listed for completeness |
| Desert temple | `chest` × 4 in a cluster | None | Usually seen on the surface anyway |

### 1.4 How a client mod reads the same data legitimately

Two ways to do it, from strictest to fastest:

**A. Read the actual profiler result (L1, the exact human signal).** Vanilla's `ProfilerFiller` / `ActiveProfiler`
records a `blockentities` section with one child per type each frame when the profiler chart is on. A mixin on
the block-entity render dispatcher can count the same thing without the profiler overhead: increment a
per-type, per-frame counter in `BlockEntityRenderDispatcher.render` / `submit`. DIH already mixes into that class
(`src/main/java/dihclient/mixin/DihBlockEntityRenderDispatcherMixin.java`), so that is the natural hook.
Bearing and distance then come from the same procedure a runner uses: sweep yaw in steps, record which steps
show the type, and step the render distance down. This is slow (about 2–6 s per fix), but nothing in it is
beyond what a human gets.

**B. Read block entities from loaded client chunks (L2).** `ClientLevel` → `ClientChunkCache` → `LevelChunk
.getBlockEntities()` holds exactly the block entities the server sent with each chunk. That is the set the pie
chart draws from, before frustum and visibility culling. `SpawnerBlockEntity.getSpawner().getOrCreateDisplayEntity`
gives the cage mob that a human can *see*. DIH already iterates these:

- `src/main/java/dihclient/modules/ModuleSpawnerEsp.java` reads spawners and their mob type, through
  `DihBaseSpawnerAccessor`.
- `src/main/java/dihclient/modules/ModuleStorageEsp.java` reads chests, barrels and the like.
- `src/main/java/baritone/cache/CachedChunk.java` (`BLOCKS_TO_KEEP_TRACK_OF` includes `CHEST`, `SPAWNER`,
  `END_PORTAL_FRAME`) keeps them in Baritone's cache.

To stay at L2 and not L3, filter to block entities **with a renderer** (chest, trapped chest, spawner, bed,
sign, banner, bell, ender chest, shulker box, skull, and so on). Barrels, furnaces and hoppers have no
renderer and never show in the chart. Optionally also require the section to be in the renderer's visible
section set (`LevelRenderer`'s visible sections), which matches the culling exactly.

**Caveats:**

- Servers running anti-x-ray, or Paper's `hide-ores`-style block-entity hiding, may withhold block entities until
  the player is near. The human pie chart is blind then too, so this is fair.
- Entity-culling mods (EntityCulling and similar) stop block entities rendering behind walls. They break the
  human pie chart, and they would break method A. Method B is unaffected.
- The bot's client render or view distance bounds the reach of both. The server's view distance caps what it
  sends. Runners use about 8–16 chunks in the Nether and about 5 when hunting buried treasure.

**DIH status:** Spawner and chest reading exists in the ESP modules (render only). `KillRunner` finds blaze
spawners with `NearestBlock.find(... Blocks.SPAWNER ...)`, which is a block scan of loaded chunks (L3 in form,
L2 in content, because spawners are block entities): `src/main/java/baritone/acquire/exec/KillRunner.java:267`.
Nothing uses the pie-chart *signal* to choose a direction from afar, and no code reads the spawner's mob type to
reject magma cube or cave-spider spawners.

---

## 2. Overworld: the first structure

The any% RSG overworld goal is iron (a bucket, a pickaxe, flint and steel), wood, and often food and gold. Runners
take whichever structure gives these soonest. Typical priority: **shipwreck or buried treasure** when spawning
near an ocean, a **village** or **ruined portal** inland, a **desert temple** in desert.

### 2.1 Reading terrain and biomes

- **Mechanics:** The F3 screen shows the player's biome, coordinates and facing. Biomes also show as grass,
  foliage and water colour and as terrain shape. Structures generate only in allowed biomes: shipwrecks and
  ocean ruins in oceans and beaches, buried treasure on beaches, villages in plains, desert, savanna, taiga and
  snowy plains, desert temples in desert, and ruined portals anywhere.
- **Inputs:** biome at the player and along the horizon, sea level, coastline.
- **Bot implementation (L0):** `ClientLevel.getBiome(pos)` for loaded chunks. Biomes are synced in chunk packets
  and visible by colour, so this is legitimate. Sample the biome over the loaded area to build a coarse map, and
  pick the exploration direction toward ocean or beach (shipwreck, treasure) or plains (village).
- **Reliability and speed:** Instant. It only biases direction.
- **DIH status:** Not done. No exploration code reads biomes. `LocateRunner.underWater`
  (`src/main/java/baritone/acquire/exec/LocateRunner.java:475`) samples biomes from the *server's* biome source.
  That is seed mode only.

### 2.2 Shipwrecks

- **What:** A wrecked ship of logs, planks and stripped wood, sitting in an ocean or on a beach, often half buried
  or upside down. It has up to three chests: supply (food, iron), treasure (iron, gold, emeralds) and **map** (a
  buried treasure map). See [Wikibooks, Shipwrecks](https://en.wikibooks.org/wiki/Minecraft_Speedrunning/Shipwrecks).
- **Mechanics:** Random-spread placement, spacing 24 / separation 4 chunks *(verify on 26.2)*. Beached variants
  show above water. The map chest sits at the back of the ship, above deck, in a small room
  ([Wikibooks](https://en.wikibooks.org/wiki/Minecraft_Speedrunning/Shipwrecks)).
- **How runners find them:** Look across the ocean for wood shapes. Swim or boat in. The pie chart's `chest`
  slice finds the chests in murky water.
- **Bot implementation:** L0: scan surface and near-surface blocks in line of sight for clusters of log and plank
  types *inside ocean or beach biomes*, where a lone wooden block has no natural reason to be. Such a cluster is
  a shipwreck. L2: chest block entities in ocean biomes, below sea level, with no nearby mineshaft (no rails or
  cobwebs). Open each chest with the vanilla container screen. Take the items the plan needs and the map.
- **Reliability and speed:** High once in view. Visible at 64–128 blocks by boat. In ocean-spawn seeds this is
  usually the first structure, within the first 30–60 s.
- **DIH status:** Not done. Chest looting does not exist in `baritone.acquire`, and no `Step` opens a chest.

### 2.3 Buried treasure

- **What:** A single chest buried under sand or gravel on a beach. Loot: iron, gold, TNT, a guaranteed
  heart of the sea, and often cooked fish. A strong first structure.
- **Mechanics (Java):** The chest is always at local block **(9, 9)** of its chunk: `x mod 16 = 9`,
  `z mod 16 = 9` ([Talk:Buried Treasure](https://minecraft.wiki/w/Talk:Buried_Treasure),
  [mapless guide](https://speedrunmc.netlify.app/guide/buried_treasure)). Its Y is the top of the terrain,
  slightly sunk. Placement is per chunk with a small chance in beach biomes *(verify the frequency on 26.2)*.
- **Two ways runners find it:**
  1. **Map:** from the shipwreck map chest, which always holds a treasure map when the map chest exists
     ([source](https://sportskeeda.com/minecraft/minecraft-buried-treasure-map-trick-explained)). Walk to the
     red X, then dig at local (9, 9) of that chunk. Runners don't dig at the X itself; they use the chunk rule.
  2. **Mapless ("pie chart treasure"):** on a beach, render distance about 5, pie chart → `blockentities` → look
     for the `chest` slice. Turn to find the bearing. Walk to the chunk and dig at (9, 9). Entity culling breaks
     it. Mineshaft or spawner false positives exist ([speedrun.com](https://www.speedrun.com/posts/hy41n)).
- **Bot implementation:**
  - *Map (L0):* when a `filled_map` with a treasure decoration is in the inventory, read
    `MapItemSavedData.getDecorations()` for the `RED_X` / `TARGET_X` decoration. The client gets this through the
    map data packet, and the player sees it on the map. Convert map pixels to world coordinates using the map's
    centre and scale. Snap to the chunk and go to local (9, 9). Dig down through sand or gravel until a chest
    shows. This is precise to the chunk, so the result is exact.
  - *Mapless (L1/L2):* look for chest block entities with `(x & 15) == 9 && (z & 15) == 9`, in or near a beach
    biome and no deeper than a few blocks below sea level. Such a chest is almost certainly buried treasure.
    At L1, use the frustum bearing method from 1.4A and the (9, 9) rule to finish.
- **Reliability and speed:** The map is about 100% once the map chest is reached. Mapless is high on beaches with
  a clear chart, and the bot could do it in seconds at L2.
- **DIH status:** Not done.

### 2.4 Villages

- **What:** Houses, farms, a bell, beds, a blacksmith chest (iron, sometimes obsidian), hay bales (bread), and
  iron golems (iron).
- **Mechanics:** Jigsaw structures in plains, desert, savanna, taiga and snowy biomes. Random-spread placement,
  spacing 34 / separation 8 chunks *(verify on 26.2)*. Easy to see from afar: paths, crops, roofs and torches
  stand out.
- **How runners find them:** Look around from high ground, and follow paths. They loot the blacksmith chest and
  hay, and sometimes kill the golem for iron.
- **Bot implementation (L0):** Look for clusters of distinctive blocks that cannot generate naturally:
  `dirt_path` in lines, `bell`, `hay_block`, `composter`, the job-site blocks (`smithing_table`, `blast_furnace`,
  `lectern`), crops on farmland, and villager entities. Use only blocks in line of sight, or within a few blocks
  of an exposed surface. Bells and beds are block entities with renderers (L2). Villager and iron golem
  entities in render distance are legitimate, since they are drawn on screen.
- **Reliability and speed:** High once in view. Found in the first minute only if the spawn is near one.
- **DIH status:** Partly. `dihclient.trade.*` and `AutoTradeModule` deal with villagers already present.
  Nothing searches for a village.

### 2.5 Ruined portals

- **What:** A broken nether portal of obsidian and crying obsidian, with netherrack, magma, gold blocks,
  sometimes lava, and one chest. The chest holds obsidian, flint and steel, gold, iron nuggets, and golden
  gear. Runners use it to *complete* a portal, often with lava buckets.
- **Mechanics:** Placed in any overworld biome, with a high density *(spacing 40 / separation 15 chunks, verify
  on 26.2)*. The netherrack "aura" and the obsidian on the surface can be seen at a distance. Variants:
  surface, buried, mountain and ocean.
- **Bot implementation (L0):** Surface blocks in line of sight: `obsidian` or `crying_obsidian` near
  `netherrack` / `magma_block` / `gold_block` in an overworld biome mean a ruined portal. Count the obsidian
  in place to decide between "complete it" (needs `count ≥ 10` minus what is held) and "mine and cast". Loot
  the chest (L2 or line of sight).
- **Reliability and speed:** Common, and usually visible within a few hundred blocks.
- **DIH status:** Partial building blocks: `PortalFrame`, `PortalCaster`, `ObsidianRunner` and `TravelRunner`
  (`src/main/java/baritone/acquire/exec/TravelRunner.java`) can build or cast a portal, and `TravelRunner`
  reuses a lit portal in view. Nothing recognises a *ruined* portal as an obsidian or loot source.

### 2.6 Desert temples

- **What:** A sandstone pyramid with an orange terracotta pattern on top and a hidden room with 4 chests (gold,
  iron, emeralds, diamonds, enchanted apples), guarded by a TNT trap on a stone pressure plate.
- **Mechanics:** Desert only. Random spread, spacing 32 / separation 8 chunks *(verify on 26.2)*. The chests
  sit at the bottom of the shaft under the blue terracotta.
- **Bot implementation (L0):** In a desert biome, look for a visible pattern of `orange_terracotta` /
  `blue_terracotta` / `chiseled_sandstone`. Dig down beside the centre and never step on the pressure plate.
  Optionally break it first. At L2, four `chest` block entities in a 2-block ring are confirmation.
- **Reliability and speed:** High in desert spawns. Gives plenty of gold for bartering.
- **DIH status:** Not done. `ModuleStorageStructures` (`src/main/java/dihclient/modules/ModuleStorageStructures.java`)
  lists the marker blocks for ESP filtering. That list can be reused as a structure fingerprint table.

### 2.7 Lava pools and magma ravines (for the portal)

These are not structures, but they matter as much as one. Runners make the portal with a water bucket and a
lava source, or with a bucket of lava and a mould. Lava pools on the surface show from afar by their glow and
the smoke particles.

- **Bot implementation (L0):** Look for `lava` source blocks with line of sight within render distance, plus
  lava light at night.
- **DIH status:** Done, but at L3. `PortalCaster` / `ObsidianRunner` find lava with block scans of loaded
  chunks. In random-seed mode they should prefer lava with line of sight.

---

## 3. Nether

### 3.1 Placement mechanics (why the quadrant rules work)

Fortresses and bastions share one structure set, `nether_complexes`. It uses random-spread placement with
**spacing 27, separation 4 chunks** *(verify on 26.2)*, and each region picks one structure: **fortress weight 2,
bastion weight 3**. A bastion is not placed in basalt deltas, and then the region has *nothing*.

Consequences:

- The world is cut into regions of **27×27 chunks = 432×432 blocks**, aligned to the origin. The four regions
  that touch (0, 0) are exactly the four quadrants: `+x+z`, `−x+z`, `+x−z` and `−x−z`, each out to ±432.
  That is why runners say "each quadrant has one structure, bastion or fortress" and "about 430 blocks out"
  ([speedrun.com Q&A](https://www.speedrun.com/mcbe/forums/n20w6),
  [RSG questions](https://www.speedrun.com/posts/n0lfs)).
- In each region the start chunk is uniform in the first **23×23** chunks (27 − 4). In the positive quadrant,
  the start can be right next to the axes. In a negative quadrant, the start is at least **64 blocks** (4
  chunks) from the axis it borders. *This follows from the placement rule; treat it as a derived heuristic,
  not a sourced runner rule.*
- **Each quadrant holds a fortress with about 40% odds**, independently. That matches the quoted "40% fortress per
  quadrant". The chance that none of the four nearest regions holds a fortress is about 0.6⁴ ≈ 13%.
- **Bastion found → fortress elsewhere.** A region with a bastion cannot also hold a fortress. Runners at a
  bastion near the origin therefore head for a *different* quadrant, usually the one diagonally opposite
  ([speedrun.com](https://www.speedrun.com/mcbe/forums/n20w6)).
- **Axis travel.** Fortresses are long lines of corridors and bridges laid out along x and z, often hundreds of
  blocks long. Walking along an axis (x = 0 or z = 0 in nether coordinates, or the ±x line through the
  quadrant) crosses more of them per block walked. This is the origin of "go east or west"
  ([speedrun.com](https://www.speedrun.com/posts/3bit9)). It also keeps the player near the origin, so the
  portal back works.

### 3.2 Finding a bastion

- **How runners find them:** Most runs enter the Nether and look around. Bastions are big blackstone masses that
  stand out against netherrack. Piglins, gold blocks and the sound of hoglins help. In a soul sand valley or
  basalt delta spawn, runners leave immediately.
- **Bot implementation (L0):** Look for surface or line-of-sight clusters of `polished_blackstone_bricks`,
  `gilded_blackstone`, `chiseled_polished_blackstone` and `basalt` in walls, plus piglin entities. Blackstone
  also forms naturally in basalt deltas, so `gilded_blackstone` and the brick variants are the discriminators.
- **Reliability and speed:** Visible from 100+ blocks with 12+ chunk render distance. Most seeds have one within
  about 200 blocks of a portal near the origin.
- **DIH status:** Not done as a search. `BarterRunner` (`src/main/java/baritone/acquire/exec/BarterRunner.java:97`)
  explores in 48-block legs in the facing direction looking for piglins. There is no `Location.BASTION`
  (`src/main/java/baritone/acquire/model/Location.java`).

### 3.3 Identifying the bastion type

Runners pick a route by type. Housing is the easiest, and stables and bridge are slower
([speedrun.com](https://www.speedrun.com/posts/3n370)). The four types:

| Type | Visual tells | L2 tell |
|---|---|---|
| **Treasure** | Square, hollow, very tall central tower over a lava pit, gold blocks in the middle | A `mob_spawner` whose display mob is a **magma cube** |
| **Bridge** | A long arched bridge from a rampart to a smaller tower, with gold-block "snouts" on the bridge supports | The fewest chests; the smallest footprint |
| **Housing** | Large interlocking rampart blocks, often lava on top, with nether wart and soul sand patches in the courtyard | Many chests spread across the units |
| **Stables** | A long open hall with hoglins inside, and a gold snout high on the front | Hoglin entities inside the walls |

- **Bot implementation:** Combine the cage mob type of the spawner block entity (L2) with entity counts (hoglins
  inside the bounding box) and footprint (the bounding box of brick-type blocks in view). This is a simple
  classifier, and each type gets its own looting route.
- **DIH status:** Not done.

### 3.4 Finding a fortress

Runners use these methods in rough order of speed:

1. **Seen from the bastion.** Nether bricks show at a distance, standing out from netherrack and basalt.
2. **Quadrant logic** (3.1): go to an untried quadrant, ideally one bordering the bastion's.
3. **Pie ray** (1.3): from high up, look for a `mob_spawner` slice. Turn to get the bearing and walk to it. False
   positive: the treasure bastion's magma cube spawner, which runners mine ahead of time.
4. **Blind exploration along an axis**, with sound cues (3.5).

Bot implementation:

- L0: line-of-sight `nether_bricks` / `nether_brick_fence` / `nether_brick_stairs` on any surface give a
  confirmed sighting.
- L1/L2: spawner block entities whose display mob is a **blaze** are fortress blaze spawners. Their positions
  are the *goal*, not just the fortress, which skips the slow walk around the fortress (`FortressWalk`).
- Quadrant planner: keep a 2×2 (or larger) grid of nether regions with states {unknown, bastion, fortress,
  explored-empty}. Pick the next search target by the expected distance to a fortress. A region with a bastion
  scores 0.
- Exploration: walk along the region's diagonal or along an axis, at a height that lets surface scans see far.
  Re-scan every chunk or so.
- Reliability: high when render distance is 12+. Each fortress has a couple of blaze spawners
  *(verify on 26.2)*.

**DIH status:**

- `LocateRunner.find()` (`src/main/java/baritone/acquire/exec/LocateRunner.java:401`) asks the **integrated
  server** (`findNearestMapStructure`) or the **seed** (`SeedStructureScanner`). Random-seed mode must not use
  either. The fallback is already random-seed-safe in spirit: explore 2000 blocks straight along the facing
  axis, `EXPLORE_BLOCKS` at line 41, lines 113–123. It succeeds when `nearestBrick()` (line 393) sees nether
  bricks, but that is a block scan (L3) of loaded chunks.
- `BaritoneWorldView.here()` (`src/main/java/baritone/acquire/exec/BaritoneWorldView.java:52`) decides "at the
  fortress" by counting 24+ nether bricks within 3 chunks (L3).
- `KillRunner` finds blaze spawners (L2 equivalent) and walks the fortress (`FortressWalk.java`) when none is in
  view.

### 3.5 Sound cues and subtitles

- **Mechanics:** Positional sounds reach the client with a world position in `ClientboundSoundPacket`. A human
  hears their direction, and with subtitles on (an allowed accessibility option) sees an arrow and the name
  ("Blaze breathes", "Piglin snorts", "Hoglin growls", "Ghast cries", "Silverfish hisses", "Lava pops").
  Blazes and wither skeletons mean a fortress. Piglins and hoglins mean a bastion, or a crimson forest for
  hoglins.
- **Bot implementation (L0):** Register a `SoundEventListener` on the client `SoundManager`. Vanilla's
  `SubtitleOverlay` uses the same hook. Keep a short-lived list of (sound type, bearing). To stay human-like,
  keep only the **bearing** from the listener to the sound, plus a rough loudness-based distance, not the exact
  packet coordinates. Use the bearings to break ties between quadrants and to steer exploration.
- **Reliability and speed:** Medium. Sounds carry about 16 blocks for most mobs, more for ghasts. Good as a
  tiebreaker and very cheap.
- **DIH status:** Not done.

### 3.6 Blind travel (nether → overworld stronghold)

- **What:** After blazes and pearls, runners build a portal in the Nether at a spot that, multiplied by 8, lands
  in the first stronghold ring. They then throw eyes from the overworld side, which is usually much closer.
- **Mechanics:** The first ring holds 3 strongholds at about **1280–2816 blocks** from the origin, as usually
  quoted (the 1.19+ placement formula gives about 88–168 chunks, or 1408–2688 blocks, before biome snapping;
  *verify on 26.2*). They sit 120° apart from a random starting angle. Divided by 8, that is about 160–350
  nether blocks. Runners aim at about **200–220** nether blocks from the origin
  ([speedrun.com](https://www.speedrun.com/mc/forums/2yx35),
  [blind travel explained](https://www.mc-mod.net/speedrun-blind-travel-technique-explained/)). Ninjabrain Bot
  shows the odds of a good blind on F3+C in the Nether
  ([Ninjabrain Bot](https://github.com/Ninjabrain1/Ninjabrain-Bot)).
- **Bot implementation (L0):** Pure geometry. Pick the nether point on the player's current bearing from the
  origin, at radius ≈ 216 (1728 overworld blocks). Stay on the current bearing so no backtracking is needed.
  Build or cast a portal there with the existing portal runners and go through. Then throw eyes. Optionally
  compute P(stronghold within 400 blocks) by integrating the ring prior over the three angles, the way
  Ninjabrain Bot does, and only blind when it beats walking.
- **Reliability and speed:** Removes most of the overworld walk, often 1000+ blocks. With a good blind, the
  stronghold is often within 200–600 blocks.
- **DIH status:** Not done. The plan goes `HOME` back through the *same* portal
  (`src/main/java/baritone/beat/Phase.java` javadoc, "home to the Overworld through the same portal").

---

## 4. Stronghold

### 4.1 Eye triangulation

- **Mechanics:** A thrown eye of ender flies about 12 blocks toward the nearest stronghold's locate position,
  then hovers and either drops (80%) or breaks (20%). If the target is within 12 blocks horizontally, it
  flies to it and heads *down*. Since 1.19 the locate position is the start chunk's centre, (8, 8); 1.16 used
  the starter staircase at about (4, 4). Ninjabrain Bot shows both conventions *(verify on 26.2)*.
- **How runners do it:** Throw from a standstill, look straight at the hovering eye, press F3+C to copy the
  angle, and feed it to Ninjabrain Bot. Move a few hundred blocks to the side and throw again. Ninjabrain does
  a Bayesian fit over the possible stronghold chunks with the ring prior
  ([Ninjabrain Bot](https://github.com/Ninjabrain1/Ninjabrain-Bot)).
- **DIH status: done.** `LocateRunner.triangulate()` (`src/main/java/baritone/acquire/exec/LocateRunner.java:196`)
  throws an eye and tracks the `EyeOfEnder` entity's flight, which the client renders, so this is L0. It walks
  aside 120 blocks for the second ray (`ASIDE`, `AHEAD`), refines at 160 and 24 blocks, and treats a dive as
  "right here". `EyeTriangulation` (`src/main/java/baritone/acquire/exec/EyeTriangulation.java`) does a
  least-squares crossing with a 2.5° minimum spread. Behind the `strongholdByEyes` setting
  (`src/api/java/baritone/api/Settings.java:64`).
- **Gaps for random-seed mode:**
  1. **Fallbacks:** `fallBack()` (line 373) calls `find()`, which uses the server or the seed. Random-seed mode
     must replace it with "keep the last estimate" or "throw again".
  2. **No ring prior:** two near-parallel rays from 1500+ blocks have a large error along the ray. A prior
     (the stronghold lies 1280–2816 blocks out in ring 1, at chunk (8, 8) give or take biome snapping) cuts the
     error a lot, as Ninjabrain shows. Adding a prior to `EyeTriangulation.estimate()` is cheap: a maximum
     likelihood search over candidate chunks along the ray, weighted by the ring density.
  3. **Angle precision:** see 4.2.

### 4.2 Measuring the angle precisely (boat eye, subpixel)

- **What runners do:** F3+C gives yaw to 0.01°. Mouse yaw is quantised by sensitivity, so a human cannot aim at
  the eye's exact pixel. **Boat eye:** entering a boat resets yaw to a known value. From there, every mouse
  step is a known multiple of the sensitivity's step size, so Ninjabrain can recover more decimals than F3+C
  shows. With a tall-resolution macro and subpixel correction, one throw is "almost guaranteed" to hit the
  stronghold, with a standard deviation of about 0.001° against about 0.05–0.2° for plain throws
  ([Ninjabrain boat measurements wiki](https://github.com/Ninjabrain1/Ninjabrain-Bot/wiki/Boat-measurements)).
  The "8-8" setting runners mention is the (8, 8) chunk display in Ninjabrain, not a sensitivity.
- **What the bot needs:** None of this. Boat eye fixes *human aiming* error. The bot reads the `EyeOfEnder`
  entity's interpolated positions every tick, so its direction is the eye's actual velocity vector, which is
  far more precise than any F3+C angle. What does matter:
  - Throw **from a standstill**. A moving throw desyncs and the eye spawns offset. The FAQ warns about this, and
    `triangulate()` already requires `onGround()` and no water.
  - Measure from the **first to last** tracked position, as it already does. Fitting a line through all positions
    is slightly better than the first and last alone.
  - The eye's direction has error from the integer target and the server-side spawn position. Model it as about
    0.01–0.05° and use the ring prior.
- **DIH status:** Effectively done, since entity tracking is better than boat eye. A line fit and a prior are small
  wins.

### 4.3 Finding the portal room inside

- **Mechanics:** The stronghold is a tree of corridors, rooms and crossings grown from the starter staircase.
  There is exactly one portal room, with 12 frames, a lava pool and a **silverfish spawner** on the stairs. It
  is often deep in the tree. There are many empty rooms and dead ends, and libraries in big strongholds
  ([community stronghold doc](https://docs.google.com/document/d/1NEJ_BaQOqyDlt-h2GiUg4zXlqBHv8YfMVdGpQhDLD8U/export?format=pdf)).
- **Runner methods:**
  1. **Pie chart from the staircase ("preemptive nav"):** before or while digging in, take the `mob_spawner`
     slice's bearing (silverfish spawner), and dig or walk straight toward it. Cave-spider spawners from a
     mineshaft crossing the stronghold are the main trap. The community advice: if a mineshaft is visible in
     the first room, skip preemptive nav.
  2. **Room-by-room navigation** with layout knowledge. Some rooms only lead on in certain directions. Runners
     follow corridors toward the side the eyes pointed, and they hear silverfish hiss when near the spawner.
  3. **Eye inside:** throwing an eye inside points to the start (8, 8), not the portal room, so it is of little use
     once inside.
- **Bot implementation:**
  - L2: any `SpawnerBlockEntity` whose display mob is a **silverfish** in the loaded chunks is the portal room.
    Go to it, with Baritone pathing through stone. Reject cave-spider and zombie spawners.
  - L1: frustum-sweep bearing for `mob_spawner` from the staircase, then a straight tunnel or corridor walk.
  - Seen frames (L0, line of sight) or a nearby lava glow confirm it.
- **Reliability and speed:** L2 is close to 100% once within about 8–12 chunks. Strongholds span up to about 100
  blocks, so standing at the estimate usually loads it.
- **DIH status:**
  - `EndPortalRoom.nearestFrame` (`src/main/java/baritone/acquire/exec/EndPortalRoom.java`) scans loaded chunks
    for `END_PORTAL_FRAME` blocks (L3).
  - `LocateRunner.strongholdBricks()` (line 345) walks to the stone bricks furthest from explored spots (L3) until
    frames show.
  - Nothing reads the silverfish spawner. Using it at L2 would replace both with one fair, faster lookup.
  - The "dry stronghold" choice (`dryStronghold`, line 451) is server-side and seed-only. A human can't know if
    a stronghold is under an ocean before getting there. In random-seed mode, detect water above the estimate
    (L0: ocean biome or visible water surface) and handle it by draining or by triangulating the next ring-1
    stronghold.

---

## 5. The End

### 5.1 Finding the exit portal (fountain)

- **Mechanics:** The exit portal (the bedrock fountain) is always at **x = 0, z = 0**. The obsidian spawn
  platform is at (100, 49, 0), so the fountain is always 100 blocks −x of where the player arrives. Its
  height comes from the terrain. The dragon circles it.
- **Bot implementation (L0):** Head to (0, 0). The player's own coordinates are on F3, and the fountain is
  visible from the platform. A human knows this rule.
- **DIH status: done.** `DragonRunner.podium()` (`src/main/java/baritone/acquire/exec/DragonRunner.java:1644`)
  finds bedrock at (0, y, 0) in loaded chunks. That is fair, since (0, 0) is a known constant and the fountain
  is in view from the platform.

### 5.2 Perch timing cues

- **Mechanics:** The dragon flies a graph of nodes around the pillars. After finishing a path it may choose to
  land, more often with fewer crystals alive. It then flies to the fountain, slows down, and sits ("perch").
  It breathes fire on the nearest player and flies off after a few flame cycles or after taking enough damage.
  Runners use beds (one-cycle) at the perch, or zero-cycle the dragon before it lands
  ([MCSR beginner guide, End](https://piglinblaze.github.io/MCSR_Beginner_Guide_School_Project/HTML/TheEnd.html),
  [Minecraft speedrunning overview](https://www.wikiwand.com/en/articles/Minecraft_speedrunning)).
- **Cues a human uses:** the dragon heading for the fountain and dropping, its wing flap and roar sounds, the
  boss bar, and crystal count (healing beams visible).
- **Bot implementation:** `EnderDragon.getPhaseManager().getCurrentPhase()` is synced to the client as entity
  data, and the human sees the same state: dragon sitting or not. Using it is fair. Destroying crystals first
  raises the chance of a perch. A strict variant could infer the perch from position and velocity (dragon within
  about 5 blocks above the fountain and nearly still) so it does not depend on synced phase data.
- **DIH status: done.** `DragonRunner.perched()` (line 1593) uses `isSitting()`. The full bed strategy is in
  `DragonRunner`.

---

## 6. Other legitimate random-seed signals

| Signal | Mechanics | Bot use | Level |
|---|---|---|---|
| F3 coordinates, facing, biome, light | Shown on the F3 screen | All of the geometry above (quadrants, blind coordinates, fountain, chunk (9, 9)) | L0 |
| Subtitles and sounds | `SoundManager` listener, directional | Fortress/bastion tiebreakers; silverfish near the portal room; lava pops for portal lava | L0 |
| Rendered entities | Entities in render distance are drawn | Piglins and hoglins → bastion; blazes and wither skeletons → fortress; villagers and golems → village; endermen in warped forest → pearls | L0 |
| Block-entity pie chart | See section 1 | Spawners, chests, beds | L1/L2 |
| Light and glow | Lava and glowstone light; torches in villages at night | Lava pools (portal), villages, portal room lava | L0 |
| Map items | Map decorations synced to the holder | Buried treasure X | L0 |
| Chunk-load geometry | The server sends chunks in a square around the player; the chunk grid shows on F3+G | Snapping to chunk (9, 9); render-distance binning for pie ray | L0 |
| Eye of ender flight | Entity motion | Stronghold direction; dive = within 12 blocks | L0 |
| Lightning, fog, particles | Basalt deltas have white ash particles, soul sand valleys have blue fire, warped forests have warped spores | Identifying nether biomes from afar, to avoid deltas or seek warped forest for endermen | L0 |

Things **not** allowed in random-seed mode, all present in the code today:

- `ClientStructureFinder` / `SeedStructureScanner` / `StructureCommand.findNearestSeeded`, and `#seedinput`,
  `#seedmap`, `#structure`, `#where` (`src/main/java/baritone/command/defaults/`).
- `DihSeedCrackerPlugin` (`src/main/java/baritone/util/DihSeedCrackerPlugin.java`), which reads the seed from
  SeedCrackerX's database or cracks.
- `ClientStructureFinder.serverSeedHash` / `BiomeManager.biomeZoomSeed`. This is not human-visible, and it is
  only a hash, but it should still not be used to check seeds.
- Anything that calls `ctx.minecraft().getSingleplayerServer()` to read structures, biome sources or chunk
  generators: `LocateRunner.find`, `dryStronghold`, `portalRoom`, `underWater`.
- OreSim (`dihclient.util.oresim.*`, `ModuleOreSim`), which simulates ore placement from the seed.
- L3 block scans used to *find* structures (fine for pathing safety).

---

## 7. Method summary

| # | Method | Inputs | Reliability | Speed | Level | DIH today |
|---|---|---|---|---|---|---|
| 1 | Eye triangulation | Eyes, entity tracking | Very high | 30–90 s | L0 | **Done** (`LocateRunner`, `EyeTriangulation`); fallback to seed or server must go |
| 2 | Ring prior on eyes | Ring distances | Raises the accuracy of 1 | Free | L0 | Not done |
| 3 | Blind travel | Origin geometry | High | Saves minutes | L0 | Not done |
| 4 | Silverfish spawner → portal room | Loaded block entities | Very high | Seconds | L2 | Not done (frames and stone-brick walk at L3) |
| 5 | Blaze spawner pie ray | Loaded block entities + mob type | High | Seconds | L1/L2 | Partly (`KillRunner` finds spawners nearby; no long-range bearing; no mob-type filter) |
| 6 | Nether quadrant planner | Region math + sightings | Medium–high | Cuts search time | L0 | Not done (straight 2000-block walk) |
| 7 | Fortress/bastion sighting by visible bricks | Line-of-sight blocks | High within render distance | Instant | L0 | At L3 (`nearestBrick`, `BaritoneWorldView.here`) |
| 8 | Bastion finding and type ID | Visible blocks, entities, spawner mob | High | Instant once in view | L0/L2 | Not done (`BarterRunner` explores for piglins) |
| 9 | Buried treasure (map or (9, 9) + chest) | Map decorations / loaded block entities, biome | Very high | 30–90 s | L0/L2 | Not done |
| 10 | Shipwreck / ruined portal / village / temple recognition | Visible blocks, biomes, entities | High in view | Depends on spawn | L0 | Not done (no chest looting at all) |
| 11 | Sound bearings | Sound listener | Medium | Instant | L0 | Not done |
| 12 | Exit portal at (0, 0) | Constant | 100% | Instant | L0 | **Done** (`DragonRunner.podium`) |
| 13 | Perch detection | Dragon phase / motion | High | Instant | L0 | **Done** (`DragonRunner.perched`) |

---

## 8. Prioritised implementation plan for random-seed mode

Ordered by (how much it unblocks) ÷ (effort). Each item is independent unless noted.

### P0: make the mode exist and be honest

1. **Add a `SeedMode { SET_SEED, RANDOM_SEED }` setting** (with `#beat speedrun rsg` or similar). Thread it
   through `ExecContext` so runners can check it. In `RANDOM_SEED`:
   - `LocateRunner.find()` returns `completedFuture(null)` and never touches `getSingleplayerServer()` or
     `ClientStructureFinder`.
   - `LocateRunner.fallBack()` keeps the best eye estimate, or fails with a clear reason. It never looks the
     answer up.
   - `Phase.SPEEDRUN_PEARLS` (12, "the stronghold comes from the seed, so no eye is thrown") becomes 12 + 3–4
     spare in random-seed mode, because eyes are thrown and 20% break. The same goes for blaze rods (7, not 6).
   - Add a guard (a static check or a unit test) that fails if a random-seed code path reaches
     `SeedStructureScanner`, `StructureCommand.findNearestSeeded`, `getSingleplayerServer()` or OreSim.
2. **Add a `ScanPolicy`** carrying the fairness level (L0–L3, section 0), with helpers `visibleBlocks(...)`
   (line-of-sight filter over the existing scanner results) and `renderedBlockEntities(type, filter)`.
   Random-seed mode uses L2 for block entities and L0 for blocks when *locating*. Pathing keeps full access
   for safety.

### P1: the biggest time and reliability wins (all reuse existing code)

3. **Portal room by silverfish spawner (method 4).** In `LocateRunner`, once `triangulated` and near the
   estimate, look for a `SpawnerBlockEntity` with a silverfish display mob before falling back to
   `strongholdBricks()`. Reuse the spawner reading in `ModuleSpawnerEsp` / `DihBaseSpawnerAccessor`.
   Small change, large gain.
4. **Ring prior in `EyeTriangulation` (method 2).** Add a ring-1 likelihood term (and the next rings for far
   throws) and an (8, 8) chunk snap. Use it to accept one-ray estimates when the eye's ray crosses ring 1 at
   a narrow band. That often saves the second throw. Keep the current least-squares as the likelihood core.
5. **Blaze-spawner-first fortress search (method 5).** In `KillRunner` / `LocateRunner`, use block-entity
   spawners with a **blaze** display mob up to the full loaded radius as both "fortress found" and the walk
   target. Skip `FortressWalk` when one is known. Reject magma-cube spawners, which mark bastions.
6. **Replace L3 "fortress here" and "brick seen" checks with L0 line of sight** in random-seed mode
   (`BaritoneWorldView.here`, `LocateRunner.nearestBrick`). Keep the count threshold. Use only blocks with a
   visible face, or within a few blocks of the player.

### P2: the Nether as runners play it

7. **Nether region planner (method 6).** A small `NetherRegions` class with the 27-chunk grid, per-region state
   from sightings (bastion bricks → bastion, nether bricks or blaze spawner → fortress, explored to a radius →
   empty), and the expected-distance choice of the next target. Replace the straight `EXPLORE_BLOCKS` walk in
   `LocateRunner` with walks along the chosen region's axis or diagonal, at a good height. Unit-testable
   without the game.
8. **`Location.BASTION` plus bastion finding and type ID (method 8).** Recognise bastions from visible blocks,
   classify the type (section 3.3), then route `BarterRunner` to the bastion's piglins. Add chest looting
   (item 10) for obsidian, gold, iron and string.
9. **Sound bearings (method 11).** A `SoundBearings` listener feeding the region planner and fortress/bastion
   tiebreaks.

### P3: the overworld start and the trip back

10. **Generic chest looting step** (`Step.Loot(structure, wanted items)`): open a chest block entity via the
    vanilla container screen, take wanted items, close. Prerequisite for 11 and 12, and for bastion loot.
11. **Buried treasure (method 9):** map decoration reading plus the (9, 9) dig, and the mapless (9, 9)-chest
    detector on beaches. Shipwreck detection (map chest).
12. **Structure recognisers (method 10)** for ruined portals (obsidian count for "complete the frame"),
    villages (hay, bells, blacksmith chest, golem), and desert temples (terracotta pattern, TNT-safe dig).
    Use the marker lists in `ModuleStorageStructures` as fingerprints. A biome-guided exploration direction
    (section 2.1) goes with them.
13. **Blind travel (method 3):** a `BLIND` step between `PEARLS`/`EYES` and `STRONGHOLD`. Build or cast a
    portal at about 216 nether blocks out on the current bearing, with the existing `TravelRunner` /
    `PortalCaster`. Record it in `PortalMemory`, then go through and throw eyes. Gate it on the expected gain
    against the walk.

### P4: polish

14. **Strict L1 mode:** the frustum-sweep pie ray from a counter mixin on `DihBlockEntityRenderDispatcherMixin`,
    for people who want the bot to be limited to exactly what the chart shows. It is slower, and the same
    planner consumes it.
15. **Under-water stronghold handling** without server biomes: detect water over the estimate and drain it or
    move on to the next ring-1 stronghold (120° away, re-triangulate).
16. **Telemetry:** log which signal found each structure, and how long it took, in random-seed runs. That shows
    where the bot still loses time against human splits.

### Suggested order of work

P0 (1–2) → 3 → 4 → 5 → 6 → 7 → 10 → 8 → 13 → 11 → 12 → 9 → P4.

The first five items make random-seed `#beat` work end to end from the current speedrun route. That route
already gets beds, iron, portals by casting, and rods and pearls by killing and bartering. Nothing in the
first five depends on chest looting.

---

## Sources

- speedrun.com Minecraft forums:
  [new runner help (pie ray method)](https://www.speedrun.com/posts/2uo5x),
  [pie chart navigation](https://www.speedrun.com/posts/1h8es),
  [e ray for fortress](https://www.speedrun.com/post/v1kiu),
  [buried treasure without map](https://www.speedrun.com/posts/hy41n),
  [RSG quadrant questions](https://www.speedrun.com/mcbe/forums/n20w6),
  [Questions related to RSG](https://www.speedrun.com/posts/n0lfs),
  ["always go east or west"](https://www.speedrun.com/posts/3bit9),
  [bastion route times](https://www.speedrun.com/posts/3n370),
  [blind coordinates](https://www.speedrun.com/mc/forums/2yx35),
  [calculator ruling](https://www.speedrun.com/mc/thread/aaa6u)
- Ninjabrain Bot: [README](https://github.com/Ninjabrain1/Ninjabrain-Bot),
  [Boat measurements](https://github.com/Ninjabrain1/Ninjabrain-Bot/wiki/Boat-measurements)
- Community stronghold navigation doc (pie spikes, mineshaft bait):
  [Google Doc export](https://docs.google.com/document/d/1NEJ_BaQOqyDlt-h2GiUg4zXlqBHv8YfMVdGpQhDLD8U/export?format=pdf)
- MCSR beginner guide: [Nether](https://piglinblaze.github.io/MCSR_Beginner_Guide_School_Project/HTML/TheNether.html),
  [End](https://piglinblaze.github.io/MCSR_Beginner_Guide_School_Project/HTML/TheEnd.html)
- speedrunmc guides (could not be fetched from the research environment; cited from search results):
  [buried treasure](https://speedrunmc.netlify.app/guide/buried_treasure),
  [stronghold](https://speedrunmc.netlify.app/guide/stronghold),
  [bastion](https://speedrunmc.netlify.app/guide/bastion)
- Wikibooks: [Minecraft Speedrunning/Shipwrecks](https://en.wikibooks.org/wiki/Minecraft_Speedrunning/Shipwrecks)
- Minecraft Wiki (generation numbers; not reachable from the research environment, so check them against the 26.2
  data): [Nether Fortress](https://minecraft.wiki/w/Nether_Fortress),
  [Bastion Remnant](https://minecraft.wiki/w/Bastion_Remnant), [Stronghold](https://minecraft.wiki/w/Stronghold),
  [Eye of Ender](https://minecraft.wiki/w/Eye_of_Ender), [Buried Treasure](https://minecraft.wiki/w/Buried_Treasure),
  [Talk:Buried Treasure](https://minecraft.wiki/w/Talk:Buried_Treasure), [Shipwreck](https://minecraft.wiki/w/Shipwreck),
  [Ruined Portal](https://minecraft.wiki/w/Ruined_Portal), [Debug screen](https://minecraft.wiki/w/Debug_screen),
  [Ender Dragon](https://minecraft.wiki/w/Ender_Dragon)
- Debug profiler internals: [NeoForge debug profiler docs](https://docs.neoforged.net/docs/misc/debugprofiler),
  [Debug screen (wiki mirror, 2025-11)](https://wiki.ronlab.site/content/minecraftwiki_en_all_maxi_2025-11/F3),
  [debug screen keys, Java 26.x](https://wikily.gg/minecraft/charts/debug-screen-keys)
- Overview: [Minecraft speedrunning (Wikipedia via Wikiwand)](https://www.wikiwand.com/en/articles/Minecraft_speedrunning)
