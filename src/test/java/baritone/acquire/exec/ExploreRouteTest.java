package baritone.acquire.exec;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExploreRouteTest {

    @Test
    void theFourRegionsRoundTheOriginComeFirstNearestFirst() {
        List<BlockPos> route = LocateRunner.exploreRoute(new BlockPos(10, 70, 10));
        assertEquals(new BlockPos(184, 70, 184), route.get(0));
        List<BlockPos> first = route.subList(0, 4);
        assertTrue(first.contains(new BlockPos(-248, 70, 184)));
        assertTrue(first.contains(new BlockPos(184, 70, -248)));
        assertTrue(first.contains(new BlockPos(-248, 70, -248)));
        assertEquals(new BlockPos(-248, 70, -248), route.get(3));
    }

    @Test
    void theRingBeyondFollowsAllTwelveOfIt() {
        List<BlockPos> route = LocateRunner.exploreRoute(BlockPos.ZERO);
        assertEquals(16, route.size());
        for (BlockPos p : route.subList(4, 16)) {
            assertTrue(Math.abs(p.getX()) > 400 || Math.abs(p.getZ()) > 400, p.toShortString());
        }
    }
}
