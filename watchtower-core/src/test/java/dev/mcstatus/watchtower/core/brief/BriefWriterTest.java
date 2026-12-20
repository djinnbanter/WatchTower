package dev.mcstatus.watchtower.core.brief;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.FactsBuilder;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R14 T2: the order the brief prints issues and actions in, and that it never sets status. */
class BriefWriterTest {

    private static JsonObject issue(String id, String severity, String message) {
        JsonObject i = new JsonObject();
        i.addProperty("id", id);
        i.addProperty("severity", severity);
        i.addProperty("message", message);
        return i;
    }

    private static JsonObject facts(JsonObject... issues) {
        JsonObject facts = new JsonObject();
        JsonObject meta = new JsonObject();
        meta.addProperty("hostname", "test-host");
        facts.add("meta", meta);
        JsonObject health = new JsonObject();
        health.addProperty("status", "warning");
        health.addProperty("current_status", "ok");
        health.addProperty("java_running", true);
        facts.add("health", health);
        JsonArray arr = new JsonArray();
        for (JsonObject i : issues) {
            arr.add(i);
        }
        facts.add("issues", arr);
        facts.add("events", new JsonArray());
        return facts;
    }

    /** D11 (AMP evidence): a missing heartbeat is not a missing local archive, so its actions must not say so. */
    @Test
    void aMissingHeartbeatGetsHeartbeatAdviceNotLocalBackupAdvice() {
        String brief = BriefWriter.writeBrief(facts(
                issue("issue.backup.not-found", "warning", "No external backup heartbeat received yet.")));
        assertTrue(!brief.contains("Configure automated world backups"), brief);
        assertTrue(!brief.contains("Verify BACKUP_DIR"), brief);
        assertTrue(brief.contains("heartbeat"), brief);
    }

    @Test
    void aMissingLocalArchiveKeepsTheLocalBackupAdvice() {
        String brief = BriefWriter.writeBrief(facts(
                issue("issue.backup.not-found", "warning", "No backup archive found.")));
        assertTrue(brief.contains("Configure automated world backups"), brief);
        assertTrue(brief.contains("Verify BACKUP_DIR"), brief);
    }

    private static int at(String brief, String needle) {
        int idx = brief.indexOf(needle);
        assertTrue(idx >= 0, "missing '" + needle + "' in:\n" + brief);
        return idx;
    }

    @Test
    void criticalPrintsFirst() {
        String brief = BriefWriter.writeBrief(facts(
                issue("OOM_HEAP", "warning", "Heap is tight"),
                issue("SERVER_DOWN", "critical", "Server is down")));
        assertTrue(at(brief, "[CRITICAL] Server is down") < at(brief, "[WARNING] Heap is tight"),
                "critical line prints before the warning line:\n" + brief);
    }

    @Test
    void tiesKeepStoredOrder() {
        String brief = BriefWriter.writeBrief(facts(
                issue("OOM_HEAP", "warning", "Second heap note"),
                issue("SESSION_ATTACH", "warning", "First session note")));
        assertTrue(at(brief, "[WARNING] Second heap note") < at(brief, "[WARNING] First session note"), brief);
    }

    @Test
    void briefDoesNotSetStatus() {
        JsonObject facts = facts(issue("SERVER_DOWN", "critical", "Server is down"));
        JsonObject before = facts.getAsJsonObject("health").deepCopy();
        BriefWriter.writeBrief(facts);
        assertEquals(before, facts.getAsJsonObject("health"));
    }

    @Test
    void actionsKeepStoredOrder() {
        String brief = BriefWriter.writeBrief(facts(
                issue("OOM_HEAP", "warning", "Heap is tight"),
                issue("SESSION_ATTACH", "warning", "Session note")));
        String firstOom = FactsBuilder.actions("issue.memory.oom-heap").get(0);
        String firstSession = FactsBuilder.actions("issue.session.attach").get(0);
        assertTrue(at(brief, firstOom) < at(brief, firstSession), brief);
    }

    @Test
    void sharedOrderCases() throws Exception {
        Path cwd = Path.of("").toAbsolutePath();
        Path file = null;
        for (Path root : new Path[] {cwd, cwd.resolve(".."), cwd.resolve("../..")}) {
            Path p = root.resolve("samples/fixtures/brief-order/cases.json");
            if (Files.exists(p)) {
                file = p;
                break;
            }
        }
        assertTrue(file != null, "samples/fixtures/brief-order/cases.json not found from " + cwd);
        JsonArray cases = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonArray("cases");
        assertTrue(cases.size() >= 5, "case table is short");
        for (JsonElement el : cases) {
            JsonObject c = el.getAsJsonObject();
            String name = c.get("name").getAsString();
            List<JsonObject> in = new ArrayList<>();
            for (JsonElement ie : c.getAsJsonArray("input")) {
                JsonObject src = ie.getAsJsonObject();
                JsonObject i = issue(src.get("id").getAsString(), src.get("severity").getAsString(),
                        "msg " + src.get("id").getAsString());
                if (src.has("rule_priority")) {
                    i.add("rule_priority", src.get("rule_priority"));
                }
                in.add(i);
            }
            String brief = BriefWriter.writeBrief(facts(in.toArray(new JsonObject[0])));
            List<String> got = new ArrayList<>();
            Matcher m = Pattern.compile("\\[[A-Z]+\\] msg (\\S+)").matcher(brief);
            while (m.find()) {
                got.add(m.group(1));
            }
            List<String> want = new ArrayList<>();
            for (JsonElement w : c.getAsJsonArray("expected")) {
                want.add(w.getAsString());
            }
            assertEquals(want, got, name + "\n" + brief);
        }
    }

    @Test
    void lookbackCountsOnlyCrashesInsideTheWindow() {
        JsonObject f = facts();
        JsonArray rows = new JsonArray();
        JsonObject old = new JsonObject();
        old.addProperty("file", "old.txt");
        old.addProperty("before_window", true);
        JsonObject recent = new JsonObject();
        recent.addProperty("file", "new.txt");
        rows.add(old);
        rows.add(recent);
        JsonObject mc = new JsonObject();
        mc.add("new_crash_reports", rows);
        f.add("minecraft", mc);
        String brief = BriefWriter.writeBrief(f);
        assertTrue(brief.contains("Lookback: 1 crash report(s)"), brief);
    }

    /** AMP pack, 25 Nov 2026: the crash list and the timeline held 3 crashes, the facts' new_crash_reports was empty. */
    @Test
    void lookbackCountsTheSameCrashesAsTheCrashList() {
        JsonObject f = facts();
        JsonObject mc = new JsonObject();
        mc.add("new_crash_reports", new JsonArray());
        f.add("minecraft", mc);
        JsonArray summaries = new JsonArray();
        for (String name : new String[] {"crash-2026-11-25_13.29.05-server.txt",
                "crash-2026-11-25_13.28.06-server.txt", "crash-2026-11-25_13.08.25-fml.txt"}) {
            JsonObject row = new JsonObject();
            row.addProperty("file", name);
            summaries.add(row);
        }
        JsonObject optional = new JsonObject();
        optional.add("crash_summaries", summaries);
        f.add("optional", optional);
        String brief = BriefWriter.writeBrief(f);
        assertTrue(brief.contains("Lookback: 3 crash report(s)"), brief);
    }

    private static JsonObject criticalForCrashes(int n) {
        JsonObject f = facts();
        JsonObject status = new JsonObject();
        status.addProperty("status", "critical");
        JsonArray reasons = new JsonArray();
        JsonObject reason = new JsonObject();
        reason.addProperty("code", "unreviewed_crashes");
        reason.addProperty("severity", "critical");
        reason.addProperty("message", n + " unreviewed crash reports");
        reasons.add(reason);
        status.add("reasons", reasons);
        status.addProperty("unreviewed_crashes", n);
        f.add("status", status);
        return f;
    }

    /** AMP pack, 25 Nov 2026: Overall CRITICAL with a calm TL;DR and no reason anywhere. */
    @Test
    void criticalFromUnreviewedCrashesSaysWhy() {
        String brief = BriefWriter.writeBrief(criticalForCrashes(3));
        int tldr = at(brief, "TL;DR");
        int glance = at(brief, "AT A GLANCE");
        String tldrPart = brief.substring(tldr, glance);
        assertTrue(tldrPart.contains("3 crash report(s) are waiting for review"), tldrPart);
        String glancePart = brief.substring(glance, at(brief, "SUMMARY"));
        assertTrue(glancePart.contains("Why Critical: 3 crash report(s) are waiting for review"), glancePart);
    }

    @Test
    void noCrashReasonMeansNoWhyLine() {
        String brief = BriefWriter.writeBrief(facts());
        assertTrue(!brief.contains("Why Critical"), brief);
        assertTrue(!brief.contains("waiting for review"), brief);
    }

    @Test
    void unknownPanelRaisesNothing() {
        for (boolean asNull : new boolean[] {true, false}) {
            JsonObject f = facts();
            f.getAsJsonObject("meta").addProperty("panel", "crafty");
            if (asNull) {
                f.getAsJsonObject("health").add("panel_running", com.google.gson.JsonNull.INSTANCE);
            }
            String brief = BriefWriter.writeBrief(f);
            assertTrue(brief.contains("Panel: unknown"), brief);
            assertTrue(!brief.contains("Panel: DOWN"), brief);
            assertTrue(brief.contains("Panel process: UNKNOWN") || !asNull, brief);
            assertTrue(!brief.contains("Panel process: NOT RUNNING"), brief);
            assertTrue(!brief.contains("Management panel is not running"), brief);
        }
    }

    private static JsonObject factsWithLaunches(int launches, int startEvents) {
        JsonObject f = facts();
        JsonObject mc = new JsonObject();
        mc.addProperty("launch_count", launches);
        f.add("minecraft", mc);
        JsonArray ev = new JsonArray();
        for (int i = 0; i < startEvents; i++) {
            JsonObject e = new JsonObject();
            e.addProperty("type", "server_start");
            e.addProperty("time", "2026-11-25 13:0" + i + ":00");
            ev.add(e);
        }
        f.add("events", ev);
        return f;
    }

    @Test
    void launchesThatNeverFinishedStartingAreNamed() {
        String brief = BriefWriter.writeBrief(factsWithLaunches(4, 1));
        assertTrue(brief.contains("Start events in window: 1 (4 launches, the rest never finished starting)"), brief);
    }

    @Test
    void noLaunchNoteWhenEveryLaunchFinishedStarting() {
        String brief = BriefWriter.writeBrief(factsWithLaunches(2, 2));
        assertTrue(brief.contains("Start events in window: 2  |"), brief);
        assertTrue(!brief.contains("never finished starting"), brief);
    }
}
