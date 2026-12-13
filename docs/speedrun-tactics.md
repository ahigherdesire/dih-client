# Speedrun tactics, mapped to DIH Client's `#beat`

This document lists the tactics human Minecraft: Java Edition speedrunners use, mainly in **Any% Random Seed Glitchless
(RSG)**, plus the Set Seed (SSG) and any% techniques that a survival bot can also use. For each tactic it gives:

- **What** it is.
- **Mechanics**: the vanilla behaviour that makes it work. Most runs are played on 1.16.1, and 1.16.2 and later
  versions changed several numbers. DIH Client targets **26.2**, so each tactic notes where the number may differ there.
  Anything marked *(verify on 26.2)* should be checked against the game's data or code before we rely on it.
- **Needs**: the items or conditions it requires.
- **Gain**: the time it saves, or why it is safer.
- **DIH status**: whether `#beat` already does it, with the source file paths. "Yes", "Partly" and "No" come from
  reading and grepping the code at commit `befafc8`.

The target is the competitor's 27-minute time. For scale, top 1.16.1 RSG runs finish in under 10 minutes and a
competent human runner takes 15–20, so the human route has a lot of room to spare.

Paths are relative to `src/main/java/baritone/` unless they start with `src/`.

---

## 0. How `#beat` is laid out today (for reference)

- Phases: `beat/Phase.java` runs GEAR → PORTAL → BLAZE_RODS → PEARLS → HOME → EYES → STRONGHOLD → END → DRAGON. In
  speedrun mode, GEAR becomes 7 beds (`Phase.SPEEDRUN_BEDS`), with 6 rods and 12 pearls.
- HOME returns to the Overworld **through the same portal** (`Goal.AtLocation(Location.OVERWORLD)`, and
  `acquire/exec/TravelRunner.java` uses `PortalMemory`). The stronghold is then reached on foot in the Overworld.
- The planner (`acquire/planner/AcquirePlanner.java`) picks sources from mining, crafting, smelting, killing mobs and
  bartering (`acquire/model/*Source.java`). **No source reads structure loot chests.** `Location` knows only
  OVERWORLD, NETHER, END, FORTRESS and STRONGHOLD (`acquire/model/Location.java`), so villages, shipwrecks, buried
  treasure, ruined portals and bastions do not exist as places for it.
- Stronghold position (`acquire/exec/LocateRunner.java`): when `strongholdByEyes` is on (the default,
  `src/api/java/baritone/api/Settings.java:64`) it triangulates with eyes. Otherwise it asks the integrated server
  (`/locate`-style, including the portal room itself and skipping strongholds under water) or uses a seed cracked by
  SeedCrackerX (`util/DihSeedCrackerPlugin.java`). Fortresses are found the same way, or by exploring in a straight
  line for up to 2000 blocks.

---

## 1. Overworld start

### 1.1 Structure-loot openers (village, shipwreck, buried treasure, ruined portal, desert temple)

**What.** Runners do not mine and smelt iron from scratch. They spawn, look for a structure in view, and take the
loot:

- **Buried treasure.** Follow a shipwreck's treasure map, or dig at chunk offset (9, 9) next to a beach. The chest
  is guaranteed to hold a Heart of the Sea and usually has **iron ingots** (often 5+), gold, TNT and cooked cod/salmon (food). This was the strongest 1.16.1 opener.
- **Shipwreck.** The supply chest gives food, paper and sometimes TNT. The treasure chest gives iron ingots and
  nuggets, gold and emeralds. The map chest points to buried treasure.
- **Village.** Hay bales (9 wheat = 3 bread each) and bread in chests, iron from the blacksmith/weaponsmith chest,
  **beds from houses** (one per villager bed, already crafted), and sometimes an iron golem (3–5 iron).
- **Ruined portal.** The chest has obsidian, flint and steel, a fire charge, gold ingots, gold nuggets and golden
  armour. The frame is often completable: 0–3 missing obsidian, or crying obsidian that has to be replaced. Runners
  often enter the Nether in under 2 minutes this way.
- **Desert temple.** 4 chests with gold, iron, emeralds and sometimes golden apples, plus 9 TNT under the floor.

**Mechanics.** Every chest rolls a loot table (`chests/buried_treasure`, `chests/shipwreck_treasure`,
`chests/village/village_weaponsmith`, `chests/ruined_portal`, `chests/desert_pyramid`) when it is first opened.
Opening a chest is instant, whereas smelting iron takes 10 s per ingot (5 s in a blast furnace). The tables have
changed several times since 1.16. For example, 1.20 added trim templates and sherds, which dilute some tables
*(verify on 26.2 by reading the jar's `loot_table/chests/*.json`; `acquire/knowledge/VanillaKnowledge.java` already
loads every loot table, so the expected counts are available to the planner)*.

**Needs.** A way to see the structure: the client's render distance, or the seed through `#seedmap` and
`#structure` (`util/JourneyMapHelper.java`). Buried treasure also needs a shovel or hand to dig.

**Gain.** About 1–3 minutes per run compared with mining and smelting the ~10 iron the bucket portal and tools need. A
ruined portal can save the whole cast (~1–2 min). Village beds replace the speedrun's sheep-shearing phase for the
dragon (7 beds = 21 wool = several sheep).

**DIH status: No.** Loot tables are loaded (`acquire/knowledge/LootReader.java`, `VanillaKnowledge.java:360`), but
only for block drops, mob drops and barters. There is no chest source in `acquire/model/` and no structure
`Location`. Beds come only from sheep (`Phase.SPEEDRUN_BED`, `AcquirePlanner.SPEEDRUN_BEDS`).

### 1.2 Finding structures

**What.** Runners pick a route by what they see from spawn: ocean → shipwreck/treasure, plains → village, and a
ruined portal anywhere. Without a seed they use visual cues (shipwreck masts, village roofs, lit lava from ruined
portals). With the seed (SSG, or a seed-cracker in practice tools), the exact positions are known.

**Mechanics.** Every structure type generates on a fixed region grid (spacing and separation in
`worldgen/structure_set`), so at most one start per region, and it must pass a biome check.

**DIH status: Partly.** `#seedmap` and `#structure` know where structures are when a seed is available
(`util/JourneyMapHelper.java`, `util/DihSeedCrackerPlugin.java`), but the planner never uses them as sources.

### 1.3 Iron, tools and the minimum kit

**What.** A typical RSG kit is a stone pickaxe and axe (or wooden ones and then stone), 1–3 buckets, flint and
steel (gravel → flint plus 1 iron), and a stone sword or axe. Runners skip armour entirely; at most they keep golden
boots or a golden helmet for piglins.

**Mechanics.** A bucket costs 3 iron, flint and steel 1 iron plus flint (10% per gravel block broken without
Fortune, *verify on 26.2*). An axe does more damage per hit than a sword of the same tier but attacks more slowly.
Runners use the axe for blazes and endermen when they have no sword.

**DIH status: Yes, mostly.** The speedrun route drops all armour (`AcquirePlanner.SPEEDRUN_NETHER_GEAR` is a single
stone sword) and plans 4 buckets for the cast (`CAST_BUCKETS = 4`, minimum 2). See §2.1 for the one-bucket method,
which would cut this.

### 1.4 Food on the way

**What.** Runners eat whatever they pass: hay → bread, cooked fish from chests, and early sheep/cows/pigs for raw
meat (cooked on the furnace that is already smelting). In the Nether they kill hoglins for porkchops.

**DIH status: Partly.** `acquire/exec/FoodGoal.java` picks the cheapest food by plan cost. `EatBehavior.java`,
`HealthPolicy.java` and `Meal.java` eat between fights. Without chest sources it cannot take hay or bread from
villages (§1.1).

---

## 2. Getting into the Nether

### 2.1 Lava-pool portal ("bucket portal"), one-bucket variant

**What.** The runner finds a surface lava pool and builds a mould with dirt or cobblestone. With **one water
bucket** they turn the pool's lava sources into obsidian **in place**: place water so it flows over a lava source,
then pick the water back up. They shape the frame by choosing which sources get covered and by placing lava with a
second bucket only where the pool lacks a source. Lighting happens with flint and steel or by placing lava next to
the frame plus fire.

**Mechanics.** Flowing water that touches a lava **source** turns it into obsidian. Flowing water touching **flowing**
lava makes cobblestone. A frame needs 10 obsidian (corners are optional, the minimum interior is 2×3). A portal can
also be lit by fire spreading from lava next to it. This is slow and RNG-dependent, so runners use flint and steel.

**Needs.** 1 water bucket (3 iron), ~10–20 mould blocks and flint and steel. An extra empty bucket helps.

**Gain.** Saves the iron for 2–3 extra buckets (6–9 iron, ~1 min of mining and smelting). Casting directly on the
pool also avoids walking back and forth.

**DIH status: Partly.** `acquire/exec/PortalCaster.java` and `PortalCast.java` cast the frame beside a lava pool,
carrying lava one bucket at a time. `AcquirePlanner` asks for 4 buckets and accepts 2 (`CAST_BUCKETS`,
`CAST_MIN_BUCKETS`). The in-pool, one-bucket cast is not implemented. `ObsidianRunner.java` casts single obsidian
blocks for a 10-obsidian frame.

### 2.2 Ruined portal completion

**What.** The runner fills the missing blocks of a ruined portal frame with obsidian from its chest, or from a
1-block cast, and lights it. Crying obsidian in the frame has to be mined out (diamond pickaxe) or bypassed by
building a smaller frame inside.

**Gain.** About 1–2 minutes when one is near spawn.

**DIH status: No.** `PortalFrame.java` only builds a fresh frame on flat ground. It does not complete an existing
one.

### 2.3 Other portal methods

- **Bastion/barter obsidian exit portal.** Obsidian is a common barter (see §3.3), so runners often get the 10
  obsidian for their *exit* portal while bartering for pearls. → DIH: partly. `TravelRunner` builds a `PortalFrame`
  from 10 held obsidian, but the planner never asks for obsidian as a barter target for a second portal (§5.2).
- **Fire-charge lighting.** A fire charge from a ruined portal chest or a barter lights portals like flint and
  steel. → DIH: only flint and steel is planned (`AcquirePlanner.java:689`, `:693`).
- **Diamond pickaxe + mined obsidian.** Slow. Runners don't do this. DIH avoids it too.

---

## 3. Bastions and bartering

### 3.1 Bastion types and routing

**What.** A bastion remnant is one of four layouts:

- **Housing units.** Many piglins and gold blocks around the central pit. The most common choice.
- **Bridge.** A long rampart with gold blocks and chests, and many piglins. Runners like it for fast gold.
- **Hoglin stables.** Gold is hidden in chests and floors. Hoglins make it dangerous.
- **Treasure room.** Lots of gold blocks at the centre, guarded by magma cubes and piglin brutes. Dangerous.

Runners learn a fixed "route" per type: where the gold blocks and chests are. They then dig into a
**barter spot**: a 1×1 hole or a small covered pocket where piglins can reach the gold they drop but can't easily hit
them.

**Mechanics.** In 1.16.2+, bastions and fortresses share one structure grid in the Nether (`nether_complexes` set:
spacing 27 chunks, separation 4; bastion weight 3, fortress weight 2, *verify on 26.2*). So each ~432×432 block
region holds exactly one of them, unless a biome rules it out (bastions don't spawn in basalt deltas). Piglins become
hostile to a player who opens a chest or breaks a gold block or gilded blackstone within their sight
(`#piglin_loved` / `guarded_by_piglins` tag), even if the player wears gold.

**Needs.** One piece of golden armour (boots are cheapest at 4 gold), a pickaxe for gold blocks, and blocks to dig
in or wall up.

**Gain.** A bastion is the densest source of both piglins and gold. A typical 1.16 run spends 2–4 minutes there and
leaves with pearls, string, obsidian and fire resistance.

**DIH status: No.** `BarterRunner.java` and `BarterTactics.java` barter with any adult piglins they find, but there is
no bastion location, no route through a layout, and no gold-block or chest looting. Gold is planned only from
ingots held or mined (`VanillaKnowledge.readBarters`).

### 3.2 Gold sources

| Source | Yield | Notes |
|---|---|---|
| Gold block in a bastion | 9 ingots | Angers piglins that see it broken |
| Bastion chests | Ingots, gold blocks, gilded blackstone | Opening angers piglins that see it |
| Gilded blackstone | 10% chance of 2–5 nuggets, otherwise itself | Angers piglins |
| Nether gold ore | 2–6 nuggets | Everywhere in the Nether, any pickaxe |
| Ruined portal chest | Ingots, nuggets, golden armour/tools | Overworld |
| Buried treasure, desert temple | Ingots | Overworld |

**DIH status: Partly.** Mining nether gold ore follows from the block-drop tables. Bastion blocks and chests are not
targeted.

### 3.3 What to trade for (the barter table)

In 1.16.2 and later (and still in current versions, *verify on 26.2* since `VanillaKnowledge` reads the live
`gameplay/piglin_bartering` table), one gold ingot rolls once on a table of total weight 459. The speedrun-relevant
entries are:

| Item | Weight | Chance | Count | Expected per ingot |
|---|---|---|---|---|
| Ender pearl | 10 | 2.18% | 4–8 (1.16.1: 2–4, weight 20/423) | 0.131 |
| String | 20 | 4.36% | 3–9 | 0.26 (→ wool → beds) |
| Obsidian | 40 | 8.71% | 1 | 0.087 |
| Crying obsidian | 40 | 8.71% | 1–3 | — (respawn anchor) |
| Fire Resistance potion | 8 | 1.74% | 1 | 0.017 |
| Splash Fire Resistance | 8 | 1.74% | 1 | 0.017 |
| Gravel | 40 | 8.71% | 8–16 | flint source |
| Fire charge | 40 | 8.71% | 1 | lights portals |
| Soul Speed book/boots | 5 / 8 | — | — | movement on soul sand |

**Mechanics.** A piglin "admires" the ingot for 6 seconds (120 ticks) and then throws the result. Each piglin handles
one ingot at a time, so runners throw ingots to **many piglins in parallel**.

**Gain.** About 92 ingots give 12 pearls (expected), alongside ~8 obsidian (an exit portal), ~24 string
(≈ 6 wool → 2 beds) and about 1.5 fire resistance potions as a side benefit.

**DIH status: Partly.** `BarterRunner`/`BarterTactics` throw one ingot to each piglin that is not already admiring
one (parallel bartering, which is good). The step only collects what the goal wants. **It does not keep fire
resistance, obsidian or string for later use**, and the planner doesn't credit them. Fire resistance is not
referenced anywhere in `acquire/`, `combat/` or `guardian/`.

### 3.4 Barter traps (the "piglin pen")

**What.** The runner stands in a 1×1 hole, 2 deep, or behind a fence or slab, and drops gold so that piglins crowd
around but can't hit back if they become angry. Some runners lure piglins into a pen with gold on the ground.

**DIH status: No.** Bartering is done in the open, protected only by gold armour.

---

## 4. Fortress and blazes

### 4.1 Finding the fortress

**What.** In RSG, runners read the terrain from the Nether ceiling or from a high pillar, and they know the
fortress/bastion grid: if the region you spawned in held a bastion, the fortress is in a neighbouring region, often
within 100–300 blocks. Fortress corridors run along the X or Z axes, so once one is seen, it can be followed.
Pre-1.16 runners used the "Z axis" rule for fortress strips. That rule doesn't apply since 1.16.

**Mechanics.** See §3.1 for the shared grid. A fortress's spawner room is in the "fortress" piece group at the end of
corridor branches.

**DIH status: Partly.** `LocateRunner` uses the integrated server or the seed. Without either, it explores straight
ahead for up to 2000 blocks (`LocateRunner.EXPLORE_BLOCKS`) and then heads for nether bricks in view.
`FortressWalk.java` walks the fortress floor to find spawners. There is no region-grid reasoning (e.g. checking the
neighbouring regions in turn, or "bastion here ⇒ fortress in the next region").

### 4.2 Blaze fighting tricks

- **Fight at the spawner, from cover.** Stand where only 1–2 blazes can see you: around a corner of the spawner
  room, below the spawner, or behind a block you placed. Blazes only fire when they have line of sight. Runners also
  place blocks to box the spawner in partly so that blazes spawn close and in the open.
  - Mechanics: the spawner activates within 16 blocks; spawns are 200–799 ticks apart, up to 4 per spawn, at most 6
    nearby; blazes spawn at block light ≤ 11 (*verify on 26.2*). Do **not** light the room.
  - DIH: **Partly.** `KillRunner` waits next to the spawner (`KillRunner.java:51–57`, `:232`) and rests before the
    next dangerous mob (`:192`). It does no cover placement and no line-of-sight positioning.
- **Shield.** A shield blocks fireballs. DIH: the shield is in the normal route's Nether gear and in
  `combat/CombatRunner.java` and `GearEquip.java`, but the speedrun route takes no shield (`SPEEDRUN_NETHER_GEAR`).
- **Snowballs.** A snowball does 3 damage to a blaze, so 7 snowballs kill one, at range, without line-of-sight
  risk. Few runners bother, but it is cheap for a bot if snow is nearby. DIH: no, beyond the clicker utility
  `dihclient/util/DihCombatClicker.java`.
- **Fire resistance.** With a barter potion, fireballs only do impact damage, and lava falls are survivable. DIH: no.
- **Crits.** A falling hit does 1.5× damage. DIH: yes, `combat/Crits.java`.
- **Bow.** DIH has `combat/BowMath.java` and bow use in `CombatRunner`. Runners rarely bow blazes, but a bot with
  perfect aim could.
- **Rods needed.** 6 rods = 12 powder = 12 eyes. In RSG, runners stop at 5–7 depending on pearls, because the
  portal room usually has 1+ frames pre-filled (each frame has a 10% chance to hold an eye, expected 1.2 per portal)
  and because eyes can be picked back up after a throw. DIH: wants 6 in speedrun mode (`Phase.SPEEDRUN_BLAZE_RODS`)
  and 7 otherwise. That is fine, but see §6.4 for crafting eyes on demand.

---

## 5. Pearls

### 5.1 Bartering vs. hunting endermen

**What.** In 1.16+, most runners **barter**, because it happens next to gold and piglins and yields obsidian and
string at the same time. Hunting endermen is the backup: in **warped forests**, which spawn almost only endermen
(plus striders), or in the Overworld at night or in the End. An enderman drops 0–1 pearls (+1 per Looting level), so
12 pearls need ~24 kills.

**Gain.** Bartering with a housing bastion gets 12+ pearls in ~2–3 minutes. A warped forest hunt takes about
3–5 minutes and is riskier without traps.

**DIH status: Yes, both.** The planner chooses between `BarterSource` and `KillSource`. `KillRunner` heads for a
warped forest in the Nether (`KillRunner.java:34`).

### 5.2 Enderman traps

- **Boat trap.** An enderman that walks into a boat sits in it and can't teleport. DIH: **yes**,
  `acquire/exec/EndermanBoatTrap.java`, with the boat planned in `AcquirePlanner` (`BOATS`, `BOAT_BUDGET`).
- **Two-high ceiling.** An enderman is 2.9 blocks tall, so the player stands under a 2-block-high roof (or in a
  1-wide, 2-high tunnel). The enderman can't step in and gets hit on its legs. DIH: no.
- **Water/rain.** Water damages endermen and makes them teleport away. Runners escape this way, but they don't kill
  with it. DIH: the brief describes an "EndermanRefuge" (escape into water or a 2-deep pit). **No class or method
  with that name exists at `befafc8`**. `grep -rn -i refuge` finds nothing; the only "two-deep pit" is the dragon
  fight's (`DragonRunner.java:119`, `:581`). It may live on another branch.
- **Pitched view.** Don't look an enderman in the eyes until ready, so it isn't provoked. DIH: yes in the End
  (`DragonRunner` keeps the pitch down; `SAFE_PITCH`, `STARE_MARGIN`).

---

## 6. Finding the stronghold

### 6.1 Triangulation (two throws)

**What.** The runner throws an eye and reads its angle with F3, moves sideways (or forward), throws again and
intersects the two rays. A calculator such as Ninjabrain Bot gives the distance and a confidence. The rule of thumb
is distance ≈ 1000 / Δangle for a short sideways move.

**Mechanics.** An eye flies toward the nearest stronghold's start (the starter staircase) and has a 20% chance to
break. 1.16-era guides say the eye points at chunk-offset (4, 4). Newer community posts say (8, 8). *Verify on 26.2
in `EyeOfEnder`/`StrongholdPieces`*. Knowing the exact offset lets the estimate snap to the chunk grid ("8,8"
snapping), which turns a ±20-block estimate into an exact block to dig at.

**DIH status: Yes.** `acquire/exec/LocateRunner.java` (throw, read flight, pick up, move 120 blocks aside and 80
ahead, re-throw at 160 blocks and at 24 blocks), and `EyeTriangulation.java`. It does not snap to the chunk offset.

### 6.2 Stronghold rings and "first-ring" knowledge

**What.** In 1.9+, 128 strongholds sit in 8 rings. The first ring holds 3 strongholds, about 120° apart, at
1280–2816 blocks from (0, 0) *(verify on 26.2; these numbers have been stable since 1.9)*. So a single throw plus
"it is in the first ring" already gives a usable distance estimate.

**DIH status: Partly.** `LocateRunner.dryStronghold` reads the ring positions from the server when it has one. The
eye method doesn't use ring bounds to bound its estimate.

### 6.3 Nether travel (the big one)

**What.** After blazes and pearls, runners **don't** go home through the entry portal. They do one of these:

1. **Educated travel.** Throw once (in the Overworld after a quick exit), or use ring knowledge, then travel in the
   Nether to `(stronghold / 8)` and build an exit portal there. 1 Nether block = 8 Overworld blocks.
2. **Blind travel.** With no throw, travel in the Nether to a spot ~150–250 blocks from (0, 0), i.e. 1200–2000
   Overworld blocks, inside the first ring. Exit, throw, and the stronghold is usually < 400–600 blocks away.
   Ninjabrain Bot gives "blind" coordinates with a high chance of < 400 blocks.
3. **8-8 / snapping.** Combined with §6.1: at the exit, one or two throws and chunk-offset snapping, then dig
   straight down at the starter staircase.

**Mechanics.** Nether coordinates are scaled 1:8 with Overworld coordinates. A portal exit is created or linked
within 128 Overworld blocks (16 Nether) of the scaled point.

**Needs.** 10 obsidian (from barters; 4 corners not needed) and flint and steel or a fire charge. Alternatively, an
in-Nether cast is not possible because water evaporates, so obsidian must be carried.

**Gain.** This is the **largest single time-save** missing. A first-ring stronghold is ~1300–2800 blocks from the
origin and usually 1000–2000 blocks from a spawn-area portal. On foot at ~5.6 b/s (sprint) that is 3–6 minutes plus
terrain. In the Nether the same is 125–250 blocks, i.e. 25–60 seconds plus ~15 s to build and light a portal.

**DIH status: No.** `Phase.HOME` is `Goal.AtLocation(Location.OVERWORLD)`. `TravelRunner` goes back through the
remembered portal (`PortalMemory`), and STRONGHOLD is then walked in the Overworld. Nothing plans obsidian for a
second portal, and nothing travels to a scaled coordinate.

### 6.4 Eye count and crafting on site

**What.** Runners craft eyes in the 2×2 inventory grid (the recipe is shapeless: 1 pearl + 1 powder) and keep
**powder + pearls** until they know how many frames are missing. They pick up thrown eyes that didn't break.

**Gain.** Fewer rods and pearls needed: 1–2 fewer of each on average (one frame in ten is pre-filled). That is about
15–60 s of blaze/pearl farming.

**DIH status: Partly.** Thrown eyes are picked up (`LocateRunner` `Throw.PICKUP`). `EndTravelRunner` only places
eyes in empty frames. But the EYES phase crafts all 12 up front (`Phase.EYES_WANTED`) and the rod and pearl targets
assume 12.

---

## 7. Inside the stronghold

### 7.1 Dig to the staircase, then find the portal room

**What.** At the predicted staircase (chunk offset, §6.1), runners dig straight down, or staircase-dig, into the
starter staircase. They then find the portal room by:

- **Last throw inside.** An eye thrown near the staircase dives at it, which confirms the position.
- **Layout knowledge.** The portal room is generated as one of the branching pieces, usually within ~100 blocks of
  the start. Runners tunnel through walls in a straight line rather than follow corridors, and they look for the
  portal room's lava and silverfish spawner, and for the iron bars and stairs of its entrance.
- **"Hearing" silverfish.** Unreliable. Not a standard technique.

**Mechanics.** Stronghold pieces are placed by `StrongholdPieces`. The portal room is forced once the piece budget
runs low, so it tends to be in the deeper part of the generation tree.

**DIH status: Partly.** In singleplayer or with the seed, `LocateRunner.portalRoom` reads the portal-room piece's
bounding box directly, which is better than any human. With eyes only, it walks to the estimate and stops once an end
portal frame is close (`BaritoneWorldView.here`). There is no portal-room search strategy beyond Baritone's normal
pathing, and no straight tunnelling through walls.

### 7.2 Filling the portal and jumping in

**DIH status: Yes.** `acquire/exec/EndTravelRunner.java` and `EndPortalRoom.java` fill the empty frames and step in
with the movement keys.

---

## 8. Dragon fight

### 8.1 One-cycle with beds

**What.** Wait for the dragon to perch on the exit-portal fountain. Then place a bed against its head (from below or
beside the fountain) and click it. Beds explode in the End (power 5, setting fire). Runners take 4–6 beds to kill a
200 HP dragon in a single perch, often standing in a 1-deep hole or with a block in front to take less blast.

**Mechanics.** Explosion damage depends on exposure and distance. The dragon's head takes full damage and body parts
take about 1/4 + 1 *(verify on 26.2 in `EnderDragon.hurt`)*. While perched (sitting phases), arrows don't hurt it.
The dragon decides to land with a chance of 1 in (3 + crystals left) each time it finishes a holding-pattern path, so
fewer crystals means more frequent perches.

**DIH status: Yes.** `acquire/exec/DragonRunner.java` waits at `POST_DISTANCE` from the portal, computes each blast
with the game's own explosion maths and a health margin (`BED_POWER`, `BLAST_MARGIN`), digs a two-deep pit
(`:119`, `:581`) and falls back to sword hits on the head. It plans 7 beds (`SPEEDRUN_BEDS`).

### 8.2 Zero-cycle

**What.** The runner kills the dragon **before its first perch**. Right after entering, the dragon flies over the End
spikes on a predictable path (it depends on which spike heights the seed gives, the "front/back diagonal" names come
from that). The runner pillars or bridges to the right spike and blows up beds at the dragon as it passes low.

**Gain.** It removes the wait for the perch, often 30–90 s and occasionally several minutes with "perch luck".

**Needs.** Beds (5–7), blocks to pillar, and precise knowledge of the dragon's node path. It is hard for humans. For a
bot that can simulate the dragon's path nodes, it is mainly an engineering problem.

**DIH status: No.**

### 8.3 Crystals

**What.** Runners doing one-cycle usually **ignore** crystals (bed damage outpaces healing). Some knock down one or
two with arrows to raise the perch chance. Caged crystals on the two tallest spikes are hard to reach.

**DIH status: No crystal handling** (`grep -i crystal` finds nothing in `acquire/`, `combat/` or `guardian/`). With
the bow kit of the normal route (`END_GEAR`), shooting the uncaged crystals while waiting would shorten the wait. The
speedrun route has no bow.

### 8.4 "Stand in the fountain"

**What.** While waiting for the perch, runners stand at the fountain or just beside it, under the dragon's landing
spot, so they're in position the moment it lands. They dodge the breath by staying out of its line, and duck into a
hole when it charges.

**DIH status: Yes, in effect.** It waits by the exit portal at a fixed distance, out of the dragon's breath
(`BREATH_DISTANCE`, `FLAME_CLEAR`, `DODGE_DISTANCE`).

### 8.5 Respawn-anchor explosions

**What.** A charged respawn anchor explodes (power 5) when used outside the Nether, like a bed. It needs 6 crying
obsidian and 3 glowstone to craft, plus glowstone blocks to charge. Both come from barters and bastions. Used when
beds are short.

**DIH status: No.** Only beds (`DragonRunner`).

### 8.6 Bow use

**What.** Arrows damage the dragon in flight (not when perched). Runners rarely use them in RSG.

**DIH status: Partly.** The normal route carries a bow (`END_GEAR`). `DragonRunner` uses beds and the sword, not
the bow.

---

## 9. Food and health

| Tactic | Mechanics | DIH status |
|---|---|---|
| Eat only when a full item's value fits (avoid overeating) | Hunger 20, saturation ≤ hunger. Fast regeneration at hunger 20 with saturation | Yes: `EatBehavior.java`, `Meal.java`, `FoodChoice.java` |
| Rest/eat between fights | Regeneration needs hunger ≥ 18 | Yes: `HealthPolicy.java`, `KillRunner.java:192` |
| Sprint-jumping costs more hunger | Sprinting 0.1 exhaustion/m, sprint-jump 0.2 per jump | Not modelled in planning |
| Bread from hay bales | 1 bale = 9 wheat = 3 bread | No (no chest/structure sources) |
| Porkchops from hoglins | 2–4 porkchops per hoglin, 8 hunger each cooked | Partly: hoglins are fought (`combat/CombatTactics.java:42`), FoodGoal could pick them |
| Golden carrots/apples | Not used in RSG | n/a |
| Fire resistance potion | 3 min of immunity to fire and lava | No |

---

## 10. Mob handling

| Mob | Runner tactic | DIH status |
|---|---|---|
| Hostiles in the open | Outrun them. Fight only if they block the route | Yes: `guardian/ThreatRanking.java` with `guardianAvoidFights` (Settings.java:1721) |
| Piglins | Wear one gold piece. Never open chests or break gold in their sight | Partly: gold armour in `BarterTactics`. No sight check while looting (because there is no looting) |
| Hoglins | Avoid, or kill for food. They flee from warped fungus | Fought as melee (`CombatTactics.java:42`). No warped-fungus repellent |
| Ghasts | Deflect fireballs by hitting them. Break line of sight | Partly: treated like a blaze (`combat/CombatRunner.java:97`). No fireball deflection |
| Endermen | Don't look at them. Boat trap. Two-high ceiling | Partly (§5.2) |
| Blazes | Cover, crits, shield (§4.2) | Partly |
| Zombified piglins | Never hit one: the whole group aggroes | Yes: in `AcquirePlanner.NEVER_KILL` |
| Silverfish (stronghold) | Don't break infested blocks. Leave quickly | Yes for pathing: Baritone avoids breaking infested blocks (`pathing/movement/MovementHelper.java:76`) |

---

## 11. Movement

| Tactic | Mechanics | Gain | DIH status |
|---|---|---|---|
| Sprint-jumping | ~7.1 b/s vs ~5.6 b/s sprinting on flat ground | ~25% faster travel | Baritone sprints. `parkour/sim/PlayerPhysics.java` and `GuardianProcess.java:404` can sprint-jump, but normal pathing doesn't bunny-hop. Worth checking |
| Boats on water | ~8 b/s on water, much more on ice | Faster ocean crossings | No (boats only trap endermen) |
| Water-bucket clutch | Water cancels fall damage | Safe long drops | Yes: `GuardianProcess` `WATER_CLUTCH`, `CLUTCH_HEIGHT` |
| Pillaring up | Jump and place a block under you | Escape, scout | Yes: Baritone pillars; `DragonRunner` uses pillars |
| Dig straight down onto the staircase | Saves walking corridors | 10–30 s in strongholds | No |
| Pearl travel | Pearls teleport where they land | Crossing gaps | No |
| Soul Speed | Faster on soul sand/soil | Nether travel | No |
| Straight-line Nether travel (bridging or tunnelling) | Straight lines in the Nether | Faster Nether travel | Partly (Baritone bridges and tunnels) |

---

## 12. Inventory and time-saving tricks

- **2×2 crafting** for eyes, planks, sticks and buttons. No crafting table trip. DIH: `CraftRunner.java` chooses
  stations. Check that shapeless 2-item recipes use the inventory grid (`StationFinder`).
- **Stack-and-go smelting.** Smelt while doing something else, then come back. DIH: `SplitSmeltRunner.java` and
  `SmeltRunner.java` exist. It is not clear the run walks away while the smelt proceeds.
- **Throw away junk** to keep pickups going. DIH: `JunkPolicy.java`.
- **Don't wait for perfect gear.** Speedrunners go in with a stone sword. DIH: yes, `SPEEDRUN_NETHER_GEAR`.

---

## 13. Prioritised list of missing tactics

Ranked by **time saved ÷ implementation effort**. The time saved is a rough average per RSG-like run, and the effort
is relative to the existing code.

| # | Tactic | Avg. time saved | Effort | Why it ranks here |
|---|---|---|---|---|
| 1 | **Nether travel to the stronghold**: exit at `(stronghold/8)` with a second portal from barter obsidian (§6.3) | 3–5 min | Medium: a new HOME goal that travels in the Nether to a scaled target, plus 10 obsidian in the barter step. `PortalFrame`/`TravelRunner` already build and light a frame | Biggest single gap |
| 2 | **Blind travel** when the stronghold isn't known (no seed, eyes mode): go to ~200 Nether blocks from the origin in the player's quadrant, exit, triangulate (§6.3) | 2–4 min on servers | Low once #1 exists | Reuses #1 |
| 3 | **Keep barter by-products**: obsidian (exit portal), string (beds), fire resistance, fire charges (§3.3) | 1–2 min (no separate bed/flint work), plus safety | Low: let `BarterRunner` pick up and keep these, and credit them in the planner | Cheap, and needed by #1 |
| 4 | **Craft eyes on demand at the portal room** (§6.4) | 0.5–1 min | Low: shapeless 2×2 recipe, count empty frames in `EndPortalRoom` first | Small change |
| 5 | **Structure chests as sources**: buried treasure, shipwreck, village, ruined portal, desert temple (§1.1) | 1–3 min | Medium–high: a new `LootSource` reading `chests/*` tables, with structure positions from the seed or what's in view | Large gain, but needs world knowledge |
| 6 | **Village beds and hay** (§1.1) | 1–2 min (vs. shearing sheep) | Low once #5 exists | |
| 7 | **Bastion routing**: gold blocks and chests, barter pen (§3.1–3.4) | 1–2 min, plus safety | Medium–high: layout recognition and piglin sight checks | |
| 8 | **One-bucket lava-pool portal** (§2.1) | ~1 min | Medium: a cast variant in `PortalCaster` | |
| 9 | **Ruined portal completion** (§2.2) | 1–2 min when present | Medium | Situational |
| 10 | **Blaze cover and line-of-sight positioning**, plus a shield or fire resistance (§4.2) | 0.5–1 min, plus a lot of safety | Medium | Fewer deaths and retreats |
| 11 | **Sprint-jump in normal pathing** (§11) | ~10–20% of all walking | Medium (Baritone movement) | Broad but invasive |
| 12 | **Chunk-offset snapping and dig-down at the staircase** (§6.1, §7.1) | 20–60 s | Low–medium | |
| 13 | **Shoot crystals while waiting for the perch** (normal route with a bow) (§8.3) | 0–60 s | Low–medium | |
| 14 | **Region-grid fortress search** (§4.1) | 0.5–2 min when no seed | Medium | Only matters without seed or server |
| 15 | **Two-high-ceiling enderman trap** (§5.2) | Safety | Low | Backup for the boat trap |
| 16 | **Respawn-anchor dragon damage** (§8.5) | Safety (fewer beds) | Medium | |
| 17 | **Zero-cycle** (§8.2) | 0.5–1.5 min | High: dragon path prediction and spike climbing | Best saved for last |

---

## Sources

- Minecraft Wiki: [Bartering](https://minecraft.wiki/w/Bartering),
  [Bastion Remnant](https://minecraft.wiki/w/Bastion_Remnant),
  [Nether Fortress](https://minecraft.wiki/w/Nether_Fortress), [Blaze](https://minecraft.wiki/w/Blaze),
  [Monster Spawner](https://minecraft.wiki/w/Monster_Spawner), [Enderman](https://minecraft.wiki/w/Enderman),
  [Stronghold](https://minecraft.wiki/w/Stronghold), [Eye of Ender](https://minecraft.wiki/w/Eye_of_Ender),
  [End Portal](https://minecraft.wiki/w/End_Portal), [Ender Dragon](https://minecraft.wiki/w/Ender_Dragon),
  [Bed](https://minecraft.wiki/w/Bed), [Respawn Anchor](https://minecraft.wiki/w/Respawn_Anchor),
  [Nether Portal](https://minecraft.wiki/w/Nether_Portal), [Obsidian](https://minecraft.wiki/w/Obsidian),
  [Ruined Portal](https://minecraft.wiki/w/Ruined_Portal), [Buried Treasure](https://minecraft.wiki/w/Buried_Treasure),
  [Shipwreck](https://minecraft.wiki/w/Shipwreck), [Village](https://minecraft.wiki/w/Village),
  [Hunger](https://minecraft.wiki/w/Hunger), [Sprinting](https://minecraft.wiki/w/Sprinting),
  [Structure set](https://minecraft.wiki/w/Structure_set).
- Wikipedia/Wikiwand, [Minecraft speedrunning](https://www.wikiwand.com/en/articles/Minecraft_speedrunning) (zero
  cycle, bed counts).
- speedrun.com forums: [best Nether coordinates to go back to the Overworld](https://www.speedrun.com/mc/forums/2yx35),
  [triangulation tips (1.9+)](https://www.speedrun.com/mc/forums/de7g4),
  [eyes point to 8,8 in the chunk](https://www.speedrun.com/posts/4d1tk),
  [zero cycle discussion](https://www.speedrun.com/posts/m5plm),
  ["How to beat Minecraft in 6 minutes glitchless, explained"](https://www.speedrun.com/posts/jx6ku).
- [Spigot issue SPIGOT-6252: "Ender Dragon cannot be one-cycled"](https://hub.spigotmc.org/jira/si/jira.issueviews:issue-html/SPIGOT-6252/SPIGOT-6252.html)
  (perch retry after a bed blast).
- [MCSR beginner guide, "The Nether"](https://piglinblaze.github.io/MCSR_Beginner_Guide_School_Project/HTML/TheNether.html);
  [Manual triangulation tutorial](https://stcrosland.github.io/wdd130-Reeder/Manual_tutorial.html);
  [Kowalk, "End portal triangulation" (PDF)](https://davidkowalk.github.io/end_portal_triangulator/docs/paper/triangulation.pdf);
  [Blind travel explained](https://www.mc-mod.net/speedrun-blind-travel-technique-explained/).
- Tools runners use: Ninjabrain Bot (stronghold calculator; github.com/Ninjabrain1/Ninjabrain-Bot).

Numbers marked *(verify on 26.2)* come from 1.16-era sources. Read them from the game jar before hard-coding them;
`acquire/knowledge/VanillaKnowledge.java` already loads loot and barter tables at runtime, so prefer those.
