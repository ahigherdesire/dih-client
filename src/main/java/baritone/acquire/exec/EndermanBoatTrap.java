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

    /** Boat goes this far in front of the player, toward the enderman. */
    private static final double BOAT_AHEAD = 2.0;
    /** Only set a trap for an enderman this far or more: one nearer is already at us. */
    private static final double MIN_SET_DISTANCE = 5;
    private static final double MAX_SET_DISTANCE = 28;
    /** How long to wait for it to sit in the boat before fighting it the usual way. */
    private static final int LURE_TICKS = 400;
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
    /** Where the boat is going, fixed at the first try; and whether the boat item has been used. */
    private BlockPos planned;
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
        planned = null;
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
        AbstractBoat boat = boat();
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
        if (boat == null) {
            // Already going down: see it through.
            if (clicked) return place(player, enderman);
            if (!hasBoat()) return Step.NOT_USED;
            double d = player.distanceTo(enderman);
            // Too close, or already at us: no time to set it.
            if (d < MIN_SET_DISTANCE || d > MAX_SET_DISTANCE || !player.onGround() || player.hurtTime > 0
                    || enderNear(player, MIN_SET_DISTANCE)) {
                return Step.NOT_USED;
            }
            return place(player, enderman);
        }
        // Set: look it in the eyes to bring it on, and keep the boat between us. Hurt, or one at us outside the
        // boat (it came round, or another one did): no standing still for it, fight.
        if (player.hurtTime > 0 || enderNear(player, 2.5)) {
            givenUp = true;
            return Step.NOT_USED;
        }
        if (++lureTicks > LURE_TICKS) {
            givenUp = true;
            return Step.NOT_USED;
        }
        Vec3 b = boat.position();
        Vec3 away = b.subtract(enderman.position()).multiply(1, 0, 1);
        if (away.lengthSqr() < 1e-4) away = b.subtract(player.position()).multiply(1, 0, 1);
        away = away.normalize();
        BlockPos stand = BlockPos.containing(b.x + away.x * 1.8, player.getY(), b.z + away.z * 1.8);
        if (!ctx.playerFeet().equals(stand) && standable(ctx.world(), stand)) return Step.move(new GoalBlock(stand));
        // Its eyes, for real (not a silent look): a stare is what sets it on us. Once it's angry, look away, down at
        // the boat: an angry enderman being looked at stands frozen, and it's meant to come at us through the boat.
        if (enderman.isCreepy()) {
            x.lookAt(Vec3.atBottomCenterOf(boat.blockPosition()), true);
        } else {
            x.lookAt(enderman.getEyePosition(), true);
        }
        return Step.HANDLED;
    }

    /** Puts the boat down on the ground two blocks toward the enderman. */
    private Step place(LocalPlayer player, EnderMan enderman) {
        Level level = ctx.world();
        // A boat that came down where it was meant to go, or anywhere near once the item was used (the player
        // drifts a step while it goes down): the trap is set.
        if (planned != null) {
            double reach = clicked ? 6 : 2;
            for (AbstractBoat b : level.getEntitiesOfClass(AbstractBoat.class, player.getBoundingBox().inflate(reach))) {
                if (b.getPassengers().isEmpty() && b.isAlive()) {
                    if (boatId != b.getId()) x.logDirect("Boat down for the enderman.");
                    boatId = b.getId();
                    boatAt = b.blockPosition();
                    lureTicks = 0;
                    placeTicks = 0;
                    clicked = false;
                    planned = null;
                    return Step.HANDLED;
                }
            }
        }
        if (planned == null) {
            Vec3 toward = enderman.position().subtract(player.position()).multiply(1, 0, 1).normalize();
            planned = BlockPos.containing(player.getX() + toward.x * BOAT_AHEAD, player.getY(), player.getZ() + toward.z * BOAT_AHEAD);
            if (!standable(level, planned)) {
                planned = null;
                givenUp = true;
                return Step.NOT_USED;
            }
        }
        if (++placeTicks > 40 || (clicked && !hasBoat() && placeTicks > 20)) {
            givenUp = true;
            planned = null;
            return Step.NOT_USED;
        }
        if (clicked && !hasBoat()) return Step.HANDLED; // gone from the hand: wait for it to show up
        int slot = InventoryOps.toHotbar(ctx, s -> s.is(ItemTags.BOATS));
        if (slot < 0) return Step.NOT_USED;
        player.getInventory().setSelectedSlot(slot);
        Vec3 top = Vec3.atBottomCenterOf(planned);
        Rotation look = RotationUtils.calcRotationFromVec3d(player.getEyePosition(), top, ctx.playerRotations());
        x.look(look, true);
        if (placeTicks % 5 == 4) {
            var hit = player.pick(x.reach(), 1.0F, false);
            if (hit instanceof net.minecraft.world.phys.BlockHitResult bh && bh.getDirection() == Direction.UP
                    && bh.getBlockPos().distManhattan(planned.below()) <= 1) {
                ctx.minecraft().gameMode.useItem(player, InteractionHand.MAIN_HAND);
                DihEntities.swing(player, InteractionHand.MAIN_HAND);
                clicked = true;
            }
        }
        return Step.HANDLED;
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
