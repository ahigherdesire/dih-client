package baritone.acquire.exec;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class EyeTriangulationTest {

    private static final double SX = 1500, SZ = -900;

    private static EyeTriangulation.Ray toward(double x, double z) {
        return EyeTriangulation.Ray.of(x, z, SX, SZ);
    }

    @Test
    void twoCrossingThrowsFindTheStronghold() {
        EyeTriangulation t = new EyeTriangulation();
        t.add(toward(0, 0));
        t.add(toward(100, -150));
        double[] at = t.estimate();
        assertNotNull(at);
        assertEquals(SX, at[0], 1e-6);
        assertEquals(SZ, at[1], 1e-6);
    }

    @Test
    void oneThrowIsNotEnough() {
        EyeTriangulation t = new EyeTriangulation();
        t.add(toward(0, 0));
        assertNull(t.estimate());
    }

    @Test
    void nearlyParallelThrowsAreRefused() {
        EyeTriangulation t = new EyeTriangulation();
        t.add(toward(0, 0));
        t.add(toward(3, 2));
        assertNull(t.estimate());
    }

    @Test
    void aPointBehindTheThrowerIsRefused() {
        EyeTriangulation t = new EyeTriangulation();
        // Rays that meet only behind where they were thrown from.
        t.add(EyeTriangulation.Ray.of(0, 0, 100, 100));
        t.add(EyeTriangulation.Ray.of(200, 0, 300, 100));
        assertNull(t.estimate());
    }

    @Test
    void aSlightlyOffAimStaysClose() {
        EyeTriangulation t = new EyeTriangulation();
        // A hundredth of a degree off on each throw (the eye's position comes to a 4096th of a block).
        double off = Math.toRadians(0.01);
        for (double[] from : new double[][] {{0, 0}, {120, 80}, {900, -500}}) {
            double a = Math.atan2(SZ - from[1], SX - from[0]) + off;
            off = -off;
            t.add(EyeTriangulation.Ray.of(from[0], from[1], from[0] + Math.cos(a), from[1] + Math.sin(a)));
        }
        double[] at = t.estimate();
        assertNotNull(at);
        assertEquals(0, Math.hypot(at[0] - SX, at[1] - SZ), 20);
    }

    @Test
    void theSecondSpotIsAsideOfTheFirstRay() {
        EyeTriangulation.Ray first = EyeTriangulation.Ray.of(0, 0, 1, 0);
        double[] left = EyeTriangulation.secondThrowSpot(first, 120, 80, true);
        assertEquals(80, left[0], 1e-9);
        assertEquals(120, Math.abs(left[1]), 1e-9);
        double[] right = EyeTriangulation.secondThrowSpot(first, 120, 80, false);
        assertEquals(-left[1], right[1], 1e-9);
    }
}
