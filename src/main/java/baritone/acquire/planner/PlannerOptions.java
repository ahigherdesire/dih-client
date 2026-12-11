package baritone.acquire.planner;

/**
 * @param allowPlaceStations may place a crafting table or furnace when none is nearby (else it must find one)
 * @param allowKill          may plan kill steps at all
 * @param maxDepth           recursion limit for sub-goals
 * @param maxSteps           give up (with a "missing" reason) past this many steps
 * @param gearCheckpoints    before the first trip to the Nether or the End, get the gear for it (armour, a shield and a
 *                           sword; a bow, arrows and blocks)
 * @param speedrun           the speedrun route: the gear checkpoints shrink to a sword for the Nether and beds and
 *                           blocks for the End (the dragon is blown up with beds), and no iron gear is added on the way
 */
public record PlannerOptions(boolean allowPlaceStations, boolean allowKill, int maxDepth, int maxSteps, boolean gearUp,
                             boolean gearCheckpoints, boolean speedrun) {
    public PlannerOptions(boolean allowPlaceStations, boolean allowKill, int maxDepth, int maxSteps) {
        this(allowPlaceStations, allowKill, maxDepth, maxSteps, true);
    }

    public PlannerOptions(boolean allowPlaceStations, boolean allowKill, int maxDepth, int maxSteps, boolean gearUp) {
        this(allowPlaceStations, allowKill, maxDepth, maxSteps, gearUp, true);
    }

    public PlannerOptions(boolean allowPlaceStations, boolean allowKill, int maxDepth, int maxSteps, boolean gearUp,
                          boolean gearCheckpoints) {
        this(allowPlaceStations, allowKill, maxDepth, maxSteps, gearUp, gearCheckpoints, false);
    }

    public static final PlannerOptions DEFAULT = new PlannerOptions(true, true, 24, 400, true, true, false);
    /** The speedrun route: speedrun checkpoints, no iron gear on the way. */
    public static final PlannerOptions SPEEDRUN = new PlannerOptions(true, true, 24, 400, false, true, true);

    /** These options with the speedrun route on: no iron gear on the way, speedrun checkpoints. */
    public PlannerOptions asSpeedrun() {
        return new PlannerOptions(allowPlaceStations, allowKill, maxDepth, maxSteps, false, gearCheckpoints, true);
    }
}
