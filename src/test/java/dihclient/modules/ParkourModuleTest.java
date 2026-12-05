package dihclient.modules;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ParkourModuleTest {

    @Test
    void aShallowStepDownIsSafe() {

        assertTrue(BuiltinModules.ParkourModule.landingSafe(
            new double[] {1.0}, new boolean[] {false}, 3));
        assertTrue(BuiltinModules.ParkourModule.landingSafe(
            new double[] {3.0}, new boolean[] {false}, 3));
    }

    @Test
    void aFlatGapWhoseFarSideIsLevelOrHigherIsSafe() {

        assertTrue(BuiltinModules.ParkourModule.landingSafe(
            new double[] {0.0}, new boolean[] {false}, 3));
        assertTrue(BuiltinModules.ParkourModule.landingSafe(
            new double[] {-1.0}, new boolean[] {false}, 3));
    }

    @Test
    void aDropDeeperThanMaxFallIsRefused() {

        assertFalse(BuiltinModules.ParkourModule.landingSafe(
            new double[] {4.0}, new boolean[] {false}, 3));
    }

    @Test
    void aVoidOrTooWideGapHasNoColumnsSoItIsRefused() {

        assertFalse(BuiltinModules.ParkourModule.landingSafe(
            new double[] {}, new boolean[] {}, 3));
    }

    @Test
    void lavaUnderTheOnlyLandingIsRefused() {

        assertFalse(BuiltinModules.ParkourModule.landingSafe(
            new double[] {1.0}, new boolean[] {true}, 3));
    }

    @Test
    void oneSafeColumnAmongHazardsOrDeepDropsIsEnough() {

        assertTrue(BuiltinModules.ParkourModule.landingSafe(
            new double[] {9.0, 2.0, 5.0},
            new boolean[] {true, false, false},
            3));
    }

    @Test
    void everyColumnBadMeansRefuse() {

        assertFalse(BuiltinModules.ParkourModule.landingSafe(
            new double[] {5.0, 1.0, 7.0},
            new boolean[] {false, true, false},
            3));
    }
}
