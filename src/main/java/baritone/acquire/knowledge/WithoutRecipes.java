package baritone.acquire.knowledge;

import baritone.acquire.model.CraftSource;
import baritone.acquire.model.Location;
import baritone.acquire.model.Source;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * {@link Knowledge} without the crafting recipes for some items: the ones the game wouldn't craft this time (a
 * recipe not unlocked yet, such as a boat before the player has been in water). The planner then plans without them,
 * or without the item where it was optional, instead of planning the same failing craft again.
 */
public final class WithoutRecipes implements Knowledge {

    private final Knowledge base;
    private final Set<String> uncraftable;

    public WithoutRecipes(Knowledge base, Set<String> uncraftable) {
        this.base = base;
        this.uncraftable = Set.copyOf(uncraftable);
    }

    @Override
    public List<Source> sourcesFor(String item) {
        List<Source> sources = base.sourcesFor(item);
        if (!uncraftable.contains(item)) return sources;
        return sources.stream().filter(s -> !(s instanceof CraftSource)).toList();
    }

    @Override
    public String toolType(String item) {
        return base.toolType(item);
    }

    @Override
    public int toolTier(String item) {
        return base.toolTier(item);
    }

    @Override
    public List<String> toolsOf(String type, int minTier) {
        return base.toolsOf(type, minTier);
    }

    @Override
    public Map<String, Integer> fuels() {
        return base.fuels();
    }

    @Override
    public boolean isItem(String item) {
        return base.isItem(item);
    }

    @Override
    public Optional<String> resolveItem(String userText) {
        return base.resolveItem(userText);
    }

    @Override
    public List<String> suggest(String userText, int limit) {
        return base.suggest(userText, limit);
    }

    @Override
    public Location locationOf(Source source) {
        return base.locationOf(source);
    }

    @Override
    public List<Source> allSources() {
        return base.allSources().stream()
                .filter(s -> !(s instanceof CraftSource c && uncraftable.contains(c.output())))
                .toList();
    }
}
