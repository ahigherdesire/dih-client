package baritone.guardian;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The mobs a job wants dead (a kill step's target): the Guardian fights those, and runs from the rest when it can.
 * Entity ids, set by the job while it hunts one and cleared when it stops.
 */
public final class HuntTargets {

    private static final Set<Integer> WANTED = ConcurrentHashMap.newKeySet();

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

    /** A copy of the wanted ids. */
    public static Set<Integer> wanted() {
        return Set.copyOf(WANTED);
    }
}
