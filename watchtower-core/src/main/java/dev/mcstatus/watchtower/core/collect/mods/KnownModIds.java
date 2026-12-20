package dev.mcstatus.watchtower.core.collect.mods;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Whether a mod id is on the server: the mods of the jars and the mods inside those jars. It answers yes, no or not
 * known. It says no only when the list is complete. The list that names a mod on a row is a smaller one and stays apart.
 */
public final class KnownModIds {

    public static final KnownModIds NONE = new KnownModIds(Set.of(), Set.of(), false);

    private final Set<String> ids;
    private final Set<String> unsure;
    private final boolean complete;

    /** ids and unsure are lower case; unsure ids may be on the server (an inner jar that names no mod id). */
    KnownModIds(Set<String> ids, Set<String> unsure, boolean complete) {
        this.ids = Set.copyOf(ids);
        this.unsure = Set.copyOf(unsure);
        this.complete = complete;
    }

    /** A list that is complete, such as the mod list of the log. An empty or missing one is not known. */
    public static KnownModIds of(Set<String> installed) {
        if (installed == null || installed.isEmpty()) {
            return NONE;
        }
        Set<String> lower = new HashSet<>();
        installed.forEach(id -> lower.add(id.toLowerCase(Locale.ROOT)));
        return new KnownModIds(lower, Set.of(), true);
    }

    /** True or false when known, else null. */
    public Boolean has(String id) {
        String lower = id == null ? "" : id.toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) {
            return null;
        }
        if (ids.contains(lower)) {
            return true;
        }
        return complete && !unsure.contains(lower) ? false : null;
    }
}
