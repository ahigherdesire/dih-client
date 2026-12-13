package baritone.acquire.exec;

import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.utils.IPlayerContext;
import baritone.api.utils.Rotation;
import dihclient.util.DihEntities;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * The speedrunner's way out of an enderman fight that is being lost: get where it can't hit back, heal, then go on.
 * Water first (one click), then a pit (the fight goes on from it, and wins), a pillar, a pool last.
 * <ul>
 *   <li><b>Water</b>, poured from a bucket at the feet: an enderman never walks into water and teleports away when it
 *   is wet, so standing in the spread of a source keeps them all off. Scooped back up once healed.</li>
 *   <li><b>A pit two deep</b> (the roof is the ground above the head): a mob's melee reach only widens sideways, so an
 *   enderman standing on the ground beside it can't hit a player whose head is below that ground, while the player
 *   still hits its legs. Fought from there until it dies or the player has healed.</li>
 *   <li><b>A pool</b> near enough to get into, as the bucket's water, when neither of those can be had.</li>
 * </ul>
 * Eating goes on meanwhile (the acquire's heal check runs whenever the step pauses).
 */
final class EndermanRefuge {

    enum Mode { NONE, WATER, PIT, PILLAR, POOL }

    /**
     * Losing: this health or less (7.5 hearts) with an angry enderman at us. A hit takes 3.5 hearts and getting in
     * (a pit dug, a pillar built) takes a second or two under its hits: two of them must not kill.
     */
    static final float ENTER_HEALTH = 15;
    /** Two or more of them at us: as soon as any health is gone; two hit twice as often. */
    static final float ENTER_HEALTH_CROWD = 18;
    /** Healed enough to go on: 9.5 hearts (going on at less only brings the next refuge on sooner). */
    static final float LEAVE_HEALTH = 19;
    /** Out of a pit only with no angry enderman this near. */
    private static final double CLEAR_DISTANCE = 16;
    /** An open pit this near is gone back to rather than a new one dug. */
    private static final double REUSE_DISTANCE = 6;
    /** Longest wait in a refuge with nothing to hit. */
    private static final int HOLD_TICKS = 1200;
    /** Longest try at getting into one (digging, walking to the pool) before trying the next kind. */
    private static final int REACH_TICKS = 200;
    /** Digging the pit must take no longer than this, in ticks for both blocks. */
    static final int MAX_DIG_TICKS = 60;
    /** How far a pool may be. */
    private static final int POOL_RANGE = 10;
    /** Water this far round a spot in a pool: further than an enderman's reach from its shore. */
    private static final int POOL_MARGIN = 2;
    /** A bucket's answer comes back a few ticks later. */
    private static final int USE_WAIT_TICKS = 10;
    /** Water flows one block in five ticks; a second for the spread round the source and the knockback to settle. */
    private static final int WATER_SPREAD_TICKS = 20;
    /** A pillar this high puts the feet above an enderman's head (2.9 tall), so its sideways reach misses. */
    static final int PILLAR_HEIGHT = 3;

    private final IPlayerContext ctx;
    private final ExecContext x;
    private Mode mode = Mode.NONE;
    /** The water poured, the pit's floor, or the pool spot. */
    private BlockPos at;
    private int ticks;
    private int idle;
    private int wait;
    /** Ticks since the water was poured. */
    private int inWaterTicks;
    /** The water is being scooped back up. */
    private boolean taking;
    /** The last pit dug, gone back to while it is near and open. */
    private BlockPos lastPit;
    /** The block being dug for the pit, to go on with rather than start over. */
    private BlockPos digging;
    /** In the refuge (on the water, on the pit's floor, in the pool). */
    private boolean settled;
    /** Kinds tried and failed since the last time the fight went well. */
    private final java.util.EnumSet<Mode> failed = java.util.EnumSet.noneOf(Mode.class);

    EndermanRefuge(ExecContext x) {
        this.x = x;
        this.ctx = x.ctx;
    }

    Mode mode() {
        return mode;
    }

    /** On the way into a refuge (pouring, digging, walking to the pool): a meal would stop that. */
    boolean gettingIn() {
        return mode != Mode.NONE && !settled;
    }

    /** A pause or a goal while sheltering. */
    record Step(Goal goal) {
    }

    /**
     * One tick against {@code target} (null between fights, to keep holding a refuge that is still needed). Null when
     * no refuge is wanted: the fight goes on the usual way.
     */
    Step tick(EnderMan target, boolean calcFailed) {
        LocalPlayer player = ctx.player();
        if (wait > 0) wait--;
        if (mode == Mode.NONE) {
            if (player.getHealth() >= LEAVE_HEALTH) failed.clear();
            if (!losing(player, target)) return null;
            if (!enter(player)) return null;
        }
        Step step = switch (mode) {
            case WATER -> water(player, target);
            case PIT -> pit(player, target, calcFailed);
            case PILLAR -> pillar(player, target);
            case POOL -> pool(player, calcFailed);
            case NONE -> null;
        };
        if (Boolean.getBoolean("dih.combat.trace") && ctx.world().getGameTime() % 10 == 0) {
            System.out.println("[Refuge] " + mode + " at " + (at == null ? "-" : at.toShortString()) + " feet " + ctx.playerFeet().toShortString()
                    + " health " + player.getHealth() + " ticks " + ticks + " idle " + idle + " step " + (step == null ? "none" : step.goal())
                    + (mode == Mode.PIT && at != null ? " walled " + walled(ctx.world(), at) : "")
                    + " angry " + ctx.entitiesStream().filter(e -> e instanceof EnderMan m && angry(m) && e.distanceToSqr(player) <= 6 * 6)
                    .map(e -> String.format("(%.1f %.1f %.1f)", e.getX(), e.getY(), e.getZ())).toList());
        }
        return step;
    }

    private boolean losing(LocalPlayer player, EnderMan target) {
        float health = player.getHealth();
        if (health > ENTER_HEALTH_CROWD) return false;
        long angry = ctx.entitiesStream().filter(e -> e instanceof EnderMan m && angry(m) && e.distanceToSqr(player) <= 8 * 8).count();
        if (angry == 0) return false;
        return health <= ENTER_HEALTH || angry >= 2;
    }

    private static boolean angry(EnderMan m) {
        return m.isAlive() && m.isCreepy() && !(m.getVehicle() instanceof AbstractBoat);
    }

    /** Picks the best refuge to hand; false when there is none. */
    private boolean enter(LocalPlayer player) {
        Level level = ctx.world();
        BlockPos feet = ctx.playerFeet();
        ticks = 0;
        idle = 0;
        // Water first: one click, and every enderman about keeps off it. A pit or a pillar takes a second or two of
        // digging or building under its hits, and a hit knocks us off the work.
        if (!failed.contains(Mode.WATER) && has(Items.WATER_BUCKET) && level.dimension() != Level.NETHER && spreads(level, feet)) {
            mode = Mode.WATER;
            at = feet;
            x.logDirect("Losing to the enderman (" + HealthPolicy.hearts(player.getHealth()) + "): water at my feet.");
            return true;
        }
        if (!failed.contains(Mode.PIT) && lastPit != null && openPit(level, lastPit) && !occupied(lastPit)
                && Vec3.atCenterOf(lastPit).distanceTo(player.position()) <= REUSE_DISTANCE) {
            mode = Mode.PIT;
            at = lastPit;
            x.logDirect("Losing to the enderman (" + HealthPolicy.hearts(player.getHealth()) + "): back into the pit.");
            return true;
        }
        if (!failed.contains(Mode.PIT) && pitDiggable(level, feet)) {
            mode = Mode.PIT;
            at = feet.below(2);
            x.logDirect("Losing to the enderman (" + HealthPolicy.hearts(player.getHealth()) + "): into a pit it can't reach into.");
            return true;
        }
        if (!failed.contains(Mode.PILLAR) && pillarable(level, feet)) {
            mode = Mode.PILLAR;
            at = feet;
            x.logDirect("Losing to the enderman (" + HealthPolicy.hearts(player.getHealth()) + "): up a pillar out of its reach.");
            return true;
        }
        if (!failed.contains(Mode.POOL)) {
            BlockPos pool = pool(level, feet);
            if (pool != null) {
                mode = Mode.POOL;
                at = pool;
                x.logDirect("Losing to the enderman (" + HealthPolicy.hearts(player.getHealth()) + "): into the water at " + pool.toShortString() + ".");
                return true;
            }
        }
        if (Boolean.getBoolean("dih.combat.trace") && ctx.world().getGameTime() % 20 == 0) {
            System.out.println("[Refuge] none: ground " + player.onGround() + " pitDiggable " + pitDiggable(level, feet)
                    + " walled " + walled(level, feet.below(2)) + " blocks " + throwaways() + " failed " + failed);
        }
        return false;
    }

    private void leave(String why) {
        if (mode != Mode.NONE) x.logDirect("Out of the " + mode.name().toLowerCase() + ": " + why + ".");
        if (mode == Mode.PILLAR) x.baritone.getInputOverrideHandler().setInputForceState(baritone.api.utils.input.Input.JUMP, false);
        if (mode == Mode.WATER) x.baritone.getInputOverrideHandler().setInputForceState(baritone.api.utils.input.Input.MOVE_FORWARD, false);
        mode = Mode.NONE;
        at = null;
        digging = null;
        taking = false;
        settled = false;
        ticks = 0;
        idle = 0;
    }

    private void fail(String why) {
        failed.add(mode);
        leave(why);
    }

    private boolean healed(LocalPlayer player) {
        return player.getHealth() >= LEAVE_HEALTH;
    }

    // ---------------------------------------------------------------- water from a bucket

    private Step water(LocalPlayer player, EnderMan target) {
        Level level = ctx.world();
        boolean poured = level.getFluidState(at).is(FluidTags.WATER) && level.getFluidState(at).isSource();
        if (!poured && settled && Boolean.getBoolean("dih.combat.trace")) {
            System.out.println("[Refuge] the source at " + at.toShortString() + " is now " + level.getBlockState(at));
        }
        if (!poured) {
            if (wait > 0) return new Step(null);
            if (taking) {
                leave("healed (" + HealthPolicy.hearts(player.getHealth()) + "), water taken back");
                return null;
            }
            if (++ticks > REACH_TICKS / 4 || !has(Items.WATER_BUCKET)) {
                fail("couldn't pour the water");
                return null;
            }
            if (!player.onGround() || !ctx.playerFeet().equals(at)) {
                // Knocked off the spot: pour where we are now.
                if (player.onGround()) at = ctx.playerFeet();
                return new Step(null);
            }
            BlockPos below = at.below();
            if (!level.getBlockState(at).isAir() || !level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)) {
                fail("no ground to pour on");
                return null;
            }
            use(Items.WATER_BUCKET);
            return new Step(null);
        }
        if (!settled) inWaterTicks = 0;
        settled = true;
        // The empty bucket out of the hand: any right click with it (a shield raised, a use) takes the water back.
        if (!taking && player.getMainHandItem().is(Items.BUCKET)) {
            int sword = InventoryOps.toHotbar(ctx, st -> st.is(net.minecraft.tags.ItemTags.SWORDS));
            int slot = sword >= 0 ? sword : InventoryOps.toHotbar(ctx, st -> !st.is(Items.BUCKET) && !st.is(Items.WATER_BUCKET));
            if (slot >= 0) player.getInventory().setSelectedSlot(slot);
        }
        inWaterTicks++;
        // Hit by one standing dry beside the water (it didn't spread there): no refuge, another kind instead. Not the
        // hits of the first second: the water takes that long to flow out round us.
        if (inWaterTicks > WATER_SPREAD_TICKS && player.hurtTime == 9 && ctx.entitiesStream().anyMatch(e -> e instanceof EnderMan m && angry(m)
                && !m.isInWater() && m.distanceToSqr(player) <= 3 * 3)) {
            fail("it reaches me in the water");
            if (!enter(player)) return null;
            return switch (mode) {
                case PIT -> pit(player, target, false);
                case PILLAR -> pillar(player, target);
                case POOL -> pool(player, false);
                default -> null;
            };
        }
        boolean done = healed(player) && !angryNear(player, CLEAR_DISTANCE) || ++idle > HOLD_TICKS;
        EnderMan hit = done ? null : inReach(player, target);
        if (hit != null) {
            x.baritone.getInputOverrideHandler().setInputForceState(baritone.api.utils.input.Input.MOVE_FORWARD, false);
            swing(player, hit);
            return new Step(null);
        }
        if (!done) {
            ticks = 0;
            // Anywhere in its spread keeps them off; the flow carries a player off the source, and a path won't go
            // through flowing water, so only a player knocked right out of it walks back.
            // Knocked out of it: walked back by hand when near (a path may bridge the water with a block, the
            // source gone).
            if (!player.isInWater() && Vec3.atBottomCenterOf(at).distanceTo(player.position()) > 5) {
                return new Step(new baritone.api.pathing.goals.GoalNear(at, 1));
            }
            // The flow carries us out to the edge of its spread, where one standing dry beside it reaches in: walk
            // back up it (a path won't go through flowing water; walking beats the push).
            Vec3 source = Vec3.atBottomCenterOf(at);
            double dx = source.x - player.getX(), dz = source.z - player.getZ();
            boolean back = dx * dx + dz * dz > 0.8 * 0.8;
            x.baritone.getInputOverrideHandler().setInputForceState(baritone.api.utils.input.Input.MOVE_FORWARD, back);
            float yaw = back ? (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90) : player.getYRot();
            x.look(new Rotation(yaw, back ? 30 : 80), true);
            if (back) player.setYRot(yaw);
            return new Step(null);
        }
        x.baritone.getInputOverrideHandler().setInputForceState(baritone.api.utils.input.Input.MOVE_FORWARD, false);
        // Healed: take the water back for the next time, from wherever the source is in reach.
        if (wait > 0) return new Step(null);
        if (++ticks > REACH_TICKS) {
            leave("healed (" + HealthPolicy.hearts(player.getHealth()) + "), couldn't get back to the water to take it");
            return null;
        }
        Vec3 source = Vec3.atCenterOf(at);
        if (!level.getFluidState(at).is(FluidTags.WATER)) {
            leave("healed (" + HealthPolicy.hearts(player.getHealth()) + "), the water is gone");
            return null;
        }
        if (player.getEyePosition().distanceTo(source) > x.reach() - 0.5) {
            return new Step(new baritone.api.pathing.goals.GoalNear(at, 2));
        }
        if (!has(Items.BUCKET)) {
            leave("healed (" + HealthPolicy.hearts(player.getHealth()) + ")");
            return null;
        }
        taking = true;
        useAt(Items.BUCKET, baritone.api.utils.RotationUtils.calcRotationFromVec3d(player.getEyePosition(), source, ctx.playerRotations()));
        return new Step(null);
    }

    /** Uses {@code item} along {@code rotation} (the server aims a bucket from the rotation in the use packet). */
    private void useAt(net.minecraft.world.item.Item item, Rotation rotation) {
        LocalPlayer player = ctx.player();
        int slot = InventoryOps.toHotbar(ctx, s -> s.is(item));
        if (slot < 0) return;
        player.getInventory().setSelectedSlot(slot);
        x.look(rotation, true);
        player.setYRot(rotation.getYaw());
        player.setXRot(rotation.getPitch());
        ctx.playerController().processRightClick(player, ctx.world(), InteractionHand.MAIN_HAND);
        wait = USE_WAIT_TICKS;
    }

    /** Uses {@code item} straight down at the feet. */
    private void use(net.minecraft.world.item.Item item) {
        LocalPlayer player = ctx.player();
        int slot = InventoryOps.toHotbar(ctx, s -> s.is(item));
        if (slot < 0) return;
        player.getInventory().setSelectedSlot(slot);
        Rotation down = new Rotation(player.getYRot(), 90);
        x.look(down, true);
        player.setXRot(90);
        ctx.playerController().processRightClick(player, ctx.world(), InteractionHand.MAIN_HAND);
        wait = USE_WAIT_TICKS;
    }

    // ---------------------------------------------------------------- the pit

    private Step pit(LocalPlayer player, EnderMan target, boolean calcFailed) {
        BlockPos feet = ctx.playerFeet();
        Level level = ctx.world();
        // One of them dropped into it (it walks across the hole after us): no refuge in there, another kind instead.
        if (occupied(at)) {
            lastPit = null;
            fail("an enderman got into the pit");
            if (!enter(player)) return null;
            return switch (mode) {
                case WATER -> water(player, target);
                case PILLAR -> pillar(player, target);
                case POOL -> pool(player, calcFailed);
                default -> null;
            };
        }
        boolean inPit = feet.equals(at) && player.onGround();
        if (!inPit) {
            if (++ticks > REACH_TICKS) {
                fail("couldn't dig the pit");
                return null;
            }
            // Both blocks of the column, top first, mined from wherever a knockback leaves us (the progress on a block
            // goes on while it is still in reach); then into it.
            for (BlockPos block : new BlockPos[]{at.above(), at}) {
                if (level.getBlockState(block).getCollisionShape(level, block).isEmpty()) continue;
                Vec3 top = Vec3.atCenterOf(block).add(0, 0.5, 0);
                if (player.getEyePosition().distanceTo(top) > x.reach() - 0.3) {
                    digging = null;
                    // Still flying from the knockback: where we land decides.
                    if (!player.onGround()) return new Step(null);
                    // Knocked out of reach: a new pit where we landed (a few seconds' digging) beats a walk back
                    // under its hits.
                    if (pitDiggable(level, feet)) {
                        at = feet.below(2);
                        return new Step(null);
                    }
                    return new Step(new GoalBlock(at.above(2)));
                }
                selectTool(player, level.getBlockState(block));
                x.lookAt(top, true);
                var gameMode = ctx.minecraft().gameMode;
                if (!block.equals(digging)) {
                    gameMode.startDestroyBlock(block, Direction.UP);
                    digging = block;
                } else {
                    gameMode.continueDestroyBlock(block, Direction.UP);
                }
                DihEntities.swing(player, InteractionHand.MAIN_HAND);
                return new Step(null);
            }
            digging = null;
            return new Step(new GoalBlock(at));
        }
        digging = null;
        ticks = 0;
        settled = true;
        lastPit = at;
        EnderMan hit = inReach(player, target);
        if (hit != null) {
            idle = 0;
            swing(player, hit);
            return new Step(null);
        }
        // Out only once healed with none of them about: an angry one near takes the health straight back.
        if (healed(player) && !angryNear(player, CLEAR_DISTANCE) || ++idle > HOLD_TICKS) {
            leave("healed (" + HealthPolicy.hearts(player.getHealth()) + ")");
            return null;
        }
        // Waiting for it to come, or to heal: looking down (a stare from here would draw more).
        x.look(new Rotation(player.getYRot(), 60), true);
        return new Step(null);
    }

    /**
     * Water poured at {@code feet} flows out onto the ground on all four sides, so an enderman next to it is wet; in a
     * dip it stays in the hole and one on the rim hits from the dry.
     */
    private static boolean spreads(Level level, BlockPos feet) {
        BlockPos below = feet.below();
        if (!level.getBlockState(feet).isAir() || !level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)) return false;
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos side = feet.relative(d);
            BlockState state = level.getBlockState(side);
            if (!state.getCollisionShape(level, side).isEmpty() || !level.getFluidState(side).isEmpty() && !level.getFluidState(side).is(FluidTags.WATER)) return false;
            BlockPos floor = side.below();
            if (!level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP)) return false;
        }
        return true;
    }

    /** An enderman standing in the pit's two blocks. */
    private boolean occupied(BlockPos floorFeet) {
        var column = new net.minecraft.world.phys.AABB(floorFeet.getX(), floorFeet.getY(), floorFeet.getZ(),
                floorFeet.getX() + 1, floorFeet.getY() + 2, floorFeet.getZ() + 1).deflate(0.05);
        return ctx.entitiesStream().anyMatch(e -> e instanceof EnderMan m && m.isAlive() && m.getBoundingBox().intersects(column));
    }

    /** The target, or the nearest other angry enderman, if it can be hit from here. */
    private EnderMan inReach(LocalPlayer player, EnderMan target) {
        if (target != null && target.isAlive() && player.isWithinEntityInteractionRange(target, -0.25D) && player.hasLineOfSight(target)) {
            return target;
        }
        return ctx.entitiesStream().filter(e -> e instanceof EnderMan m && angry(m))
                .map(e -> (EnderMan) e)
                .filter(m -> player.isWithinEntityInteractionRange(m, -0.25D) && player.hasLineOfSight(m))
                .min(java.util.Comparator.comparingDouble(m -> m.distanceToSqr(player)))
                .orElse(null);
    }

    /** The carried tool that breaks {@code state} fastest. */
    private void selectTool(LocalPlayer player, BlockState state) {
        var inv = player.getInventory();
        int best = -1;
        float bestSpeed = 1;
        for (int i = 0; i < inv.getNonEquipmentItems().size(); i++) {
            float speed = inv.getNonEquipmentItems().get(i).getDestroySpeed(state);
            if (speed > bestSpeed) {
                bestSpeed = speed;
                best = i;
            }
        }
        if (best < 0) return;
        ItemStack want = inv.getNonEquipmentItems().get(best);
        int slot = InventoryOps.toHotbar(ctx, s -> s == want);
        if (slot >= 0) inv.setSelectedSlot(slot);
    }

    /** A plain hit at full strength (a jump would lift the head out of the pit and into its reach). */
    private void swing(LocalPlayer player, EnderMan enderman) {
        int slot = InventoryOps.toHotbar(ctx, s -> s.is(net.minecraft.tags.ItemTags.SWORDS));
        if (slot >= 0) player.getInventory().setSelectedSlot(slot);
        // Its body: aimed at its feet, the look from below the ground meets the pit's rim.
        var box = enderman.getBoundingBox();
        // From a pillar, its head: the nearest of it to the eye.
        double y = mode == Mode.PILLAR ? box.maxY - 0.3 : box.minY + 1.2;
        x.lookAt(new net.minecraft.world.phys.Vec3((box.minX + box.maxX) / 2, y, (box.minZ + box.maxZ) / 2), true);
        if (player.getAttackStrengthScale(0.5F) >= 0.95F) {
            ctx.minecraft().gameMode.attack(player, enderman);
            DihEntities.swing(player, InteractionHand.MAIN_HAND);
        }
    }

    /**
     * Whether two blocks straight down from {@code feet} can be dug quickly with what is carried, and the pit is safe:
     * solid ground under it and no liquid beside it.
     */
    private boolean pitDiggable(Level level, BlockPos feet) {
        LocalPlayer player = ctx.player();
        if (!player.onGround()) return false;
        int digTicks = 0;
        for (int dy = 1; dy <= 2; dy++) {
            BlockPos p = feet.below(dy);
            BlockState state = level.getBlockState(p);
            if (state.isAir() || !level.getFluidState(p).isEmpty()) return false;
            int t = digTicks(player, state, level, p);
            if (t < 0) return false;
            digTicks += t;
            for (Direction d : Direction.Plane.HORIZONTAL) {
                if (!level.getFluidState(p.relative(d)).isEmpty()) return false;
            }
        }
        BlockPos floor = feet.below(3);
        if (!level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP)) return false;
        if (!walled(level, feet.below(2))) return false;
        return digTicks <= MAX_DIG_TICKS;
    }

    /**
     * Solid all round both of the pit's levels, diagonals too: an enderman standing on lower ground beside it (a
     * hillside, a ledge) would be level with the player and reach in.
     */
    static boolean walled(Level level, BlockPos floorFeet) {
        for (int dy = 0; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    BlockPos p = floorFeet.offset(dx, dy, dz);
                    if (level.getBlockState(p).getCollisionShape(level, p).isEmpty()) return false;
                }
            }
        }
        return true;
    }

    /** A pit dug before: its two blocks open, its floor solid, walled all round. */
    private static boolean openPit(Level level, BlockPos floorFeet) {
        BlockPos floor = floorFeet.below();
        return walled(level, floorFeet) && level.getBlockState(floorFeet).getCollisionShape(level, floorFeet).isEmpty()
                && level.getBlockState(floorFeet.above()).getCollisionShape(level, floorFeet.above()).isEmpty()
                && level.getFluidState(floorFeet).isEmpty()
                && level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP);
    }

    /** Ticks to break {@code state} with the best tool carried, or -1 when it can't be broken. */
    static int digTicks(LocalPlayer player, BlockState state, Level level, BlockPos pos) {
        float hardness = state.getDestroySpeed(level, pos);
        if (hardness < 0) return -1;
        if (hardness == 0) return 1;
        float best = 1;
        boolean drops = !state.requiresCorrectToolForDrops();
        for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
            if (stack.isEmpty()) continue;
            float speed = stack.getDestroySpeed(state);
            if (speed > best) best = speed;
            if (stack.isCorrectToolForDrops(state)) drops = true;
        }
        double perTick = best / hardness / (drops ? 30.0 : 100.0);
        return (int) Math.ceil(1.0 / perTick);
    }

    // ---------------------------------------------------------------- the pillar

    private Step pillar(LocalPlayer player, EnderMan target) {
        Level level = ctx.world();
        var input = x.baritone.getInputOverrideHandler();
        BlockPos next = at;
        while (next.getY() < at.getY() + PILLAR_HEIGHT && !level.getBlockState(next).getCollisionShape(level, next).isEmpty()) {
            next = next.above();
        }
        boolean onColumn = Math.abs(player.getX() - (at.getX() + 0.5)) < 0.5 && Math.abs(player.getZ() - (at.getZ() + 0.5)) < 0.5;
        boolean onTop = next.getY() >= at.getY() + PILLAR_HEIGHT && onColumn && player.onGround()
                && ctx.playerFeet().getY() >= at.getY() + PILLAR_HEIGHT;
        if (!onTop) {
            input.setInputForceState(baritone.api.utils.input.Input.JUMP, false);
            if (++ticks > REACH_TICKS) {
                fail("couldn't build the pillar");
                return null;
            }
            if (!onColumn) {
                // Knocked off: a new one where we land (the blocks of the old one are left).
                if (!player.onGround()) return new Step(null);
                if (pillarable(level, ctx.playerFeet())) {
                    at = ctx.playerFeet();
                    return new Step(null);
                }
                fail("knocked off the pillar");
                return null;
            }
            int slot = InventoryOps.toHotbar(ctx, EndermanRefuge::throwaway);
            if (slot < 0) {
                fail("out of blocks");
                return null;
            }
            player.getInventory().setSelectedSlot(slot);
            x.look(new Rotation(player.getYRot(), 90), true);
            player.setXRot(90);
            if (player.onGround()) input.setInputForceState(baritone.api.utils.input.Input.JUMP, true);
            // High enough over the next block's place: onto the top of the one under it.
            if (player.getY() >= next.getY() + 1.0) {
                BlockPos under = next.below();
                var hit = new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(under).add(0, 0.5, 0), Direction.UP, under, false);
                ctx.playerController().processRightClickBlock(player, level, InteractionHand.MAIN_HAND, hit);
                DihEntities.swing(player, InteractionHand.MAIN_HAND);
            }
            return new Step(null);
        }
        input.setInputForceState(baritone.api.utils.input.Input.JUMP, false);
        ticks = 0;
        settled = true;
        EnderMan hit = inReach(player, target);
        if (hit != null) {
            idle = 0;
            swing(player, hit);
            return new Step(null);
        }
        if (healed(player) && !angryNear(player, CLEAR_DISTANCE) || ++idle > HOLD_TICKS) {
            leave("healed (" + HealthPolicy.hearts(player.getHealth()) + ")");
            return null;
        }
        x.look(new Rotation(player.getYRot(), 60), true);
        return new Step(null);
    }

    /** On the ground, with blocks enough and open air for the pillar and the player on it. */
    private boolean pillarable(Level level, BlockPos feet) {
        if (!ctx.player().onGround() || throwaways() < PILLAR_HEIGHT) return false;
        BlockPos floor = feet.below();
        if (!level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP)) return false;
        for (int dy = 0; dy < PILLAR_HEIGHT + 2; dy++) {
            BlockPos p = feet.above(dy);
            if (!level.getBlockState(p).getCollisionShape(level, p).isEmpty() || !level.getFluidState(p).isEmpty()) return false;
        }
        return true;
    }

    private static boolean throwaway(ItemStack s) {
        return !s.isEmpty() && baritone.Baritone.settings().acceptableThrowawayItems.value.contains(s.getItem())
                && s.getItem() instanceof net.minecraft.world.item.BlockItem;
    }

    private int throwaways() {
        int n = 0;
        for (ItemStack s : ctx.player().getInventory().getNonEquipmentItems()) if (throwaway(s)) n += s.getCount();
        return n;
    }

    // ---------------------------------------------------------------- a pool

    private Step pool(LocalPlayer player, boolean calcFailed) {
        BlockPos feet = ctx.playerFeet();
        if (!ctx.world().getFluidState(feet).is(FluidTags.WATER) || feet.distManhattan(at) > 1) {
            if (calcFailed || ++ticks > REACH_TICKS) {
                fail("couldn't get into the water");
                return null;
            }
            return new Step(new GoalBlock(at));
        }
        ticks = 0;
        settled = true;
        if ((healed(player) && !angryNear(player, 3)) || ++idle > HOLD_TICKS) {
            leave("healed (" + HealthPolicy.hearts(player.getHealth()) + ")");
            return null;
        }
        x.look(new Rotation(player.getYRot(), 80), true);
        return new Step(null);
    }

    /** The nearest water with water {@link #POOL_MARGIN} all round it at the top, within {@link #POOL_RANGE}. */
    private static BlockPos pool(Level level, BlockPos feet) {
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (int dx = -POOL_RANGE; dx <= POOL_RANGE; dx++) {
            for (int dz = -POOL_RANGE; dz <= POOL_RANGE; dz++) {
                for (int dy = -3; dy <= 2; dy++) {
                    BlockPos p = feet.offset(dx, dy, dz);
                    if (!openWater(level, p)) continue;
                    double d = p.distSqr(feet);
                    if (d >= bestD) continue;
                    boolean wide = true;
                    for (int ax = -POOL_MARGIN; ax <= POOL_MARGIN && wide; ax++) {
                        for (int az = -POOL_MARGIN; az <= POOL_MARGIN && wide; az++) {
                            wide = level.getFluidState(p.offset(ax, 0, az)).is(FluidTags.WATER);
                        }
                    }
                    if (wide) {
                        best = p;
                        bestD = d;
                    }
                }
            }
        }
        return best;
    }

    /** Water at the top: open air above it. */
    private static boolean openWater(Level level, BlockPos p) {
        return level.getFluidState(p).is(FluidTags.WATER) && level.getBlockState(p.above()).isAir();
    }

    // ---------------------------------------------------------------- helpers

    private boolean has(net.minecraft.world.item.Item item) {
        return ctx.player().getInventory().getNonEquipmentItems().stream().anyMatch(s -> s.is(item));
    }

    /** An angry enderman within {@code distance}. */
    private boolean angryNear(LocalPlayer player, double distance) {
        return ctx.entitiesStream().anyMatch(e -> e instanceof EnderMan m && angry(m) && e.distanceToSqr(player) <= distance * distance);
    }
}
