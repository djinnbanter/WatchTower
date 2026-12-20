package dev.mcstatus.watchtower.core.panel;

import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Where memory and startup flags are set on the owner's setup, worded for the out-of-memory cards. The words are in
 * {@code rulebook/text/host.yaml}; this class only picks which ids to read: the setup's own lines first, then the
 * generic lines for its kind, then the unknown line. The lines say where a setting lives, never which way to move it.
 * A server on the owner's own machine ({@code self}) gets no lines.
 */
public final class HostMemorySteps {

    /** The most host lines any card shows. */
    public static final int MAX_LINES = 3;

    // text-ids: text.host.memory.pterodactyl_1, text.host.memory.pterodactyl_2, text.host.memory.pterodactyl_3, text.host.memory.pelican_1, text.host.memory.pelican_2, text.host.memory.pelican_3
    // text-ids: text.host.memory.amp_1, text.host.memory.amp_2, text.host.memory.docker_1, text.host.memory.docker_2, text.host.memory.docker_3
    // text-ids: text.host.memory.multicraft_1, text.host.memory.multicraft_2, text.host.memory.crafty_1, text.host.memory.crafty_2
    // text-ids: text.host.memory.shockbyte_1, text.host.memory.shockbyte_2, text.host.memory.shockbyte_3, text.host.memory.exaroton_1, text.host.memory.exaroton_2
    // text-ids: text.host.memory.winternode_1, text.host.memory.winternode_2, text.host.memory.winternode_3, text.host.memory.berrybyte_1, text.host.memory.berrybyte_2
    // text-ids: text.host.memory.panel_generic_1, text.host.memory.panel_generic_2, text.host.memory.panel_generic_3
    // text-ids: text.host.memory.host_generic_1, text.host.memory.host_generic_2, text.host.memory.other_host_1, text.host.memory.other_host_2
    // text-ids: text.host.memory.unknown_1
    /** How many lines each key's text has. Only ids with checked paths get their own entry. */
    private static final Map<String, Integer> COUNTS = Map.ofEntries(
            Map.entry("pterodactyl", 3), Map.entry("pelican", 3), Map.entry("amp", 2), Map.entry("docker", 3),
            Map.entry("multicraft", 2), Map.entry("crafty", 2), Map.entry("shockbyte", 3), Map.entry("exaroton", 2),
            Map.entry("winternode", 3), Map.entry("berrybyte", 2),
            Map.entry("panel_generic", 3), Map.entry("host_generic", 2), Map.entry("other_host", 2),
            Map.entry("unknown", 1));

    private HostMemorySteps() {
    }

    /** True when this id has lines of its own (not the generic ones). */
    public static boolean hasOwnSteps(String id) {
        return id != null && !id.endsWith("_generic") && !"unknown".equals(id) && !"other-host".equals(id)
                && COUNTS.containsKey(id);
    }

    /**
     * The host lines for a setup, one sentence each. Null or a setup that is not known gives the one unknown line.
     * A server on the owner's own machine gives an empty list.
     */
    public static List<String> forHost(HostChoices.Resolved host) {
        if (host == null) {
            return read("unknown", null);
        }
        if ("self".equals(host.id())) {
            return List.of();
        }
        if ("other-host".equals(host.id())) {
            return read("other_host", null);
        }
        if (hasOwnSteps(host.id())) {
            return read(host.id(), host.name());
        }
        if (HostChoices.KIND_HOST.equals(host.kind())) {
            return read("host_generic", host.name());
        }
        if (HostChoices.KIND_PANEL.equals(host.kind())) {
            return read("panel_generic", host.name());
        }
        return read("unknown", null);
    }

    /** The lines joined with a newline, the way a report fact carries them. Empty for a server on the owner's own machine. */
    public static String joined(HostChoices.Resolved host) {
        return String.join("\n", forHost(host));
    }

    /** The lines for an id and kind read back from a report (id may be blank when the setup was not known). */
    public static String joined(String id, String kind, String name) {
        return joined(resolvedOf(id, kind, name));
    }

    /** The setup a report names (id, kind, name), or null when the id is blank or not on the list. */
    public static HostChoices.Resolved resolvedOf(String id, String kind, String name) {
        HostChoices.Entry e = HostChoices.byId(id);
        if (e == null) {
            return null;
        }
        return new HostChoices.Resolved(e.id(), e.kind(), name == null || name.isBlank() ? e.name() : name, "");
    }

    /**
     * Adds the host lines after the card's own steps. A line the card already says (same words once case, punctuation
     * and spacing are ignored) is left out, and at most {@link #MAX_LINES} lines are added. They do not count toward
     * the card's own step cap. Returns a new list; {@code base} is not changed.
     */
    public static List<String> appendTo(List<String> base, List<String> hostLines) {
        List<String> out = new ArrayList<>(base == null ? List.of() : base);
        if (hostLines == null || hostLines.isEmpty()) {
            return out;
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String s : out) {
            seen.add(normalise(s));
        }
        int added = 0;
        for (String line : hostLines) {
            if (line == null || line.isBlank() || added >= MAX_LINES) {
                continue;
            }
            if (seen.add(normalise(line))) {
                out.add(line.strip());
                added++;
            }
        }
        return out;
    }

    /** Case, punctuation and spacing folded away, so two lines that read the same compare equal. */
    public static String normalise(String s) {
        if (s == null) {
            return "";
        }
        return s.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    private static List<String> read(String key, String name) {
        int n = COUNTS.get(key);
        List<String> out = new ArrayList<>(n);
        for (int i = 1; i <= n; i++) {
            String id = "text.host.memory." + key + "_" + i;
            out.add(RulebookText.say(id, RulebookText.values("name", name == null ? "your host" : name)));
        }
        return out;
    }
}
