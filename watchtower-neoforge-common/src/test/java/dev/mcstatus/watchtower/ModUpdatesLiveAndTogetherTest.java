package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.ModMutateImpactFingerprint;
import dev.mcstatus.watchtower.core.collect.ModMutateJob;
import dev.mcstatus.watchtower.core.collect.ModrinthFileFetcher;
import dev.mcstatus.watchtower.core.collect.ModrinthScanProgress;
import dev.mcstatus.watchtower.core.collect.mods.ModVersionRequirementsCache;
import dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService;
import dev.mcstatus.watchtower.core.collect.mods.ModrinthScanJob;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModUpdatesLiveAndTogetherTest {

    @TempDir
    Path temp;

    @AfterEach
    void tearDown() throws Exception {
        ModrinthLookupService.resetForTests();
        ModJarMetadataCacheScheduler.stop();
    }

    @Test
    void parseBatchStepsPreservesProjectId() {
        JsonArray steps = JsonParser.parseString("""
                [
                  {"mod_id":"create","project_id":"LNytGWDc","modrinth_version_id":"v_new","jar":"create-1.0.jar"}
                ]
                """).getAsJsonArray();
        List<ModMutateJob.Step> out = new ArrayList<>();
        assertNull(ModMutateHttp.parseBatchSteps(steps, out));
        assertEquals(1, out.size());
        assertEquals("LNytGWDc", out.get(0).project_id);
        assertEquals("v_new", out.get(0).version_id);
    }

    @Test
    void scanFingerprintRoundTripsThroughOpsCacheIntoBatchRefusal() throws Exception {
        Path server = temp.resolve("srv-fp");
        Path modsDir = Files.createDirectories(server.resolve("mods"));
        Path jar = modsDir.resolve("testmod-1.0.jar");
        byte[] jarBytes = modJarBytes("testmod", "1.0", "");
        Files.write(jar, jarBytes);
        String hash = sha512Hex(jarBytes);

        JsonArray running = new JsonArray();
        JsonObject rm = new JsonObject();
        rm.addProperty("id", "testmod");
        rm.addProperty("version", "1.0");
        rm.addProperty("jar_file", "testmod-1.0.jar");
        running.add(rm);
        OpsCacheWriter.applyRunningMods(StorageHandles.opsStoreForServer(server), running);

        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                return "{\"" + hash + "\":{\"project_id\":\"p1\",\"id\":\"v1\",\"version_number\":\"1.0\"}}";
            }

            @Override
            public String getJson(String url) {
                if (url.contains("/v2/projects")) {
                    return "[{\"id\":\"p1\",\"slug\":\"testmod\",\"client_side\":\"optional\","
                            + "\"server_side\":\"required\",\"title\":\"Test Mod\"}]";
                }
                if (url.contains("p1/version")) {
                    return "[{\"id\":\"v2\",\"version_number\":\"2.0\","
                            + "\"dependencies\":[{\"project_id\":\"p_opt\",\"dependency_type\":\"optional\"}],"
                            + "\"files\":[{\"primary\":true,\"hashes\":{\"sha512\":\"newhash\"}}]}]";
                }
                return "[]";
            }
        });

        ModrinthScanJob.ScanResult scanRes = ModrinthScanJob.run(
                server.toString(),
                ReportConfig.builder().modrinthLookup(true).build(),
                WatchtowerFiles.reportDir(server),
                ModrinthScanProgress.NOOP,
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        assertTrue(scanRes.success(), scanRes.message());

        JsonObject ops = StorageHandles.opsStoreForServer(server).readDocument();
        JsonArray liveUpdates = ModMutateHttp.liveUpdateRows(ops);
        assertNotNull(liveUpdates);
        assertEquals(1, liveUpdates.size());
        JsonObject row = liveUpdates.get(0).getAsJsonObject();
        assertEquals("safe", row.get("impact_verdict").getAsString());
        String fp = row.get("impact_fingerprint").getAsString();
        String compatVerId = row.get("compatible_version_id").getAsString();
        assertEquals("v2", compatVerId);

        ModMutateJob.Step step = new ModMutateJob.Step();
        step.mod_id = "testmod";
        step.version_id = compatVerId;
        JsonObject body = new JsonObject();
        JsonArray fps = new JsonArray();
        JsonObject fpEntry = new JsonObject();
        fpEntry.addProperty("mod_id", "testmod");
        fpEntry.addProperty("version_id", compatVerId);
        fpEntry.addProperty("fingerprint", fp);
        fps.add(fpEntry);
        body.add("impact_fingerprints", fps);

        assertNull(ModMutateHttp.batchRefusal(
                body, List.of(step), false, id -> ModMutateHttp.loadImpactSnapshot(server, id)));
    }

    @Test
    void batchRefusalAllowsPairedUpdateTogetherAndRefusesUnpairedWhenAllowNonSafeFalse() {
        ModMutateHttp.ImpactSnapshot consumerTogether = new ModMutateHttp.ImpactSnapshot(
                "caution",
                "Consumer 2.0 needs Cool Lib 2.0 or newer. Update them together.",
                "[]",
                "update_together",
                List.of(new ModMutateHttp.CoUpdateRequirement(
                        "coollib", "needed_by_new_version", "[2.0,)", "2.1.0", "ver_lib_21")));

        ModMutateHttp.ImpactSnapshot libOthersRely = new ModMutateHttp.ImpactSnapshot(
                "caution",
                "Consumer relies on Cool Lib.",
                "[]",
                "others_rely",
                List.of());

        ModMutateJob.Step consStep = step("consumer", "ver_cons_2");
        ModMutateJob.Step libStep = step("coollib", "ver_lib_21");
        ModMutateJob.Step wrongLibStep = step("coollib", "ver_lib_other");

        java.util.function.Function<String, ModMutateHttp.ImpactSnapshot> impacts =
                id -> "consumer".equals(id) ? consumerTogether : libOthersRely;

        // 1. Paired batch [consumer, coollib] -> allowed even with allow_non_safe=false
        JsonObject pairedBody = perStepBody(
                new String[][] {{"consumer", "ver_cons_2"}, {"coollib", "ver_lib_21"}}, impacts);
        assertNull(ModMutateHttp.batchRefusal(pairedBody, List.of(consStep, libStep), false, impacts));

        // 2. Order-independent: [coollib, consumer] -> also allowed
        JsonObject reversedBody = perStepBody(
                new String[][] {{"coollib", "ver_lib_21"}, {"consumer", "ver_cons_2"}}, impacts);
        assertNull(ModMutateHttp.batchRefusal(reversedBody, List.of(libStep, consStep), false, impacts));

        // 3. Unpaired consumer alone -> refused with 400 non_safe_confirm_required
        JsonObject unpairedBody = perStepBody(new String[][] {{"consumer", "ver_cons_2"}}, impacts);
        ModMutateHttp.FingerprintRefusal refusedUnpaired =
                ModMutateHttp.batchRefusal(unpairedBody, List.of(consStep), false, impacts);
        assertNotNull(refusedUnpaired);
        assertEquals(400, refusedUnpaired.status());
        assertEquals("non_safe_confirm_required", refusedUnpaired.code());

        // 4. Library alone (others_rely without update_together parent) -> refused
        JsonObject libOnlyBody = perStepBody(new String[][] {{"coollib", "ver_lib_21"}}, impacts);
        ModMutateHttp.FingerprintRefusal refusedLib =
                ModMutateHttp.batchRefusal(libOnlyBody, List.of(libStep), false, impacts);
        assertNotNull(refusedLib);
        assertEquals("non_safe_confirm_required", refusedLib.code());

        // 5. Wrong library version in batch -> refused
        JsonObject wrongLibBody = perStepBody(
                new String[][] {{"consumer", "ver_cons_2"}, {"coollib", "ver_lib_other"}}, impacts);
        ModMutateHttp.FingerprintRefusal refusedWrongLib =
                ModMutateHttp.batchRefusal(wrongLibBody, List.of(consStep, wrongLibStep), false, impacts);
        assertNotNull(refusedWrongLib);
        assertEquals("non_safe_confirm_required", refusedWrongLib.code());

        // 6. Consumer with hard break verdict -> refused even if paired
        ModMutateHttp.ImpactSnapshot consumerBreak = new ModMutateHttp.ImpactSnapshot(
                "break",
                "Missing dependency.",
                "[missing]",
                "update_together",
                consumerTogether.coUpdates());
        java.util.function.Function<String, ModMutateHttp.ImpactSnapshot> breakImpacts =
                id -> "consumer".equals(id) ? consumerBreak : libOthersRely;
        JsonObject breakBody = perStepBody(
                new String[][] {{"consumer", "ver_cons_2"}, {"coollib", "ver_lib_21"}}, breakImpacts);
        ModMutateHttp.FingerprintRefusal refusedBreak =
                ModMutateHttp.batchRefusal(breakBody, List.of(consStep, libStep), false, breakImpacts);
        assertNotNull(refusedBreak);
        assertEquals("non_safe_confirm_required", refusedBreak.code());
    }

    @Test
    void mutateRunnerRecordsStagedRequirementsEvenWhenBatchIsRefused() throws Exception {
        Path server = temp.resolve("srv-req-cache");
        Path modsDir = Files.createDirectories(server.resolve("mods"));
        Files.createDirectories(WatchtowerFiles.root(server));
        Files.writeString(WatchtowerFiles.snapshot(server), "{\"minecraft_version\":\"1.21.1\"}");

        byte[] oldConsumer = modJarBytes("consumer", "1.0.0", "");
        byte[] oldLib = modJarBytes("coollib", "1.0.0", "");
        Files.write(modsDir.resolve("consumer-1.0.0.jar"), oldConsumer);
        Files.write(modsDir.resolve("coollib-1.0.0.jar"), oldLib);

        // Staged consumer 2.0.0 requires coollib [2.0.0,) -> refused because coollib stays at 1.0.0
        byte[] newConsumer = modJarBytes("consumer", "2.0.0",
                "[[dependencies.consumer]]\nmodId=\"coollib\"\ntype=\"required\"\nmandatory=true\nversionRange=\"[2.0.0,)\"\n");
        String sha = sha512Hex(newConsumer);
        String versionJson = """
                {
                  "project_id": "proj_cons",
                  "loaders": ["neoforge"],
                  "game_versions": ["1.21.1"],
                  "version_number": "2.0.0",
                  "files": [{
                    "primary": true,
                    "url": "https://cdn.modrinth.com/data/proj_cons/versions/ver_cons_200/consumer-2.0.0.jar",
                    "filename": "consumer-2.0.0.jar",
                    "hashes": { "sha512": "%s" }
                  }]
                }
                """.formatted(sha);

        ModMutateJob.Step step = new ModMutateJob.Step();
        step.mod_id = "consumer";
        step.jar_basename = "consumer-1.0.0.jar";
        step.project_id = "proj_cons";
        step.version_id = "ver_cons_200";
        step.expected_sha512 = sha;

        ModMutateJob job = ModMutateJob.newBatchSwap("acc_1", "owner", List.of(step), "fp1", false);
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        assertTrue(state.tryBeginMutate(job));

        ModMutateRunner.continueAfterBegin(
                new FakeServerContext(server) {
                    @Override
                    public String loaderVersion() {
                        return "21.1.233";
                    }
                },
                state,
                job,
                new ModrinthFileFetcher(uri -> newConsumer),
                url -> versionJson).get(30, TimeUnit.SECONDS);

        assertEquals(ModMutateJob.STATE_FAILED, job.state);
        assertEquals(ModMutateRunner.REQUIREMENTS_UNMET, job.error_code);

        Map<String, ModVersionRequirementsCache.Entry> cached =
                ModVersionRequirementsCache.load(WatchtowerFiles.root(server));
        assertTrue(cached.containsKey("ver_cons_200"), "requirements must be cached even on refusal");
        ModVersionRequirementsCache.Entry entry = cached.get("ver_cons_200");
        assertEquals("consumer", entry.modId());
        assertEquals("2.0.0", entry.version());
        assertEquals(1, entry.dependencies().size());
        assertEquals("coollib", entry.dependencies().get(0).modId());
        assertEquals("[2.0.0,)", entry.dependencies().get(0).versionRange());
    }

    private static ModMutateJob.Step step(String modId, String versionId) {
        ModMutateJob.Step s = new ModMutateJob.Step();
        s.mod_id = modId;
        s.version_id = versionId;
        return s;
    }

    private static JsonObject perStepBody(
            String[][] pairs,
            java.util.function.Function<String, ModMutateHttp.ImpactSnapshot> impacts) {
        JsonObject body = new JsonObject();
        JsonArray list = new JsonArray();
        for (String[] pair : pairs) {
            ModMutateHttp.ImpactSnapshot snap = impacts.apply(pair[0]);
            String fp = ModMutateImpactFingerprint.compute(
                    pair[0], pair[1], snap.verdict(), snap.summary(), snap.blockersCanonical());
            JsonObject e = new JsonObject();
            e.addProperty("mod_id", pair[0]);
            e.addProperty("version_id", pair[1]);
            e.addProperty("fingerprint", fp);
            list.add(e);
        }
        body.add("impact_fingerprints", list);
        return body;
    }

    private static byte[] modJarBytes(String modId, String version, String extraDepsToml) throws Exception {
        String toml = "modLoader=\"javafml\"\nloaderVersion=\"[1,)\"\n[[mods]]\nmodId=\"" + modId
                + "\"\nversion=\"" + version + "\"\ndisplayName=\"" + modId + "\"\n" + extraDepsToml;
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(baos)) {
            zip.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zip.write(toml.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return baos.toByteArray();
    }

    private static String sha512Hex(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-512").digest(bytes));
    }
}
