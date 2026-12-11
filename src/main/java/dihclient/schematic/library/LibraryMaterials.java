package dihclient.schematic.library;

import baritone.construct.BillOfMaterials;
import baritone.utils.schematic.LoadedSchematic;
import dihclient.schematic.SchematicMaterials;
import dihclient.schematic.SchematicMaterialsCsv;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/**
 * What a whole schematic (or one layer of it) is made of, in items, using the same costs as placements
 * ({@link BillOfMaterials}: a double slab is two slabs, a door is one door). Counting goes by distinct block state
 * first, so a seven-million-block file is one pass over its cells.
 */
public final class LibraryMaterials {

    public record Line(String item, long count, int stackSize) {}

    /**
     * @param lines       items, the most first
     * @param unplaceable blocks no item places (water, fire, portals), by block id
     * @param blocks      non-air cells counted
     */
    public record Totals(List<Line> lines, Map<String, Long> unplaceable, long blocks) {
        public int types() {
            return lines.size();
        }

        public static final Totals EMPTY = new Totals(List.of(), Map.of(), 0);
    }

    private LibraryMaterials() {}

    /**
     * @param layer a y to count only that layer, or -1 for the whole schematic
     */
    public static Totals count(LoadedSchematic s, int layer) {
        Map<BlockState, long[]> byState = new IdentityHashMap<>();
        int minY = layer < 0 ? 0 : Math.min(layer, s.heightY() - 1);
        int maxY = layer < 0 ? s.heightY() - 1 : minY;
        long blocks = 0;
        for (int x = 0; x < s.widthX(); x++) {
            for (int z = 0; z < s.lengthZ(); z++) {
                for (int y = minY; y <= maxY; y++) {
                    BlockState state = s.getDirect(x, y, z);
                    if (state == null || state.isAir() || !s.contains(x, y, z)) continue;
                    blocks++;
                    long[] n = byState.get(state);
                    if (n == null) byState.put(state, new long[]{1});
                    else n[0]++;
                }
            }
        }
        Map<String, Long> items = new TreeMap<>();
        Map<String, Long> unplaceable = new TreeMap<>();
        Map<String, Integer> stack = new TreeMap<>();
        byState.forEach((state, n) -> {
            BillOfMaterials.Cost cost = BillOfMaterials.costOf(state);
            if (cost == null) {
                unplaceable.merge(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(), n[0], Long::sum);
            } else if (cost.count() > 0) {
                String id = BuiltInRegistries.ITEM.getKey(cost.item()).toString();
                items.merge(id, n[0] * cost.count(), Long::sum);
                stack.putIfAbsent(id, stackSize(cost.item()));
            }
        });
        List<Line> lines = new ArrayList<>();
        items.forEach((id, count) -> lines.add(new Line(id, count, stack.getOrDefault(id, 64))));
        lines.sort(Comparator.comparingLong(Line::count).reversed().thenComparing(Line::item));
        return new Totals(List.copyOf(lines), Map.copyOf(unplaceable), blocks);
    }

    /** @return the item's stack size, or 64 before a world is joined (item components are bound only then) */
    public static int stackSize(Item item) {
        try {
            return Math.max(1, item.getDefaultMaxStackSize());
        } catch (RuntimeException e) {
            return 64;
        }
    }

    /**
     * @return the item's (or block's) in-game name, or a readable form of the id when names cannot be read yet (on the
     * title screen item components are not bound)
     */
    public static String displayName(String id) {
        try {
            return dihclient.schematic.SchematicActions.displayName(id);
        } catch (RuntimeException e) {
            Identifier key = Identifier.tryParse(id);
            try {
                if (key != null) {
                    var block = BuiltInRegistries.BLOCK.getOptional(key);
                    if (block.isPresent()) return block.get().getName().getString();
                }
            } catch (RuntimeException ignored) {
                // fall through to the id
            }
            String path = key == null ? id : key.getPath();
            StringBuilder out = new StringBuilder();
            for (String word : path.split("_")) {
                if (word.isEmpty()) continue;
                if (!out.isEmpty()) out.append(' ');
                out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
            }
            return out.toString();
        }
    }

    public static Item item(String id) {
        Identifier key = Identifier.tryParse(id);
        return key == null ? Items.AIR : BuiltInRegistries.ITEM.getOptional(key).orElse(Items.AIR);
    }

    /**
     * A checklist to take shopping (or to a storage system): one line per item, the most first, with shulkers and
     * stacks worked out.
     */
    public static String shoppingList(String title, Totals totals, Function<String, String> names, ToIntFunction<String> held) {
        StringBuilder out = new StringBuilder();
        out.append("Shopping list: ").append(title).append("\n");
        out.append(totals.types()).append(" types, ").append(LibraryFormat.grouped(totals.blocks())).append(" blocks\n\n");
        for (Line line : totals.lines()) {
            long have = Math.max(0, held.applyAsInt(line.item()));
            long missing = Math.max(0, line.count() - have);
            out.append(missing == 0 ? "[x] " : "[ ] ")
                .append(String.format(java.util.Locale.ROOT, "%10s", LibraryFormat.grouped(line.count()))).append("  ")
                .append(names.apply(line.item()))
                .append("  (").append(LibraryFormat.stacks(line.count(), line.stackSize())).append(")");
            if (have > 0 && missing > 0) out.append("  - have ").append(LibraryFormat.grouped(have)).append(", need ")
                .append(LibraryFormat.grouped(missing)).append(" more");
            out.append("\n");
        }
        if (!totals.unplaceable().isEmpty()) {
            out.append("\nNo item places these:\n");
            totals.unplaceable().forEach((block, n) -> out.append("    ").append(names.apply(block)).append(" x")
                .append(LibraryFormat.grouped(n)).append("\n"));
        }
        return out.toString();
    }

    /** The same list as {@code .schem materials} CSV, against what the player holds. */
    public static String csv(Totals totals, Function<String, String> names, ToIntFunction<String> held) {
        List<SchematicMaterials.Line> lines = new ArrayList<>();
        for (Line line : totals.lines()) {
            int needed = (int) Math.min(Integer.MAX_VALUE, line.count());
            lines.add(new SchematicMaterials.Line(line.item(), needed, Math.max(0, held.applyAsInt(line.item()))));
        }
        Map<String, Integer> unplaceable = new TreeMap<>();
        totals.unplaceable().forEach((k, v) -> unplaceable.put(k, (int) Math.min(Integer.MAX_VALUE, v)));
        int remaining = (int) Math.min(Integer.MAX_VALUE, totals.blocks());
        return SchematicMaterialsCsv.csv(new SchematicMaterials.Report(lines, unplaceable, remaining), names);
    }
}
