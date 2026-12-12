package baritone.acquire.exec;

import baritone.acquire.model.Location;
import baritone.acquire.model.Step;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.utils.Rotation;
import baritone.api.utils.input.Input;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;

import java.util.List;
import java.util.Optional;

/**
 * {@link Step.Travel} from the stronghold to the End: walk to the portal room's frame, put an eye in every frame block
 * that has none, and once the portal lights, step off the frame into it. Baritone never paths into an end portal, so
 * the last step is made with the movement keys: facing the middle of the portal, forward and jump.
 */
final class EndTravelRunner extends RunnerBase {

    private enum State { FIND, FILL, LIT, ENTER }

    /** Ticks to wait for the portal to light after the last eye goes in. */
    private static final int LIGHT_TICKS = 40;
    /** Ticks of walking into the portal before trying again from the frame. */
    private static final int ENTER_TICKS = 80;
    private static final int ENTER_TRIES = 6;
    /** Ticks of walking to a side's spot before trying another side. */
    private static final int WALK_TICKS = 600;
    /** Clicks at one frame without its eye going in before giving up on it. */
    private static final int CLICK_TRIES = 20;

    private final Step.Travel step;
    private State state = State.FIND;
    private List<BlockPos> frames = List.of();
    private BlockPos centre;
    private BlockPos filling;
    private int clicks;
    private int waited;
    private int entering;
    private int tries;
    private int walking;
    private boolean positioned;
    private boolean forcing;

    EndTravelRunner(ExecContext x, Step.Travel step) {
        super(x);
        this.step = step;
    }

    static boolean supports(Step.Travel travel) {
        return travel.to() == Location.END && travel.from().dimension() == Location.OVERWORLD;
    }

    @Override
    public Result tick(boolean calcFailed, boolean safeToCancel) {
        Level level = ctx.world();
        if (BaritoneWorldView.dimension(level) == Location.END) {
            release();
            return Result.done();
        }
        switch (state) {
            case FIND -> {
                BlockPos frame = EndPortalRoom.nearestFrame(ctx, 64);
                if (frame == null) return Result.failed("no end portal frame in sight");
                frames = EndPortalRoom.portalFrames(ctx, frame);
                centre = EndPortalRoom.centre(frames);
                if (frames.size() < EndPortalRoom.FRAMES) {
                    // Part of the ring may still be out of the scan: go closer and look again.
                    if (!new GoalNear(frame, 2).isInGoal(ctx.playerFeet())) {
                        if (calcFailed) return Result.failed("no path to the end portal at " + frame.toShortString());
                        return walk(new GoalNear(frame, 2));
                    }
                    if (frames.size() < EndPortalRoom.FRAMES) {
                        x.logDirect("Only " + frames.size() + " of the end portal's 12 frames are here; filling those.");
                    }
                }
                state = EndPortalRoom.portalBlock(level, centre) != null ? State.ENTER : State.FILL;
                return Result.pause();
            }
            case FILL -> {
                if (EndPortalRoom.portalBlock(level, centre) != null) {
                    state = State.ENTER;
                    return Result.pause();
                }
                List<BlockPos> empty = EndPortalRoom.empty(level, frames);
                if (empty.isEmpty()) {
                    if (++waited > LIGHT_TICKS) return Result.failed("every frame has an eye but the portal didn't light");
                    return Result.pause();
                }
                if (filling == null || EndPortalRoom.hasEye(level, filling)) {
                    BlockPos feet = ctx.playerFeet();
                    filling = empty.stream().min(java.util.Comparator.comparingDouble(p -> p.distSqr(feet))).orElseThrow();
                    clicks = 0;
                }
                if (x.have("minecraft:ender_eye") < 1) {
                    return Result.failed("out of eyes of ender with " + empty.size() + " frames still empty");
                }
                Result going = approach(filling, calcFailed);
                if (going != null) return going;
                if (++clicks > CLICK_TRIES) return Result.failed("couldn't put an eye in the frame at " + filling.toShortString());
                int slot = InventoryOps.toHotbar(ctx, stack -> stack.is(Items.ENDER_EYE));
                if (slot < 0) return Result.failed("no eye of ender to put in the frame");
                ctx.player().getInventory().setSelectedSlot(slot);
                Optional<BlockHitResult> hit = aim(filling);
                hit.ifPresent(h -> use(h, InteractionHand.MAIN_HAND));
                return Result.pause();
            }
            case LIT -> {
                state = State.ENTER;
                return Result.pause();
            }
            case ENTER -> {
                BlockPos portal = EndPortalRoom.portalBlock(level, centre);
                if (portal == null) return Result.failed("the end portal at " + centre.toShortString() + " went out");
                // Stand just outside a middle frame of one side, face straight in, and jump over the frame: the block
                // past it is the opening. A corner or the stairs leaves the ring in the way, so walk there first.
                List<BlockPos> sides = entrySpots();
                if (sides.isEmpty()) return Result.failed("no side of the end portal at " + centre.toShortString() + " to step in from");
                BlockPos stand = sides.get(tries % sides.size());
                var player = ctx.player();
                double sx = player.getX() - (stand.getX() + 0.5);
                double sz = player.getZ() - (stand.getZ() + 0.5);
                double toCentre = Math.hypot(player.getX() - (centre.getX() + 0.5), player.getZ() - (centre.getZ() + 0.5));
                boolean onRing = toCentre <= 2.6 && player.getY() >= centre.getY() + 0.5;
                if (!positioned && !onRing) {
                    if (sx * sx + sz * sz <= 0.8 * 0.8 && Math.abs(player.getY() - stand.getY()) <= 2.5) {
                        positioned = true;
                        entering = 0;
                    } else {
                        release();
                        if (walking == 0) {
                            x.logDirect("Going to the end portal's side at " + stand.toShortString() + " to step in.");
                        }
                        // No path to this side (once the new goal has had time to be tried): another side.
                        if (calcFailed && walking > 20) {
                            walking = 0;
                            if (++tries > ENTER_TRIES) return Result.failed("no path to the end portal at " + centre.toShortString());
                            return Result.pause();
                        }
                        if (++walking > WALK_TICKS) {
                            walking = 0;
                            if (++tries > ENTER_TRIES) return Result.failed("couldn't reach the end portal at " + centre.toShortString());
                        }
                        return walk(new GoalBlock(stand));
                    }
                }
                if (++entering > ENTER_TICKS) {
                    x.logDirect("Didn't fall into the end portal from " + ctx.playerFeet().toShortString()
                            + " (side " + stand.toShortString() + "); trying another side.");
                    release();
                    entering = 0;
                    walking = 0;
                    positioned = false;
                    if (++tries > ENTER_TRIES) return Result.failed("couldn't step into the end portal at " + centre.toShortString());
                    return Result.pause();
                }
                walking = 0;
                double yaw = Math.toDegrees(Math.atan2(-(centre.getX() + 0.5 - player.getX()), centre.getZ() + 0.5 - player.getZ()));
                x.look(new Rotation((float) yaw, 30), true);
                var input = x.baritone.getInputOverrideHandler();
                input.setInputForceState(Input.MOVE_FORWARD, true);
                // Jump onto the frame from outside; once over it, just walk off its inner edge.
                input.setInputForceState(Input.JUMP, !onRing || player.horizontalCollision);
                forcing = true;
                return Result.pause();
            }
        }
        return Result.pause();
    }

    /**
     * The floor spot just outside the middle frame of each side, nearest first: from there straight in is frame,
     * then opening.
     */
    private List<BlockPos> entrySpots() {
        BlockPos feet = ctx.playerFeet();
        List<BlockPos> spots = new java.util.ArrayList<>();
        for (BlockPos f : frames) {
            int ox = f.getX() - centre.getX();
            int oz = f.getZ() - centre.getZ();
            if (ox != 0 && oz != 0) continue;
            BlockPos out = f.offset(Integer.signum(ox), 0, Integer.signum(oz));
            // Feet go on the first open spot with ground under it, at the frame's level or a step below.
            BlockPos spot = null;
            for (int dy : new int[] {0, -1, 1}) {
                BlockPos at = out.above(dy);
                if (ctx.world().getBlockState(at).getCollisionShape(ctx.world(), at).isEmpty()
                        && ctx.world().getBlockState(at.above()).getCollisionShape(ctx.world(), at.above()).isEmpty()
                        && !ctx.world().getBlockState(at.below()).getCollisionShape(ctx.world(), at.below()).isEmpty()
                        && ctx.world().getFluidState(at).isEmpty()) {
                    spot = at;
                    break;
                }
            }
            if (spot != null) spots.add(spot);
        }
        spots.sort(java.util.Comparator.comparingDouble(p -> p.distSqr(feet)));
        return spots;
    }

    private void release() {
        if (!forcing) return;
        var input = x.baritone.getInputOverrideHandler();
        input.setInputForceState(Input.MOVE_FORWARD, false);
        input.setInputForceState(Input.JUMP, false);
        forcing = false;
    }

    @Override
    public void cancel() {
        release();
    }
}
