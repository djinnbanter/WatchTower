package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;
import dev.mcstatus.watchtower.core.report.state.StateManager;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * How far a boot that never finished got. {@link #fromLines} reads the phase markers of the unfinished boot window
 * of {@code latest.log}; {@link #record} keeps the newest five in the {@code boot_stages} state section; and
 * {@link #applyToGroups} joins one to each boot-failure crash group whose time is within ten minutes of the boot.
 * Best effort: a group with no matching boot gets no stage.
 */
public final class BootStage {

    public static final String SECTION = "boot_stages";
    public static final int KEEP = 5;
    public static final Duration JOIN = Duration.ofMinutes(10);
    private static final int DETAIL_MAX = 200;

    private BootStage() {
    }

    /**
     * One unfinished boot.
     *
     * @param reached phase ids in the order they first showed up
     * @param stoppedAt the last phase reached, or null when none was
     * @param detail the first decisive log line, shortened, or null
     */
    public record Window(String startedAt, String endedAt, List<String> reached, String stoppedAt, String detail) {

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("started_at", startedAt);
            o.addProperty("ended_at", endedAt);
            JsonArray r = new JsonArray();
            reached.forEach(r::add);
            o.add("reached", r);
            if (stoppedAt != null) {
                o.addProperty("stopped_at", stoppedAt);
            }
            if (detail != null) {
                o.addProperty("detail", detail);
            }
            return o;
        }
    }

    /** Reads the boot lines. Empty when there is nothing to read or no line carries a time. */
    public static java.util.Optional<Window> fromLines(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return java.util.Optional.empty();
        }
        List<String> reached = new ArrayList<>();
        String detail = null;
        ZonedDateTime first = null;
        ZonedDateTime last = null;
        for (String line : lines) {
            if (line == null) {
                continue;
            }
            ZonedDateTime ts = CollectSupport.parseLogTs(line);
            if (ts != null) {
                if (first == null) {
                    first = ts;
                }
                last = ts;
            }
            StartupPhaseMarkers.PhaseDef phase = StartupPhaseMarkers.match(line);
            if (phase != null && !reached.contains(phase.id())) {
                reached.add(phase.id());
            }
            if (detail == null && isDecisive(line)) {
                detail = shorten(line);
            }
        }
        if (first == null) {
            return java.util.Optional.empty();
        }
        String stopped = reached.isEmpty() ? null : reached.get(reached.size() - 1);
        return java.util.Optional.of(new Window(first.toInstant().toString(), last.toInstant().toString(),
                List.copyOf(reached), stopped, detail));
    }

    private static boolean isDecisive(String line) {
        return line.contains("/ERROR]") || line.contains("/FATAL]");
    }

    private static String shorten(String line) {
        String one = line.replaceAll("\\s+", " ").strip();
        int at = one.indexOf("]: ");
        if (at >= 0 && at + 3 < one.length()) {
            one = one.substring(at + 3);
        }
        return one.length() <= DETAIL_MAX ? one : one.substring(0, DETAIL_MAX - 1) + "…";
    }

    /** Keeps this boot in the state file. A boot with the same start time replaces its earlier entry. */
    public static void record(Path statePath, Window w) throws IOException {
        StateManager.batch(statePath, edit -> {
            JsonObject doc = edit.document();
            JsonObject old = doc.has(SECTION) && doc.get(SECTION).isJsonObject() ? doc.getAsJsonObject(SECTION) : null;
            List<JsonObject> kept = new ArrayList<>();
            if (old != null && old.has("windows") && old.get("windows").isJsonArray()) {
                for (JsonElement el : old.getAsJsonArray("windows")) {
                    if (el.isJsonObject() && !w.startedAt().equals(text(el.getAsJsonObject(), "started_at"))) {
                        kept.add(el.getAsJsonObject());
                    }
                }
            }
            kept.add(w.toJson());
            JsonArray windows = new JsonArray();
            for (int i = Math.max(0, kept.size() - KEEP); i < kept.size(); i++) {
                windows.add(kept.get(i));
            }
            JsonObject section = new JsonObject();
            section.addProperty("v", 1);
            section.add("windows", windows);
            doc.add(SECTION, section);
        });
    }

    /** The stored section, or null when there is none or the file cannot be read. */
    public static JsonObject read(Path statePath) {
        try {
            JsonObject doc = StateManager.loadStateObject(statePath);
            return doc != null && doc.has(SECTION) && doc.get(SECTION).isJsonObject()
                    ? doc.getAsJsonObject(SECTION) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * The stage for a crash at {@code crashAt}: {@code {reached, stopped_at?, detail?}} of the stored boot that
     * contains the time or ends within ten minutes of it (the closest one when several do). Null when none does.
     */
    public static JsonObject forCrash(JsonObject section, Instant crashAt) {
        if (section == null || crashAt == null || !section.has("windows") || !section.get("windows").isJsonArray()) {
            return null;
        }
        JsonObject best = null;
        long bestGap = Long.MAX_VALUE;
        for (JsonElement el : section.getAsJsonArray("windows")) {
            if (!el.isJsonObject()) {
                continue;
            }
            Instant from = parse(text(el.getAsJsonObject(), "started_at"));
            Instant to = parse(text(el.getAsJsonObject(), "ended_at"));
            if (from == null || to == null) {
                continue;
            }
            long gap = crashAt.isBefore(from) ? Duration.between(crashAt, from).getSeconds()
                    : crashAt.isAfter(to) ? Duration.between(to, crashAt).getSeconds() : 0;
            if (gap <= JOIN.getSeconds() && gap < bestGap) {
                best = el.getAsJsonObject();
                bestGap = gap;
            }
        }
        if (best == null) {
            return null;
        }
        JsonObject out = new JsonObject();
        out.add("reached", best.has("reached") && best.get("reached").isJsonArray()
                ? best.getAsJsonArray("reached").deepCopy() : new JsonArray());
        if (best.has("stopped_at") && best.get("stopped_at").isJsonPrimitive()) {
            out.add("stopped_at", best.get("stopped_at"));
        }
        if (best.has("detail") && best.get("detail").isJsonPrimitive()) {
            out.add("detail", best.get("detail"));
        }
        return out;
    }

    /** True for the crash kinds that happen while the server is still starting. */
    public static boolean isBootKind(String failureKind) {
        return failureKind != null && (failureKind.startsWith("mod_load")
                || "platform_mismatch".equals(failureKind) || "loader".equals(failureKind)
                || "env_lock".equals(failureKind));
    }

    /** Adds {@code boot_stage} to each boot-failure group whose newest time matches a stored boot. */
    public static void applyToGroups(JsonObject grouped, JsonObject section) {
        if (grouped == null || section == null || !grouped.has("groups") || !grouped.get("groups").isJsonArray()) {
            return;
        }
        for (JsonElement el : grouped.getAsJsonArray("groups")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject g = el.getAsJsonObject();
            if (!isBootKind(text(g, "failure_kind"))) {
                continue;
            }
            Instant at = RuntimeChangeStore.parse(text(g, "last_at"));
            JsonObject stage = forCrash(section, at);
            if (stage != null) {
                g.add("boot_stage", stage);
            }
        }
    }

    private static Instant parse(String iso) {
        return RuntimeChangeStore.parse(iso);
    }

    private static String text(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }
}
