package baritone.acquire.exec;

import baritone.api.utils.IPlayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/**
 * What a random-seed runner reads off the F3 pie chart: the block entities the game is rendering. A spawner or a
 * chest shows up there through any amount of ground once it is within the block entity render distance, and turning
 * to watch the count rise and fall gives its direction; runners find blaze spawners, the stronghold's portal room
 * (its silverfish spawner) and buried treasure that way. Here the same block entities are read straight from the
 * chunks the client holds, cut to that render distance, so nothing is known that the pie chart wouldn't show.
 */
final class PieChart {

    /** A block entity renders (and counts on the pie chart) within this of the camera. */
    static final double VIEW_DISTANCE = 64;

    private PieChart() {
    }

    /** The block entities {@code what} picks out that the pie chart would count from where the player stands, nearest first. */
    static List<BlockPos> find(IPlayerContext ctx, Predicate<BlockEntity> what) {
        Level level = ctx.world();
        Vec3 eye = ctx.playerHead();
        ChunkPos here = ctx.player().chunkPosition();
        int chunks = (int) Math.ceil(VIEW_DISTANCE / 16) + 1;
        List<BlockPos> found = new ArrayList<>();
        for (int cx = here.x() - chunks; cx <= here.x() + chunks; cx++) {
            for (int cz = here.z() - chunks; cz <= here.z() + chunks; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, false);
                if (chunk == null) continue;
                for (BlockEntity entity : chunk.getBlockEntities().values()) {
                    BlockPos pos = entity.getBlockPos();
                    if (Vec3.atCenterOf(pos).distanceTo(eye) <= VIEW_DISTANCE && what.test(entity)) found.add(pos.immutable());
                }
            }
        }
        found.sort(Comparator.comparingDouble(p -> Vec3.atCenterOf(p).distanceToSqr(eye)));
        return found;
    }

    /** The nearest spawner on the pie chart that {@code where} accepts, or null. */
    static BlockPos spawner(IPlayerContext ctx, Predicate<BlockPos> where) {
        return find(ctx, e -> e instanceof SpawnerBlockEntity).stream().filter(where).findFirst().orElse(null);
    }

    /**
     * The nearest spawner on the pie chart for {@code mob} ("minecraft:blaze"), or null. The pie chart doesn't name the
     * mob, but the spawner's cage shows it spinning to anyone near: a fortress's blaze spawner is told from a bastion's
     * magma cube one, the portal room's silverfish spawner from a mineshaft's cave spiders. A spawner whose mob can't
     * be read is taken.
     */
    static BlockPos spawnerOf(IPlayerContext ctx, String mob, Predicate<BlockPos> where) {
        return find(ctx, e -> e instanceof SpawnerBlockEntity spawner && mobMatches(spawner, mob)).stream()
                .filter(where).findFirst().orElse(null);
    }

    private static boolean mobMatches(SpawnerBlockEntity spawner, String mob) {
        String id = mobOf(spawner);
        return id == null || id.equals(mob);
    }

    /** The mob a spawner makes ("minecraft:blaze"), or null when it can't be read. */
    static String mobOf(SpawnerBlockEntity spawner) {
        try {
            var data = ((dihclient.mixin.accessor.DihBaseSpawnerAccessor) spawner.getSpawner()).dih$getNextSpawnData();
            if (data == null) return null;
            var tag = data.getEntityToSpawn();
            String id = tag == null ? "" : tag.getString("id").orElse("");
            return id.isBlank() ? null : id.toLowerCase(java.util.Locale.ROOT);
        } catch (Throwable e) {
            return null;
        }
    }

    /** The nearest chest on the pie chart that {@code where} accepts, or null. */
    static BlockPos chest(IPlayerContext ctx, Predicate<BlockPos> where) {
        return find(ctx, e -> e instanceof ChestBlockEntity).stream().filter(where).findFirst().orElse(null);
    }
}
