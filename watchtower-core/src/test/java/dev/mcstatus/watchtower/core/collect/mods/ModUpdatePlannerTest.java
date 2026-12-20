package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.ops.JsonOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ModUpdatePlannerTest {

    private static final ModUpdateRequirementsChecker.RuntimeVersions RUNTIME =
            ModUpdateRequirementsChecker.RuntimeVersions.of("1.21.1", "21.1.233");

    @Test
    void fourAmpCasesResolveToGroupedPlansWithLibraries() {
        List<ModJarMetadataReader.ModEntry> installed = List.of(
                entry("sophisticatedcore", "Sophisticated Core", "1.5.31", List.of()),
                entry("moonlight", "Moonlight Lib", "1.21.1-3.8.2", List.of()),
                entry("blueprint", "Blueprint", "8.2.0", List.of()),
                entry("sophisticatedbackpacks", "Sophisticated Backpacks", "3.25.0",
                        List.of(req("sophisticatedcore", "[1.5.0,)"))),
                entry("supplementaries", "Supplementaries", "1.21.1-3.1.10",
                        List.of(req("moonlight", "[1.21.1-3.8.0,1.21.1-3.9.0)"))),
                entry("amendments", "Amendments", "1.21-2.1.1",
                        List.of(req("moonlight", "[1.21.1-3.8.0,1.21.1-3.9.0)"))),
                entry("woodworks", "Woodworks", "4.0.0",
                        List.of(req("blueprint", "[8.2.0,8.3)")))
        );

        Map<String, List<ModUpdatePlanner.CandidateVersion>> versions = Map.of(
                "sophisticatedbackpacks", List.of(cand("sophisticatedbackpacks", "Sophisticated Backpacks", "sb-27", "3.26.27")),
                "sophisticatedcore", List.of(cand("sophisticatedcore", "Sophisticated Core", "sc-51", "1.5.51")),
                "supplementaries", List.of(cand("supplementaries", "Supplementaries", "supp-17", "1.21.1-4.1.7")),
                "amendments", List.of(cand("amendments", "Amendments", "amend-36", "1.21-2.3.6")),
                "moonlight", List.of(cand("moonlight", "Moonlight Lib", "ml-96", "1.21.1-3.9.6")),
                "woodworks", List.of(cand("woodworks", "Woodworks", "ww-10", "4.1.0")),
                "blueprint", List.of(cand("blueprint", "Blueprint", "bp-25", "8.2.5"))
        );

        Map<String, ModVersionRequirementsCache.Entry> reqs = Map.of(
                "sb-27", reqEntry("sophisticatedbackpacks", "3.26.27", req("sophisticatedcore", "[1.5.47,)")),
                "sc-51", reqEntry("sophisticatedcore", "1.5.51"),
                "supp-17", reqEntry("supplementaries", "1.21.1-4.1.7", req("moonlight", "[1.21.1-3.9.0,)")),
                "amend-36", reqEntry("amendments", "1.21-2.3.6", req("moonlight", "[1.21.1-3.8.7,)")),
                "ml-96", reqEntry("moonlight", "1.21.1-3.9.6"),
                "ww-10", reqEntry("woodworks", "4.1.0", req("blueprint", "[8.2.4,8.3)")),
                "bp-25", reqEntry("blueprint", "8.2.5")
        );

        List<ModUpdatePlanner.CandidateVersion> available = List.of(
                versions.get("sophisticatedbackpacks").get(0),
                versions.get("supplementaries").get(0),
                versions.get("amendments").get(0),
                versions.get("woodworks").get(0)
        );

        ModUpdatePlanner.PackPlan plan = ModUpdatePlanner.planPack(
                installed, Map.of(), RUNTIME, available, mapSource(versions, reqs));

        assertEquals(3, plan.groups().size(), "should form 3 library+mod co-update groups");
        for (ModUpdatePlanner.GroupPlan g : plan.groups()) {
            assertTrue(g.isReady(), "group " + g.label() + " should be ready: " + g.reason());
        }

        // Supplementaries + Amendments share Moonlight Lib so they collapse into one group!
        ModUpdatePlanner.GroupPlan mlGroup = plan.groups().stream()
                .filter(g -> g.seedModIds().contains("supplementaries"))
                .findFirst().orElseThrow();
        assertTrue(mlGroup.seedModIds().contains("amendments"));
        assertTrue(mlGroup.steps().stream().anyMatch(s -> "moonlight".equals(s.modId())));
        String mlWhy = mlGroup.steps().stream().filter(s -> "moonlight".equals(s.modId())).findFirst().orElseThrow().why();
        assertTrue(mlWhy.contains("Supplementaries") && mlWhy.contains("Amendments"), mlWhy);
    }

    @Test
    void updatingLibraryPullsBreakingInstalledDependentIntoPlan() {
        List<ModJarMetadataReader.ModEntry> installed = List.of(
                entry("moonlight", "Moonlight Lib", "1.21.1-3.8.2", List.of()),
                entry("supplementaries", "Supplementaries", "1.21.1-3.1.10",
                        List.of(req("moonlight", "[1.21.1-3.8.0,1.21.1-3.9.0)")))
        );
        Map<String, List<ModUpdatePlanner.CandidateVersion>> versions = Map.of(
                "moonlight", List.of(cand("moonlight", "Moonlight Lib", "ml-96", "1.21.1-3.9.6")),
                "supplementaries", List.of(cand("supplementaries", "Supplementaries", "supp-17", "1.21.1-4.1.7"))
        );
        Map<String, ModVersionRequirementsCache.Entry> reqs = Map.of(
                "ml-96", reqEntry("moonlight", "1.21.1-3.9.6"),
                "supp-17", reqEntry("supplementaries", "1.21.1-4.1.7", req("moonlight", "[1.21.1-3.9.0,)"))
        );

        ModUpdatePlanner.SelectionPlan sel = ModUpdatePlanner.planSelection(
                installed, Map.of(), RUNTIME,
                List.of(versions.get("moonlight").get(0)),
                mapSource(versions, reqs));

        assertTrue(sel.ok(), sel.reason());
        assertEquals(2, sel.steps().size());
        assertTrue(sel.steps().stream().anyMatch(s -> "supplementaries".equals(s.modId()) && s.addedAutomatically()));
    }

    @Test
    void impossibleConflictMarksBlockedAndLeavesOtherGroupsReady() {
        List<ModJarMetadataReader.ModEntry> installed = List.of(
                entry("moonlight", "Moonlight Lib", "1.21.1-3.8.2", List.of()),
                entry("supplementaries", "Supplementaries", "1.21.1-3.1.10",
                        List.of(req("moonlight", "[1.21.1-3.8.0,1.21.1-3.9.0)"))),
                entry("amendments", "Amendments", "1.21-2.1.1",
                        List.of(req("moonlight", "[1.21.1-3.8.0,1.21.1-3.9.0)"))),
                entry("jade", "Jade", "15.1.0", List.of())
        );
        Map<String, List<ModUpdatePlanner.CandidateVersion>> versions = Map.of(
                "supplementaries", List.of(cand("supplementaries", "Supplementaries", "supp-17", "1.21.1-4.1.7")),
                "moonlight", List.of(cand("moonlight", "Moonlight Lib", "ml-96", "1.21.1-3.9.6")),
                // Amendments has NO version accepting Moonlight 3.9+
                "amendments", List.of(cand("amendments", "Amendments", "amend-11", "1.21-2.1.2")),
                "jade", List.of(cand("jade", "Jade", "jade-2", "15.2.0"))
        );
        Map<String, ModVersionRequirementsCache.Entry> reqs = Map.of(
                "supp-17", reqEntry("supplementaries", "1.21.1-4.1.7", req("moonlight", "[1.21.1-3.9.0,)")),
                "ml-96", reqEntry("moonlight", "1.21.1-3.9.6"),
                "amend-11", reqEntry("amendments", "1.21-2.1.2", req("moonlight", "[1.21.1-3.8.0,1.21.1-3.9.0)")),
                "jade-2", reqEntry("jade", "15.2.0")
        );

        ModUpdatePlanner.PackPlan plan = ModUpdatePlanner.planPack(
                installed, Map.of(), RUNTIME,
                List.of(versions.get("supplementaries").get(0), versions.get("jade").get(0)),
                mapSource(versions, reqs));

        ModUpdatePlanner.GroupPlan suppGroup = plan.groups().stream()
                .filter(g -> g.seedModIds().contains("supplementaries"))
                .findFirst().orElseThrow();
        assertEquals("blocked", suppGroup.status());
        assertNotNull(suppGroup.reason());
        assertTrue(suppGroup.reason().contains("Amendments"), suppGroup.reason());

        ModUpdatePlanner.GroupPlan jadeGroup = plan.groups().stream()
                .filter(g -> g.seedModIds().contains("jade"))
                .findFirst().orElseThrow();
        assertEquals("ready", jadeGroup.status());
    }

    @Test
    void cyclicUpdatesStopWithinTenRoundsInsteadOfLoopingForever() {
        List<ModJarMetadataReader.ModEntry> installed = List.of(
                entry("mod_a", "Mod A", "1.0", List.of(req("mod_b", "[1.0,2.0)"))),
                entry("mod_b", "Mod B", "1.0", List.of(req("mod_a", "[1.0,2.0)")))
        );
        // Updating mod_a -> 2.0 forces mod_b -> 2.0 which forces mod_a -> 3.0 which needs mod_b -> 3.0 ...
        List<ModUpdatePlanner.CandidateVersion> aVers = new java.util.ArrayList<>();
        List<ModUpdatePlanner.CandidateVersion> bVers = new java.util.ArrayList<>();
        Map<String, ModVersionRequirementsCache.Entry> reqs = new HashMap<>();
        for (int v = 14; v >= 2; v--) {
            String avId = "a-" + v;
            String bvId = "b-" + v;
            aVers.add(cand("mod_a", "Mod A", avId, v + ".0"));
            bVers.add(cand("mod_b", "Mod B", bvId, v + ".0"));
            reqs.put(avId, reqEntry("mod_a", v + ".0", req("mod_b", "[" + v + ".0," + (v + 1) + ".0)")));
            reqs.put(bvId, reqEntry("mod_b", v + ".0", req("mod_a", "[" + (v + 1) + ".0," + (v + 2) + ".0)")));
        }

        ModUpdatePlanner.SelectionPlan sel = ModUpdatePlanner.planSelection(
                installed, Map.of(), RUNTIME,
                List.of(aVers.get(aVers.size() - 1)),
                mapSource(Map.of("mod_a", aVers, "mod_b", bVers), reqs));

        assertFalse(sel.ok());
        assertEquals("blocked", sel.status());
        assertNotNull(sel.reason());
    }

    @Test
    void modrinthScanJobEndsWithGroupedUpdatePlanInOpsStore(@TempDir Path dir) throws Exception {
        Path modsDir = dir.resolve("mods");
        Files.createDirectories(modsDir);
        Path suppJar = modsDir.resolve("supplementaries-1.21.1-3.1.10.jar");
        Path mlJar = modsDir.resolve("moonlight-1.21.1-3.8.2.jar");
        writeJar(suppJar, toml("supplementaries", "Supplementaries", "1.21.1-3.1.10", "moonlight", "[1.21.1-3.8.0,)"));
        writeJar(mlJar, toml("moonlight", "Moonlight Lib", "1.21.1-3.8.2", null, null));

        byte[] remoteSuppJar = jarBytes(toml("supplementaries", "Supplementaries", "1.21.1-4.1.7", "moonlight", "[1.21.1-3.9.0,)"));
        byte[] remoteMlJar = jarBytes(toml("moonlight", "Moonlight Lib", "1.21.1-3.9.6", null, null));
        String suppOldSha = ModrinthLookupService.sha512Hex(suppJar);
        String mlOldSha = ModrinthLookupService.sha512Hex(mlJar);

        HttpServer cdn = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            cdn.createContext("/supp.jar", ex -> serveFull(ex, remoteSuppJar));
            cdn.createContext("/ml.jar", ex -> serveFull(ex, remoteMlJar));
            cdn.start();
            int port = cdn.getAddress().getPort();

            ModrinthLookupService.HttpTransport prevTransport = ModrinthLookupService.transportForTests;
            RemoteJarToml.RangeFetcher prevFetcher = RemoteJarToml.fetcherForTests;
            try {
                ModrinthLookupService.transportForTests = new ModrinthLookupService.HttpTransport() {
                    @Override
                    public String postJson(String url, String body) {
                        JsonObject map = new JsonObject();
                        map.add(suppOldSha, mrFileResp("proj-supp", "supp-old", "1.21.1-3.1.10"));
                        map.add(mlOldSha, mrFileResp("proj-ml", "ml-old", "1.21.1-3.8.2"));
                        return map.toString();
                    }

                    @Override
                    public String getJson(String url) {
                        if (url.contains("projects?")) {
                            JsonArray arr = new JsonArray();
                            arr.add(mrProject("proj-supp", "supplementaries", "Supplementaries"));
                            arr.add(mrProject("proj-ml", "moonlight", "Moonlight Lib"));
                            return arr.toString();
                        }
                        if (url.contains("/project/proj-supp/version")) {
                            JsonArray arr = new JsonArray();
                            arr.add(mrVersion("supp-417", "1.21.1-4.1.7", "http://127.0.0.1:" + port + "/supp.jar", "supplementaries-4.1.7.jar"));
                            return arr.toString();
                        }
                        if (url.contains("/project/proj-ml/version")) {
                            JsonArray arr = new JsonArray();
                            arr.add(mrVersion("ml-396", "1.21.1-3.9.6", "http://127.0.0.1:" + port + "/ml.jar", "moonlight-3.9.6.jar"));
                            return arr.toString();
                        }
                        return "[]";
                    }
                };
                RemoteJarToml.fetcherForTests = (uri, range) -> {
                    byte[] body = uri.getPath().endsWith("/supp.jar") ? remoteSuppJar : remoteMlJar;
                    return new RemoteJarToml.FetchResponse(200, null, body);
                };

                JsonOpsStore ops = new JsonOpsStore(dir.resolve("watchtower/ops-cache.json"), null);
                ReportConfig cfg = ReportConfig.builder()
                        .loader("neoforge")
                        .modrinthLookup(true)
                        .build();
                ModrinthScanJob.ScanResult res = ModrinthScanJob.run(
                        dir.toString(), cfg, null, ops, null,
                        dev.mcstatus.watchtower.core.rulebook.LimitResolver.bookOnly(
                                dev.mcstatus.watchtower.core.rulebook.RulebookService.builtin().current()));
                assertTrue(res.success(), res.message());

                JsonObject cache = ops.readDocument();
                JsonObject scan = cache.getAsJsonObject(OpsCacheSchema.MODRINTH_SCAN);
                assertNotNull(scan, "modrinth_scan must be written");
                assertTrue(scan.has("update_plan"), "update_plan must be saved in ops.modrinth_scan: " + scan);
                JsonObject plan = scan.getAsJsonObject("update_plan");
                JsonArray groups = plan.getAsJsonArray("groups");
                assertTrue(groups.size() >= 1);
                JsonObject g = groups.get(0).getAsJsonObject();
                assertEquals("ready", g.get("status").getAsString(), "groups=" + groups);
                assertEquals(2, g.getAsJsonArray("steps").size(),
                        "should group supplementaries + moonlight before any click: " + groups);

                JsonArray savedUpdates = scan.getAsJsonArray("updates");
                assertNotNull(savedUpdates, "modrinth_scan.updates must be written");
                assertTrue(savedUpdates.size() >= 2, "expected grouped updates in scan.updates: " + savedUpdates);
                for (JsonElement el : savedUpdates) {
                    JsonObject u = el.getAsJsonObject();
                    assertEquals(g.get("id").getAsString(), u.get("plan_group_id").getAsString(),
                            "ModSideScorer must not wipe plan_group_id: " + u);
                    assertEquals("ready", u.get("plan_status").getAsString(),
                            "ModSideScorer must not wipe plan_status: " + u);
                    assertEquals("caution", u.get("impact_verdict").getAsString(),
                            "ModSideScorer must not wipe impact_verdict: " + u);
                    assertEquals("update_together", u.get("impact_reason").getAsString(),
                            "ModSideScorer must not wipe impact_reason: " + u);
                    assertTrue(u.has("co_updates") && u.getAsJsonArray("co_updates").size() >= 1,
                            "ModSideScorer must not wipe co_updates: " + u);
                }
            } finally {
                ModrinthLookupService.transportForTests = prevTransport;
                RemoteJarToml.fetcherForTests = prevFetcher;
            }
        } finally {
            cdn.stop(0);
        }
    }

    @Test
    void candidateBundledJarInJarSatisfiesRequiredDependencyInImpactAnalyzer() {
        JsonArray mods = new JsonArray();
        JsonObject depOld = new JsonObject();
        depOld.addProperty("id", "deployer");
        depOld.addProperty("display_name", "Create: Deployer API");
        depOld.addProperty("version", "0.1.3");
        mods.add(depOld);

        JsonArray updates = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "deployer");
        row.addProperty("current_version", "0.1.3");
        row.addProperty("latest_compatible", "1.3.0");
        row.addProperty("compatible_version_id", "dep-130");
        updates.add(row);

        ModVersionRequirementsCache.Entry cached = new ModVersionRequirementsCache.Entry(
                "2026-12-18T00:00:00Z",
                "deployer",
                "1.3.0",
                "[1.21.1]",
                "[21.1.265,)",
                List.of(req("constants_manager", "[1.1.0,2.0.0)")),
                Map.of("constants_manager", "1.1.0"));

        JsonArray enriched = ModUpdateImpactAnalyzer.enrich(mods, updates, Map.of(), Map.of("dep-130", cached));
        JsonObject out = enriched.get(0).getAsJsonObject();
        assertEquals(0, out.getAsJsonArray("blockers").size(),
                "bundled constants_manager should satisfy requirement: " + out);
        assertNotEquals("break", out.get("impact_verdict").getAsString(), out.toString());
        assertTrue(out.has("bundled_deps"), "bundled_deps should be exposed on update row: " + out);
        assertEquals("constants_manager 1.1.0", out.getAsJsonArray("bundled_deps").get(0).getAsString());
    }

    @Test
    void applyPlanToUpdateRowsClearsGroupResolvedCoUpdateBlockers() {
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "deployer");
        row.addProperty("compatible_version_id", "dep-130");
        row.addProperty("impact_verdict", "break");
        row.addProperty("impact_summary", "Create: Extra Gauges won't accept 1.3.0");
        JsonArray blockers = new JsonArray();
        JsonObject blk = new JsonObject();
        blk.addProperty("mod_id", "create_extra_gauges");
        blk.addProperty("kind", "need_co_update");
        blk.addProperty("detail", "Depends on Deployer; candidate 1.3.0 is outside that range.");
        blockers.add(blk);
        row.add("blockers", blockers);
        JsonArray checks = new JsonArray();
        JsonObject chk = new JsonObject();
        chk.addProperty("id", "versions_in_range");
        chk.addProperty("state", "fail");
        chk.addProperty("detail", "Create: Extra Gauges doesn't accept 1.3.0.");
        checks.add(chk);
        row.add("impact_checks", checks);

        JsonArray updates = new JsonArray();
        updates.add(row);
        JsonArray mods = new JsonArray();

        ModUpdatePlanner.GroupPlan gp = new ModUpdatePlanner.GroupPlan(
                "grp-dep-eg",
                "ready",
                "Deployer + Create: Extra Gauges: update together",
                List.of("deployer"),
                List.of(
                        new ModUpdatePlanner.PlannedStep("deployer", "Deployer", "p-dep", "0.1.3", "1.3.0", "dep-130", "deployer-0.1.3.jar", false, List.of(), "You selected this update.", null),
                        new ModUpdatePlanner.PlannedStep("create_extra_gauges", "Create: Extra Gauges", "p-eg", "2.1.3", "2.4.0", "eg-240", "extragauges-2.1.3.jar", true, List.of("Deployer"), "Needs to update with Deployer", null)),
                null,
                List.of());
        ModUpdatePlanner.PackPlan plan = new ModUpdatePlanner.PackPlan(
                "2026-12-18T00:00:00Z",
                List.of(gp),
                Map.of("deployer", "grp-dep-eg", "create_extra_gauges", "grp-dep-eg"));

        ModUpdateScanPlanner.annotateUpdates(updates, plan, mods);

        assertEquals(0, row.getAsJsonArray("blockers").size(), "group-resolved blocker should be cleared");
        assertEquals("caution", row.get("impact_verdict").getAsString());
        assertEquals("update_together", row.get("impact_reason").getAsString());
        assertEquals("ok", row.getAsJsonArray("impact_checks").get(0).getAsJsonObject().get("state").getAsString());
    }

    @Test
    void annotateUpdatesClearsPeerBundledNeedInstallBlockersAcrossGroup() {
        JsonObject egRow = new JsonObject();
        egRow.addProperty("mod_id", "create_extra_gauges");
        egRow.addProperty("compatible_version_id", "eg-240");
        egRow.addProperty("impact_verdict", "break");
        egRow.addProperty("impact_summary", "This update needs constants_manager, and it is not installed.");
        JsonArray blockers = new JsonArray();
        JsonObject blk = new JsonObject();
        blk.addProperty("mod_id", "constants_manager");
        blk.addProperty("kind", "need_install");
        blk.addProperty("detail", "Required dependency is not installed.");
        blockers.add(blk);
        egRow.add("blockers", blockers);
        JsonArray checks = new JsonArray();
        JsonObject chk = new JsonObject();
        chk.addProperty("id", "deps_installed");
        chk.addProperty("state", "fail");
        chk.addProperty("detail", "Missing constants_manager.");
        checks.add(chk);
        egRow.add("impact_checks", checks);

        JsonArray updates = new JsonArray();
        updates.add(egRow);

        ModUpdatePlanner.GroupPlan gp = new ModUpdatePlanner.GroupPlan(
                "grp-dep-eg",
                "ready",
                "Deployer + Create: Extra Gauges: update together",
                List.of("deployer"),
                List.of(
                        new ModUpdatePlanner.PlannedStep("deployer", "Deployer", "p-dep", "0.1.3", "1.3.0", "dep-130", "deployer-0.1.3.jar", false, List.of(), "You selected this update.", null),
                        new ModUpdatePlanner.PlannedStep("create_extra_gauges", "Create: Extra Gauges", "p-eg", "2.1.3", "2.4.0", "eg-240", "extragauges-2.1.3.jar", true, List.of("Deployer"), "Needs to update with Deployer", null)),
                null,
                List.of());
        ModUpdatePlanner.PackPlan plan = new ModUpdatePlanner.PackPlan(
                "2026-12-18T00:00:00Z",
                List.of(gp),
                Map.of("deployer", "grp-dep-eg", "create_extra_gauges", "grp-dep-eg"));

        ModVersionRequirementsCache.Entry depEntry = new ModVersionRequirementsCache.Entry(
                "2026-12-18T00:00:00Z",
                "deployer",
                "1.3.0",
                "[1.21.1]",
                "[21.1.265,)",
                List.of(),
                Map.of("constants_manager", "1.1.0"));

        ModUpdateScanPlanner.annotateUpdates(updates, plan, new JsonArray(), Map.of("dep-130", depEntry));

        assertEquals(0, egRow.getAsJsonArray("blockers").size(), "peer-bundled blocker must be cleared: " + egRow);
        assertEquals("caution", egRow.get("impact_verdict").getAsString());
        assertEquals("update_together", egRow.get("impact_reason").getAsString());
        assertEquals("constants_manager 1.1.0 (in Deployer)",
                egRow.getAsJsonArray("bundled_deps").get(0).getAsString());
    }

    @Test
    void annotateUpdatesClearsBlockersAndBreakVerdictForBundledTogetherGroup() {
        JsonObject depRow = new JsonObject();
        depRow.addProperty("mod_id", "deployer");
        depRow.addProperty("compatible_version_id", "dep-130");
        depRow.addProperty("impact_verdict", "break");
        depRow.addProperty("impact_summary", "Create: Extra Gauges won't accept 1.3.0");
        JsonArray depBlockers = new JsonArray();
        JsonObject coBlk = new JsonObject();
        coBlk.addProperty("mod_id", "extra_gauges");
        coBlk.addProperty("kind", "need_co_update");
        coBlk.addProperty("detail", "Depends on Deployer.");
        depBlockers.add(coBlk);
        depRow.add("blockers", depBlockers);
        JsonArray depDependents = new JsonArray();
        JsonObject dependent = new JsonObject();
        dependent.addProperty("mod_id", "extra_gauges");
        dependent.addProperty("display_name", "Create: Extra Gauges");
        dependent.addProperty("in_range", "no");
        depDependents.add(dependent);
        depRow.add("dependents", depDependents);
        JsonArray depChecks = new JsonArray();
        JsonObject virChk = new JsonObject();
        virChk.addProperty("id", "versions_in_range");
        virChk.addProperty("state", "fail");
        virChk.addProperty("detail", "Create: Extra Gauges won't accept it.");
        depChecks.add(virChk);
        depRow.add("impact_checks", depChecks);

        JsonObject egRow = new JsonObject();
        egRow.addProperty("mod_id", "extra_gauges");
        egRow.addProperty("compatible_version_id", "eg-240");
        egRow.addProperty("impact_verdict", "break");
        egRow.addProperty("impact_summary", "This update needs constants_manager, and it is not installed.");
        JsonArray egBlockers = new JsonArray();
        JsonObject missingBlk = new JsonObject();
        missingBlk.addProperty("mod_id", "constants_manager");
        missingBlk.addProperty("kind", "need_install");
        missingBlk.addProperty("detail", "Required dependency is not installed.");
        egBlockers.add(missingBlk);
        egRow.add("blockers", egBlockers);
        JsonArray egChecks = new JsonArray();
        JsonObject depsChk = new JsonObject();
        depsChk.addProperty("id", "deps_installed");
        depsChk.addProperty("state", "warn");
        depsChk.addProperty("detail", "Missing constants_manager.");
        egChecks.add(depsChk);
        egRow.add("impact_checks", egChecks);

        JsonArray updates = new JsonArray();
        updates.add(depRow);
        updates.add(egRow);

        ModUpdatePlanner.GroupPlan gp = new ModUpdatePlanner.GroupPlan(
                "grp-dep-eg",
                "ready",
                "Deployer + Create: Extra Gauges: update together",
                List.of("deployer"),
                List.of(
                        new ModUpdatePlanner.PlannedStep("deployer", "Deployer", "p-dep", "0.1.3", "1.3.0", "dep-130", "deployer-0.1.3.jar", false, List.of(), "You selected this update.", null),
                        new ModUpdatePlanner.PlannedStep("extra_gauges", "Create: Extra Gauges", "p-eg", "2.1.3", "2.4.0", "eg-240", "extragauges-2.1.3.jar", true, List.of("Deployer"), "Needs to update with Deployer", null)),
                null,
                List.of());
        ModUpdatePlanner.PackPlan plan = new ModUpdatePlanner.PackPlan(
                "2026-12-19T00:00:00Z",
                List.of(gp),
                Map.of("deployer", "grp-dep-eg", "extra_gauges", "grp-dep-eg"));
        ModVersionRequirementsCache.Entry depEntry = new ModVersionRequirementsCache.Entry(
                "2026-12-19T00:00:00Z",
                "deployer",
                "1.3.0",
                "[1.21.1]",
                "[21.1.265,)",
                List.of(),
                Map.of("constants_manager", "1.1.0"));

        ModUpdateScanPlanner.annotateUpdates(updates, plan, new JsonArray(), Map.of("dep-130", depEntry));

        assertEquals(0, depRow.getAsJsonArray("blockers").size());
        assertEquals("caution", depRow.get("impact_verdict").getAsString());
        assertEquals("update_together", depRow.get("impact_reason").getAsString());
        assertEquals("yes", depRow.getAsJsonArray("dependents").get(0).getAsJsonObject().get("in_range").getAsString());
        assertEquals("ok", depRow.getAsJsonArray("impact_checks").get(0).getAsJsonObject().get("state").getAsString());

        assertEquals(0, egRow.getAsJsonArray("blockers").size());
        assertEquals("caution", egRow.get("impact_verdict").getAsString());
        assertEquals("update_together", egRow.get("impact_reason").getAsString());
        assertEquals("ok", egRow.getAsJsonArray("impact_checks").get(0).getAsJsonObject().get("state").getAsString());
        assertEquals("constants_manager 1.1.0 (in Deployer)",
                egRow.getAsJsonArray("bundled_deps").get(0).getAsString());
    }

    private static ModUpdatePlanner.CandidateSource mapSource(
            Map<String, List<ModUpdatePlanner.CandidateVersion>> versions,
            Map<String, ModVersionRequirementsCache.Entry> reqs) {
        return new ModUpdatePlanner.CandidateSource() {
            @Override
            public List<ModUpdatePlanner.CandidateVersion> versionsFor(String modId) {
                return versions.getOrDefault(modId.toLowerCase(java.util.Locale.ROOT), List.of());
            }

            @Override
            public Optional<ModVersionRequirementsCache.Entry> requirementsFor(ModUpdatePlanner.CandidateVersion c) {
                return Optional.ofNullable(reqs.get(c.versionId()));
            }
        };
    }

    private static ModJarMetadataReader.ModEntry entry(
            String id, String display, String version, List<ModJarMetadataReader.ModDependency> deps) {
        return new ModJarMetadataReader.ModEntry(id, version, display, null, null, null, deps, id + "-" + version + ".jar", false, null);
    }

    private static ModJarMetadataReader.ModDependency req(String target, String range) {
        return new ModJarMetadataReader.ModDependency(target, "required", true, "BOTH", range);
    }

    private static ModUpdatePlanner.CandidateVersion cand(String modId, String display, String verId, String verNum) {
        return new ModUpdatePlanner.CandidateVersion(modId, display, "proj-" + modId, verId, verNum,
                "https://cdn.modrinth.com/" + modId + ".jar", modId + "-" + verNum + ".jar", null, null);
    }

    private static ModVersionRequirementsCache.Entry reqEntry(
            String modId, String version, ModJarMetadataReader.ModDependency... deps) {
        return new ModVersionRequirementsCache.Entry("2026-12-18T00:00:00Z", modId, version, "[1.21.1]", "[21.1.0,)", List.of(deps));
    }

    private static String toml(String modId, String display, String version, String depId, String range) {
        StringBuilder sb = new StringBuilder();
        sb.append("[[mods]]\n");
        sb.append("modId=\"").append(modId).append("\"\n");
        sb.append("version=\"").append(version).append("\"\n");
        sb.append("displayName=\"").append(display).append("\"\n");
        if (depId != null) {
            sb.append("[[dependencies.").append(modId).append("]]\n");
            sb.append("modId=\"").append(depId).append("\"\n");
            sb.append("type=\"required\"\n");
            sb.append("versionRange=\"").append(range).append("\"\n");
        }
        return sb.toString();
    }

    private static void writeJar(Path p, String toml) throws IOException {
        Files.write(p, jarBytes(toml));
    }

    private static byte[] jarBytes(String toml) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            zos.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zos.write(toml.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return baos.toByteArray();
    }

    private static void serveFull(com.sun.net.httpserver.HttpExchange ex, byte[] bytes) throws IOException {
        ex.sendResponseHeaders(200, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static String sha1Hex(Path p) throws Exception {
        byte[] data = Files.readAllBytes(p);
        byte[] dig = java.security.MessageDigest.getInstance("SHA-1").digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : dig) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static JsonObject mrFileResp(String projectId, String versionId, String verNum) {
        JsonObject o = new JsonObject();
        o.addProperty("project_id", projectId);
        o.addProperty("id", versionId);
        o.addProperty("version_number", verNum);
        return o;
    }

    private static JsonObject mrProject(String id, String slug, String title) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("slug", slug);
        o.addProperty("title", title);
        o.addProperty("client_side", "required");
        o.addProperty("server_side", "required");
        return o;
    }

    private static JsonObject mrVersion(String id, String verNum, String url, String filename) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("version_number", verNum);
        o.addProperty("version_type", "release");
        JsonArray loaders = new JsonArray();
        loaders.add("neoforge");
        o.add("loaders", loaders);
        JsonObject file = new JsonObject();
        file.addProperty("primary", true);
        file.addProperty("url", url);
        file.addProperty("filename", filename);
        JsonObject hashes = new JsonObject();
        hashes.addProperty("sha512", "sha512-" + id);
        file.add("hashes", hashes);
        JsonArray files = new JsonArray();
        files.add(file);
        o.add("files", files);
        o.add("dependencies", new JsonArray());
        o.add("game_versions", new JsonArray());
        o.getAsJsonArray("game_versions").add("1.21.1");
        return o;
    }
}
