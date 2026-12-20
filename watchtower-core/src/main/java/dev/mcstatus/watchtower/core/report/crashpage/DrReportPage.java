package dev.mcstatus.watchtower.core.report.crashpage;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.mcstatus.watchtower.core.analyze.CrashFixPlan;
import dev.mcstatus.watchtower.core.analyze.CrashFixWords;
import dev.mcstatus.watchtower.core.report.SupportRedactor;
import dev.mcstatus.watchtower.core.report.dr.DrModListDiffAnalyzer;
import dev.mcstatus.watchtower.core.util.Json;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The crash report page the recovery CLI writes beside its zip. It covers the newest crash row in the facts. All
 * its text goes through {@link SupportRedactor#redactText}, because this page is meant to be passed around.
 */
public final class DrReportPage {

    public static final String FILE_NAME = "watchtower-dr-report.html";

    private DrReportPage() {}

    /**
     * Writes {@link #FILE_NAME} in the zip's folder and returns its path. The crash text comes from
     * {@code <serverDir>/crash-reports/<row file>} when that file exists.
     */
    public static Path write(Path zipPath, JsonObject facts, Path serverDir, Path briefPathOrNull,
                             DrModListDiffAnalyzer.ModDiffResult modDiff, String correlationSummary) throws IOException {
        JsonObject row = newestRow(facts);
        JsonObject extras = new JsonObject();
        if (row == null) {
            row = new JsonObject();
            String head = briefHeadline(briefPathOrNull);
            if (!head.isEmpty()) {
                extras.addProperty("brief_headline", head);
            }
        }
        if (row.has("file")) {
            boolean hadCreate = row.has("create_issue") && !row.get("create_issue").isJsonNull();
            CrashFixWords.carryCreateIssue(row);
            boolean gotCreate = !hadCreate && row.has("create_issue") && !row.get("create_issue").isJsonNull();
            JsonElement title = row.get("title");
            boolean hasTitle = title != null && title.isJsonPrimitive() && !title.getAsString().isBlank();
            // Same rule as the Crashes tab: new words need a new plan.
            if (!hasTitle || gotCreate) {
                CrashFixWords.fill(row);
                CrashFixPlan.fill(row, null, Map.of());
            } else if (!row.has("fix_plan")) {
                CrashFixPlan.fill(row, null, Map.of());
            }
        }
        // An old or acknowledged row is not what stopped this server. The brief, when there is one, says what did.
        if (row.has("file") && (Json.bool(row, "historical", false) || Json.bool(row, "acknowledged", false))) {
            String head = briefHeadline(briefPathOrNull);
            if (!head.isEmpty()) {
                extras.addProperty("brief_headline", head);
                row.remove("plain_english");
                row.remove("likely_cause");
                row.remove("summary");
            }
        }
        JsonArray lines = new JsonArray();
        if (correlationSummary != null) {
            for (String l : correlationSummary.split("\\R")) {
                if (!l.isBlank()) {
                    lines.add(l.strip());
                }
            }
        }
        if (!lines.isEmpty()) {
            extras.add("correlation_lines", lines);
        }
        JsonObject diff = diffObject(modDiff);
        if (diff != null) {
            extras.add("mod_diff", diff);
        }

        String text = "";
        long mtime = 0L;
        long size = 0L;
        String file = row.has("file") && row.get("file").isJsonPrimitive() ? row.get("file").getAsString() : "";
        if (!file.isEmpty() && serverDir != null) {
            String name = file.substring(Math.max(file.lastIndexOf('/'), file.lastIndexOf('\\')) + 1);
            Path txt = serverDir.resolve("crash-reports").resolve(name);
            if (!name.isEmpty() && Files.isRegularFile(txt)) {
                try {
                    text = CrashPageFiles.readCrashText(txt);
                    mtime = Files.getLastModifiedTime(txt).toInstant().getEpochSecond();
                    size = Files.size(txt);
                } catch (UncheckedIOException | IOException e) {
                    text = "";
                }
            }
        }

        // Redact the inputs, not the finished HTML: a value pattern can eat a closing tag.
        JsonObject safeRow = (JsonObject) redactAll(row);
        JsonObject safeExtras = extras.size() == 0 ? null : (JsonObject) redactAll(extras);
        String html = CrashPageHtml.render(new CrashPage(safeRow, SupportRedactor.redactText(text), mtime, size,
                CrashPage.Source.CLI, Instant.now(), safeExtras));
        Path dir = zipPath.toAbsolutePath().getParent();
        Path target = dir.resolve(FILE_NAME);
        CrashPageFiles.writeAtomic(target, html);
        return target;
    }

    private static JsonElement redactAll(JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return el;
        }
        if (el.isJsonPrimitive()) {
            return el.getAsJsonPrimitive().isString()
                    ? new JsonPrimitive(SupportRedactor.redactText(el.getAsString())) : el;
        }
        if (el.isJsonArray()) {
            JsonArray out = new JsonArray();
            for (JsonElement e : el.getAsJsonArray()) {
                out.add(redactAll(e));
            }
            return out;
        }
        JsonObject out = new JsonObject();
        for (var en : el.getAsJsonObject().entrySet()) {
            out.add(en.getKey(), redactAll(en.getValue()));
        }
        return out;
    }

    private static JsonObject newestRow(JsonObject facts) {
        if (facts == null || !facts.has("optional") || !facts.get("optional").isJsonObject()) {
            return null;
        }
        JsonElement rows = facts.getAsJsonObject("optional").get("crash_summaries");
        if (rows == null || !rows.isJsonArray()) {
            return null;
        }
        JsonObject best = null;
        String bestTime = "";
        for (JsonElement el : rows.getAsJsonArray()) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject r = el.getAsJsonObject();
            String t = r.has("time") && r.get("time").isJsonPrimitive() ? r.get("time").getAsString() : "";
            if (best == null || t.compareTo(bestTime) > 0) {
                best = r;
                bestTime = t;
            }
        }
        return best == null ? null : best.deepCopy();
    }

    private static String briefHeadline(Path brief) {
        if (brief == null) {
            return "";
        }
        try {
            for (String l : Files.readAllLines(brief, StandardCharsets.UTF_8)) {
                if (!l.isBlank()) {
                    return l.strip();
                }
            }
        } catch (IOException | RuntimeException e) {
            return "";
        }
        return "";
    }

    /** The renderer reads an object with added, removed and updated string arrays. */
    private static JsonObject diffObject(DrModListDiffAnalyzer.ModDiffResult d) {
        if (d == null || !d.hasChanges()) {
            return null;
        }
        JsonObject o = new JsonObject();
        o.add("added", names(d.added()));
        o.add("removed", names(d.removed()));
        o.add("updated", names(d.updated()));
        return o;
    }

    private static JsonArray names(List<DrModListDiffAnalyzer.ModChange> changes) {
        JsonArray a = new JsonArray();
        List<String> out = new ArrayList<>();
        if (changes != null) {
            for (DrModListDiffAnalyzer.ModChange c : changes) {
                StringBuilder s = new StringBuilder(String.valueOf(c.id()));
                boolean from = c.fromVersion() != null && !c.fromVersion().isBlank();
                boolean to = c.toVersion() != null && !c.toVersion().isBlank();
                if (from && to) {
                    s.append(' ').append(c.fromVersion()).append(" to ").append(c.toVersion());
                } else if (to) {
                    s.append(' ').append(c.toVersion());
                } else if (from) {
                    s.append(' ').append(c.fromVersion());
                }
                out.add(s.toString());
            }
        }
        out.forEach(a::add);
        return a;
    }
}
