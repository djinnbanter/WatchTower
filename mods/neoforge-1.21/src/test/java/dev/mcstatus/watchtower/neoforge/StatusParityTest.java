package dev.mcstatus.watchtower.neoforge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.report.OverviewMetaBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.SupportFactsMapper;
import dev.mcstatus.watchtower.core.status.Status;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import dev.mcstatus.watchtower.core.status.StatusStamp;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R46 T3: Overview meta, the sidebar route, the facts, the support facts and the command text give one answer for
 * one ops cache. Each sample runs twice: as the old cache it is (no {@code status} key) and as a cache a save has
 * stamped. The command text reads the stored block and falls back to the remembered facts for an old cache, so it
 * is checked on the stamped form only.
 */
class StatusParityTest {

    @TempDir
    Path temp;

    private static List<JsonObject> samples() throws IOException {
        List<JsonObject> out = new ArrayList<>();
        Path cwd = Path.of("").toAbsolutePath();
        for (String dir : new String[] {"samples/fixtures/ops-cache", "samples/fixtures/issues-live"}) {
            Path root = null;
            for (String up : new String[] {"", "../", "../../"}) {
                Path p = cwd.resolve(up + dir).normalize();
                if (Files.isDirectory(p)) {
                    root = p;
                    break;
                }
            }
            if (root == null) {
                continue;
            }
            try (Stream<Path> files = Files.list(root)) {
                for (Path p : files.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
                    out.add(JsonParser.parseString(Files.readString(p)).getAsJsonObject());
                }
            }
        }
        return out;
    }

    private static JsonObject withoutStatus(JsonObject doc) {
        JsonObject copy = doc.deepCopy();
        copy.remove(OpsCacheSchema.STATUS);
        return copy;
    }

    private JsonObject stamped(JsonObject doc) throws Exception {
        InMemoryOpsStore store = InMemoryOpsStore.seeded(withoutStatus(doc), null);
        StatusStamp.save(store, save -> { });
        return store.readDocument();
    }

    private JsonObject overviewStatus(JsonObject ops) {
        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(meta, new JsonObject(), ops, temp.resolve("none-rollups.json"), null,
                ReportConfig.fromMap(Map.of()), 8, false, false, false, null, null);
        return meta.getAsJsonObject("status");
    }

    private static JsonObject supportStatus(JsonObject ops) {
        SupportFactsMapper.Context ctx = new SupportFactsMapper.Context("srv", "host", "neoforge", "none", true, 5);
        JsonObject facts = SupportFactsMapper.fromOpsCache(ops, ctx);
        JsonObject block = facts.getAsJsonObject("status");
        assertEquals(StatusWord.forGrade(block.get("grade").getAsString()),
                facts.getAsJsonObject("health").get("status").getAsString(),
                "the support health word is the block's status word");
        return block;
    }

    /** The status word each grade maps to, spelled out so the test does not use the code it checks. */
    private static final class StatusWord {
        static String forGrade(String grade) {
            return switch (grade) {
                case "critical" -> "critical";
                case "degraded" -> "warning";
                default -> "ok";
            };
        }
    }

    private static void sameAnswer(String where, JsonObject want, JsonObject got) {
        assertEquals(want.get("grade_word"), got.get("grade_word"), where + " grade word");
        assertEquals(want.get("grade"), got.get("grade"), where + " grade");
        assertEquals(want.get("status"), got.get("status"), where + " status");
        assertEquals(want.get("open_issue_count"), got.get("open_issue_count"), where + " open issues");
        assertEquals(want.get("unreviewed_crashes"), got.get("unreviewed_crashes"), where + " unreviewed crashes");
        assertEquals(want.get("reasons"), got.get("reasons"), where + " reasons");
    }

    @Test
    void fivePlacesAgree() throws Exception {
        List<JsonObject> samples = samples();
        assertTrue(samples.size() >= 7, "samples found: " + samples.size());
        StatusLimits limits = StatusLimits.live();
        Instant now = Instant.now();
        int commandChecks = 0;
        for (int i = 0; i < samples.size(); i++) {
            JsonObject sample = samples.get(i);
            JsonObject old = withoutStatus(sample);
            JsonObject saved = stamped(sample);

            // The answer every place must give: the block a save stamps on this document.
            JsonObject want = saved.getAsJsonObject(OpsCacheSchema.STATUS);
            Status direct = StatusStamp.compute(old, null, limits, now);
            assertEquals(direct.gradeWord(), want.get("grade_word").getAsString(), "sample " + i + " stamp vs compute");

            for (JsonObject ops : new JsonObject[] {old, saved}) {
                String form = "sample " + i + (ops == old ? " old cache" : " stamped cache");
                sameAnswer(form + " / overview meta", want, overviewStatus(ops));
                sameAnswer(form + " / sidebar route", want, StatusStamp.readOrCompute(ops, null, limits, now));
                sameAnswer(form + " / facts", want, StatusStamp.compute(ops, null, limits, now).toJson());
                sameAnswer(form + " / support facts", want, supportStatus(ops));
            }

            CommandStatusCache.Snapshot cmd = CommandStatusCache.compute(temp, temp.resolve("state.json"),
                    () -> saved);
            assertEquals(want.get("grade_word").getAsString(), cmd.gradeWord(), "sample " + i + " / command text");
            commandChecks++;
        }
        assertEquals(samples.size(), commandChecks);
    }

    @Test
    void commandTextBlockBeatsFacts() throws Exception {
        JsonObject ops = new JsonObject();
        JsonObject block = new JsonObject();
        block.addProperty("grade_word", "Critical");
        ops.add(OpsCacheSchema.STATUS, block);
        // Remembered facts say Healthy; the stored block wins.
        Path facts = temp.resolve("watchtower-facts-2026-11-14_10-00-00.json");
        Files.writeString(facts, "{\"scorecard\":{\"grade_word\":\"Healthy\"}}");
        CommandStatusCache.Snapshot withBlock = CommandStatusCache.compute(temp,
                temp.resolve("state.json"), () -> ops);
        assertEquals("Critical", withBlock.gradeWord());
    }

    @Test
    void aReportsHealthWordIsNotAGradeWord() throws Exception {
        // Old reports are not part of the grade (21 Nov): remembered facts with only a health word give no grade.
        Path facts = temp.resolve("watchtower-facts-2026-11-14_10-00-00.json");
        Files.writeString(facts, "{\"health\":{\"status\":\"critical\"}}");
        CommandStatusCache.Snapshot snap = CommandStatusCache.compute(temp,
                temp.resolve("state.json"), JsonObject::new);
        assertEquals(null, snap.gradeWord());
    }

    @Test
    void remembered_facts_never_give_the_commands_a_grade_or_issues() throws Exception {
        // Old reports are not used (21 Nov): empty live issues means none, and no status block means no grade word.
        Path facts = temp.resolve("watchtower-facts-2026-11-14_10-00-00.json");
        Files.writeString(facts, "{\"scorecard\":{\"grade_word\":\"Watch\"},\"issues\":[{\"id\":\"LOW_RAM\",\"severity\":\"warning\",\"message\":\"Low RAM\"}]}");
        JsonObject ops = new JsonObject();
        ops.add("issues_live", new com.google.gson.JsonArray());
        CommandStatusCache.Snapshot snap = CommandStatusCache.compute(temp,
                temp.resolve("state.json"), () -> ops);
        assertEquals(null, snap.gradeWord());
        assertEquals(java.util.List.of(), snap.issues());
    }

    @Test
    void commandTextHasNoGradeForAnOldCache() throws Exception {
        // No block in the document: no grade word. The remembered facts are not read.
        CommandStatusCache.Snapshot none = CommandStatusCache.compute(temp, temp.resolve("state.json"),
                JsonObject::new);
        assertEquals(null, none.gradeWord());
    }
}
