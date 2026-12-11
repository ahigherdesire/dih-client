package baritone.beat;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.ToIntFunction;

/**
 * One {@code #beat} run as it is saved: the goal, the phase it is in, progress counters, and the portal and structure
 * positions it has found. Pure data; {@link CampaignStore} writes it to {@code baritone/beat/<world>.json}.
 */
public final class Campaign {
    public static final int VERSION = 1;
    public static final String GOAL = "dragon_dead";

    private final String world;
    private Phase phase = Phase.GEAR;
    private final long started;
    private long saved;
    private String problem = "";
    /** The speedrun route ({@code #beat speedrun}): see {@link Phase#goals(ToIntFunction, boolean)}. */
    private boolean speedrun;
    /** Time spent running, in milliseconds, over every session of this run: the speedrun timer. */
    private long runMillis;
    /** When {@link #runMillis} last had the time since added, while the run goes; 0 while stopped. */
    private long runningSince;
    /** Progress when last saved, by phase id ("blaze_rods" -> 4). */
    private final Map<String, Integer> counters = new LinkedHashMap<>();
    /** Remembered portal positions, by dimension ("overworld" -> x y z). */
    private final Map<String, int[]> portals = new LinkedHashMap<>();
    /** Found structures ("fortress", "stronghold" -> x y z). */
    private final Map<String, int[]> structures = new LinkedHashMap<>();

    public Campaign(String world, long started) {
        this.world = world;
        this.started = started;
    }

    public String world() {
        return world;
    }

    public Phase phase() {
        return phase;
    }

    public void setPhase(Phase phase) {
        this.phase = phase;
    }

    public long started() {
        return started;
    }

    public long saved() {
        return saved;
    }

    /** Why the run stopped last, or "" while it goes. */
    public String problem() {
        return problem;
    }

    public void setProblem(String problem) {
        this.problem = problem == null ? "" : problem;
    }

    public boolean speedrun() {
        return speedrun;
    }

    public void setSpeedrun(boolean speedrun) {
        this.speedrun = speedrun;
    }

    /** Starts (or carries on) the run timer at {@code now}. */
    public void clockOn(long now) {
        if (runningSince == 0) runningSince = now;
    }

    /** Adds the time since {@link #clockOn} to the timer and stops it. */
    public void clockOff(long now) {
        tick(now);
        runningSince = 0;
    }

    /** Adds the time since the last call to the timer, if it runs. */
    public void tick(long now) {
        if (runningSince == 0) return;
        runMillis += Math.max(0, now - runningSince);
        runningSince = now;
    }

    /** The run time so far, in milliseconds. */
    public long runMillis() {
        return runMillis;
    }

    /** "12:34", or "1:02:03" past the hour. */
    public static String clock(long millis) {
        long s = millis / 1000;
        long h = s / 3600;
        long m = s / 60 % 60;
        long sec = s % 60;
        return h > 0 ? String.format(java.util.Locale.ROOT, "%d:%02d:%02d", h, m, sec)
                : String.format(java.util.Locale.ROOT, "%d:%02d", m, sec);
    }

    public Map<String, Integer> counters() {
        return counters;
    }

    public Map<String, int[]> portals() {
        return portals;
    }

    public Map<String, int[]> structures() {
        return structures;
    }

    /** Moves to the next phase; false when the dragon phase was the last. */
    public boolean next() {
        if (phase.ordinal() + 1 >= Phase.values().length) return false;
        phase = Phase.values()[phase.ordinal() + 1];
        problem = "";
        return true;
    }

    /** "Phase 3/9: blaze rods 4/7". */
    public String statusLine(ToIntFunction<String> have) {
        String line = phase.number() + ": " + phase.progress(have, speedrun);
        return speedrun ? line + " [" + clock(runMillis) + "]" : line;
    }

    /** Records the current phase's progress for the save file. */
    public void count(ToIntFunction<String> have) {
        String progress = phase.progress(have, speedrun);
        int slash = progress.lastIndexOf('/');
        int space = progress.lastIndexOf(' ', slash);
        if (slash > 0 && space >= 0) {
            try {
                counters.put(phase.id(), Integer.parseInt(progress.substring(space + 1, slash)));
            } catch (NumberFormatException ignored) {
                // A place phase has no counter.
            }
        }
    }

    public JsonObject toJson(long now) {
        this.saved = now;
        JsonObject json = new JsonObject();
        json.addProperty("version", VERSION);
        json.addProperty("goal", GOAL);
        json.addProperty("world", world);
        json.addProperty("phase", phase.id());
        json.addProperty("phaseNumber", phase.ordinal() + 1);
        json.addProperty("started", started);
        json.addProperty("saved", saved);
        json.addProperty("problem", problem);
        json.addProperty("speedrun", speedrun);
        json.addProperty("runMillis", runMillis);
        JsonObject counts = new JsonObject();
        counters.forEach(counts::addProperty);
        json.add("counters", counts);
        json.add("portals", positions(portals));
        json.add("structures", positions(structures));
        return json;
    }

    /** Reads a saved campaign; unknown or missing fields fall back to a fresh start at the gear phase. */
    public static Campaign fromJson(JsonObject json, String world) {
        long started = json.has("started") ? json.get("started").getAsLong() : 0;
        Campaign campaign = new Campaign(json.has("world") ? json.get("world").getAsString() : world, started);
        Phase phase = json.has("phase") ? Phase.byId(json.get("phase").getAsString()) : null;
        if (phase != null) campaign.phase = phase;
        if (json.has("saved")) campaign.saved = json.get("saved").getAsLong();
        if (json.has("problem")) campaign.problem = json.get("problem").getAsString();
        if (json.has("speedrun")) campaign.speedrun = json.get("speedrun").getAsBoolean();
        if (json.has("runMillis")) campaign.runMillis = json.get("runMillis").getAsLong();
        if (json.has("counters")) {
            for (Map.Entry<String, JsonElement> e : json.getAsJsonObject("counters").entrySet()) {
                campaign.counters.put(e.getKey(), e.getValue().getAsInt());
            }
        }
        read(json, "portals", campaign.portals);
        read(json, "structures", campaign.structures);
        return campaign;
    }

    private static JsonObject positions(Map<String, int[]> map) {
        JsonObject out = new JsonObject();
        map.forEach((key, pos) -> {
            JsonArray array = new JsonArray();
            for (int v : pos) array.add(v);
            out.add(key, array);
        });
        return out;
    }

    private static void read(JsonObject json, String name, Map<String, int[]> into) {
        if (!json.has(name) || !json.get(name).isJsonObject()) return;
        for (Map.Entry<String, JsonElement> e : json.getAsJsonObject(name).entrySet()) {
            JsonArray array = e.getValue().getAsJsonArray();
            if (array.size() != 3) continue;
            into.put(e.getKey(), new int[]{array.get(0).getAsInt(), array.get(1).getAsInt(), array.get(2).getAsInt()});
        }
    }
}
