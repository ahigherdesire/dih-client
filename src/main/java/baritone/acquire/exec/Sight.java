package baritone.acquire.exec;

import baritone.api.utils.IPlayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * What a player can see from where it stands: a block counts only when a straight look from the eyes meets it before
 * anything else. Random-seed mode finds structure blocks (nether bricks, stone bricks, portal frames) this way rather
 * than through the ground.
 */
final class Sight {

    /** How many of the nearest candidates are looked at, at most (each look is a ray). */
    private static final int MAX_LOOKS = 48;

    private Sight() {
    }

    /** Whether the eyes see {@code pos}: its middle or the middle of one of its faces. */
    static boolean sees(IPlayerContext ctx, BlockPos pos) {
        Vec3 eye = ctx.playerHead();
        Vec3 middle = Vec3.atCenterOf(pos);
        if (meets(ctx, eye, middle, pos)) return true;
        for (Direction d : Direction.values()) {
            Vec3 face = middle.add(d.getStepX() * 0.49, d.getStepY() * 0.49, d.getStepZ() * 0.49);
            if (meets(ctx, eye, face, pos)) return true;
        }
        return false;
    }

    /** The nearest of {@code candidates} (nearest first) the eyes see, or null. */
    static BlockPos nearestSeen(IPlayerContext ctx, List<BlockPos> candidates) {
        int looks = 0;
        for (BlockPos p : candidates) {
            if (++looks > MAX_LOOKS) break;
            if (sees(ctx, p)) return p;
        }
        return null;
    }

    private static boolean meets(IPlayerContext ctx, Vec3 eye, Vec3 point, BlockPos pos) {
        // A little past the point, so the ray reaches into the block.
        Vec3 end = point.add(point.subtract(eye).normalize().scale(0.1));
        BlockHitResult hit = ctx.world().clip(new ClipContext(eye, end, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, ctx.player()));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos);
    }
}
