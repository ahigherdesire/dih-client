package baritone.acquire.exec;

import baritone.api.BaritoneAPI;
import baritone.api.utils.BlockOptionalMetaLookup;
import baritone.api.utils.IPlayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EndPortalFrameBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The end portal in a stronghold's portal room, read from the loaded chunks: its frame blocks, which of them still
 * want an eye, and the portal blocks once it is lit.
 */
final class EndPortalRoom {

    /** A portal room has 12 frame blocks, all on one level, around a 3x3 opening. */
    static final int FRAMES = 12;
    /** Chunks scanned around the player for frame blocks (about 100 blocks). */
    private static final int SCAN_CHUNKS = 6;

    private EndPortalRoom() {
    }

    /** The nearest end portal frame block within {@code within} blocks of the player, or null. */
    static BlockPos nearestFrame(IPlayerContext ctx, double within) {
        BlockPos feet = ctx.playerFeet();
        BlockPos best = null;
        double bestDistance = within * within;
        for (BlockPos pos : frames(ctx, Math.min(SCAN_CHUNKS, (int) Math.ceil(within / 16) + 1))) {
            double d = pos.distSqr(feet);
            if (d <= bestDistance) {
                best = pos;
                bestDistance = d;
            }
        }
        return best;
    }

    /** Every end portal frame block in the loaded chunks within {@code chunks} of the player, nearest first. */
    static List<BlockPos> frames(IPlayerContext ctx, int chunks) {
        List<BlockPos> found = new ArrayList<>(BaritoneAPI.getProvider().getWorldScanner().scanChunkRadius(
                ctx, new BlockOptionalMetaLookup(Blocks.END_PORTAL_FRAME), 64, -1, chunks));
        BlockPos feet = ctx.playerFeet();
        found.sort(Comparator.comparingDouble(p -> p.distSqr(feet)));
        return found;
    }

    /** The frame blocks of the portal around {@code anyFrame}: those on its level within 4 blocks of it. */
    static List<BlockPos> portalFrames(IPlayerContext ctx, BlockPos anyFrame) {
        List<BlockPos> out = new ArrayList<>();
        for (BlockPos pos : frames(ctx, SCAN_CHUNKS)) {
            if (pos.getY() == anyFrame.getY() && Math.abs(pos.getX() - anyFrame.getX()) <= 4
                    && Math.abs(pos.getZ() - anyFrame.getZ()) <= 4) {
                out.add(pos);
            }
        }
        return out;
    }

    static boolean hasEye(Level level, BlockPos frame) {
        BlockState state = level.getBlockState(frame);
        return state.is(Blocks.END_PORTAL_FRAME) && state.getValue(EndPortalFrameBlock.HAS_EYE);
    }

    /** The frames among {@code frames} that still want an eye. */
    static List<BlockPos> empty(Level level, List<BlockPos> frames) {
        List<BlockPos> out = new ArrayList<>();
        for (BlockPos frame : frames) if (!hasEye(level, frame)) out.add(frame);
        return out;
    }

    /**
     * The middle of the opening the frames go round: the average of the frame blocks, which for a full ring of 12
     * is the middle portal block.
     */
    static BlockPos centre(List<BlockPos> frames) {
        if (frames.isEmpty()) return null;
        double x = 0;
        double z = 0;
        for (BlockPos pos : frames) {
            x += pos.getX();
            z += pos.getZ();
        }
        return BlockPos.containing(x / frames.size(), frames.get(0).getY(), z / frames.size());
    }

    /** An end portal block of the lit portal in the opening at {@code centre}, or null while it is not lit. */
    static BlockPos portalBlock(Level level, BlockPos centre) {
        if (centre == null) return null;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos pos = centre.offset(dx, 0, dz);
                if (level.getBlockState(pos).is(Blocks.END_PORTAL)) return pos;
            }
        }
        return null;
    }
}
