package baritone.guardian;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The mobs a job wants dead (a kill step's target): the Guardian fights those, and runs from the rest when it can.
 * Entity ids, set by the job while it hunts one and cleared when it stops. A hunt that handles its mob's fights
 * itself (endermen: boat trap, refuge) also names the type, and the Guardian leaves those fights to it.
 */
public final class HuntTargets {

    private static final Set<Integer> WANTED = ConcurrentHashMap.newKeySet();
    /** Mob types a running hunt fights itself (with its own traps and refuge), each until when (ms). */
    private static final java.util.Map<String, Long> HUNTED = new ConcurrentHashMap<>();
    /**
     * A hunt not heard from for this long has stopped. Long: the hunt doesn't run while the job eats or the Guardian
     * deals with another mob, and it clears this itself when it ends.
     */
    private static final long HUNT_TIMEOUT_MS = 60_000;

    private HuntTargets() {
    }

    public static void want(int entityId) {
        WANTED.add(entityId);
    }

    public static void drop(int entityId) {
        WANTED.remove(entityId);
    }

    public static void clear() {
        WANTED.clear();
    }

    /** A hunt for {@code type} is running and fights that type itself; call it every tick it runs. */
    public static void hunting(String type) {
        HUNTED.put(type, System.currentTimeMillis() + HUNT_TIMEOUT_MS);
    }

    /** The hunt is over: the Guardian deals with every mob again. */
    public static void stopHunting() {
        HUNTED.clear();
    }

    /** The mob types a running hunt fights itself. */
    public static Set<String> huntedTypes() {
        long now = System.currentTimeMillis();
        HUNTED.values().removeIf(until -> until < now);
        return Set.copyOf(HUNTED.keySet());
    }

    /** A copy of the wanted ids. */
    public static Set<Integer> wanted() {
        return Set.copyOf(WANTED);
    }
}
