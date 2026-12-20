package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What changed between boots: the heap limit, the Minecraft version, the loader, Java and WatchTower itself. Kept in
 * the {@code runtime_changes} state section, so it follows whichever storage engine is on. One write at boot, no
 * background work. The first boot only writes a baseline. The list keeps the newest 20 rows for 90 days.
 */
public final class RuntimeChangeStore {

    public static final String SECTION = "runtime_changes";
    public static final int CAP = 20;
    public static final Duration RETENTION = Duration.ofDays(90);
    public static final List<String> KINDS = List.of("xmx", "minecraft", "loader", "java", "watchtower");

    private static final Pattern XMX = Pattern.compile("^-Xmx(\\d+)([kKmMgG]?)$");
    private static final double GIB = 1024.0 * 1024.0 * 1024.0;

    private RuntimeChangeStore() {
    }

    /**
     * Compares {@code current} (kind to value; a null or blank value is skipped) with the values of the last boot and
     * appends one row per difference. A kind with no earlier value is a baseline, not a change.
     */
    public static void recordBoot(Path statePath, Instant now, Map<String, String> current) throws IOException {
        StateManager.batch(statePath, edit -> apply(edit.document(), now, current));
    }

    /** The edit itself, on a state document. Running it twice with the same input gives the same document. */
    static void apply(JsonObject doc, Instant now, Map<String, String> current) {
        JsonObject section = doc.has(SECTION) && doc.get(SECTION).isJsonObject()
                ? doc.getAsJsonObject(SECTION).deepCopy() : new JsonObject();
        JsonObject last = section.has("last") && section.get("last").isJsonObject()
                ? section.getAsJsonObject("last") : new JsonObject();
        JsonArray old = section.has("changes") && section.get("changes").isJsonArray()
                ? section.getAsJsonArray("changes") : new JsonArray();
        List<JsonObject> rows = new ArrayList<>();
        Instant keepFrom = now.minus(RETENTION);
        for (JsonElement el : old) {
            if (!el.isJsonObject()) {
                continue;
            }
            Instant at = parse(el.getAsJsonObject().has("at") ? el.getAsJsonObject().get("at").getAsString() : null);
            if (at != null && !at.isBefore(keepFrom)) {
                rows.add(el.getAsJsonObject());
            }
        }
        for (String kind : KINDS) {
            String value = current == null ? null : current.get(kind);
            if (value == null || value.isBlank()) {
                continue;
            }
            String before = last.has(kind) && !last.get(kind).isJsonNull() ? last.get(kind).getAsString() : null;
            if (before != null && !before.equals(value)) {
                JsonObject row = new JsonObject();
                row.addProperty("at", now.toString());
                row.addProperty("kind", kind);
                row.addProperty("from", before);
                row.addProperty("to", value);
                rows.add(row);
            }
            last.addProperty(kind, value);
        }
        JsonArray kept = new JsonArray();
        for (int i = Math.max(0, rows.size() - CAP); i < rows.size(); i++) {
            kept.add(rows.get(i));
        }
        JsonObject next = new JsonObject();
        next.addProperty("v", 1);
        next.add("last", last);
        next.add("changes", kept);
        doc.add(SECTION, next);
    }

    /** The change rows of a stored section, oldest first. Empty for a missing or damaged section. */
    public static List<JsonObject> changes(JsonObject section) {
        List<JsonObject> out = new ArrayList<>();
        if (section == null || !section.has("changes") || !section.get("changes").isJsonArray()) {
            return out;
        }
        for (JsonElement el : section.getAsJsonArray("changes")) {
            if (el.isJsonObject()) {
                out.add(el.getAsJsonObject());
            }
        }
        return out;
    }

    /**
     * The first heap-limit increase after {@code crashAt}: {@code {at, from_gb, to_gb}}. Null when there is none, or
     * when the only later changes lowered the limit.
     */
    public static JsonObject heapRaisedAfter(JsonObject section, Instant crashAt) {
        if (crashAt == null) {
            return null;
        }
        for (JsonObject row : changes(section)) {
            if (!"xmx".equals(text(row, "kind"))) {
                continue;
            }
            Instant at = parse(text(row, "at"));
            Double from = number(text(row, "from"));
            Double to = number(text(row, "to"));
            if (at == null || from == null || to == null || at.isBefore(crashAt) || to <= from) {
                continue;
            }
            JsonObject out = new JsonObject();
            out.addProperty("at", at.toString());
            out.addProperty("from_gb", from);
            out.addProperty("to_gb", to);
            return out;
        }
        return null;
    }

    /**
     * Adds {@code heap_raised} to each crash group that died of heap exhaustion when the heap limit was raised after
     * its newest crash. The group time is {@code last_at}; a group without one is left alone.
     */
    public static void applyHeapRaised(JsonObject grouped, JsonObject section) {
        if (grouped == null || section == null || !grouped.has("groups") || !grouped.get("groups").isJsonArray()) {
            return;
        }
        for (JsonElement el : grouped.getAsJsonArray("groups")) {
            if (!el.isJsonObject() || !isHeapGroup(el.getAsJsonObject())) {
                continue;
            }
            JsonObject g = el.getAsJsonObject();
            JsonObject raised = heapRaisedAfter(section, parse(text(g, "last_at")));
            if (raised != null) {
                g.add("heap_raised", raised);
            }
        }
    }

    private static boolean isHeapGroup(JsonObject group) {
        if (!group.has("members") || !group.get("members").isJsonArray()) {
            return false;
        }
        for (JsonElement m : group.getAsJsonArray("members")) {
            if (!m.isJsonObject()) {
                continue;
            }
            String rule = text(m.getAsJsonObject(), "rule_id");
            String exception = text(m.getAsJsonObject(), "exception");
            if ("crash.jvm.oom_heap".equals(rule)
                    || (exception != null && exception.toLowerCase(Locale.ROOT).contains("java heap space"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The heap limit in gigabytes as short text ({@code 12}, {@code 12.5}). Reads the {@code -Xmx} argument when there
     * is one, so a JVM that reports a slightly smaller limit never looks like a change. Otherwise the limit the JVM
     * reports ({@code maxMemoryBytes}), rounded to a quarter gigabyte. Null when neither is known.
     */
    public static String xmxGb(List<String> jvmArgs, long maxMemoryBytes) {
        if (jvmArgs != null) {
            for (String arg : jvmArgs) {
                Matcher m = XMX.matcher(arg == null ? "" : arg.strip());
                if (!m.matches()) {
                    continue;
                }
                double n = Double.parseDouble(m.group(1));
                double bytes = switch (m.group(2).toLowerCase(Locale.ROOT)) {
                    case "k" -> n * 1024.0;
                    case "m" -> n * 1024.0 * 1024.0;
                    case "g" -> n * GIB;
                    default -> n;
                };
                return gbText(bytes / GIB);
            }
        }
        if (maxMemoryBytes > 0 && maxMemoryBytes < Long.MAX_VALUE) {
            return gbText(Math.round(maxMemoryBytes / GIB * 4.0) / 4.0);
        }
        return null;
    }

    private static String gbText(double gb) {
        double rounded = Math.round(gb * 100.0) / 100.0;
        if (rounded == Math.rint(rounded)) {
            return Long.toString((long) rounded);
        }
        String s = String.format(Locale.ROOT, "%.2f", rounded);
        return s.endsWith("0") ? s.substring(0, s.length() - 1) : s;
    }

    private static String text(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    private static Double number(String s) {
        try {
            return s == null ? null : Double.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** An ISO instant, with or without an offset; null when it is not one. */
    static Instant parse(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(iso);
        } catch (RuntimeException ignored) {
            // fall through to the offset form
        }
        try {
            return java.time.OffsetDateTime.parse(iso).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
