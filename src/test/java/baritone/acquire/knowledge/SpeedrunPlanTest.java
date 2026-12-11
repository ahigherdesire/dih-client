package baritone.acquire.knowledge;

import baritone.acquire.model.Goal;
import baritone.acquire.model.InventorySnapshot;
import baritone.acquire.model.Location;
import baritone.acquire.model.Plan;
import baritone.acquire.model.Step;
import baritone.acquire.planner.AcquirePlanner;
import baritone.acquire.planner.PlannerOptions;
import baritone.beat.CampaignChain;
import baritone.beat.Phase;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The speedrun route against the real vanilla data: no iron armour or shield anywhere, beds and blocks before the
 * End, and the whole {@code #beat speedrun} chain plans to the dragon with fewer steps than the normal route.
 */
final class SpeedrunPlanTest {
    private static VanillaKnowledge knowledge;
    private static final Set<String> ARMOUR = Set.of("minecraft:iron_helmet", "minecraft:iron_chestplate",
            "minecraft:iron_leggings", "minecraft:iron_boots", "minecraft:shield");

    @BeforeAll
    static void load() {
        knowledge = VanillaKnowledge.fromData(VanillaData.fromClasspath());
    }

    private static Plan plan(PlannerOptions options) {
        return new AcquirePlanner(knowledge, WorldView.UNKNOWN, options)
                .plan(new Goal.DragonDead(), InventorySnapshot.empty(), Location.OVERWORLD);
    }

    private static boolean crafts(Plan plan, Set<String> items) {
        return plan.steps().stream().anyMatch(s -> s instanceof Step.Craft c && items.contains(c.recipe().output()));
    }

    @Test
    void theSpeedrunSkipsTheArmourAndBringsBeds() {
        Plan plan = plan(PlannerOptions.SPEEDRUN);
        String explained = AcquirePlanner.explain(plan);
        assertTrue(plan.complete(), plan.missing() + "\n" + explained);
        assertFalse(crafts(plan, ARMOUR), "no armour or shield in a speedrun:\n" + explained);
        assertTrue(plan.steps().stream().anyMatch(s -> s instanceof Step.Craft c && c.recipe().output().endsWith("_bed")),
                "beds for the dragon:\n" + explained);
        assertTrue(plan.steps().stream().anyMatch(s -> s instanceof Step.Locate l && l.site() == Location.STRONGHOLD), explained);
        assertTrue(plan.steps().stream().anyMatch(s -> s instanceof Step.SlayDragon), explained);
        // The beds are got before the trip into the End.
        int lastBed = -1;
        int intoEnd = -1;
        for (int i = 0; i < plan.steps().size(); i++) {
            Step step = plan.steps().get(i);
            if (step instanceof Step.Craft c && c.recipe().output().endsWith("_bed")) lastBed = i;
            if (step instanceof Step.Travel t && t.to() == Location.END) intoEnd = i;
        }
        assertTrue(lastBed >= 0 && lastBed < intoEnd, explained);

        Plan normal = plan(PlannerOptions.DEFAULT);
        assertTrue(normal.complete(), normal.missing().toString());
        assertTrue(crafts(normal, ARMOUR), "the normal route still gears up");
        System.out.println("[SpeedrunPlanTest] speedrun " + plan.steps().size() + " steps, cost " + Math.round(plan.cost())
                + "; normal " + normal.steps().size() + " steps, cost " + Math.round(normal.cost()));
        assertTrue(plan.cost() < normal.cost(), "the speedrun is the cheaper route");
    }

    @Test
    void theSpeedrunChainPlansEveryPhase() {
        AcquirePlanner planner = new AcquirePlanner(knowledge, WorldView.UNKNOWN, PlannerOptions.SPEEDRUN);
        List<CampaignChain.PhasePlan> chain = CampaignChain.plan(planner, InventorySnapshot.empty(), Location.OVERWORLD,
                Phase.GEAR, true);
        List<String> lines = CampaignChain.explain(chain);
        String explained = String.join("\n", lines);
        CampaignChain.PhasePlan last = chain.get(chain.size() - 1);
        assertEquals(Phase.DRAGON, last.phase(), explained);
        assertTrue(last.complete(), explained);
        assertTrue(chain.get(0).plans().stream().allMatch(p -> p.goal().equals("minecraft:white_bed")),
                "the first phase makes beds, not armour:\n" + explained);
        // The beds come first, so the End's checkpoint has nothing left to fetch.
        assertTrue(chain.stream().filter(p -> p.phase() == Phase.END).allMatch(p -> p.steps() <= 3), explained);
        System.out.println("[SpeedrunPlanTest] " + lines.get(lines.size() - 1));
    }
}
