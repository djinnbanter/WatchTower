package dev.mcstatus.watchtower.core.panel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The list the owner picks "where this server runs" from: self-hosted panels, hosting providers and two catch-alls.
 * It is separate from {@link PanelLabels}: detection, the panel daemon check and every PANEL_* key stay as they are.
 * The choice only decides which advice WatchTower words (memory steps, for now). Brand names live here, in Java.
 */
public final class HostChoices {

    /** The saved value that means "use what WatchTower finds". */
    public static final String AUTO = "auto";

    public static final String KIND_PANEL = "panel";
    public static final String KIND_HOST = "host";
    public static final String KIND_NONE = "none";

    /** One entry of the list. */
    public record Entry(String id, String kind, String name) {}

    /** What the setup counts as: an id from the list, its kind and name, and who decided ("owner" or "detected"). */
    public record Resolved(String id, String kind, String name, String source) {}

    private static final List<Entry> ALL = List.of(
            // Self-hosted panels.
            new Entry("amp", KIND_PANEL, "CubeCoders AMP"),
            new Entry("crafty", KIND_PANEL, "Crafty Controller"),
            new Entry("pterodactyl", KIND_PANEL, "Pterodactyl"),
            new Entry("pelican", KIND_PANEL, "Pelican"),
            new Entry("pufferpanel", KIND_PANEL, "PufferPanel"),
            new Entry("mcsmanager", KIND_PANEL, "MCSManager"),
            new Entry("mineos", KIND_PANEL, "MineOS"),
            new Entry("multicraft", KIND_PANEL, "Multicraft"),
            new Entry("discopanel", KIND_PANEL, "DiscoPanel"),
            new Entry("tcadmin", KIND_PANEL, "TCAdmin"),
            new Entry("wisp", KIND_PANEL, "WISP"),
            new Entry("docker", KIND_PANEL, "Docker"),
            // Hosting providers.
            new Entry("apex", KIND_HOST, "Apex Hosting"),
            new Entry("bisect", KIND_HOST, "BisectHosting"),
            new Entry("bloom", KIND_HOST, "bloom.host"),
            new Entry("shockbyte", KIND_HOST, "Shockbyte"),
            new Entry("pebblehost", KIND_HOST, "PebbleHost"),
            new Entry("sparked", KIND_HOST, "Sparked Host"),
            new Entry("mcprohosting", KIND_HOST, "MCProHosting"),
            new Entry("ggservers", KIND_HOST, "GGServers"),
            new Entry("akliz", KIND_HOST, "Akliz"),
            new Entry("nodecraft", KIND_HOST, "Nodecraft"),
            new Entry("serverminer", KIND_HOST, "ServerMiner"),
            new Entry("berrybyte", KIND_HOST, "BerryByte"),
            new Entry("winternode", KIND_HOST, "WinterNode"),
            new Entry("godlike", KIND_HOST, "Godlike"),
            new Entry("exaroton", KIND_HOST, "exaroton"),
            // Catch-alls.
            new Entry("self", KIND_NONE, "No panel (start script or service)"),
            new Entry("other-host", KIND_HOST, "Another host (not listed)"));

    private static final Map<String, Entry> BY_ID = index();

    private HostChoices() {
    }

    private static Map<String, Entry> index() {
        Map<String, Entry> m = new LinkedHashMap<>();
        for (Entry e : ALL) {
            m.put(e.id(), e);
        }
        return Map.copyOf(m);
    }

    /** Every entry, in the order the owner sees them. */
    public static List<Entry> all() {
        return ALL;
    }

    /** True for an id on the list. {@code auto} is a saved value, not an entry, so it is not valid here. */
    public static boolean isValid(String id) {
        return id != null && BY_ID.containsKey(id);
    }

    /** The entry for an id, or null. */
    public static Entry byId(String id) {
        return id == null ? null : BY_ID.get(id);
    }

    /** What is saved: an id from the list, or {@code auto} for a blank, an unknown or an {@code auto} value. */
    public static String normalizeChoice(String raw) {
        if (raw == null) {
            return AUTO;
        }
        String v = raw.trim().toLowerCase(Locale.ROOT);
        return isValid(v) ? v : AUTO;
    }

    /**
     * What counts as the setup. An owner's choice (anything but auto) wins. Otherwise detection decides: bloom and
     * pebblehost map to those hosts, other detected panel ids map to the panel of the same id, {@code none} maps to
     * {@code self}, and {@code unknown} (or an id not on the list) gives null. A choice that is not on the list reads
     * as auto. Detection itself is never changed.
     */
    public static Resolved resolve(String choice, PanelInfo detected) {
        String picked = normalizeChoice(choice);
        if (!AUTO.equals(picked)) {
            return of(byId(picked), "owner");
        }
        String panelId = detected == null ? null : detected.panelId();
        if (panelId == null) {
            return null;
        }
        String id = switch (panelId) {
            case "none" -> "self";
            case "unknown" -> null;
            default -> panelId;
        };
        Entry e = byId(id);
        return e == null ? null : of(e, "detected");
    }

    private static Resolved of(Entry e, String source) {
        return new Resolved(e.id(), e.kind(), e.name(), source);
    }

    /** The list as plain rows, for a route to send. */
    public static List<Map<String, String>> asRows() {
        List<Map<String, String>> rows = new ArrayList<>();
        for (Entry e : ALL) {
            Map<String, String> row = new LinkedHashMap<>();
            row.put("id", e.id());
            row.put("kind", e.kind());
            row.put("name", e.name());
            rows.add(row);
        }
        return rows;
    }
}
