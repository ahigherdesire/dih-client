package baritone.acquire.exec;

import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.utils.IPlayerContext;
import baritone.api.utils.Rotation;
import baritone.api.utils.RotationUtils;
import baritone.combat.Crits;
import dihclient.util.DihEntities;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * The speedrunner's enderman trap: put a boat down between the player and the enderman, look it in the eyes, and
 * stand so the boat is in its way. A mob that walks into a boat sits in it, and an enderman sitting in a boat can't
 * teleport away, so it dies to sword hits (crits) without a fight. Afterwards the boat is broken and picked up for the
 * next one.
 */
final class EndermanBoatTrap {

    /** What the trap wants this tick. */
    enum Kind { NOT_USED, MOVE, HANDLED }

    record Step(Kind kind, Goal goal) {
        static final Step NOT_USED = new Step(Kind.NOT_USED, null);
        static final Step HANDLED = new Step(Kind.HANDLED, null);

        static Step move(Goal goal) {
            return new Step(Kind.MOVE, goal);
        }
    }

    /** Put the boat down from this near (horizontally): well inside the reach to the ground at its feet. */
    private static final double PLACE_REACH = 3.2;
    /** Ticks to get near enough and put the boat down before fighting it the usual way. */
    private static final int PLACE_TICKS = 300;
    /** Ticks for it to sit in a boat that came down by it. */
    private static final int SIT_TICKS = 20;
    /** For the trace: an enderman this near. */
    private static final double MIN_SET_DISTANCE = 5;
    /** Hits on the boat to break it (fewer with a sword, but never more than this). */
    private static final int BREAK_TICKS = 120;

    private final IPlayerContext ctx;
    private final ExecContext x;
    private int boatId = -1;
    private BlockPos boatAt;
    private int placeTicks;
    private int lureTicks;
    private int breakTicks;
    private boolean givenUp;
    private int caughtId = -1;
    /** Whether the boat item has been used and its boat not seen yet. */
    private boolean clicked;

    EndermanBoatTrap(ExecContext x) {
        this.x = x;
        this.ctx = x.ctx;
    }

    /** Whether the player carries a boat to trap with. */
    boolean hasBoat() {
        return ctx.player().getInventory().getNonEquipmentItems().stream().anyMatch(s -> s.is(ItemTags.BOATS));
    }

    /** The trap's boat, if it's still there. */
    AbstractBoat boat() {
        if (boatId < 0) return null;
        return ctx.world().getEntity(boatId) instanceof AbstractBoat b && b.isAlive() ? b : null;
    }

    /** A new target: try the trap again for it. */
    void reset() {
        givenUp = false;
        lureTicks = 0;
        placeTicks = 0;
        clicked = false;
    }

    /** One tick of the trap against {@code enderman}. */
    Step tick(EnderMan enderman) {
        Step step = decide(enderman);
        if (Boolean.getBoolean("dih.combat.trace") && ctx.world().getGameTime() % 10 == 0) {
            LocalPlayer p = ctx.player();
            System.out.println("[BoatTrap] " + step.kind() + " givenUp " + givenUp + " boat " + boatId + " hasBoat " + hasBoat()
                    + " d " + Math.round(p.distanceTo(enderman) * 10) / 10.0 + " ground " + p.onGround() + " hurt " + p.hurtTime
                    + " near " + enderNear(p, MIN_SET_DISTANCE) + " place " + placeTicks + " lure " + lureTicks
                    + " offEyes " + Math.round(Math.toDegrees(Math.acos(Math.min(1, p.getViewVector(1).dot(
                            enderman.getEyePosition().subtract(p.getEyePosition()).normalize())))) * 10) / 10.0 + "deg"
                    + " creepy " + enderman.isCreepy() + " sight " + p.hasLineOfSight(enderman));
        }
        return step;
    }

    private Step decide(EnderMan enderman) {
        LocalPlayer player = ctx.player();
        // Caught: it can't teleport out. Hit it, crits when the jump is free.
        if (enderman.getVehicle() instanceof AbstractBoat) {
            if (caughtId != enderman.getId()) {
                caughtId = enderman.getId();
                x.logDirect("Enderman caught in the boat.");
            }
            Vec3 body = enderman.getBoundingBox().getCenter();
            if (player.isWithinEntityInteractionRange(enderman, -0.25D) && player.hasLineOfSight(enderman)) {
                x.lookAt(body, true);
                selectSword(player);
                Crits.swing(ctx.minecraft(), player, enderman, true);
                return Step.HANDLED;
            }
            return Step.move(new baritone.api.pathing.goals.GoalNear(enderman.blockPosition(), 2));
        }
        if (givenUp) return Step.NOT_USED;
        // A boat came down and it didn't sit in it: fight it the usual way (the boat is picked up after).
        if (boat() != null) {
            if (++lureTicks > SIT_TICKS) givenUp = true;
            return givenUp ? Step.NOT_USED : Step.HANDLED;
        }
        if (clicked) return placed(player);
        if (!hasBoat()) return Step.NOT_USED;
        // Hurt, or another one at us: no time for it.
        if (player.hurtTime > 0 || otherNear(player, enderman, 3)) return Step.NOT_USED;
        if (++placeTicks > PLACE_TICKS) {
            givenUp = true;
            return Step.NOT_USED;
        }
        // Walk up to it (looking where we go, never in its eyes) and put the boat down where it stands: a mob a boat
        // comes down on sits in it.
        double d = horizontal(player.position(), enderman.position());
        if (d > PLACE_REACH) return Step.move(new baritone.api.pathing.goals.GoalNear(enderman.blockPosition(), 2));
        BlockPos under = enderman.blockPosition().below();
        Level level = ctx.world();
        if (!level.getBlockState(under).isFaceSturdy(level, under, Direction.UP)) return Step.HANDLED;
        int slot = InventoryOps.toHotbar(ctx, s -> s.is(ItemTags.BOATS));
        if (slot < 0) return Step.NOT_USED;
        player.getInventory().setSelectedSlot(slot);
        // The ground at its feet, a little toward us: under its legs, not up at its eyes.
        Vec3 feet = enderman.position();
        Vec3 toUs = player.position().subtract(feet).multiply(1, 0, 1);
        if (toUs.lengthSqr() > 1e-4) toUs = toUs.normalize().scale(0.2);
        Vec3 aim = new Vec3(feet.x + toUs.x, under.getY() + 1.0, feet.z + toUs.z);
        x.look(RotationUtils.calcRotationFromVec3d(player.getEyePosition(), aim, ctx.playerRotations()), true);
        var hit = player.pick(x.reach(), 1.0F, false);
        if (hit instanceof net.minecraft.world.phys.BlockHitResult bh && bh.getDirection() == Direction.UP
                && horizontal(bh.getLocation(), feet) <= 0.9) {
            ctx.minecraft().gameMode.useItem(player, InteractionHand.MAIN_HAND);
            DihEntities.swing(player, InteractionHand.MAIN_HAND);
            clicked = true;
            placeTicks = 0;
        }
        return Step.HANDLED;
    }

    /** After the boat item was used: the boat that came down (with the enderman in it, with luck). */
    private Step placed(LocalPlayer player) {
        for (AbstractBoat b : ctx.world().getEntitiesOfClass(AbstractBoat.class, player.getBoundingBox().inflate(6))) {
            if (b.isAlive() && (b.getPassengers().isEmpty() || b.getPassengers().get(0) instanceof EnderMan)) {
                boatId = b.getId();
                boatAt = b.blockPosition();
                clicked = false;
                lureTicks = 0;
                x.logDirect("Boat down on the enderman.");
                return Step.HANDLED;
            }
        }
        // Still in the hand after a while: the click didn't take.
        if (++placeTicks > 20) {
            clicked = false;
            if (hasBoat()) return Step.HANDLED;
            givenUp = true;
            return Step.NOT_USED;
        }
        return Step.HANDLED;
    }

    private static double horizontal(Vec3 a, Vec3 b) {
        return Math.hypot(a.x - b.x, a.z - b.z);
    }

    /** Another enderman, not sitting in a boat, within {@code distance} of the player. */
    private boolean otherNear(LocalPlayer player, EnderMan target, double distance) {
        for (EnderMan e : ctx.world().getEntitiesOfClass(EnderMan.class, player.getBoundingBox().inflate(distance))) {
            if (e != target && e.isAlive() && !(e.getVehicle() instanceof AbstractBoat) && e.distanceTo(player) <= distance) return true;
        }
        return false;
    }

    /**
     * After the kill: break the boat and pick it up, for the next enderman. Null once done (or there was no boat),
     * else the goal or a pause.
     */
    Step recover() {
        LocalPlayer player = ctx.player();
        AbstractBoat boat = boat();
        if (boat != null) {
            if (!boat.getPassengers().isEmpty() || ++breakTicks > BREAK_TICKS) {
                // Something else sat in it (or it won't break): leave it.
                boatId = -1;
                breakTicks = 0;
                return null;
            }
            if (!player.isWithinEntityInteractionRange(boat, -0.25D)) {
                return Step.move(new baritone.api.pathing.goals.GoalNear(boat.blockPosition(), 1));
            }
            x.lookAt(boat.getBoundingBox().getCenter(), true);
            if (player.getAttackStrengthScale(0.5F) >= 0.9F) {
                ctx.minecraft().gameMode.attack(player, boat);
                DihEntities.swing(player, InteractionHand.MAIN_HAND);
            }
            return Step.HANDLED;
        }
        if (boatAt != null) {
            for (ItemEntity item : ctx.world().getEntitiesOfClass(ItemEntity.class, new AABB(boatAt).inflate(6))) {
                if (item.getItem().is(ItemTags.BOATS) && ++breakTicks < BREAK_TICKS) {
                    return Step.move(new GoalBlock(item.blockPosition()));
                }
            }
        }
        boatId = -1;
        boatAt = null;
        breakTicks = 0;
        return null;
    }

    /** An enderman not sitting in a boat within {@code distance} of the player. */
    private boolean enderNear(LocalPlayer player, double distance) {
        for (EnderMan e : ctx.world().getEntitiesOfClass(EnderMan.class, player.getBoundingBox().inflate(distance))) {
            if (e.isAlive() && !(e.getVehicle() instanceof AbstractBoat) && e.distanceTo(player) <= distance) return true;
        }
        return false;
    }

    private void selectSword(LocalPlayer player) {
        int slot = InventoryOps.toHotbar(ctx, stack -> stack.is(ItemTags.SWORDS));
        if (slot >= 0) player.getInventory().setSelectedSlot(slot);
    }

    private static boolean standable(Level level, BlockPos at) {
        return level.getBlockState(at).getCollisionShape(level, at).isEmpty()
                && level.getBlockState(at.above()).getCollisionShape(level, at.above()).isEmpty()
                && level.getFluidState(at).isEmpty()
                && level.getBlockState(at.below()).isFaceSturdy(level, at.below(), Direction.UP);
    }
}
