package baritone.acquire.exec;

import baritone.acquire.model.Location;
import baritone.acquire.model.Step;
import baritone.api.pathing.goals.GoalGetToBlock;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.pathing.goals.GoalXZ;
import baritone.api.BaritoneAPI;
import baritone.api.utils.BlockOptionalMetaLookup;
import baritone.command.defaults.ClientStructureFinder;
import baritone.command.defaults.SeedStructureScanner;
import baritone.command.defaults.StructureCommand;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.structure.Structure;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * {@link Step.Locate} for a nether fortress or the stronghold: find where one is, walk there, and finish once nether
 * bricks are all around, or an end portal frame is close ({@link BaritoneWorldView#here}). Where it is comes from, in
 * order: the integrated server in singleplayer (the same search as {@code /locate}, and for the stronghold the portal
 * room itself), the world seed entered with {@code #seedinput} on a server, or, with neither, for a fortress,
 * exploring straight along the axis the player faces until one comes into view.
 */
public final class LocateRunner extends RunnerBase {

    private enum State { FIND, GO, CLOSE_IN }

    /** How far to explore without a known position before giving up. */
    static final int EXPLORE_BLOCKS = 2000;
    /** Near the found position, head for the nearest nether brick in view. */
    private static final int CLOSE_BLOCKS = 48;
    private static final int CHECK_EVERY = 20;

    private final Step.Locate step;
    private State state = State.FIND;
    private CompletableFuture<BlockPos> search;
    private BlockPos target;
    private boolean exploring;
    private BlockPos brick;
    private int ticks;

    LocateRunner(ExecContext x, Step.Locate step) {
        super(x);
        this.step = step;
    }

    /** Whether this runner can find {@code site}. */
    static boolean supports(Location site) {
        return site == Location.FORTRESS || site == Location.STRONGHOLD;
    }

    private boolean stronghold() {
        return step.site() == Location.STRONGHOLD;
    }

    @Override
    public Result tick(boolean calcFailed, boolean safeToCancel) {
        if (!supports(step.site())) return Result.failed("finding " + step.site().label() + " isn't built yet");
        if (++ticks % CHECK_EVERY == 1 && BaritoneWorldView.here(ctx) == step.site()) return Result.done();
        switch (state) {
            case FIND -> {
                if (search == null) search = find();
                if (!search.isDone()) return Result.pause();
                target = search.getNow(null);
                if (target == null && stronghold()) {
                    return Result.failed("no stronghold position known: play in singleplayer, or enter the world seed "
                            + "with #seedinput");
                }
                if (target == null) {
                    // Nothing known: explore straight ahead along the nearer axis.
                    exploring = true;
                    BlockPos feet = ctx.playerFeet();
                    float yaw = ctx.player().getYRot();
                    int dx = (int) Math.round(-Math.sin(Math.toRadians(yaw)));
                    int dz = (int) Math.round(Math.cos(Math.toRadians(yaw)));
                    if (Math.abs(dx) + Math.abs(dz) != 1) dx = 1;
                    if (dx != 0) dz = 0;
                    target = feet.offset(dx * EXPLORE_BLOCKS, 0, dz * EXPLORE_BLOCKS);
                    x.logDirect("No fortress position known: exploring toward " + target.getX() + " " + target.getZ() + ".");
                } else {
                    x.logDirect(stronghold()
                            ? "Stronghold portal room at " + target.getX() + " " + target.getY() + " " + target.getZ() + "."
                            : "Nether fortress at " + target.getX() + " " + target.getZ() + ".");
                }
                state = State.GO;
                return Result.pause();
            }
            case GO -> {
                if (calcFailed) return Result.failed("no path toward " + step.site().label() + " at " + target.getX() + " " + target.getZ());
                BlockPos feet = ctx.playerFeet();
                double dx = feet.getX() - target.getX();
                double dz = feet.getZ() - target.getZ();
                boolean near = dx * dx + dz * dz <= CLOSE_BLOCKS * CLOSE_BLOCKS;
                if (near || ticks % CHECK_EVERY == 1) {
                    // Nether bricks (or a portal frame) in view: the site is found, head for it.
                    brick = stronghold() ? EndPortalRoom.nearestFrame(ctx, CLOSE_BLOCKS * 2) : nearestBrick();
                    if (brick != null) {
                        state = State.CLOSE_IN;
                        return Result.pause();
                    }
                    if (near && stronghold()) {
                        // The portal room's middle, dug down to: frames come into the scan on the way.
                        return walk(new GoalNear(target, 2));
                    }
                    if (near) {
                        if (exploring) return Result.failed("explored " + EXPLORE_BLOCKS + " blocks and found no fortress");
                        return Result.failed("no nether bricks in sight near " + target.getX() + " " + target.getZ());
                    }
                }
                return walk(new GoalXZ(target.getX(), target.getZ()));
            }
            case CLOSE_IN -> {
                if (calcFailed) return Result.failed("no path to " + step.site().label() + " at " + brick.toShortString());
                if (stronghold() && BaritoneWorldView.here(ctx) == Location.STRONGHOLD) return Result.done();
                return walk(stronghold() ? new GoalNear(brick, 3) : new GoalGetToBlock(brick));
            }
        }
        return Result.pause();
    }

    @Override
    public void cancel() {
        if (search != null) search.cancel(false);
    }

    /** The nearest nether brick block in the loaded chunks, or null. */
    private BlockPos nearestBrick() {
        List<BlockPos> found = BaritoneAPI.getProvider().getWorldScanner().scanChunkRadius(
                ctx, new BlockOptionalMetaLookup(Blocks.NETHER_BRICKS), 64, -1, 6);
        BlockPos feet = ctx.playerFeet();
        return found.stream().min(Comparator.comparingDouble(p -> p.distSqr(feet))).orElse(null);
    }

    /** The fortress position from the integrated server or the seed, off the game thread; null when neither knows. */
    private CompletableFuture<BlockPos> find() {
        BlockPos origin = ctx.playerFeet();
        String query = stronghold() ? "tag:eye_of_ender_located" : "id:fortress";
        MinecraftServer server = ctx.minecraft().getSingleplayerServer();
        if (server != null) {
            ServerLevel level = server.getLevel(ctx.world().dimension());
            if (level != null) {
                return CompletableFuture.supplyAsync(() -> {
                    HolderSet<Structure> structures = StructureCommand.resolveStructures(query, level);
                    if (structures == null) return null;
                    Pair<BlockPos, Holder<Structure>> found = level.getChunkSource().getGenerator()
                            .findNearestMapStructure(level, structures, origin, 100, false);
                    if (found == null) return null;
                    if (!stronghold()) return found.getFirst();
                    BlockPos dry = dryStronghold(level, origin, found.getSecond().value());
                    if (dry != null) return dry;
                    BlockPos room = portalRoom(level, found.getFirst(), found.getSecond().value());
                    return room != null ? room : found.getFirst();
                }, server).exceptionally(e -> null);
            }
        }
        if (ClientStructureFinder.hasSeed()) {
            long seed = ClientStructureFinder.getSeed();
            var dimension = ctx.world().dimension();
            return CompletableFuture.supplyAsync(() -> {
                SeedStructureScanner.Found found = StructureCommand.findNearestSeeded(query, seed, dimension,
                        origin.getX(), origin.getZ());
                return found == null ? null : new BlockPos(found.x(), found.y(), found.z());
            }).exceptionally(e -> null);
        }
        return CompletableFuture.completedFuture(null);
    }

    /**
     * The portal room of the stronghold a speedrun goes for from {@code origin}: the nearest not under water. Null if
     * no stronghold can be read.
     */
    public static BlockPos dryStrongholdRoom(ServerLevel level, BlockPos origin) {
        HolderSet<Structure> structures = StructureCommand.resolveStructures("tag:eye_of_ender_located", level);
        if (structures == null || structures.size() == 0) return null;
        return dryStronghold(level, origin, structures.get(0).value());
    }

    /** How many of the nearest strongholds to try for one that is not under water. */
    private static final int STRONGHOLDS_TRIED = 6;

    /**
     * The portal room of the nearest stronghold not under an ocean or a river, of the few nearest {@code origin}; null
     * if none of them can be read. Under water the way down is closed: Baritone breaks nothing with water on it.
     */
    private static BlockPos dryStronghold(ServerLevel level, BlockPos origin, Structure structure) {
        var sets = level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.STRUCTURE_SET);
        var set = sets.get(net.minecraft.world.level.levelgen.structure.BuiltinStructureSets.STRONGHOLDS);
        if (set.isEmpty() || !(set.get().value().placement()
                instanceof net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement rings)) {
            return null;
        }
        List<net.minecraft.world.level.ChunkPos> starts = level.getChunkSource().getGeneratorState().getRingPositionsFor(rings);
        if (starts == null) return null;
        List<net.minecraft.world.level.ChunkPos> nearest = new java.util.ArrayList<>(starts);
        nearest.sort(Comparator.comparingDouble(c -> {
            double dx = c.getMiddleBlockX() - origin.getX();
            double dz = c.getMiddleBlockZ() - origin.getZ();
            return dx * dx + dz * dz;
        }));
        for (int i = 0; i < Math.min(STRONGHOLDS_TRIED, nearest.size()); i++) {
            net.minecraft.world.level.ChunkPos chunk = nearest.get(i);
            BlockPos room = portalRoom(level, new BlockPos(chunk.getMiddleBlockX(), 0, chunk.getMiddleBlockZ()), structure);
            if (room != null && !underWater(level, room)) return room;
        }
        return null;
    }

    /** Whether the ground over {@code room}, or near it, is an ocean or a river, from the biomes alone. */
    private static boolean underWater(ServerLevel level, BlockPos room) {
        var source = level.getChunkSource().getGenerator().getBiomeSource();
        var sampler = level.getChunkSource().randomState().sampler();
        for (int dx = -16; dx <= 16; dx += 16) {
            for (int dz = -16; dz <= 16; dz += 16) {
                var biome = source.getNoiseBiome(net.minecraft.core.QuartPos.fromBlock(room.getX() + dx),
                        net.minecraft.core.QuartPos.fromBlock(level.getSeaLevel()),
                        net.minecraft.core.QuartPos.fromBlock(room.getZ() + dz), sampler);
                if (biome.is(net.minecraft.tags.BiomeTags.IS_OCEAN) || biome.is(net.minecraft.tags.BiomeTags.IS_RIVER)) return true;
            }
        }
        return false;
    }

    /**
     * The middle of the portal room of the stronghold that starts in {@code start}'s chunk, from the server's own
     * structure pieces; null if it can't be read (the start is then gone to, and the frames looked for from there).
     */
    private static BlockPos portalRoom(ServerLevel level, BlockPos start, Structure structure) {
        net.minecraft.world.level.ChunkPos chunk = net.minecraft.world.level.ChunkPos.containing(start);
        net.minecraft.world.level.levelgen.structure.StructureStart structureStart = level.getChunk(chunk.x(), chunk.z(),
                net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_STARTS).getStartForStructure(structure);
        if (structureStart == null || !structureStart.isValid()) return null;
        for (net.minecraft.world.level.levelgen.structure.StructurePiece piece : structureStart.getPieces()) {
            if (piece instanceof net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces.PortalRoom) {
                return piece.getBoundingBox().getCenter();
            }
        }
        return null;
    }
}
