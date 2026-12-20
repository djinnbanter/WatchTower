package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.analyze.FindingsState;
import dev.mcstatus.watchtower.core.findings.FindingSet;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.Text;
import dev.mcstatus.watchtower.core.util.Json;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Writes and prints the issue and advice findings of a CLI report. */
final class CliFindings {

    static final String ISSUES_FILE = "issues.json";
    static final String ADVICE_FILE = "advice.json";

    private CliFindings() {
    }

    /** Writes {@code issues.json} and {@code advice.json} into {@code dir}, in the findings wire shape. */
    static void write(Path dir, FindingSet findings) throws IOException {
        write(dir, findings, FindingsState.CHECKED);
    }

    /**
     * Writes nothing when the findings step failed. When issues were not checked it writes {@code advice.json}
     * only and removes an old {@code issues.json}: an empty list would read as "checked, all clear".
     */
    static void write(Path dir, FindingSet findings, FindingsState state) throws IOException {
        if (state == FindingsState.FAILED) {
            return;
        }
        Files.createDirectories(dir);
        if (state == FindingsState.ISSUES_NOT_CHECKED) {
            Files.deleteIfExists(dir.resolve(ISSUES_FILE));
        } else {
            SafeFiles.writeString(dir.resolve(ISSUES_FILE),
                    Finding.canonicalJson(findings.issues()) + System.lineSeparator(), Durability.NO_SYNC);
        }
        SafeFiles.writeString(dir.resolve(ADVICE_FILE),
                Finding.canonicalJson(findings.advice()) + System.lineSeparator(), Durability.NO_SYNC);
    }

    static void print(PrintStream out, FindingSet findings) {
        print(out, findings, FindingsState.CHECKED);
    }

    static void print(PrintStream out, FindingSet findings, FindingsState state) {
        print(out, findings, state, null);
    }

    /**
     * Same, plus the issue rows the report's facts carry. A report raises some rows (server down, crash loop, OOM,
     * host and backup rows) that the live scan behind {@code findings} never runs, so the terminal list was shorter
     * than the brief. Each id is printed once: when it is in both, the facts row wins, because the brief and the
     * bundle show that row's severity and message, and the terminal must say the same thing.
     */
    static void print(PrintStream out, FindingSet findings, FindingsState state, JsonObject facts) {
        if (state == FindingsState.FAILED) {
            out.println("Findings could not be worked out this time. The facts and the brief are fine.");
            return;
        }
        if (state == FindingsState.ISSUES_NOT_CHECKED) {
            out.println("Issues: not checked, because the ops cache is missing or could not be read.");
            for (String row : factsRows(facts).values()) {
                out.println(row);
            }
        } else {
            section(out, "Issues", "severity", findings.issues(), factsRows(facts));
        }
        section(out, "Advice", "verdict", findings.advice());
    }

    /** Prints the findings of a finished report on {@code out}, and on {@code err} why they failed, if they did. */
    static void show(PrintStream out, PrintStream err, dev.mcstatus.watchtower.core.report.engine.ReportEngine.ReportResult result) {
        print(out, result.findings(), result.findingsState(), result.facts());
        explain(err, result.findingsState(), result.findingsError());
    }

    /** Says why the findings failed, on one line of stderr. Says nothing when they did not fail. */
    static void explain(PrintStream err, FindingsState state, String error) {
        if (state != FindingsState.FAILED) {
            return;
        }
        String oneLine = error == null ? "" : error.replaceAll("\\s*[\\r\\n]+\\s*", " ").strip();
        err.println("Findings error: " + (oneLine.isEmpty() ? "no cause was recorded" : oneLine));
    }

    /** The printed line of each issue row in {@code facts}, by id as the report spells it, in facts order. */
    private static java.util.Map<String, String> factsRows(JsonObject facts) {
        java.util.Map<String, String> rows = new java.util.LinkedHashMap<>();
        if (facts == null || !facts.has("issues") || !facts.get("issues").isJsonArray()) {
            return rows;
        }
        for (JsonElement el : facts.getAsJsonArray("issues")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String id = Json.str(row, "id", "");
            if (id.isEmpty()) {
                continue;
            }
            String severity = Json.str(row, "severity", "");
            String message = Json.str(row, "message", "");
            rows.putIfAbsent(IssueIdMoves.reportId(id),
                    "  - " + (severity.isEmpty() ? "" : "[" + severity + "] ") + (message.isEmpty() ? id : message));
        }
        return rows;
    }

    private static void section(PrintStream out, String heading, String answerKey, List<Finding> list) {
        section(out, heading, answerKey, list, java.util.Map.of());
    }

    private static void section(PrintStream out, String heading, String answerKey, List<Finding> list,
                                java.util.Map<String, String> extra) {
        java.util.Set<String> shown = new java.util.HashSet<>();
        java.util.List<String> lines = new ArrayList<>();
        for (Finding f : list) {
            String id = IssueIdMoves.reportId(f.ruleId());
            if (extra.containsKey(id)) {
                if (shown.add(id)) {
                    lines.add(extra.get(id));
                }
                continue;
            }
            Text text = f.text();
            Object answer = f.result().get(answerKey);
            String title = text == null || text.title().isBlank() ? f.ruleId() : text.title();
            String summary = text == null ? "" : text.summary();
            lines.add("  - " + (answer == null ? "" : "[" + answer + "] ") + title
                    + (summary.isBlank() ? "" : ": " + summary));
        }
        for (java.util.Map.Entry<String, String> e : extra.entrySet()) {
            if (shown.add(e.getKey())) {
                lines.add(e.getValue());
            }
        }
        out.println(heading + " (" + lines.size() + "):");
        if (lines.isEmpty()) {
            out.println("  none");
        }
        for (String line : lines) {
            out.println(line);
        }
    }
}
