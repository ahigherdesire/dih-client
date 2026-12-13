package baritone.beat;

import baritone.acquire.model.Goal;
import baritone.acquire.model.Location;

import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

/**
 * The steps of beating the game, in order. Each is one or more planner goals: gear, then reaching the Nether, blaze
 * rods, pearls, home to the Overworld through the same portal, eyes, the stronghold, the End and the dragon.
 */
public enum Phase {
    GEAR("gear"),
    PORTAL("the Nether"),
    BLAZE_RODS("blaze rods"),
    PEARLS("pearls"),
    HOME("home"),
    EYES("eyes"),
    STRONGHOLD("the stronghold"),
    END("the End"),
    DRAGON("the dragon");

    /** Blaze rods to get: 6 make the 12 powder 12 eyes need, plus one spare. */
    public static final int BLAZE_RODS_WANTED = 7;
    /** Pearls to get: 12 for the eyes, and 4 spare for eyes that break when thrown to find the stronghold. */
    public static final int PEARLS_WANTED = 16;
    public static final int EYES_WANTED = 12;
    /** The set-seed speedrun's blaze rods: 6 make exactly the 12 powder 12 eyes need. */
    public static final int SPEEDRUN_BLAZE_RODS = 6;
    /** The set-seed speedrun's pearls: the stronghold comes from the seed, so no eye is thrown and none breaks. */
    public static final int SPEEDRUN_PEARLS = 12;
    /** The random-seed speedrun's blaze rods: 7 make the 14 powder for 14 eyes. */
    public static final int RANDOM_SEED_BLAZE_RODS = 7;
    /** The random-seed speedrun's pearls: eyes are thrown to find the stronghold, and one in five breaks: 2 spare. */
    public static final int RANDOM_SEED_PEARLS = 14;
    /**
     * Whether the run is on a random seed (eyes are thrown, so spares are wanted). Set seed until {@code #beat} wires
     * it to the {@code setSeed} setting.
     */
    public static volatile java.util.function.BooleanSupplier randomSeed = () -> false;

    /** The speedrun's blaze rods for the seed mode. */
    public static int speedrunBlazeRods() {
        return randomSeed.getAsBoolean() ? RANDOM_SEED_BLAZE_RODS : SPEEDRUN_BLAZE_RODS;
    }

    /** The speedrun's pearls for the seed mode. */
    public static int speedrunPearls() {
        return randomSeed.getAsBoolean() ? RANDOM_SEED_PEARLS : SPEEDRUN_PEARLS;
    }

    /** The speedrun's eyes: one per pearl (12 on a set seed). */
    public static int speedrunEyes() {
        return randomSeed.getAsBoolean() ? RANDOM_SEED_PEARLS : EYES_WANTED;
    }
    /** The speedrun's first phase: beds for the dragon, from the sheep around spawn, instead of armour. */
    public static final String SPEEDRUN_BED = "minecraft:white_bed";
    public static final int SPEEDRUN_BEDS = baritone.acquire.planner.AcquirePlanner.SPEEDRUN_BEDS;

    /** The Nether gear: each piece is any one of its ids; the first is the one to make. */
    public static final List<List<String>> GEAR_PIECES = List.of(
            ids("iron_helmet", "diamond_helmet", "netherite_helmet"),
            ids("iron_chestplate", "diamond_chestplate", "netherite_chestplate"),
            ids("iron_leggings", "diamond_leggings", "netherite_leggings"),
            ids("iron_boots", "diamond_boots", "netherite_boots"),
            ids("shield"),
            ids("iron_sword", "diamond_sword", "netherite_sword"));

    private final String label;

    Phase(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** "Phase 3/9". */
    public String number() {
        return "Phase " + (ordinal() + 1) + "/" + values().length;
    }

    /**
     * The goals left in this phase given what is held: the missing gear pieces one by one, or the phase's single
     * goal. Empty when an item phase is already met (the location phases always have their goal).
     */
    public List<Goal> goals(ToIntFunction<String> have) {
        return goals(have, false);
    }

    /**
     * {@link #goals(ToIntFunction)} for the normal route or the speedrun one, which skips the gear phase (the Nether
     * checkpoint gets a sword instead) and wants fewer rods and pearls.
     */
    public List<Goal> goals(ToIntFunction<String> have, boolean speedrun) {
        if (speedrun) {
            switch (this) {
                case GEAR -> {
                    return beds(have) >= SPEEDRUN_BEDS ? List.of() : List.of(new Goal.ItemGoal(SPEEDRUN_BED, SPEEDRUN_BEDS));
                }
                case BLAZE_RODS -> {
                    return item("minecraft:blaze_rod", speedrunBlazeRods(), have);
                }
                case PEARLS -> {
                    return item("minecraft:ender_pearl", speedrunPearls(), have);
                }
                case EYES -> {
                    return item("minecraft:ender_eye", speedrunEyes(), have);
                }
                default -> {
                }
            }
        }
        return switch (this) {
            case GEAR -> GEAR_PIECES.stream().filter(piece -> held(piece, have) == null)
                    .map(piece -> (Goal) new Goal.ItemGoal(piece.get(0), 1)).toList();
            case PORTAL -> List.of(new Goal.AtLocation(Location.NETHER));
            case BLAZE_RODS -> item("minecraft:blaze_rod", BLAZE_RODS_WANTED, have);
            case PEARLS -> item("minecraft:ender_pearl", PEARLS_WANTED, have);
            case HOME -> List.of(new Goal.AtLocation(Location.OVERWORLD));
            case EYES -> item("minecraft:ender_eye", EYES_WANTED, have);
            case STRONGHOLD -> List.of(new Goal.AtLocation(Location.STRONGHOLD));
            case END -> List.of(new Goal.AtLocation(Location.END));
            case DRAGON -> List.of(new Goal.DragonDead());
        };
    }

    /** "blaze rods 4/7", "gear 3/6", or just the label for a place. */
    public String progress(ToIntFunction<String> have) {
        return progress(have, false);
    }

    public String progress(ToIntFunction<String> have, boolean speedrun) {
        if (speedrun) {
            switch (this) {
                case GEAR -> {
                    return "beds " + Math.min(beds(have), SPEEDRUN_BEDS) + "/" + SPEEDRUN_BEDS;
                }
                case BLAZE_RODS -> {
                    return label + " " + Math.min(have.applyAsInt("minecraft:blaze_rod"), speedrunBlazeRods()) + "/" + speedrunBlazeRods();
                }
                case PEARLS -> {
                    return label + " " + Math.min(have.applyAsInt("minecraft:ender_pearl"), speedrunPearls()) + "/" + speedrunPearls();
                }
                case EYES -> {
                    return label + " " + Math.min(have.applyAsInt("minecraft:ender_eye"), speedrunEyes()) + "/" + speedrunEyes();
                }
                default -> {
                }
            }
        }
        return switch (this) {
            case GEAR -> label + " " + GEAR_PIECES.stream().filter(piece -> held(piece, have) != null).count() + "/" + GEAR_PIECES.size();
            case BLAZE_RODS -> label + " " + Math.min(have.applyAsInt("minecraft:blaze_rod"), BLAZE_RODS_WANTED) + "/" + BLAZE_RODS_WANTED;
            case PEARLS -> label + " " + Math.min(have.applyAsInt("minecraft:ender_pearl"), PEARLS_WANTED) + "/" + PEARLS_WANTED;
            case EYES -> label + " " + Math.min(have.applyAsInt("minecraft:ender_eye"), EYES_WANTED) + "/" + EYES_WANTED;
            default -> label;
        };
    }

    public static Phase byId(String id) {
        for (Phase phase : values()) if (phase.id().equalsIgnoreCase(id == null ? "" : id.trim())) return phase;
        return null;
    }

    /** Beds held, of the colour with the most. */
    private static int beds(ToIntFunction<String> have) {
        int most = 0;
        for (String colour : List.of("white", "black", "brown", "gray", "light_gray", "red", "orange", "yellow", "lime",
                "green", "cyan", "light_blue", "blue", "purple", "magenta", "pink")) {
            most = Math.max(most, have.applyAsInt("minecraft:" + colour + "_bed"));
        }
        return most;
    }

    private static List<Goal> item(String id, int count, ToIntFunction<String> have) {
        return have.applyAsInt(id) >= count ? List.of() : List.of(new Goal.ItemGoal(id, count));
    }

    /** The held id of a gear piece, or null. */
    private static String held(List<String> piece, ToIntFunction<String> have) {
        for (String id : piece) if (have.applyAsInt(id) > 0) return id;
        return null;
    }

    private static List<String> ids(String... names) {
        return java.util.Arrays.stream(names).map(name -> "minecraft:" + name).toList();
    }
}
