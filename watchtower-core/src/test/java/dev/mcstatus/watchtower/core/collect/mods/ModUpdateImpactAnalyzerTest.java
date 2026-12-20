package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ModUpdateImpactAnalyzerTest {

    @Test
    void needInstallBlockerEmitsProjectAndVersionIdsForInstallCta() {
        JsonArray mods = new JsonArray();
        mods.add(mod("create", "6.0.0", null));

        JsonArray updates = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "create");
        row.addProperty("latest_compatible", "6.0.1");
        updates.add(row);

        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("create", sideWithDeps("create",
                List.of(new ModrinthLookupService.VersionDependency(
                        "flywheelproj",
                        "flywheelVerAbc",
                        "required",
                        "Flywheel",
                        "flywheel"))));

        JsonArray enriched = ModUpdateImpactAnalyzer.enrich(mods, updates, byId);
        JsonObject blocker = enriched.get(0).getAsJsonObject()
                .getAsJsonArray("blockers").get(0).getAsJsonObject();

        assertEquals("need_install", blocker.get("kind").getAsString());
        assertEquals("Flywheel", blocker.get("display_name").getAsString());
        assertEquals("flywheel", blocker.get("mod_id").getAsString(),
                "mod_id should prefer Modrinth slug for Install CTA depModId");
        assertEquals("flywheelproj", blocker.get("project_id").getAsString());
        assertTrue(
                blocker.has("version_id") || blocker.has("modrinth_version_id"),
                "Install CTA needs version_id or modrinth_version_id");
        String versionId = blocker.has("version_id")
                ? blocker.get("version_id").getAsString()
                : blocker.get("modrinth_version_id").getAsString();
        assertEquals("flywheelVerAbc", versionId);
    }

    @Test
    void missingRequiredDependencyIsBreak() {
        JsonArray mods = new JsonArray();
        mods.add(mod("create", "6.0.0", null));

        JsonArray updates = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "create");
        row.addProperty("latest_compatible", "6.0.1");
        updates.add(row);

        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("create", sideWithDeps("create",
                List.of(new ModrinthLookupService.VersionDependency(
                        "flywheelproj", null, "required", "Flywheel", "flywheel"))));

        JsonArray enriched = ModUpdateImpactAnalyzer.enrich(mods, updates, byId);
        JsonObject out = enriched.get(0).getAsJsonObject();
        assertEquals("break", out.get("impact_verdict").getAsString());
        assertTrue(out.getAsJsonArray("blockers").size() >= 1);
        JsonObject blocker = out.getAsJsonArray("blockers").get(0).getAsJsonObject();
        assertEquals("need_install", blocker.get("kind").getAsString());
        assertEquals("Flywheel", blocker.get("display_name").getAsString());
        assertEquals("flywheel", blocker.get("mod_id").getAsString());
    }

    @Test
    void incompatibleInstalledIsBreak() {
        JsonArray mods = new JsonArray();
        mods.add(mod("create", "6.0.0", "proj-create"));
        JsonObject bad = mod("oldlib", "1.0", "proj-old");
        mods.add(bad);

        JsonArray updates = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "create");
        row.addProperty("latest_compatible", "6.0.1");
        updates.add(row);

        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("create", sideWithDeps("create",
                List.of(new ModrinthLookupService.VersionDependency("proj-old", null, "incompatible"))));
        byId.put("oldlib", new ModrinthLookupService.SideInfo(
                "proj-old", "oldlib", "unknown", "unknown", "Old", false));

        JsonArray enriched = ModUpdateImpactAnalyzer.enrich(mods, updates, byId);
        assertEquals("break", enriched.get(0).getAsJsonObject().get("impact_verdict").getAsString());
    }

    @Test
    void dependentRangeMismatchIsBreak() {
        JsonArray mods = new JsonArray();
        JsonObject create = mod("create", "6.0.0", "proj-create");
        mods.add(create);
        JsonObject addon = mod("createaddon", "1.0", null);
        JsonArray deps = new JsonArray();
        JsonObject dep = new JsonObject();
        dep.addProperty("modId", "create");
        dep.addProperty("mandatory", true);
        dep.addProperty("versionRange", "[6.0.0,6.0.0]");
        deps.add(dep);
        addon.add("dependencies", deps);
        mods.add(addon);

        JsonArray updates = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "create");
        row.addProperty("latest_compatible", "6.0.1");
        updates.add(row);

        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("create", sideWithDeps("create", List.of()));

        JsonArray enriched = ModUpdateImpactAnalyzer.enrich(mods, updates, byId);
        JsonObject out = enriched.get(0).getAsJsonObject();
        assertEquals("break", out.get("impact_verdict").getAsString());
        assertTrue(out.getAsJsonArray("blockers").size() >= 1);
    }

    @Test
    void noDepsAndNoSignalsIsUnknown() {
        JsonArray mods = new JsonArray();
        mods.add(mod("jei", "1.0", "proj-jei"));

        JsonArray updates = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "jei");
        row.addProperty("latest_compatible", "1.1");
        updates.add(row);

        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("jei", sideWithDeps("jei", List.of()));

        JsonArray enriched = ModUpdateImpactAnalyzer.enrich(mods, updates, byId);
        assertEquals("unknown", enriched.get(0).getAsJsonObject().get("impact_verdict").getAsString());
    }

    @Test
    void sameGraphSameWord() throws IOException {
        JsonObject doc = JsonParser.parseString(Files.readString(graphsFile(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertTrue(doc.get("synthetic").getAsBoolean());
        JsonArray cases = doc.getAsJsonArray("cases");
        assertTrue(cases.size() >= 12);
        for (JsonElement el : cases) {
            JsonObject c = el.getAsJsonObject();
            String id = c.get("id").getAsString();
            JsonObject in = c.getAsJsonObject("inputs");
            JsonObject exp = c.getAsJsonObject("expected");
            List<JsonObject> blockers = new ArrayList<>();
            for (JsonElement b : in.getAsJsonArray("blockers")) {
                blockers.add(b.getAsJsonObject());
            }
            List<JsonObject> coUpdates = new ArrayList<>();
            for (JsonElement u : in.getAsJsonArray("coUpdates")) {
                coUpdates.add(u.getAsJsonObject());
            }
            ModUpdateImpactAnalyzer.Verdict v = ModUpdateImpactAnalyzer.verdictFor(
                    blockers, coUpdates, in.get("dependents").getAsInt(),
                    in.get("hadModrinthDeps").getAsBoolean(), in.get("hadUnknown").getAsBoolean(),
                    in.get("hasRelated").getAsBoolean());
            assertEquals(exp.get("verdict").getAsString(), v.verdict(), id + " verdict");
            assertEquals(exp.get("confidence").getAsString(), v.confidence(), id + " confidence");
            assertEquals(exp.get("summary").getAsString(), v.summary(), id + " summary");
        }
    }

    private static Path graphsFile() {
        Path p = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6 && p != null; i++, p = p.getParent()) {
            Path f = p.resolve("samples").resolve("rulebook-conformance").resolve("update-impact-graphs.json");
            if (Files.isRegularFile(f)) {
                return f;
            }
        }
        fail("samples/rulebook-conformance/update-impact-graphs.json was not found above " + Path.of("").toAbsolutePath());
        return null;
    }

    /**
     * The Desk now trusts the server's impact words and re-fills a verdict only for a row with none of these three lists.
     * So every row the scan sends must carry all three, empty when there is nothing to say.
     */
    @Test
    void everyUpdateRowAlwaysCarriesBlockersCoUpdatesAndDependents() {
        JsonArray mods = new JsonArray();
        JsonObject lone = mod("lone", "1.0", null);
        lone.addProperty("modrinth_outdated", true);
        lone.addProperty("modrinth_compatible_version_number", "1.1");
        mods.add(lone);
        JsonArray updates = ModrinthLookupService.buildUpdatesSummary(mods);
        assertEquals(1, updates.size());

        JsonArray enriched = ModUpdateImpactAnalyzer.enrich(mods, updates, new HashMap<>());
        JsonObject row = enriched.get(0).getAsJsonObject();
        for (String key : List.of("blockers", "co_updates", "dependents")) {
            assertTrue(row.has(key) && row.get(key).isJsonArray(), key + " must always be sent");
            assertEquals(0, row.getAsJsonArray(key).size(), key + " is empty when there is nothing to list");
        }
        assertTrue(row.has("impact_verdict"));
    }

    /** A report after a scan rebuilds the rows; the briefing must be rebuilt with them, never missing or from an older list. */
    @Test
    void laterReportKeepsBriefingInStepWithRows() {
        JsonObject optional = new JsonObject();
        JsonArray mods = new JsonArray();
        JsonObject lone = mod("lone", "1.0", null);
        lone.addProperty("modrinth_outdated", true);
        lone.addProperty("modrinth_compatible_version_number", "1.1");
        mods.add(lone);
        optional.add("mods", mods);
        JsonObject stale = new JsonObject();
        stale.addProperty("lead", "40 newer jars");
        optional.add("update_briefing", stale);

        ModrinthLookupService.applyCrashSuspects(optional, new HashMap<>());

        JsonArray rows = optional.getAsJsonArray("modrinth_updates");
        assertEquals(1, rows.size());
        assertEquals(ModUpdateBriefing.build(rows, mods), optional.getAsJsonObject("update_briefing"));

        optional.remove("update_briefing");
        ModrinthLookupService.applyCrashSuspects(optional, new HashMap<>());
        assertTrue(optional.has("update_briefing"), "a report with no briefing gets one");
    }

    @Test
    void rowCarriesFingerprint() {
        JsonArray mods = new JsonArray();
        mods.add(mod("create", "6.0.0", null));
        JsonArray updates = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "create");
        row.addProperty("version_id", "abc");
        row.addProperty("latest_compatible", "6.0.1");
        updates.add(row);

        JsonArray enriched = ModUpdateImpactAnalyzer.enrich(mods, updates, new HashMap<>());
        JsonObject out = enriched.get(0).getAsJsonObject();

        assertEquals("unknown", out.get("impact_verdict").getAsString());
        assertEquals(
                dev.mcstatus.watchtower.core.collect.ModMutateImpactFingerprint.compute(
                        "create", "abc", out.get("impact_verdict").getAsString(),
                        out.get("impact_summary").getAsString(), "[]"),
                out.get("impact_fingerprint").getAsString());
        // Pinned for this row; it moves whenever the update wording (text.mods.impact.*) changes.
        assertEquals("ifp_f863ef58", out.get("impact_fingerprint").getAsString());
    }

    @Test
    void rowFingerprintPrefersTheCompatibleVersion() {
        JsonArray mods = new JsonArray();
        mods.add(mod("create", "6.0.0", null));
        JsonArray updates = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "create");
        row.addProperty("version_id", "installed");
        row.addProperty("compatible_version_id", "newer");
        updates.add(row);

        JsonObject out = ModUpdateImpactAnalyzer.enrich(mods, updates, new HashMap<>())
                .get(0).getAsJsonObject();
        assertEquals(
                dev.mcstatus.watchtower.core.collect.ModMutateImpactFingerprint.compute(
                        "create", "newer", out.get("impact_verdict").getAsString(),
                        out.get("impact_summary").getAsString(), "[]"),
                out.get("impact_fingerprint").getAsString());
    }

    @Test
    void identityMergeWorksTheFingerprintOutAgain() {
        JsonObject optional = new JsonObject();
        JsonArray mods = new JsonArray();
        JsonObject m = mod("create", "6.0.0", null);
        m.addProperty("modrinth_outdated", true);
        mods.add(m);
        optional.add("mods", mods);
        JsonArray prior = new JsonArray();
        JsonObject old = new JsonObject();
        old.addProperty("mod_id", "create");
        old.addProperty("impact_verdict", "safe");
        old.addProperty("impact_summary", "ok");
        old.add("blockers", new JsonArray());
        old.addProperty("impact_fingerprint", "ifp_stale");
        prior.add(old);
        optional.add("modrinth_updates", prior);

        ModrinthLookupService.applyCrashSuspects(optional, new HashMap<>());

        JsonObject row = optional.getAsJsonArray("modrinth_updates").get(0).getAsJsonObject();
        assertEquals("safe", row.get("impact_verdict").getAsString());
        assertEquals(
                dev.mcstatus.watchtower.core.collect.ModMutateImpactFingerprint.compute(
                        "create", ModUpdateImpactAnalyzer.candidateVersionId(row), "safe", "ok", "[]"),
                row.get("impact_fingerprint").getAsString());
    }

    private static JsonObject mod(String id, String version, String projectId) {
        JsonObject m = new JsonObject();
        m.addProperty("id", id);
        m.addProperty("version", version);
        if (projectId != null) {
            m.addProperty("modrinth_project_id", projectId);
        }
        return m;
    }

    private static ModrinthLookupService.SideInfo sideWithDeps(
            String slug,
            List<ModrinthLookupService.VersionDependency> deps) {
        return new ModrinthLookupService.SideInfo(
                "proj-" + slug, slug, "optional", "required", slug, false,
                "old", "1.0", true, "new", "2.0", "https://modrinth.com/mod/" + slug,
                null, null, null, null, null, null, deps);
    }

    // ---- A6: reason code, labels, checks ----

    private static JsonObject enrichOne(JsonArray mods, String modId, String candidate,
                                        ModrinthLookupService.SideInfo info) {
        JsonArray updates = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", modId);
        row.addProperty("latest_compatible", candidate);
        updates.add(row);
        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        if (info != null) {
            byId.put(modId, info);
        }
        return ModUpdateImpactAnalyzer.enrich(mods, updates, byId).get(0).getAsJsonObject();
    }

    private static JsonObject check(JsonObject row, String id) {
        for (JsonElement el : row.getAsJsonArray("impact_checks")) {
            if (id.equals(el.getAsJsonObject().get("id").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        return null;
    }

    private static JsonArray packWithAddon(String range, boolean mandatory) {
        JsonArray mods = new JsonArray();
        mods.add(mod("create", "6.0.0", "proj-create"));
        JsonObject addon = mod("createaddon", "1.0", null);
        addon.addProperty("display_name", "Create Addon");
        JsonArray deps = new JsonArray();
        JsonObject dep = new JsonObject();
        dep.addProperty("modId", "create");
        dep.addProperty("mandatory", mandatory);
        if (range != null) {
            dep.addProperty("versionRange", range);
        }
        deps.add(dep);
        addon.add("dependencies", deps);
        mods.add(addon);
        return mods;
    }

    @Test
    void fourNoDependencyCausesGetFourDifferentReasons() {
        JsonArray mods = new JsonArray();
        mods.add(mod("jei", "1.0", "proj-jei"));
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String state : new String[] {"none_listed", "fetch_failed", "unreadable", null}) {
            JsonObject out = enrichOne(mods, "jei", "1.1", sideWithDeps("jei", List.of()).withDependencyState(state));
            assertEquals("unknown", out.get("impact_verdict").getAsString());
            assertEquals("could_not_check", out.get("impact_reason").getAsString());
            assertEquals("Couldn't check", out.get("impact_label").getAsString());
            assertEquals(state == null ? "old_cache" : state, out.get("dependency_state").getAsString());
            assertFalse(out.get("impact_summary").getAsString().contains("No dependency metadata"));
            assertTrue(seen.add(out.get("impact_summary").getAsString()), "each cause has its own sentence");
        }
        JsonObject noInfo = enrichOne(mods, "jei", "1.1", null);
        assertEquals("not_checked", noInfo.get("dependency_state").getAsString());
    }

    @Test
    void missingRequiredModSaysNeedsAnotherMod() {
        JsonArray mods = new JsonArray();
        mods.add(mod("create", "6.0.0", null));
        JsonObject out = enrichOne(mods, "create", "6.0.1", sideWithDeps("create",
                List.of(new ModrinthLookupService.VersionDependency("fwproj", null, "required", "Flywheel", "flywheel")))
                .withDependencyState("listed"));
        assertEquals("needs_mod", out.get("impact_reason").getAsString());
        assertEquals("Needs another mod", out.get("impact_label").getAsString());
        assertTrue(out.get("impact_summary").getAsString().contains("Flywheel"));
        assertEquals("fail", check(out, "deps_installed").get("state").getAsString());
        assertTrue(check(out, "deps_installed").get("detail").getAsString().contains("Flywheel"));
        assertEquals("ok", check(out, "dep_data").get("state").getAsString());
    }

    @Test
    void outOfRangeDependentSaysUpdateTogetherAndKeepsItsRange() {
        JsonArray mods = packWithAddon("[6.0.0,6.0.0]", true);
        JsonObject out = enrichOne(mods, "create", "6.0.1", sideWithDeps("create", List.of()).withDependencyState("none_listed"));
        assertEquals("break", out.get("impact_verdict").getAsString());
        assertEquals("update_together", out.get("impact_reason").getAsString());
        assertEquals("Update together", out.get("impact_label").getAsString());
        JsonObject dependent = out.getAsJsonArray("dependents").get(0).getAsJsonObject();
        assertEquals("no", dependent.get("in_range").getAsString());
        assertEquals("[6.0.0,6.0.0]", dependent.get("range").getAsString());
        assertEquals("fail", check(out, "versions_in_range").get("state").getAsString());
    }

    @Test
    void dependentWithoutListSaysOtherModsRelyOnIt() {
        JsonArray mods = packWithAddon(null, true);
        JsonObject out = enrichOne(mods, "create", "6.0.1", sideWithDeps("create", List.of()).withDependencyState("none_listed"));
        assertEquals("caution", out.get("impact_verdict").getAsString());
        assertEquals("others_rely", out.get("impact_reason").getAsString());
        assertEquals("Other mods rely on it", out.get("impact_label").getAsString());
        assertTrue(out.get("impact_summary").getAsString().contains("Create Addon"));
        assertEquals("warn", check(out, "dependents").get("state").getAsString());
        assertEquals("warn", check(out, "dep_data").get("state").getAsString());
    }

    @Test
    void unreadableRangeIsListedAsInconclusive() {
        JsonArray mods = packWithAddon("totally-not-a-range!!", true);
        JsonObject out = enrichOne(mods, "create", "6.0.1", sideWithDeps("create",
                List.of(new ModrinthLookupService.VersionDependency("other", null, "optional"))).withDependencyState("listed"));
        assertEquals("caution", out.get("impact_verdict").getAsString());
        assertEquals("could_not_check", out.get("impact_reason").getAsString());
        JsonArray inconclusive = out.getAsJsonArray("impact_inconclusive");
        assertEquals(1, inconclusive.size());
        assertEquals("createaddon", inconclusive.get(0).getAsJsonObject().get("mod_id").getAsString());
        assertTrue(inconclusive.get(0).getAsJsonObject().get("why").getAsString().contains("could not be read"));
        assertEquals("unknown", check(out, "versions_in_range").get("state").getAsString());
        assertEquals("unknown", out.getAsJsonArray("dependents").get(0).getAsJsonObject().get("in_range").getAsString());
    }

    @Test
    void safeUpdateHasClearReasonAndAllChecksOk() {
        JsonArray mods = packWithAddon("[6.0,)", true);
        JsonObject out = enrichOne(mods, "create", "6.0.1", sideWithDeps("create",
                List.of(new ModrinthLookupService.VersionDependency("other", null, "optional"))).withDependencyState("listed"));
        assertEquals("safe", out.get("impact_verdict").getAsString());
        assertEquals("clear", out.get("impact_reason").getAsString());
        assertEquals("ok", check(out, "versions_in_range").get("state").getAsString());
        assertEquals("yes", out.getAsJsonArray("dependents").get(0).getAsJsonObject().get("in_range").getAsString());
        assertTrue(out.get("confidence_why").getAsString().length() > 10);
    }

    @Test
    void everyRowCarriesReasonChecksAndInconclusiveLists() {
        JsonArray mods = new JsonArray();
        JsonObject lone = mod("lone", "1.0", null);
        lone.addProperty("modrinth_outdated", true);
        lone.addProperty("modrinth_compatible_version_number", "1.1");
        mods.add(lone);
        JsonObject out = ModUpdateImpactAnalyzer.enrich(mods, ModrinthLookupService.buildUpdatesSummary(mods), new HashMap<>())
                .get(0).getAsJsonObject();
        assertTrue(out.has("impact_reason") && out.has("impact_label") && out.has("dependency_state"));
        assertTrue(out.get("impact_checks").isJsonArray() && out.getAsJsonArray("impact_checks").size() >= 5);
        assertTrue(out.get("impact_inconclusive").isJsonArray());
        assertTrue(out.has("confidence_why"));
    }

    // ---- Stage 2.2: cached TOML requirements & exact Modrinth version_id dependencies ----

    @Test
    void cachedTomlRequirementGroupsModWithAvailableLibraryUpdateAsUpdateTogether() {
        JsonArray mods = new JsonArray();
        JsonObject consumer = mod("consumer", "1.0.0", "proj-cons");
        consumer.addProperty("display_name", "Consumer Mod");
        mods.add(consumer);
        JsonObject lib = mod("coollib", "1.0.0", "proj-lib");
        lib.addProperty("display_name", "Cool Lib");
        mods.add(lib);

        JsonArray updates = new JsonArray();
        JsonObject consRow = new JsonObject();
        consRow.addProperty("mod_id", "consumer");
        consRow.addProperty("latest_compatible", "2.0.0");
        consRow.addProperty("compatible_version_id", "ver-cons-2");
        updates.add(consRow);

        JsonObject libRow = new JsonObject();
        libRow.addProperty("mod_id", "coollib");
        libRow.addProperty("latest_compatible", "2.1.0");
        libRow.addProperty("compatible_version_id", "ver-lib-21");
        updates.add(libRow);

        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("consumer", sideWithDeps("consumer", List.of()).withDependencyState("none_listed"));
        byId.put("coollib", sideWithDeps("coollib", List.of()).withDependencyState("none_listed"));

        Map<String, ModVersionRequirementsCache.Entry> reqCache = Map.of(
                "ver-cons-2",
                new ModVersionRequirementsCache.Entry(
                        "2026-12-17T00:00:00Z",
                        "consumer",
                        "2.0.0",
                        "[1.21.1]",
                        "[21.1,)",
                        List.of(
                                new ModJarMetadataReader.ModDependency("minecraft", "required", true, "BOTH", "[1.21.1]"),
                                new ModJarMetadataReader.ModDependency("neoforge", "required", true, "BOTH", "[21.1,)"),
                                new ModJarMetadataReader.ModDependency("jei", "optional", false, "CLIENT", "[19.0,)"),
                                new ModJarMetadataReader.ModDependency("coollib", "required", true, "BOTH", "[2.0.0,)"))));

        JsonArray enriched = ModUpdateImpactAnalyzer.enrich(mods, updates, byId, reqCache);
        JsonObject out = enriched.get(0).getAsJsonObject();

        assertEquals("caution", out.get("impact_verdict").getAsString(), "never safe alone when library co-update needed");
        assertEquals("update_together", out.get("impact_reason").getAsString());
        assertEquals("Update together", out.get("impact_label").getAsString());
        assertTrue(out.get("impact_summary").getAsString().contains("Cool Lib"));
        assertEquals(0, out.getAsJsonArray("blockers").size());

        JsonArray coUpdates = out.getAsJsonArray("co_updates");
        assertEquals(1, coUpdates.size());
        JsonObject co = coUpdates.get(0).getAsJsonObject();
        assertEquals("coollib", co.get("mod_id").getAsString());
        assertEquals("needed_by_new_version", co.get("reason").getAsString());
        assertEquals("[2.0.0,)", co.get("required_range").getAsString());
        assertEquals("1.0.0", co.get("current_version").getAsString());
        assertEquals("2.1.0", co.get("target_version").getAsString());
        assertEquals("ver-lib-21", co.get("target_version_id").getAsString());
        assertEquals("proj-lib", co.get("project_id").getAsString());
        assertTrue(co.get("why").getAsString().contains("Consumer Mod 2.0.0 needs Cool Lib 2.0.0 or newer"));
    }

    @Test
    void cachedTomlRequirementWithoutCompatibleUpdateAndConflictEmitBreakBlockers() {
        JsonArray mods = new JsonArray();
        mods.add(mod("consumer", "1.0.0", "proj-cons"));
        mods.add(mod("coollib", "1.0.0", "proj-lib"));
        mods.add(mod("badmod", "1.2.0", "proj-bad"));

        JsonArray updates = new JsonArray();
        JsonObject consRow = new JsonObject();
        consRow.addProperty("mod_id", "consumer");
        consRow.addProperty("latest_compatible", "2.0.0");
        consRow.addProperty("compatible_version_id", "ver-cons-2");
        updates.add(consRow);

        Map<String, ModVersionRequirementsCache.Entry> reqCache = Map.of(
                "ver-cons-2",
                new ModVersionRequirementsCache.Entry(
                        "2026-12-17T00:00:00Z",
                        "consumer",
                        "2.0.0",
                        null,
                        null,
                        List.of(
                                new ModJarMetadataReader.ModDependency("coollib", "required", true, "BOTH", "[2.0.0,)"),
                                new ModJarMetadataReader.ModDependency("missinglib", "required", true, "BOTH", "[1.0,)"),
                                new ModJarMetadataReader.ModDependency("badmod", "incompatible", false, "BOTH", "[1.0,2.0)"))));

        JsonObject out = ModUpdateImpactAnalyzer.enrich(mods, updates, Map.of(), reqCache)
                .get(0).getAsJsonObject();

        assertEquals("break", out.get("impact_verdict").getAsString());
        assertEquals("needs_mod", out.get("impact_reason").getAsString());
        JsonArray blockers = out.getAsJsonArray("blockers");
        assertEquals(3, blockers.size());
        assertEquals("need_newer_library", blockers.get(0).getAsJsonObject().get("kind").getAsString());
        assertEquals("coollib", blockers.get(0).getAsJsonObject().get("mod_id").getAsString());
        assertEquals("[2.0.0,)", blockers.get(0).getAsJsonObject().get("required_range").getAsString());
        assertEquals("1.0.0", blockers.get(0).getAsJsonObject().get("installed_version").getAsString());
        assertEquals("need_install", blockers.get(1).getAsJsonObject().get("kind").getAsString());
        assertEquals("conflict", blockers.get(2).getAsJsonObject().get("kind").getAsString());
    }

    @Test
    void modrinthExactVersionIdDependencyDetectsCoUpdateOrBlockerOrSatisfied() {
        JsonArray mods = new JsonArray();
        mods.add(mod("consumer", "1.0.0", "proj-cons"));
        JsonObject lib = mod("coollib", "1.0.0", "proj-lib");
        lib.addProperty("modrinth_version_id", "ver-lib-1");
        mods.add(lib);

        JsonArray updates = new JsonArray();
        JsonObject consRow = new JsonObject();
        consRow.addProperty("mod_id", "consumer");
        consRow.addProperty("latest_compatible", "2.0.0");
        consRow.addProperty("compatible_version_id", "ver-cons-2");
        updates.add(consRow);
        JsonObject libRow = new JsonObject();
        libRow.addProperty("mod_id", "coollib");
        libRow.addProperty("latest_compatible", "2.0.0");
        libRow.addProperty("compatible_version_id", "ver-lib-2");
        updates.add(libRow);

        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("consumer", sideWithDeps("consumer", List.of(
                new ModrinthLookupService.VersionDependency(
                        "proj-lib", "ver-lib-2", "required", "Cool Lib", "coollib", "2.0.0")))
                .withDependencyState("listed"));

        // Case 1: installed 1.0.0 < 2.0.0, update to ver-lib-2 available -> update_together
        JsonObject paired = ModUpdateImpactAnalyzer.enrich(mods, updates, byId, Map.of())
                .get(0).getAsJsonObject();
        assertEquals("caution", paired.get("impact_verdict").getAsString());
        assertEquals("update_together", paired.get("impact_reason").getAsString());
        assertEquals("needed_by_new_version",
                paired.getAsJsonArray("co_updates").get(0).getAsJsonObject().get("reason").getAsString());

        // Case 2: no library update available -> need_newer_library break
        JsonArray onlyConsumer = new JsonArray();
        onlyConsumer.add(consRow.deepCopy());
        JsonObject blocked = ModUpdateImpactAnalyzer.enrich(mods, onlyConsumer, byId, Map.of())
                .get(0).getAsJsonObject();
        assertEquals("break", blocked.get("impact_verdict").getAsString());
        assertEquals("need_newer_library",
                blocked.getAsJsonArray("blockers").get(0).getAsJsonObject().get("kind").getAsString());

        // Case 3: installed already has ver-lib-2 -> safe
        lib.addProperty("version", "2.0.0");
        lib.addProperty("modrinth_version_id", "ver-lib-2");
        JsonObject ok = ModUpdateImpactAnalyzer.enrich(mods, onlyConsumer, byId, Map.of())
                .get(0).getAsJsonObject();
        assertEquals("safe", ok.get("impact_verdict").getAsString());
    }
}
