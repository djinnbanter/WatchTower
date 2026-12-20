package dev.mcstatus.watchtower.core.collect.mods;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.ModrinthScanProgress;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ModrinthScanJobTest {
    @AfterEach
    void reset() {
        ModrinthLookupService.resetForTests();
    }

    @Test
    void disabledGateFailsWithoutHttp(@TempDir Path dir) throws Exception {
        Path reports = Files.createDirectories(dir.resolve("reports"));
        writeFacts(reports, "testmod", "test.jar");

        ModrinthScanJob.ScanResult result = ModrinthScanJob.run(dir.toString(),
                ReportConfig.builder().modrinthLookup(false).build(), reports, null, limits());

        assertFalse(result.success());
        assertEquals(0, ModrinthLookupService.httpClientCreationsForTests());
    }

    /** An ops store that cannot copy itself. Its document lists one running mod; a save is counted. */
    private static final class PlainOpsStore implements dev.mcstatus.watchtower.core.ops.OpsStore {
        int saves;

        public JsonObject readDocument() {
            JsonObject doc = new JsonObject();
            JsonObject running = new JsonObject();
            JsonArray mods = new JsonArray();
            JsonObject mod = new JsonObject();
            mod.addProperty("id", "testmod");
            mod.addProperty("version", "1.0");
            mod.addProperty("jar_file", "test.jar");
            mods.add(mod);
            running.add(dev.mcstatus.watchtower.core.ops.OpsCacheSchema.RUNNING_MODS_MODS, mods);
            doc.add(dev.mcstatus.watchtower.core.ops.OpsCacheSchema.RUNNING_MODS, running);
            return doc;
        }

        public com.google.gson.JsonElement readSection(String section) {
            return readDocument().get(section);
        }

        public JsonObject save(dev.mcstatus.watchtower.core.ops.OpsChange change) {
            saves++;
            return readDocument();
        }

        public void flush() {
        }

        public void close() {
        }
    }

    /** One jar under mods/ and a transport that knows it, so a scan runs offline from start to finish. */
    private static void arrangeOfflineScan(Path dir) throws Exception {
        Path mods = Files.createDirectories(dir.resolve("mods"));
        Path jar = mods.resolve("test.jar");
        Files.writeString(jar, "test mod", StandardCharsets.UTF_8);
        String hash = ModrinthLookupService.sha512Hex(jar);
        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            public String postJson(String url, String body) {
                return "{\"" + hash + "\":{\"project_id\":\"p1\",\"id\":\"v1\",\"version_number\":\"1.0\"}}";
            }
            public String getJson(String url) {
                return "[{\"id\":\"p1\",\"slug\":\"testmod\",\"client_side\":\"required\","
                        + "\"server_side\":\"unsupported\",\"title\":\"Test Mod\"}]";
            }
        });
    }

    private static ModrinthScanProgress rebindAt(String stageId,
            dev.mcstatus.watchtower.core.storage.StorageHandle handle) {
        return new ModrinthScanProgress() {
            public void stage(String id, String label) {
                if (stageId.equals(id)) {
                    handle.rebindToMemory(new dev.mcstatus.watchtower.core.storage.StorageHandle.RebindListener() { });
                }
            }
            public void batch(int index, int count, int size) { }
        };
    }

    @Test
    void aReportSavedAfterARebindMidScanGoesToMemoryNotTheOldStore(@TempDir Path dir) throws Exception {
        arrangeOfflineScan(dir);
        var handle = dev.mcstatus.watchtower.core.storage.StorageHandles.of(dir);
        try {
            PlainOpsStore oldOps = new PlainOpsStore();
            handle.install(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.OPS, oldOps);

            ModrinthScanJob.ScanResult result = ModrinthScanJob.run(dir.toString(),
                    ReportConfig.builder().modrinthLookup(true).build(),
                    WatchtowerFiles.reportDir(dir), rebindAt("persist", handle), limits());

            assertTrue(result.success(), result.message());
            assertEquals(0, oldOps.saves, "the ops write reached the memory store, not the one the rebind replaced");
            assertTrue(handle.ops().readDocument().has(OpsCacheSchema.MODRINTH_SCAN),
                    "the memory ops store now holds modrinth_scan");
        } finally {
            handle.close();
        }
    }

    @Test
    void anOpsWriteAfterARebindMidScanGoesToMemoryNotTheOldStore(@TempDir Path dir) throws Exception {
        arrangeOfflineScan(dir);
        var handle = dev.mcstatus.watchtower.core.storage.StorageHandles.of(dir);
        try {
            PlainOpsStore old = new PlainOpsStore();
            handle.install(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.OPS, old);

            ModrinthScanJob.ScanResult result = ModrinthScanJob.run(dir.toString(),
                    ReportConfig.builder().modrinthLookup(true).build(),
                    dev.mcstatus.watchtower.core.WatchtowerFiles.reportDir(dir).resolve("no-reports"),
                    rebindAt("persist", handle), limits());

            assertTrue(result.success(), result.message());
            assertEquals(0, old.saves, "no-counter ops view followed the rebind (D35)");
            assertTrue(handle.ops().readDocument().has(dev.mcstatus.watchtower.core.ops.OpsCacheSchema.MODRINTH_SCAN),
                    "the scan block landed in the memory store");
        } finally {
            handle.close();
        }
    }

    @Test
    void writesStatusAndEmitsScanStages(@TempDir Path dir) throws Exception {
        Path mods = Files.createDirectories(dir.resolve("mods"));
        Path jar = mods.resolve("test.jar");
        Files.writeString(jar, "test mod", StandardCharsets.UTF_8);
        String hash = ModrinthLookupService.sha512Hex(jar);
        Path reports = Files.createDirectories(dir.resolve("reports"));
        Path facts = writeFacts(reports, "testmod", "test.jar");
        byte[] factsBefore = Files.readAllBytes(facts);

        JsonArray runningMods = new JsonArray();
        JsonObject rm = new JsonObject();
        rm.addProperty("id", "testmod");
        rm.addProperty("version", "1.0");
        rm.addProperty("jar_file", "test.jar");
        runningMods.add(rm);
        OpsCacheWriter.applyRunningMods(StorageHandles.opsStoreForServer(dir), runningMods);

        List<String> stages = new ArrayList<>();
        List<String> batches = new ArrayList<>();
        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            public String postJson(String url, String body) {
                return "{\"" + hash + "\":{\"project_id\":\"p1\",\"id\":\"v1\",\"version_number\":\"1.0\"}}";
            }
            public String getJson(String url) {
                return "[{\"id\":\"p1\",\"slug\":\"testmod\",\"client_side\":\"required\","
                        + "\"server_side\":\"unsupported\",\"title\":\"Test Mod\"}]";
            }
        });
        ModrinthScanProgress progress = new ModrinthScanProgress() {
            public void stage(String id, String label) { stages.add(id); }
            public void batch(int index, int count, int size) { batches.add(index + "/" + count + "/" + size); }
        };

        ModrinthScanJob.ScanResult result = ModrinthScanJob.run(dir.toString(),
                ReportConfig.builder().modrinthLookup(true).build(), reports, progress, limits());

        assertTrue(result.success(), result.message());
        assertTrue(Files.isRegularFile(dir.resolve("watchtower").resolve(ModrinthScanJob.STATUS_FILENAME)));
        assertTrue(stages.contains("prepare"));
        assertTrue(stages.contains("hash"));
        assertTrue(stages.contains("cache"));
        assertTrue(stages.contains("version_files"));
        assertTrue(stages.contains("projects"));
        assertTrue(stages.contains("compat"));
        assertTrue(stages.contains("persist"));
        assertTrue(stages.contains("done"));
        assertEquals(List.of("1/1/1", "1/1/1"), batches);
        assertArrayEquals(factsBefore, Files.readAllBytes(facts), "saved report on disk must stay untouched");

        JsonObject ops = StorageHandles.opsStoreForServer(dir).readDocument();
        assertEquals("testmod", ops.getAsJsonObject(OpsCacheSchema.MODRINTH_SCAN)
                .getAsJsonArray("mods").get(0).getAsJsonObject().get("modrinth_slug").getAsString());
    }

    @Test
    void enrichesRunningModsAndAppliesRequirementsCache(@TempDir Path dir) throws Exception {
        Path modsDir = Files.createDirectories(dir.resolve("mods"));
        Path consumerJar = modsDir.resolve("consumer-1.0.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(consumerJar))) {
            zip.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zip.write(("modLoader=\"javafml\"\nloaderVersion=\"[1,)\"\n[[mods]]\nmodId=\"consumer\"\nversion=\"1.0\"\n"
                    + "[[dependencies.consumer]]\nmodId=\"lib\"\ntype=\"required\"\nmandatory=true\nversionRange=\"[1.0,)\"\n")
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        Path libJar = modsDir.resolve("lib-1.0.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(libJar))) {
            zip.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zip.write(("modLoader=\"javafml\"\nloaderVersion=\"[1,)\"\n[[mods]]\nmodId=\"lib\"\nversion=\"1.0\"\n")
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        String consumerHash = ModrinthLookupService.sha512Hex(consumerJar);
        String libHash = ModrinthLookupService.sha512Hex(libJar);

        // Seed running_mods WITHOUT dependencies so buildSyntheticFacts must enrich from jars
        JsonArray runningMods = new JsonArray();
        JsonObject c = new JsonObject();
        c.addProperty("id", "consumer");
        c.addProperty("version", "1.0");
        c.addProperty("jar_file", "consumer-1.0.jar");
        runningMods.add(c);
        JsonObject l = new JsonObject();
        l.addProperty("id", "lib");
        l.addProperty("version", "1.0");
        l.addProperty("jar_file", "lib-1.0.jar");
        runningMods.add(l);
        OpsCacheWriter.applyRunningMods(StorageHandles.opsStoreForServer(dir), runningMods);

        // Seed requirements cache for consumer's candidate version v_cons_2 requiring lib [2.0,)
        ModVersionRequirementsCache.record(WatchtowerFiles.root(dir), "v_cons_2",
                new ModJarMetadataReader.ModEntry(
                        "consumer", "2.0", "Consumer", null, null, null,
                        List.of(new ModJarMetadataReader.ModDependency("lib", "required", true, "BOTH", "[2.0,)")),
                        "consumer-2.0.jar", false, null));

        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            public String postJson(String url, String body) {
                return "{\"" + consumerHash + "\":{\"project_id\":\"p_cons\",\"id\":\"v_cons_1\",\"version_number\":\"1.0\"},"
                        + "\"" + libHash + "\":{\"project_id\":\"p_lib\",\"id\":\"v_lib_1\",\"version_number\":\"1.0\"}}";
            }
            public String getJson(String url) {
                if (url.contains("/v2/projects")) {
                    return "[{\"id\":\"p_cons\",\"slug\":\"consumer\",\"client_side\":\"optional\",\"server_side\":\"required\",\"title\":\"Consumer\"},"
                            + "{\"id\":\"p_lib\",\"slug\":\"lib\",\"client_side\":\"optional\",\"server_side\":\"required\",\"title\":\"Lib\"}]";
                }
                if (url.contains("p_cons/version")) {
                    return "[{\"id\":\"v_cons_2\",\"version_number\":\"2.0\",\"dependencies\":[{\"project_id\":\"p_lib\",\"dependency_type\":\"required\"}],"
                            + "\"files\":[{\"primary\":true,\"hashes\":{\"sha512\":\"newhash1\"}}]}]";
                }
                if (url.contains("p_lib/version")) {
                    return "[{\"id\":\"v_lib_2\",\"version_number\":\"2.0\",\"dependencies\":[],"
                            + "\"files\":[{\"primary\":true,\"hashes\":{\"sha512\":\"newhash2\"}}]}]";
                }
                return "[]";
            }
        });

        ModrinthScanJob.ScanResult result = ModrinthScanJob.run(dir.toString(),
                ReportConfig.builder().modrinthLookup(true).build(),
                WatchtowerFiles.reportDir(dir), ModrinthScanProgress.NOOP, limits());
        assertTrue(result.success(), result.message());

        JsonObject scan = StorageHandles.opsStoreForServer(dir).readDocument()
                .getAsJsonObject(OpsCacheSchema.MODRINTH_SCAN);
        JsonObject consumerUpdate = null;
        for (var el : scan.getAsJsonArray("updates")) {
            if ("consumer".equals(el.getAsJsonObject().get("mod_id").getAsString())) {
                consumerUpdate = el.getAsJsonObject();
            }
        }
        assertNotNull(consumerUpdate);
        assertEquals("caution", consumerUpdate.get("impact_verdict").getAsString());
        assertEquals("update_together", consumerUpdate.get("impact_reason").getAsString());
        assertEquals("needed_by_new_version", consumerUpdate.getAsJsonArray("co_updates")
                .get(0).getAsJsonObject().get("reason").getAsString());
    }

    private static Path writeFacts(Path reports, String id, String jar) throws Exception {
        JsonObject root = new JsonObject();
        JsonObject meta = new JsonObject();
        meta.addProperty("loader", "neoforge");
        meta.addProperty("minecraft_version", "1.21.1");
        root.add("meta", meta);
        JsonObject optional = new JsonObject();
        JsonArray mods = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", id);
        mod.addProperty("version", "1.0");
        mod.addProperty("jar_file", jar);
        mods.add(mod);
        optional.add("mods", mods);
        root.add("optional", optional);
        Path facts = reports.resolve("watchtower-facts-test.json");
        Files.writeString(facts, root.toString());
        return facts;
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    /** The scan's shown words come from rulebook text keys, not Java literals. */
    @Test
    void scanWordsComeFromTextKeys(@TempDir Path dir) throws Exception {
        JsonObject bands = ModrinthScanJob.stageBands();
        assertEquals("Hash", bands.get("hash").getAsString());
        assertEquals("Lookup", bands.get("lookup").getAsString());
        assertEquals("Updates", bands.get("compat").getAsString());
        assertEquals("Impact", bands.get("impact").getAsString());

        Path reports = Files.createDirectories(dir.resolve("reports"));
        ModrinthScanJob.ScanResult off = ModrinthScanJob.run(dir.toString(),
                ReportConfig.builder().modrinthLookup(false).build(), reports, null, limits());
        assertEquals("Modrinth lookup is disabled or unavailable in disaster-recovery mode.",
                off.status().get("error").getAsString());
        assertEquals("Modrinth scan failed", off.status().get("stage_label").getAsString());
    }

    @Test
    void batchStageWordsComeFromTextKeys() {
        java.util.Map<String, String> text = new java.util.HashMap<>();
        for (String id : RulebookService.builtinBook().text().keySet()) {
            if (id.startsWith("text.mods.scan.")) {
                text.put(id, "S:" + id);
            }
        }
        dev.mcstatus.watchtower.core.rulebook.RulebookText.install(new dev.mcstatus.watchtower.core.rulebook.Rulebook(
                "t", "1", List.of(), java.util.Map.of(), java.util.Map.of(), text, java.util.Set.of()));
        try {
            List<String> labels = new ArrayList<>();
            ModrinthScanJob.StageProgress p = new ModrinthScanJob.StageProgress(new ModrinthScanProgress() {
                @Override
                public void stage(String id, String label) {
                    labels.add(label);
                }
            });
            p.batch(1, 1, 5);
            p.batch(1, 1, 5);
            assertEquals(List.of("S:text.mods.scan.stage_version_files", "S:text.mods.scan.stage_projects"), labels);
        } finally {
            dev.mcstatus.watchtower.core.rulebook.RulebookText.install(RulebookService.builtin().current());
        }
    }

    @Test
    void noInventoryWordsComeFromTextKey(@TempDir Path dir) throws Exception {
        java.util.Map<String, String> text = new java.util.HashMap<>();
        for (String id : RulebookService.builtinBook().text().keySet()) {
            if (id.startsWith("text.mods.scan.")) {
                text.put(id, "S:" + id);
            }
        }
        dev.mcstatus.watchtower.core.rulebook.RulebookText.install(new dev.mcstatus.watchtower.core.rulebook.Rulebook(
                "t", "1", List.of(), java.util.Map.of(), java.util.Map.of(), text, java.util.Set.of()));
        try {
            Path reports = Files.createDirectories(dir.resolve("reports"));
            ModrinthScanJob.ScanResult r = ModrinthScanJob.run(dir.toString(),
                    ReportConfig.builder().modrinthLookup(true).build(), reports, (Path) null, null, limits());
            assertEquals("S:text.mods.scan.error_no_inventory", r.status().get("error").getAsString());
        } finally {
            dev.mcstatus.watchtower.core.rulebook.RulebookText.install(RulebookService.builtin().current());
        }
    }
}
