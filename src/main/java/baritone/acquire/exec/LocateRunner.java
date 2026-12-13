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
 * bricks are all around, or an end portal frame is close ({@link BaritoneWorldView#here}).
 *
 * <p><b>Set seed</b> ({@code setSeed}): where it is comes from the seed, as a runner reads a seed map: the integrated
 * server in singleplayer (the same search as {@code /locate}, and for the stronghold the portal room itself), or the
 * world seed entered with {@code #seedinput} on a server. Eyes are thrown only when neither knows.
 *
 * <p><b>Random seed</b> (the default): nothing from the seed or the server, only what a player finds in game. The
 * stronghold by throwing eyes of ender and digging down where they cross, then through the stone bricks in sight to
 * the portal room's spawner on the pie chart ({@link PieChart}); a fortress by exploring straight along the axis the
 * player faces until nether bricks come into sight or a spawner shows up on the pie chart. Structure blocks count
 * only when the player can see them ({@link Sight}), never through the ground.
 */
public final class LocateRunner extends RunnerBase {

    private enum State { FIND, TRIANGULATE, GO, CLOSE_IN }

    /** Steps of one eye throw. */
    private enum Throw { AIM, FLYING, PICKUP, MOVE }

    /**
     * Nether regions: fortresses and bastions share one placement, a 27-chunk grid from 0 0 with each start in the
     * region's first 23 chunks, one structure a region (fortress 2 in 5).
     */
    static final int REGION_BLOCKS = 27 * 16;
    /** The middle of where a region's structure starts. */
    static final int REGION_MIDDLE = 23 * 16 / 2;
    /** Regions explored out from 0 0: the four round it, then the ring beyond. */
    static final int EXPLORE_RINGS = 2;
    /** Near the found position, head for the nearest nether brick in view. */
    private static final int CLOSE_BLOCKS = 48;
    private static final int CHECK_EVERY = 20;

    private final Step.Locate step;
    private State state = State.FIND;
    private CompletableFuture<BlockPos> search;
    private BlockPos target;
    private boolean exploring;
    /** The region middles still to explore. */
    private List<BlockPos> route = new java.util.ArrayList<>();
    private BlockPos brick;
    private int ticks;

    // Triangulation by eyes of ender.
    private final EyeTriangulation eyes = new EyeTriangulation();
    private Throw throwing = Throw.AIM;
    private int throwTicks;
    private int throwsMade;
    private int eyeId = -1;
    private net.minecraft.world.phys.Vec3 eyeFirst;
    private net.minecraft.world.phys.Vec3 eyeLast;
    private final java.util.Set<Integer> seenEyes = new java.util.HashSet<>();
    private BlockPos moveTo;
    private boolean triangulated;
    private boolean eyeWentDown;
    private int refines;
    private final List<BlockPos> explored = new java.util.ArrayList<>();
    private BlockPos brickGoal;

    /** Most eyes thrown to find one stronghold: each one breaks a time in five. */
    private static final int MAX_THROWS = 8;
    /** The second throw's spot: this far aside of the first ray, and this far along it. */
    private static final int ASIDE = 120;
    private static final int AHEAD = 80;
    /** On the way to the estimate, throw again this near it to set it right. */
    private static final int REFINE_AT = 160;
    /** Near the estimate, a last throw: an eye that dives went for the stronghold itself. */
    private static final int FINAL_AT = 24;
    /** Random seed, at the estimate with nothing in sight: dig down to these heights, where strongholds lie. */
    private static final int[] DIG_TO = {30, 10, -10};
    private int digLevel;
    /** Heading for a spawner seen on the pie chart, not for bricks in sight. */
    private boolean pieSpawner;
    /** Pie-chart spawners that were reached and weren't a fortress's. */
    private final java.util.Set<BlockPos> notFortress = new java.util.HashSet<>();

    LocateRunner(ExecContext x, Step.Locate step) {
        super(x);
        this.step = step;
    }

    /** Whether this runner can find {@code site}. */
    static boolean supports(Location site) {
        return site == Location.FORTRESS || site == Location.STRONGHOLD;
    }

    /** The middles of the regions round 0 0, ring by ring, each ring nearest-first from {@code feet}. */
    static List<BlockPos> exploreRoute(BlockPos feet) {
        List<BlockPos> route = new java.util.ArrayList<>();
        for (int ring = 0; ring < EXPLORE_RINGS; ring++) {
            List<BlockPos> these = new java.util.ArrayList<>();
            for (int rx = -ring - 1; rx <= ring; rx++) {
                for (int rz = -ring - 1; rz <= ring; rz++) {
                    if (Math.max(rx < 0 ? -rx - 1 : rx, rz < 0 ? -rz - 1 : rz) != ring) continue;
                    these.add(new BlockPos(rx * REGION_BLOCKS + REGION_MIDDLE, feet.getY(), rz * REGION_BLOCKS + REGION_MIDDLE));
                }
            }
            these.sort(java.util.Comparator.comparingDouble(p -> p.distSqr(feet)));
            route.addAll(these);
        }
        return route;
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
                // As a player would: throw eyes of ender and see where they fly.
                if (search == null && stronghold() && (!setSeed() || byEyes()) && x.have("minecraft:ender_eye") >= 1) {
                    x.logDirect("Finding the stronghold by throwing eyes of ender.");
                    state = State.TRIANGULATE;
                    return Result.pause();
                }
                if (search == null) search = find();
                if (!search.isDone()) return Result.pause();
                target = search.getNow(null);
                if (target == null && stronghold() && !setSeed()) {
                    return Result.failed("random seed: no eyes of ender to find the stronghold with");
                }
                if (target == null && stronghold() && x.have("minecraft:ender_eye") >= 1 && throwsMade < MAX_THROWS) {
                    x.logDirect("Set seed, but the seed isn't known here (#seedinput it): throwing eyes instead.");
                    search = null;
                    state = State.TRIANGULATE;
                    return Result.pause();
                }
                if (target == null && stronghold()) {
                    return Result.failed("no stronghold position known: play in singleplayer, or enter the world seed "
                            + "with #seedinput");
                }
                if (target == null) {
                    // Nothing known: through the middles of the nether regions round the origin, nearest first.
                    exploring = true;
                    route = exploreRoute(ctx.playerFeet());
                    target = route.remove(0);
                    x.logDirect((setSeed() ? "No fortress position known" : "Random seed") + ": exploring the nether regions"
                            + " round 0 0 (one fortress or bastion each), first " + target.getX() + " " + target.getZ()
                            + ", watching for nether bricks and the pie chart.");
                } else {
                    x.logDirect(stronghold()
                            ? "Stronghold portal room at " + target.getX() + " " + target.getY() + " " + target.getZ() + "."
                            : "Nether fortress at " + target.getX() + " " + target.getZ() + ".");
                }
                state = State.GO;
                return Result.pause();
            }
            case TRIANGULATE -> {
                return triangulate(calcFailed);
            }
            case GO -> {
                if (triangulated) {
                    Result refined = refineOnTheWay();
                    if (refined != null) return refined;
                }
                if (calcFailed && !(triangulated && brickGoal != null)) return Result.failed("no path toward " + step.site().label() + " at " + target.getX() + " " + target.getZ());
                BlockPos feet = ctx.playerFeet();
                double dx = feet.getX() - target.getX();
                double dz = feet.getZ() - target.getZ();
                boolean near = dx * dx + dz * dz <= CLOSE_BLOCKS * CLOSE_BLOCKS;
                if (near || ticks % CHECK_EVERY == 1) {
                    // Nether bricks (or a portal frame) in view: the site is found, head for it.
                    brick = stronghold() ? frame() : nearestBrick();
                    pieSpawner = false;
                    if (brick == null && !stronghold() && !setSeed()) {
                        brick = fortressSpawner();
                        pieSpawner = brick != null;
                    }
                    if (brick != null) {
                        state = State.CLOSE_IN;
                        return Result.pause();
                    }
                    if (near && stronghold() && triangulated) {
                        // The eyes give the stronghold's start, not its portal room: through the stone bricks to it.
                        if (brickGoal != null && (feet.distSqr(brickGoal) <= 3 * 3 || calcFailed)) {
                            explored.add(brickGoal);
                            brickGoal = null;
                        }
                        if (brickGoal == null && !setSeed()) {
                            // The pie chart: the portal room's spawner, dug straight to.
                            BlockPos spawner = PieChart.spawnerOf(ctx, "minecraft:silverfish", p -> p.getY() < 60 && !beenNear(p));
                            if (spawner != null) {
                                if (trace()) System.out.println("[LocateRunner] pie chart: spawner at " + spawner.toShortString());
                                brickGoal = spawner;
                            }
                        }
                        if (brickGoal == null) brickGoal = strongholdBricks();
                        if (brickGoal == null && !setSeed() && digLevel < DIG_TO.length) {
                            // Nothing in sight: dig down where the eyes crossed, as a runner does.
                            BlockPos down = new BlockPos(target.getX(), DIG_TO[digLevel], target.getZ());
                            if (feet.getY() <= down.getY() + 1 || calcFailed) {
                                digLevel++;
                                return Result.pause();
                            }
                            return walk(new GoalNear(down, 1));
                        }
                        if (brickGoal == null) return Result.failed("no stronghold under " + target.getX() + " " + target.getZ());
                        return walk(new GoalNear(brickGoal, 1));
                    }
                    if (near && stronghold()) {
                        // The portal room's middle, dug down to: frames come into the scan on the way.
                        return walk(new GoalNear(target, 2));
                    }
                    if (near) {
                        if (exploring && !route.isEmpty()) {
                            // This region's middle and nothing in sight: a bastion's, or nothing; the next one.
                            target = route.remove(0);
                            x.logDirect("No fortress about here: on to " + target.getX() + " " + target.getZ() + ".");
                            return Result.pause();
                        }
                        if (exploring) return Result.failed("explored the nether regions round 0 0 and found no fortress");
                        return Result.failed("no nether bricks in sight near " + target.getX() + " " + target.getZ());
                    }
                }
                return walk(new GoalXZ(target.getX(), target.getZ()));
            }
            case CLOSE_IN -> {
                if (pieSpawner && (calcFailed || ctx.playerFeet().distSqr(brick) <= 3 * 3)) {
                    // A spawner off the pie chart that turned out not to be a fortress's (a bastion's, a dungeon's).
                    notFortress.add(brick);
                    pieSpawner = false;
                    state = State.GO;
                    return Result.pause();
                }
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

    /** Set seed: structures may be looked up from the seed (a seed map). Off: random seed, only what a player finds. */
    static boolean setSeed() {
        return baritone.Baritone.settings().setSeed.value;
    }

    /** Set seed: throw eyes anyway (the setting), rather than look the stronghold up. */
    private static boolean byEyes() {
        return baritone.Baritone.settings().strongholdByEyes.value;
    }

    /**
     * One tick of finding the stronghold by eyes: throw, watch where the eye flies, pick it up, walk aside and throw
     * again, until two or more rays cross. Then walk there ({@link State#GO}), throwing again on the way.
     */
    private Result triangulate(boolean calcFailed) {
        var player = ctx.player();
        switch (throwing) {
            case AIM -> {
                if (throwsMade >= MAX_THROWS || x.have("minecraft:ender_eye") < 1) return fallBack("out of eyes to throw");
                if (!player.onGround() || player.isInWater()) return Result.pause();
                int slot = InventoryOps.toHotbar(ctx, stack -> stack.is(net.minecraft.world.item.Items.ENDER_EYE));
                if (slot < 0) return fallBack("no eye of ender to throw");
                player.getInventory().setSelectedSlot(slot);
                // Up at the sky: an end portal frame or any block in the way would take the click instead.
                x.look(new baritone.api.utils.Rotation(player.getYRot(), -45), true);
                if (++throwTicks < 4) return Result.pause();
                seenEyes.clear();
                for (var e : ctx.world().getEntitiesOfClass(net.minecraft.world.entity.projectile.EyeOfEnder.class,
                        player.getBoundingBox().inflate(32))) seenEyes.add(e.getId());
                ctx.minecraft().gameMode.useItem(player, net.minecraft.world.InteractionHand.MAIN_HAND);
                throwsMade++;
                throwTicks = 0;
                eyeId = -1;
                eyeFirst = null;
                eyeLast = null;
                throwing = Throw.FLYING;
                return Result.pause();
            }
            case FLYING -> {
                throwTicks++;
                net.minecraft.world.entity.projectile.EyeOfEnder eye = null;
                for (var e : ctx.world().getEntitiesOfClass(net.minecraft.world.entity.projectile.EyeOfEnder.class,
                        player.getBoundingBox().inflate(32))) {
                    if (e.getId() == eyeId || (eyeId < 0 && !seenEyes.contains(e.getId()))) {
                        eye = e;
                        break;
                    }
                }
                if (eye != null) {
                    eyeId = eye.getId();
                    if (eyeFirst == null) eyeFirst = eye.position();
                    eyeLast = eye.position();
                    return Result.pause();
                }
                if (eyeId < 0) {
                    // Never saw it leave the hand: throw again.
                    if (throwTicks > 60) {
                        throwTicks = 0;
                        throwing = Throw.AIM;
                    }
                    return Result.pause();
                }
                // Gone: it dropped or broke where it stopped.
                double moved = Math.hypot(eyeLast.x - eyeFirst.x, eyeLast.z - eyeFirst.z);
                eyeWentDown = eyeLast.y < eyeFirst.y - 0.5;
                if (moved >= 1) {
                    eyes.add(EyeTriangulation.Ray.of(eyeFirst.x, eyeFirst.z, eyeLast.x, eyeLast.z));
                    if (trace()) System.out.println("[LocateRunner] eye " + throwsMade + " from " + fmt(eyeFirst) + " to "
                            + fmt(eyeLast) + (eyeWentDown ? " (dived)" : "") + " spread " + Math.round(eyes.spread() * 10) / 10.0);
                }
                throwTicks = 0;
                throwing = Throw.PICKUP;
                return Result.pause();
            }
            case PICKUP -> {
                net.minecraft.world.entity.item.ItemEntity drop = null;
                for (var item : ctx.world().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                        new net.minecraft.world.phys.AABB(BlockPos.containing(eyeLast)).inflate(8))) {
                    if (item.getItem().is(net.minecraft.world.item.Items.ENDER_EYE)) {
                        drop = item;
                        break;
                    }
                }
                // A broken one leaves nothing; a dropped one is worth the few steps (it's an eye less to find).
                if (drop != null && ++throwTicks < 200) {
                    return follow(new baritone.api.pathing.goals.GoalBlock(drop.blockPosition()));
                }
                if (drop == null && ++throwTicks < 20) return Result.pause();
                throwTicks = 0;
                return afterThrow();
            }
            case MOVE -> {
                BlockPos feet = ctx.playerFeet();
                double dx = feet.getX() - moveTo.getX();
                double dz = feet.getZ() - moveTo.getZ();
                if (dx * dx + dz * dz <= 4 * 4 || (calcFailed && ++throwTicks > 20)) {
                    throwTicks = 0;
                    throwing = Throw.AIM;
                    return Result.pause();
                }
                return walk(new GoalXZ(moveTo.getX(), moveTo.getZ()));
            }
        }
        return Result.pause();
    }

    /** What the latest throw says to do next. */
    private Result afterThrow() {
        // An eye that dove went straight for the stronghold: it is under where the eye went down.
        if (eyeWentDown && eyeLast != null) {
            target = new BlockPos((int) Math.floor(eyeLast.x), 30, (int) Math.floor(eyeLast.z));
            x.logDirect("The eye went down: the stronghold is under " + target.getX() + " " + target.getZ() + ".");
            return goTo(target);
        }
        double[] at = eyes.estimate();
        if (at == null) {
            EyeTriangulation.Ray first = eyes.rays().isEmpty() ? null : eyes.rays().get(0);
            if (first == null) {
                throwing = Throw.AIM;
                return Result.pause();
            }
            // One ray, or rays still too near parallel: off to the side for another, further each time.
            double[] spot = EyeTriangulation.secondThrowSpot(first, ASIDE * eyes.size(), AHEAD, throwsMade % 2 == 1);
            moveTo = new BlockPos((int) spot[0], ctx.playerFeet().getY(), (int) spot[1]);
            x.logDirect("Eye thrown; walking aside to " + moveTo.getX() + " " + moveTo.getZ() + " to throw another.");
            throwing = Throw.MOVE;
            return Result.pause();
        }
        target = new BlockPos((int) Math.round(at[0]), 30, (int) Math.round(at[1]));
        x.logDirect("The eyes cross at " + target.getX() + " " + target.getZ() + " (" + eyes.size() + " throws).");
        return goTo(target);
    }

    private Result goTo(BlockPos at) {
        triangulated = true;
        throwing = Throw.AIM;
        state = State.GO;
        return Result.pause();
    }

    /**
     * On the way to the estimate: throw again once near (the angle from close by is wide), and a last time right by
     * it. Null to walk on.
     */
    private Result refineOnTheWay() {
        if (throwsMade >= MAX_THROWS || x.have("minecraft:ender_eye") < 1) return null;
        BlockPos feet = ctx.playerFeet();
        double d = Math.hypot(feet.getX() - target.getX(), feet.getZ() - target.getZ());
        boolean refine = (refines == 0 && d <= REFINE_AT && eyes.size() >= 2) || (refines <= 1 && d <= FINAL_AT && !eyeWentDown);
        if (!refine) return null;
        // Frames already in sight: no need.
        if (EndPortalRoom.nearestFrame(ctx, CLOSE_BLOCKS * 2) != null) return null;
        refines = d <= FINAL_AT ? 2 : 1;
        throwTicks = 0;
        throwing = Throw.AIM;
        state = State.TRIANGULATE;
        return Result.pause();
    }

    /**
     * The stronghold's stone bricks to head for near the estimate: the one furthest out from where the search began
     * that hasn't been gone to, so the walk spreads through the stronghold until the portal room's frames show.
     */
    private BlockPos strongholdBricks() {
        List<BlockPos> found = BaritoneAPI.getProvider().getWorldScanner().scanChunkRadius(ctx,
                new BlockOptionalMetaLookup(Blocks.STONE_BRICKS, Blocks.MOSSY_STONE_BRICKS, Blocks.CRACKED_STONE_BRICKS,
                        Blocks.INFESTED_STONE_BRICKS, Blocks.INFESTED_MOSSY_STONE_BRICKS, Blocks.INFESTED_CRACKED_STONE_BRICKS),
                512, -1, 4);
        BlockPos feet = ctx.playerFeet();
        if (!setSeed()) {
            // Only bricks in sight: nearest first, then the usual choice among those seen.
            found = new java.util.ArrayList<>(found);
            found.sort(Comparator.comparingDouble(p -> p.distSqr(feet)));
            List<BlockPos> seen = new java.util.ArrayList<>();
            int looks = 0;
            for (BlockPos p : found) {
                if (p.getY() > 56 || beenNear(p)) continue;
                if (++looks > 96) break;
                if (Sight.sees(ctx, p)) seen.add(p);
            }
            found = seen;
        }
        BlockPos best = null;
        double bestScore = -1;
        for (BlockPos p : found) {
            if (p.getY() > 56) continue;
            boolean been = false;
            for (BlockPos e : explored) {
                if (e.distSqr(p) < 20 * 20) {
                    been = true;
                    break;
                }
            }
            if (been) continue;
            double score = explored.isEmpty() ? -p.distSqr(feet) : p.distSqr(target);
            if (best == null || score > bestScore) {
                best = p;
                bestScore = score;
            }
        }
        if (best == null || explored.size() > 12) return null;
        return best;
    }

    private Result fallBack(String why) {
        boolean lookUp = !triangulated && setSeed();
        x.logDirect("Stopping the eye throws (" + why + ")" + (lookUp ? "; looking it up from the seed instead." : "."));
        if (triangulated) {
            state = State.GO;
            return Result.pause();
        }
        if (!setSeed()) return Result.failed("random seed: the eyes didn't give the stronghold (" + why + ")");
        state = State.FIND;
        search = find();
        return Result.pause();
    }

    private static boolean trace() {
        return Boolean.getBoolean("dih.locate.trace") || Boolean.getBoolean("dih.dragon.trace");
    }

    private static String fmt(net.minecraft.world.phys.Vec3 v) {
        return Math.round(v.x * 10) / 10.0 + " " + Math.round(v.y * 10) / 10.0 + " " + Math.round(v.z * 10) / 10.0;
    }

    /** The nearest nether brick block in the loaded chunks, or null. */
    private BlockPos nearestBrick() {
        List<BlockPos> found = BaritoneAPI.getProvider().getWorldScanner().scanChunkRadius(
                ctx, new BlockOptionalMetaLookup(Blocks.NETHER_BRICKS), 64, -1, 6);
        BlockPos feet = ctx.playerFeet();
        if (!setSeed()) {
            List<BlockPos> sorted = new java.util.ArrayList<>(found);
            sorted.sort(Comparator.comparingDouble(p -> p.distSqr(feet)));
            return Sight.nearestSeen(ctx, sorted);
        }
        return found.stream().min(Comparator.comparingDouble(p -> p.distSqr(feet))).orElse(null);
    }

    /** Random seed, in the Nether: a spawner on the pie chart is a fortress's blaze spawner (or a bastion's). */
    private BlockPos fortressSpawner() {
        if (ctx.world().dimension() != net.minecraft.world.level.Level.NETHER) return null;
        BlockPos spawner = PieChart.spawnerOf(ctx, "minecraft:blaze", p -> notFortress.stream().noneMatch(b -> b.distSqr(p) < 24 * 24));
        if (spawner != null && trace()) System.out.println("[LocateRunner] pie chart: spawner at " + spawner.toShortString());
        return spawner;
    }

    /** The nearest end portal frame: set seed, any in the loaded chunks; random seed, only one in sight. */
    private BlockPos frame() {
        if (setSeed()) return EndPortalRoom.nearestFrame(ctx, CLOSE_BLOCKS * 2);
        BlockPos feet = ctx.playerFeet();
        List<BlockPos> near = EndPortalRoom.frames(ctx, (int) Math.ceil(CLOSE_BLOCKS * 2 / 16.0) + 1).stream()
                .filter(p -> p.distSqr(feet) <= (double) CLOSE_BLOCKS * 2 * CLOSE_BLOCKS * 2).toList();
        return Sight.nearestSeen(ctx, near);
    }

    /** Whether the stronghold walk has already been near {@code p}. */
    private boolean beenNear(BlockPos p) {
        for (BlockPos e : explored) if (e.distSqr(p) < 20 * 20) return true;
        return false;
    }

    /** The fortress position from the integrated server or the seed, off the game thread; null when neither knows. */
    private CompletableFuture<BlockPos> find() {
        // Random seed: no seed map, no /locate.
        if (!setSeed()) return CompletableFuture.completedFuture(null);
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
