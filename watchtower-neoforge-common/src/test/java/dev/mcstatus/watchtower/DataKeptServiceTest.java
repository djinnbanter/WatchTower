package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.collect.ModHistoryStore;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.http.routes.SettingsRoutes;
import dev.mcstatus.watchtower.runtime.ServerContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataKeptServiceTest {

    @TempDir
    Path temp;

    private ServerContext serverContext(Path dir) {
        return new FakeServerContext(dir);
    }

    @Test
    void buildSummaryAndPreviewWorkInJsonAndSqliteModes() throws Exception {
        Path serverDir = temp.resolve("json-server");
        Files.createDirectories(WatchtowerFiles.root(serverDir));
        Files.writeString(WatchtowerPaths.confPath(serverDir),
                "MOD_HISTORY_DAYS=90\nISSUE_KEEP_RESOLVED_DAYS=90\n", StandardCharsets.UTF_8);

        Instant now = Instant.now();
        JsonObject oldMod = new JsonObject();
        oldMod.addProperty("id", "mh_old");
        oldMod.addProperty("at", now.minus(45, ChronoUnit.DAYS).toString());
        oldMod.addProperty("source", "manual");
        oldMod.addProperty("action", "disk_change");
        oldMod.addProperty("summary", "Old change");
        oldMod.add("items", new JsonArray());
        ModHistoryStore.recordBatch(WatchtowerFiles.state(serverDir), oldMod, (JsonArray) null, now, 90, 500);

        JsonObject ops = new JsonObject();
        JsonArray issues = new JsonArray();
        JsonObject closedOld = new JsonObject();
        closedOld.addProperty("id", "lag:old");
        closedOld.addProperty("key", "lag:old");
        closedOld.addProperty("severity", "warning");
        closedOld.addProperty("message", "Old lag");
        closedOld.addProperty("window", "live");
        closedOld.addProperty("status", IssuesLiveSchema.STATUS_RESOLVED);
        closedOld.addProperty("resolved_at", now.minus(45, ChronoUnit.DAYS).toString());
        issues.add(closedOld);
        ops.add(OpsCacheSchema.ISSUES_LIVE, issues);
        StorageHandles.opsStoreForServer(serverDir).save(doc -> doc.document().add(OpsCacheSchema.ISSUES_LIVE, issues));

        AuditStores.at(WatchtowerFiles.auditLog(serverDir))
                .append(AuditEvent.of("settings_changed", "wtadmin", null, AccountRole.OWNER, null, "d", "127.0.0.1", "ok"));

        ServerContext ctx = serverContext(serverDir);
        JsonObject summary = DataKeptService.buildSummary(ctx);
        assertEquals("json", summary.get("storage_engine").getAsString());
        assertTrue(summary.get("total_bytes").getAsLong() > 0L);

        JsonObject modCat = findCategory(summary.getAsJsonArray("categories"), "mod_history");
        assertEquals(90, modCat.get("days").getAsInt());
        assertEquals(1, modCat.get("current_count").getAsInt());
        assertTrue(modCat.get("bytes").getAsLong() > 0L);

        JsonObject prop = new JsonObject();
        prop.addProperty("modHistoryDays", 30);
        prop.addProperty("issueKeepResolvedDays", 30);
        JsonObject preview = DataKeptService.preview(ctx, prop);
        assertEquals(2, preview.get("total_remove").getAsInt());
        assertEquals(2, preview.getAsJsonArray("items").size());

        // Switching to keep until full (0) removes 0 entries.
        JsonObject fullProp = new JsonObject();
        fullProp.addProperty("modHistoryDays", 0);
        fullProp.addProperty("issueKeepResolvedDays", 0);
        assertEquals(0, DataKeptService.preview(ctx, fullProp).get("total_remove").getAsInt());

        // Applying safe prunes trims Mod history immediately when lowered.
        JsonObject saveBody = new JsonObject();
        saveBody.addProperty("modHistoryDays", 30);
        SettingsRoutes.applySettingsToConf(WatchtowerPaths.confPath(serverDir), saveBody);
        DataKeptService.applySafePrunes(ctx, saveBody);
        assertEquals(0, ModHistoryStore.readEntries(
                dev.mcstatus.watchtower.core.report.state.StateManager.loadStateObject(WatchtowerFiles.state(serverDir))).size());
    }

    @Test
    void buildSummaryReportsSqliteEngineWhenHandleIsSqlite() throws Exception {
        Path sqliteServer = temp.resolve("sqlite-server");
        Files.createDirectories(WatchtowerFiles.root(sqliteServer));
        ImportBootKit.conf(sqliteServer, "STORAGE_ENGINE=sqlite\n");
        try {
            WatchtowerStorage.open(sqliteServer, ImportBootKit.nativeDir(), ImportBootKit.realSource(),
                    new WatchtowerStorageTest.RecordingLogger());
            Instant now = Instant.now();
            JsonObject mod = new JsonObject();
            mod.addProperty("id", "mh_1");
            mod.addProperty("at", now.toString());
            mod.addProperty("source", "watchtower");
            mod.addProperty("action", "update");
            mod.addProperty("summary", "Updated create");
            mod.add("items", new JsonArray());
            ModHistoryStore.recordBatch(WatchtowerFiles.state(sqliteServer), mod, (JsonArray) null, now, 90, 500);

            JsonObject summary = DataKeptService.buildSummary(serverContext(sqliteServer));
            assertEquals("sqlite", summary.get("storage_engine").getAsString());
            JsonObject modCat = findCategory(summary.getAsJsonArray("categories"), "mod_history");
            assertEquals(1, modCat.get("current_count").getAsInt());
        } finally {
            ImportBootKit.reset(sqliteServer);
        }
    }


    @Test
    void previewNamesSavedReportsAndBackupsOldestFirstAndCapsAtTwenty() throws Exception {
        Path serverDir = temp.resolve("names-server");
        Path wt = WatchtowerFiles.root(serverDir);
        Files.createDirectories(wt);
        Files.writeString(WatchtowerPaths.confPath(serverDir),
                "REPORT_RETENTION_COUNT=30\nSTORAGE_PRE_MIGRATE_BACKUPS_KEEP=20\n", StandardCharsets.UTF_8);
        long base = Instant.now().minus(60, ChronoUnit.DAYS).toEpochMilli();
        for (int i = 0; i < 25; i++) {
            Path facts = wt.resolve(String.format("watchtower-facts-2026-01-%02d.json", i + 1));
            Files.writeString(facts, "{}", StandardCharsets.UTF_8);
            Files.setLastModifiedTime(facts, java.nio.file.attribute.FileTime.fromMillis(base + i * 1000L));
        }
        Path backups = wt.resolve("storage").resolve("backups");
        Files.createDirectories(backups);
        for (int i = 0; i < 4; i++) {
            Files.writeString(backups.resolve("pre-migrate-1-2-20260101-00000" + i + ".db"), "x", StandardCharsets.UTF_8);
        }

        JsonObject prop = new JsonObject();
        prop.addProperty("reportRetentionCount", 1);
        prop.addProperty("storagePreMigrateBackupsKeep", 1);
        JsonObject preview = DataKeptService.preview(serverContext(serverDir), prop);

        JsonObject reports = findItem(preview.getAsJsonArray("items"), "saved_reports");
        assertEquals(24, reports.get("remove_count").getAsInt());
        JsonArray names = reports.getAsJsonArray("names");
        assertEquals(20, names.size());
        assertEquals("watchtower-facts-2026-01-01.json", names.get(0).getAsString());
        assertEquals("watchtower-facts-2026-01-20.json", names.get(19).getAsString());
        assertEquals(4, reports.get("names_more").getAsInt());

        JsonObject dbs = findItem(preview.getAsJsonArray("items"), "db_backups");
        assertEquals(3, dbs.get("remove_count").getAsInt());
        JsonArray dbNames = dbs.getAsJsonArray("names");
        assertEquals(3, dbNames.size());
        assertEquals("pre-migrate-1-2-20260101-000000.db", dbNames.get(0).getAsString());
        assertEquals(0, dbs.get("names_more").getAsInt());
    }

    private static JsonObject findItem(JsonArray items, String id) {
        for (JsonElement el : items) {
            if (id.equals(el.getAsJsonObject().get("id").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        throw new AssertionError("Missing item: " + id);
    }

    private static JsonObject findCategory(JsonArray categories, String id) {
        for (JsonElement el : categories) {
            if (el.isJsonObject() && id.equals(el.getAsJsonObject().get("id").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        throw new AssertionError("Missing category: " + id);
    }
}
