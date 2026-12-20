package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportBackupFrozen;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R17 readers: a running backup past its limit (stale=true) and a backup of unknown age (age_unknown=true) must not
 * raise an out-of-date backup issue, and must not read as failed.
 */
class BackupRunningReadersTest {

    private static JsonObject external(String status, boolean stale, boolean ageUnknown) {
        JsonObject e = new JsonObject();
        e.addProperty("configured", true);
        e.addProperty("status", status);
        e.addProperty("stale", stale);
        if (ageUnknown) {
            e.addProperty("age_unknown", true);
        }
        return e;
    }

    private static Facts bag(JsonObject ext, JsonObject local) {
        JsonObject optional = new JsonObject();
        optional.add("backup_external", ext);
        if (local != null) {
            optional.add("last_backup", local);
        }
        JsonObject meta = new JsonObject();
        meta.addProperty("backup_tracking_enabled", true);
        meta.addProperty("backup_external_configured", true);
        meta.addProperty("backup_local_configured", local != null);
        return FactsBuilder.backupReportBag(optional, meta);
    }

    private static Object fact(Facts f, String name) {
        Optional<Object> v = f.get(name);
        return v.orElse(null);
    }

    @Test
    void stuckRunningRowRaisesNoStaleFact() {
        Facts f = bag(external("running", true, false), null);
        assertEquals(Boolean.FALSE, fact(f, ReportBackupFrozen.EXTERNAL_STALE),
                "a stuck running job is flagged on its row, not as an out-of-date backup");
        assertEquals("running", fact(f, ReportBackupFrozen.EXTERNAL_STATUS));
    }

    @Test
    void realStaleExternalStillRaisesTheStaleFact() {
        Facts f = bag(external("stale", true, false), null);
        assertEquals(Boolean.TRUE, fact(f, ReportBackupFrozen.EXTERNAL_STALE));
    }

    @Test
    void unknownAgeIsNotStale() {
        Facts f = bag(external("success", false, true), null);
        assertEquals(Boolean.FALSE, fact(f, ReportBackupFrozen.EXTERNAL_STALE));
        assertEquals(Boolean.TRUE, fact(f, ReportBackupFrozen.EXTERNAL_FRESH));
    }

    @Test
    void unknownAgeLocalBackupHasNoAgeFactAndIsNotStale() {
        JsonObject local = new JsonObject();
        local.addProperty("status", "success");
        local.addProperty("stale", false);
        local.addProperty("age_unknown", true);
        Facts f = bag(external("success", false, false), local);
        assertEquals(Boolean.FALSE, fact(f, ReportBackupFrozen.LOCAL_STALE));
        assertEquals(Boolean.TRUE, fact(f, ReportBackupFrozen.LOCAL_FRESH));
        assertEquals(null, fact(f, ReportBackupFrozen.LOCAL_AGE_HOURS), "no age, so no age rule can fire");
    }

    @Test
    void resolverReadsStuckRunningAsRunningNotFailed() {
        BackupStatusResolver.Resolved r = BackupStatusResolver.resolve(null, external("running", true, false),
                false, true, true);
        assertTrue(r.overallOk(), "a running job is not a failure");
        assertFalse(r.overallStale());
        assertFalse(r.overallMissing());
    }

    @Test
    void resolverReadsUnknownAgeAsOk() {
        BackupStatusResolver.Resolved r = BackupStatusResolver.resolve(null, external("success", false, true),
                false, true, true);
        assertTrue(r.overallOk());
        assertFalse(r.overallStale());
    }
}
