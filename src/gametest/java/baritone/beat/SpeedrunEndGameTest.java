package baritone.beat;

import baritone.Baritone;
import baritone.acquire.AcquireControl;
import baritone.acquire.exec.InventoryReader;
import baritone.acquire.model.Goal;
import baritone.acquire.model.Location;
import baritone.api.BaritoneAPI;
import com.mojang.datafixers.util.Pair;
import dihclient.util.DihConfig;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces;

import java.util.ArrayList;
import java.util.List;

/**
 * The speedrun's End in a real client, on Normal: (1) dropped on the surface 400 blocks from a stronghold's portal room
 * with 14 eyes, {@code #acquire} goes to the End: it throws eyes to find the stronghold, digs down to it, finds the
 * portal room, fills the frame and jumps in; (2) dropped
 * on the main End island with beds, a stone sword and blocks, it kills the dragon. {@code DIH_DRAGON_CRYSTALS=keep}
 * leaves the end crystals up (by default they're removed, so the dragon perches often and the test is quick).
 * {@code DIH_SPEEDRUN_PARTS=stronghold} or {@code dragon} runs one part.
 */
@SuppressWarnings("UnstableApiUsage")
public final class SpeedrunEndGameTest implements FabricClientGameTest {
    private static final String SEED = "8675309";

    @Override
    public void runTest(ClientGameTestContext context) {
        context.runOnClient(client -> DihConfig.getGlobal().customMainMenu = false);
        System.setProperty("dih.dragon.trace", "true");
        String parts = System.getenv("DIH_SPEEDRUN_PARTS");
        boolean stronghold = parts == null || parts.isBlank() || parts.contains("stronghold");
        boolean dragon = parts == null || parts.isBlank() || parts.contains("dragon");
        List<String> report = new ArrayList<>();
        try {
            if (stronghold) report.add(stronghold(context));
            if (dragon) report.add(dragon(context));
        } finally {
            System.out.println("[SpeedrunEndGameTest]\n  " + String.join("\n  ", report));
            context.runOnClient(client -> Baritone.settings().acquireSpeedrun.value = false);
        }
        context.setScreen(TitleScreen::new);
    }

    private static TestSingleplayerContext world(ClientGameTestContext context) {
        TestSingleplayerContext world = context.worldBuilder()
                .setUseConsistentSettings(false)
                .adjustSettings(state -> {
                    state.setSeed(SEED);
                    state.setDifficulty(Difficulty.NORMAL);
                    state.setGameMode(WorldCreationUiState.SelectedGameMode.SURVIVAL);
                    state.setAllowCommands(true);
                })
                .create();
        context.waitFor(client -> client.player != null && client.level != null);
        return world;
    }

    // ---------------------------------------------------------------- the stronghold to the End

    private static String stronghold(ClientGameTestContext context) {
        try (TestSingleplayerContext world = world(context)) {
            // The one the bot goes for: the nearest not under water (it can't dig down through the sea).
            BlockPos room = world.getServer().computeOnServer(server -> {
                BlockPos dry = baritone.acquire.exec.LocateRunner.dryStrongholdRoom(server.overworld(), BlockPos.ZERO);
                return dry != null ? dry : portalRoom(server.overworld());
            });
            if (room == null) throw new AssertionError("no stronghold portal room found for seed " + SEED);
            System.out.println("[SpeedrunEndGameTest] portal room at " + room.toShortString());
            // On the ground a few hundred blocks off the room, so the bot has to find it with eyes of ender
            // (DIH_STRONGHOLD_START sets how far; spreadplayers with no spread places nobody).
            int away = Integer.parseInt(System.getenv().getOrDefault("DIH_STRONGHOLD_START", "400"));
            int startX = room.getX() + (int) (away * 0.71), startZ = room.getZ() + (int) (away * 0.71);
            // The chunk loaded first: an unloaded one reads as no ground at all.
            int startY = world.getServer().computeOnServer(server -> server.overworld().getChunk(startX >> 4, startZ >> 4)
                    .getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, startX & 15, startZ & 15) + 1);
            for (String command : List.of(
                    "/gamerule doDaylightCycle false",
                    "/time set 1000",
                    "/clear @p",
                    "/tp @p " + startX + " " + startY + " " + startZ,
                    // 12 for the portal and 2 to spare for throws that break.
                    "/give @p minecraft:ender_eye 14",
                    "/give @p minecraft:iron_pickaxe",
                    "/give @p minecraft:stone_sword",
                    "/give @p minecraft:cobblestone 64",
                    "/give @p minecraft:white_bed " + baritone.acquire.planner.AcquirePlanner.SPEEDRUN_BEDS,
                    "/give @p minecraft:cooked_beef 32")) {
                world.getServer().runCommand(command);
            }
            context.waitFor(client -> InventoryReader.count(client.player, "minecraft:cooked_beef") > 0);
            context.waitTicks(60);
            List<String> events = listen(context, "stronghold");
            long start = context.computeOnClient(client -> client.level.getGameTime());
            boolean dead = run(context, events, new Goal.AtLocation(Location.END), 20 * 60 * 15);
            String dimension = context.computeOnClient(client -> dimension(client.level));
            long took = context.computeOnClient(client -> client.level.getGameTime()) - start;
            context.takeScreenshot("speedrun-stronghold");
            if (dead) fail(context, "died on the way to the End", events);
            if (!dimension.equals("the_end")) fail(context, "still in " + dimension, events);
            return String.format("stronghold to the End in %.1f game minutes", took / 1200.0);
        }
    }

    /** The middle of the portal room of the stronghold nearest 0 0. */
    private static BlockPos portalRoom(ServerLevel level) {
        TagKey<Structure> tag = TagKey.create(Registries.STRUCTURE, Identifier.withDefaultNamespace("eye_of_ender_located"));
        HolderSet<Structure> strongholds = level.registryAccess().lookupOrThrow(Registries.STRUCTURE).get(tag).orElseThrow();
        Pair<BlockPos, Holder<Structure>> found = level.getChunkSource().getGenerator()
                .findNearestMapStructure(level, strongholds, BlockPos.ZERO, 100, false);
        if (found == null) return null;
        ChunkPos chunk = ChunkPos.containing(found.getFirst());
        StructureStart start = level.getChunk(chunk.x(), chunk.z(), ChunkStatus.STRUCTURE_STARTS)
                .getStartForStructure(found.getSecond().value());
        if (start == null) return null;
        for (StructurePiece piece : start.getPieces()) {
            if (piece instanceof StrongholdPieces.PortalRoom) return piece.getBoundingBox().getCenter();
        }
        return null;
    }

    // ---------------------------------------------------------------- the dragon

    private static String dragon(ClientGameTestContext context) {
        boolean keepCrystals = "keep".equalsIgnoreCase(System.getenv("DIH_DRAGON_CRYSTALS"));
        try (TestSingleplayerContext world = world(context)) {
            for (String command : List.of(
                    "/clear @p",
                    // Endermen can't be angered by a look while the setup has the player looking about: off at the start.
                    "/item replace entity @p armor.head with minecraft:carved_pumpkin",
                    "/effect give @p minecraft:slow_falling 20",
                    "/execute in minecraft:the_end run tp @p 0 100 16 0 70",
                    "/give @p minecraft:white_bed " + baritone.acquire.planner.AcquirePlanner.SPEEDRUN_BEDS,
                    "/give @p minecraft:stone_sword",
                    "/give @p minecraft:stone_pickaxe",
                    "/give @p minecraft:cobblestone 64",
                    "/give @p minecraft:cooked_beef 32")) {
                world.getServer().runCommand(command);
            }
            context.waitFor(client -> client.level != null && dimension(client.level).equals("the_end")
                    && client.player.onGround(), 20 * 30);
            context.waitTicks(40);
            if (!keepCrystals) {
                world.getServer().runCommand("/kill @e[type=minecraft:end_crystal]");
                context.waitTicks(20);
            }
            world.getServer().runCommand("/item replace entity @p armor.head with minecraft:air");
            context.waitTicks(2);
            List<String> events = listen(context, "dragon");
            float[] lowest = {20};
            long start = context.computeOnClient(client -> client.level.getGameTime());
            boolean dead = run(context, events, new Goal.DragonDead(), 20 * 60 * 25, lowest);
            long took = context.computeOnClient(client -> client.level.getGameTime()) - start;
            // The dragon takes ten seconds to die; the fight only counts it killed at the end of that.
            boolean slain = false;
            for (int i = 0; i < 20 * 20 && !dead && !slain; i += 20) {
                slain = world.getServer().computeOnServer(server -> {
                    ServerLevel end = server.getLevel(net.minecraft.world.level.Level.END);
                    return end.getDragonFight() != null && end.getDragonFight().hasPreviouslyKilledDragon();
                });
                if (!slain) context.waitTicks(20);
            }
            float dragonHealth = context.computeOnClient(client -> {
                for (var e : client.level.entitiesForRendering()) if (e instanceof EnderDragon d) return d.getHealth();
                return Float.NaN; // not in sight
            });
            int bedsLeft = context.computeOnClient(client -> InventoryReader.count(client.player, "minecraft:white_bed"));
            context.takeScreenshot("speedrun-dragon");
            if (dead) fail(context, "died fighting the dragon (dragon at " + dragonHealth + ")", events);
            if (!slain) fail(context, "the dragon lives (" + dragonHealth + " health)", events);
            return String.format("dragon (%s crystals) dead in %.1f game minutes, %d beds used, lowest health %.0f",
                    keepCrystals ? "with" : "no", took / 1200.0, baritone.acquire.planner.AcquirePlanner.SPEEDRUN_BEDS - bedsLeft, lowest[0]);
        }
    }

    // ---------------------------------------------------------------- plumbing

    private static List<String> listen(ClientGameTestContext context, String part) {
        List<String> events = new ArrayList<>();
        context.runOnClient(client -> AcquireControl.get().addListener(event -> {
            String line = event.kind() == AcquireControl.AcquireEvent.Kind.STEP ? event.message() : event.kind() + " " + event.message();
            events.add(line);
            System.out.println("[SpeedrunEndGameTest] " + part + ": " + line);
        }));
        return events;
    }

    private static boolean run(ClientGameTestContext context, List<String> events, Goal goal, int ticks) {
        return run(context, events, goal, ticks, new float[]{20});
    }

    /** Runs {@code goal} with the speedrun on until it ends or {@code ticks} pass; true if the player died. */
    private static boolean run(ClientGameTestContext context, List<String> events, Goal goal, int ticks, float[] lowest) {
        boolean[] dead = {false};
        context.runOnClient(client -> {
            Baritone.settings().acquireSpeedrun.value = true;
            events.add("start: " + AcquireControl.get().startGoal(goal));
        });
        try {
            context.waitFor(client -> {
                if (client.player == null || client.player.isDeadOrDying()) {
                    dead[0] = true;
                    return true;
                }
                lowest[0] = Math.min(lowest[0], client.player.getHealth());
                return !AcquireControl.get().isActive();
            }, ticks);
        } catch (Throwable timeout) {
            events.add("timed out: " + context.computeOnClient(client -> AcquireControl.get().status()));
        } finally {
            context.runOnClient(client -> {
                AcquireControl.get().stop();
                BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().cancelEverything();
                Baritone.settings().acquireSpeedrun.value = false;
            });
        }
        return dead[0];
    }

    private static String dimension(net.minecraft.world.level.Level level) {
        return level.dimension().identifier().getPath();
    }

    private static void fail(ClientGameTestContext context, String why, List<String> events) {
        context.takeScreenshot("speedrun-failed");
        throw new AssertionError(why + "\n" + String.join("\n", events));
    }
}
