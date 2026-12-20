package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.collect.ModHistoryStore;
import dev.mcstatus.watchtower.core.collect.mods.ModMutateBackupStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.report.ReportKind;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies Stage 3.1/3.2 ModRoutes behavior: live ops-cache/disk data wins over frozen report facts,
 * and /api/mods/history filters and overlays live Undo status accurately.
 */
class ModRoutesLiveOnlyTest {

    @TempDir
    Path serverDir;

    private DashboardHttpServer dashboard;
    private String ownerCookie;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void setUp() throws Exception {
        Jobs jobs = new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), LoggerFactory.getLogger("ModRoutesLiveOnlyTest"));
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        state.bindJobs(jobs);
        ModRuntime.bindServices(state, null);
        Files.createDirectories(WatchtowerFiles.root(serverDir));
        Files.createDirectories(serverDir.resolve("mods"));
        FakeServerContext context = new FakeServerContext(serverDir);
        ModRuntime.set(context, null);
        DashboardAuthServices.init(context);
        DashboardAuthRecord owner = DashboardAuthServices.store().ownerAccount();
        SessionManager.SessionState session = DashboardAuthServices.sessions().createSession(
                owner.id, "owner", AccountRole.OWNER, false, false, false, SessionManager.DEFAULT_TTL_SECONDS);
        ownerCookie = DashboardAuthServices.sessions().cookieValue(session);
        dashboard = new DashboardHttpServer();
        dashboard.start(context, "127.0.0.1", 0);
    }

    @AfterEach
    void tearDown() {
        if (dashboard != null) {
            dashboard.stop();
        }
        DashboardAuthServices.shutdown();
        ModRuntime.clear();
        FactsCache.resetForTests();
    }

    private HttpResponse<String> get(String pathAndQuery) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + dashboard.boundPort() + pathAndQuery))
                .header("Cookie", SessionManager.COOKIE_NAME + "=" + ownerCookie)
                .GET()
                .build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private void writeFrozenReport() throws Exception {
        JsonObject factsMod = new JsonObject();
        factsMod.addProperty("id", "facts_only_mod");
        factsMod.addProperty("version", "1.0");
        JsonArray factsMods = new JsonArray();
        factsMods.add(factsMod);

        JsonObject staleConfigIssue = new JsonObject();
        staleConfigIssue.addProperty("path", "config/stale-from-facts.toml");
        staleConfigIssue.addProperty("reason", "stale_facts");
        JsonArray staleConfigHealth = new JsonArray();
        staleConfigHealth.add(staleConfigIssue);

        JsonObject corruptFromFacts = new JsonObject();
        corruptFromFacts.addProperty("jar", "stale.jar");
        JsonArray corruptArr = new JsonArray();
        corruptArr.add(corruptFromFacts);

        JsonObject forensics = new JsonObject();
        forensics.addProperty("class_index_built_at", "2020-01-01T00:00:00Z");
        forensics.add("corrupt_jars", corruptArr);

        JsonObject optional = new JsonObject();
        optional.add("mods", factsMods);
        optional.add("config_health", staleConfigHealth);
        optional.add("mod_forensics", forensics);

        JsonObject facts = new JsonObject();
        facts.add("optional", optional);

        StorageHandles.reportStore(WatchtowerPaths.reportDir(new FakeServerContext(serverDir)))
                .save(ReportKind.REPORT, "2026-12-17T00-00-00", facts.toString(), null);
    }

    @Test
    void modsTreeForensicsStatusAndConfigHealthUseLiveOpsDataOverFrozenFacts() throws Exception {
        writeFrozenReport();

        // Seed live ops-cache with mods_light and mods_deep completely distinct from frozen facts.
        JsonObject dep = new JsonObject();
        dep.addProperty("modId", "fabric_api");
        dep.addProperty("type", "required");
        dep.addProperty("mandatory", true);
        JsonArray deps = new JsonArray();
        deps.add(dep);

        JsonObject sodium = new JsonObject();
        sodium.addProperty("id", "sodium");
        sodium.addProperty("version", "0.6.0");
        sodium.add("dependencies", deps);

        JsonObject fabricApi = new JsonObject();
        fabricApi.addProperty("id", "fabric_api");
        fabricApi.addProperty("version", "0.100.0");

        JsonArray liveMods = new JsonArray();
        liveMods.add(sodium);
        liveMods.add(fabricApi);

        JsonObject modsLight = new JsonObject();
        modsLight.add("mods", liveMods);

        JsonObject classIndex = new JsonObject();
        classIndex.addProperty("built_at", "2026-12-17T09:59:00Z");
        JsonArray liveCorrupt = new JsonArray();
        liveCorrupt.add(new JsonObject());
        liveCorrupt.add(new JsonObject());
        JsonArray liveConfigHealth = new JsonArray();
        liveConfigHealth.add(new JsonObject());
        liveConfigHealth.add(new JsonObject());
        liveConfigHealth.add(new JsonObject());

        JsonObject modsDeep = new JsonObject();
        modsDeep.addProperty("updated_at", "2026-12-17T10:00:00Z");
        modsDeep.add("class_index", classIndex);
        modsDeep.add("corrupt_jars", liveCorrupt);
        modsDeep.add("config_health", liveConfigHealth);

        StorageHandles.opsStoreForServer(serverDir).save(s -> {
            s.document().add("mods_light", modsLight);
            s.document().add(OpsCacheSchema.MODS_DEEP, modsDeep);
        });

        // Create a broken live config JSON on disk (config-health must scan live disk, not facts).
        Path configDir = Files.createDirectories(serverDir.resolve("config"));
        Files.writeString(configDir.resolve("live-broken.json"), "{broken", StandardCharsets.UTF_8);

        // 1. /api/mods/tree
        HttpResponse<String> treeHit = get("/api/mods/tree?mod_id=sodium");
        assertEquals(200, treeHit.statusCode());
        JsonObject treeBody = JsonParser.parseString(treeHit.body()).getAsJsonObject();
        assertEquals("ops-cache", treeBody.get("source").getAsString());
        assertEquals("sodium", treeBody.get("mod_id").getAsString());

        HttpResponse<String> treeFactsMiss = get("/api/mods/tree?mod_id=facts_only_mod");
        assertEquals(404, treeFactsMiss.statusCode());

        // 2. /api/mods/forensics/config-health
        HttpResponse<String> cfgRes = get("/api/mods/forensics/config-health");
        assertEquals(200, cfgRes.statusCode());
        JsonObject cfgBody = JsonParser.parseString(cfgRes.body()).getAsJsonObject();
        JsonArray issues = cfgBody.getAsJsonArray("issues");
        assertTrue(issues.size() >= 1);
        assertTrue(issues.toString().contains("live-broken.json"));
        assertFalse(issues.toString().contains("stale-from-facts.toml"));

        // 3. /api/mods/forensics/status
        HttpResponse<String> statusRes = get("/api/mods/forensics/status");
        assertEquals(200, statusRes.statusCode());
        JsonObject statusBody = JsonParser.parseString(statusRes.body()).getAsJsonObject();
        JsonObject lastScan = statusBody.getAsJsonObject("last_report_scan");
        assertEquals("2026-12-17T09:59:00Z", lastScan.get("at").getAsString());
        assertEquals(2, lastScan.get("corrupt_jars").getAsInt());
        assertEquals(3, lastScan.get("config_issues").getAsInt());
    }

    @Test
    void modsHistoryOverlaysLiveUndoAndFiltersBySourceModAndLimit() throws Exception {
        Path modsDir = serverDir.resolve("mods");
        Path sodiumJar = modsDir.resolve("sodium-0.5.jar");
        Files.writeString(sodiumJar, "jar-bytes", StandardCharsets.UTF_8);

        ModMutateBackupStore backupStore = new ModMutateBackupStore(WatchtowerPaths.modBackupsDir(serverDir));
        ModMutateBackupStore.Result backup = backupStore.createBackup(
                modsDir, "sodium", "sodium-0.5.jar", "0.5", "0.6", "job_1", "acc_1", "wtadmin", "swap", Set.of());
        assertTrue(backup.ok());

        // Disabled jar on disk without conflicting enabled jar -> reversible.
        Path createDisabled = modsDir.resolve("create-6.0.jar.disabled");
        Files.writeString(createDisabled, "disabled-jar", StandardCharsets.UTF_8);

        Path statePath = WatchtowerFiles.state(serverDir);
        Instant t1 = Instant.parse("2026-12-17T08:00:00Z");
        Instant t2 = Instant.parse("2026-12-17T09:00:00Z");
        Instant t3 = Instant.parse("2026-12-17T10:00:00Z");

        ModHistoryStore.recordBatch(statePath,
                historyEntry("mh_iris", t1, "watchtower", "update", "iris", "updated",
                        "iris-1.7.jar", "bak_missing_pruned"),
                (JsonArray) null, t1, 90, 500);
        ModHistoryStore.recordBatch(statePath,
                historyEntry("mh_create", t2, "manual", "disk_change", "create", "disabled",
                        "create-6.0.jar.disabled", null),
                (JsonArray) null, t2, 90, 500);
        ModHistoryStore.recordBatch(statePath,
                historyEntry("mh_sodium", t3, "watchtower", "update", "sodium", "updated",
                        "sodium-0.6.jar", backup.record().backup_id),
                (JsonArray) null, t3, 90, 500);

        HttpResponse<String> allRes = get("/api/mods/history");
        assertEquals(200, allRes.statusCode());
        JsonObject allBody = JsonParser.parseString(allRes.body()).getAsJsonObject();
        assertEquals(3, allBody.get("total").getAsInt());
        assertEquals(90, allBody.get("retention_days").getAsInt());
        assertEquals(500, allBody.get("max_entries").getAsInt());
        assertTrue(allBody.has("scanned_at"));

        JsonArray entries = allBody.getAsJsonArray("entries");
        assertEquals("mh_sodium", entries.get(0).getAsJsonObject().get("id").getAsString());
        assertTrue(entries.get(0).getAsJsonObject().get("undoable").getAsBoolean());
        assertEquals("swap", entries.get(0).getAsJsonObject().get("backup_kind").getAsString());

        assertEquals("mh_create", entries.get(1).getAsJsonObject().get("id").getAsString());
        assertTrue(entries.get(1).getAsJsonObject().get("undoable").getAsBoolean());
        assertEquals("disable", entries.get(1).getAsJsonObject().get("backup_kind").getAsString());

        assertEquals("mh_iris", entries.get(2).getAsJsonObject().get("id").getAsString());
        assertFalse(entries.get(2).getAsJsonObject().get("undoable").getAsBoolean());
        assertFalse(entries.get(2).getAsJsonObject().has("backup_kind"));

        // Filter by source & mod_id & limit
        HttpResponse<String> filteredRes = get("/api/mods/history?source=manual&mod_id=create&limit=1");
        assertEquals(200, filteredRes.statusCode());
        JsonObject filtered = JsonParser.parseString(filteredRes.body()).getAsJsonObject();
        assertEquals(1, filtered.get("total").getAsInt());
        assertEquals("mh_create", filtered.getAsJsonArray("entries").get(0).getAsJsonObject().get("id").getAsString());

        // Creating conflicting enabled jar makes disable toggle no longer reversible.
        Files.writeString(modsDir.resolve("create-6.0.jar"), "conflict", StandardCharsets.UTF_8);
        HttpResponse<String> afterConflict = get("/api/mods/history?mod_id=create");
        assertEquals(200, afterConflict.statusCode());
        JsonObject createEntry = JsonParser.parseString(afterConflict.body()).getAsJsonObject()
                .getAsJsonArray("entries").get(0).getAsJsonObject();
        assertFalse(createEntry.get("undoable").getAsBoolean());
    }

    private static JsonObject historyEntry(
            String id,
            Instant at,
            String source,
            String action,
            String modId,
            String itemKind,
            String jar,
            String backupId) {
        JsonObject item = new JsonObject();
        item.addProperty("kind", itemKind);
        item.addProperty("mod_id", modId);
        item.addProperty("jar", jar);
        if (backupId != null) {
            item.addProperty("backup_id", backupId);
        }
        JsonArray items = new JsonArray();
        items.add(item);

        JsonObject entry = new JsonObject();
        entry.addProperty("id", id);
        entry.addProperty("at", at.toString());
        entry.addProperty("source", source);
        entry.addProperty("action", action);
        entry.addProperty("summary", action + " " + modId);
        entry.add("items", items);
        return entry;
    }
}
