package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.BackupVerifier;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B23: the step of a backup check and who asked for it show on the row while it runs, in memory only. */
class BackupVerifyStepsTest {

    private static String p(String name) {
        return Path.of(name).toString();
    }

    /** A check that walks through the steps and records what the scheduler showed at each one. */
    private static final class StepFake extends BackupVerifySchedulerSeamTest.Fake {
        final List<JsonObject> seen = new ArrayList<>();
        BackupVerifyScheduler scheduler;

        @Override
        public JsonObject check(Path file, BooleanSupplier stop, BackupVerifier.Progress progress) {
            String path = file.toString();
            checks.add(path);
            progress.step("opening");
            seen.add(scheduler.pendingDetail().get(path).deepCopy());
            progress.step("listing");
            progress.filesSeen(40);
            seen.add(scheduler.pendingDetail().get(path).deepCopy());
            JsonObject v = new JsonObject();
            v.addProperty("status", "verified");
            v.addProperty("checked_at", "2026-12-09T01:00:00Z");
            v.add("findings", new JsonArray());
            return v;
        }
    }

    @Test
    void queuedRowShowsQueuedAndWhoAsked() {
        BackupVerifySchedulerSeamTest.Fake f = new BackupVerifySchedulerSeamTest.Fake();
        List<Runnable> tasks = new ArrayList<>();
        BackupVerifyScheduler s = new BackupVerifyScheduler(f, tasks::add);
        s.enqueueManual(p("a.zip"), "ella", null);
        JsonObject d = s.pendingDetail().get(p("a.zip"));
        assertEquals("queued", d.get("step").getAsString());
        assertEquals("ella", d.get("by").getAsString());
        assertFalse(d.has("files_seen"));
        s.enqueue(p("b.zip"));
        assertEquals("queued", s.pendingDetail().get(p("b.zip")).get("step").getAsString());
        assertFalse(s.pendingDetail().get(p("b.zip")).has("by"), "the scheduler's own check has no account");
    }

    @Test
    void stepsAndFilesSeenShowWhileTheCheckRuns() {
        StepFake f = new StepFake();
        BackupVerifyScheduler s = new BackupVerifyScheduler(f, Runnable::run);
        f.scheduler = s;
        s.enqueueManual(p("a.zip"), "ella", null);
        assertEquals("opening", f.seen.get(0).get("step").getAsString());
        assertEquals("listing", f.seen.get(1).get("step").getAsString());
        assertEquals(40, f.seen.get(1).get("files_seen").getAsLong());
        assertTrue(s.pendingDetail().isEmpty(), "nothing is pending once the check ends");
    }

    @Test
    void manualVerdictKeepsWhoAndWhenAutoVerdictKeepsNoName() {
        StepFake f = new StepFake();
        BackupVerifyScheduler s = new BackupVerifyScheduler(f, Runnable::run);
        f.scheduler = s;
        s.enqueueManual(p("a.zip"), "ella", null);
        s.enqueue(p("b.zip"));
        JsonObject manual = f.savedDocs.get(0);
        JsonObject auto = f.savedDocs.get(1);
        assertEquals("ella", manual.get("by").getAsString());
        assertEquals("2026-12-09T01:00:00Z", manual.get("checked_at").getAsString());
        assertFalse(auto.has("by"));
        assertFalse(manual.has("step"), "the step is never stored");
        assertFalse(manual.has("files_seen"));
    }

    private static JsonObject doc(String path) {
        JsonObject row = new JsonObject();
        row.addProperty("path", path);
        JsonArray inv = new JsonArray();
        inv.add(row);
        JsonObject live = new JsonObject();
        live.add("inventory", inv);
        JsonObject doc = new JsonObject();
        doc.add(OpsCacheSchema.BACKUPS_LIVE, live);
        return doc;
    }

    @Test
    void overlayCarriesTheDetailAndTheOldFormStaysPlain() {
        String a = p("a.zip");
        JsonObject detail = new JsonObject();
        detail.addProperty("step", "listing");
        detail.addProperty("by", "ella");
        detail.addProperty("files_seen", 12);
        JsonObject out = BackupPendingOverlay.onDocument(doc(a), Map.of(a, detail));
        JsonObject v = out.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE).getAsJsonArray("inventory")
                .get(0).getAsJsonObject().getAsJsonObject("verify");
        assertEquals("pending", v.get("status").getAsString());
        assertEquals("listing", v.get("step").getAsString());
        assertEquals("ella", v.get("by").getAsString());
        assertEquals(12, v.get("files_seen").getAsLong());
        JsonObject plain = BackupPendingOverlay.onDocument(doc(a), java.util.Set.of(a))
                .getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE).getAsJsonArray("inventory")
                .get(0).getAsJsonObject().getAsJsonObject("verify");
        assertNull(plain.get("step"));
    }
}
