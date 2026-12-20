package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrashFixPlanTest {

    private static final Map<String, String> FAMILIES = CrashFixPlan.familyByKind(RulebookService.builtinBook());

    private static Path planFile() {
        Path p = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6 && p != null; i++, p = p.getParent()) {
            Path f = p.resolve("samples").resolve("rulebook-conformance").resolve("crash-plan.json");
            if (Files.isRegularFile(f)) {
                return f;
            }
        }
        throw new AssertionError("samples/rulebook-conformance/crash-plan.json was not found");
    }

    private static List<String> strings(JsonArray a) {
        List<String> out = new ArrayList<>();
        a.forEach(e -> out.add(e.getAsString()));
        return out;
    }

    private static JsonObject row(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    void everyRecordedCaseMatches() throws IOException {
        JsonObject doc = JsonParser.parseString(Files.readString(planFile(), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonArray rows = doc.getAsJsonArray("rows");
        assertEquals(123, rows.size(), "the record holds 123 rows; a re-record that drops rows must fail");
        for (JsonElement el : rows) {
            JsonObject row = el.getAsJsonObject().deepCopy();
            String id = row.get("id").getAsString();
            JsonObject expected = row.remove("expected").getAsJsonObject();
            JsonElement server = row.remove("server");
            JsonArray mods = row.remove("mods").getAsJsonArray();
            if (server != null && server.isJsonObject()) {
                boolean handWritten = id.startsWith("plan-");
                // Cases recorded from crash-words must match what the server says today. The plan-* extras carry hand-written words as input.
                JsonObject filled = row.deepCopy();
                CrashFixWords.fill(filled);
                for (Map.Entry<String, JsonElement> e : server.getAsJsonObject().entrySet()) {
                    if (handWritten) {
                        break;
                    }
                    if (e.getValue().isJsonNull()) {
                        assertTrue(!filled.has(e.getKey()), id + " " + e.getKey());
                    } else {
                        assertEquals(e.getValue(), filled.get(e.getKey()), id + " server " + e.getKey());
                    }
                }
                server.getAsJsonObject().entrySet().forEach(e -> {
                    if (!e.getValue().isJsonNull()) {
                        row.add(e.getKey(), e.getValue());
                    }
                });
            }
            JsonObject plan = CrashFixPlan.build(row, mods, FAMILIES);
            assertEquals(expected.get("family").getAsString(), plan.get("family").getAsString(), id + " family");
            assertEquals(expected.get("headline").getAsString(), plan.get("headline").getAsString(), id + " headline");
            assertEquals(strings(expected.getAsJsonArray("steps")), strings(plan.getAsJsonArray("steps")), id + " steps");
            assertEquals(expected.get("chip_label").getAsString(), plan.get("chip_label").getAsString(), id + " chip");
            assertEquals(expected.get("chip_tone").getAsString(), plan.get("chip_tone").getAsString(), id + " tone");
            assertEquals(strings(expected.getAsJsonArray("filters")), strings(plan.getAsJsonArray("filters")), id + " filters");
        }
    }

    @Test
    void mixinPartnerOutsideRange() {
        JsonObject r = row("{\"failure_kind\":\"mod_load_mixin_conflict\",\"primary_mod_id\":\"createaddition\"}");
        JsonArray mods = JsonParser.parseString("["
                + "{\"id\":\"createaddition\",\"version\":\"1.0.0\",\"dependencies\":[{\"mod_id\":\"create\",\"mandatory\":true,\"in_range\":\"no\"}]},"
                + "{\"id\":\"create\",\"version\":\"6.0.4\",\"modrinth_compatible_version_number\":\"6.0.8\"}]").getAsJsonArray();
        JsonObject plan = CrashFixPlan.build(r, mods, FAMILIES);
        assertEquals("Create Additions 1.0.0 conflicts with Create 6.0.4 — update Create Additions on Modrinth",
                plan.get("headline").getAsString());
        assertEquals(List.of(
                "Check Modrinth for a Create Additions build newer than 1.0.0 that matches your loader",
                "Then update Create from 6.0.4 to 6.0.8 to satisfy jar dependencies"),
                strings(plan.getAsJsonArray("steps")));
    }

    @Test
    void suspectModWithUnknownKindIsMod() {
        JsonObject plan = CrashFixPlan.build(row("{\"failure_kind\":\"some_new_kind\",\"suspect_mod_id\":\"sodium\"}"), null, FAMILIES);
        assertEquals("Mod", plan.get("chip_label").getAsString());
        assertEquals("warn", plan.get("chip_tone").getAsString());
        assertEquals(List.of("mod"), strings(plan.getAsJsonArray("filters")));
    }

    @Test
    void hostStepsAreAddedToMemoryCrashesOnly() {
        List<String> host = List.of("Raise the plan.", "Keep the heap lower.");
        JsonObject oom = CrashFixPlan.build(row("{\"failure_kind\":\"mod_runtime\",\"category\":\"OOM_heap\",\"fix_steps\":[\"Own step.\"]}"), null, FAMILIES, host);
        assertEquals(List.of("Own step.", "Raise the plan.", "Keep the heap lower."), strings(oom.getAsJsonArray("steps")));
        JsonObject mem = CrashFixPlan.build(row("{\"failure_kind\":\"host_resource\",\"category\":\"memory\",\"fix_steps\":[\"Own step.\"]}"), null, FAMILIES, host);
        assertTrue(strings(mem.getAsJsonArray("steps")).contains("Raise the plan."));
        JsonObject other = CrashFixPlan.build(row("{\"failure_kind\":\"mod_runtime\",\"category\":\"NPE\",\"fix_steps\":[\"Own step.\"]}"), null, FAMILIES, host);
        assertEquals(List.of("Own step."), strings(other.getAsJsonArray("steps")));
    }

    @Test
    void noHostStepsChangesNothing() {
        String json = "{\"failure_kind\":\"mod_runtime\",\"category\":\"OOM_heap\",\"fix_steps\":[\"Own step.\"]}";
        JsonObject plain = CrashFixPlan.build(row(json), null, FAMILIES);
        assertEquals(plain, CrashFixPlan.build(row(json), null, FAMILIES, null));
        assertEquals(plain, CrashFixPlan.build(row(json), null, FAMILIES, List.of()));
        JsonObject twice = CrashFixPlan.build(row(json), null, FAMILIES, List.of("Own step."));
        assertEquals(List.of("Own step."), strings(twice.getAsJsonArray("steps")), "a step already there is not added again");
    }

    @Test
    void fillTakesHostSteps() {
        JsonObject r = row("{\"failure_kind\":\"mod_runtime\",\"category\":\"OOM_native\",\"fix_steps\":[\"Own step.\"]}");
        CrashFixPlan.fill(r, null, FAMILIES, List.of("Raise the plan."));
        assertTrue(strings(r.getAsJsonObject("fix_plan").getAsJsonArray("steps")).contains("Raise the plan."));
    }

    private static List<String> planSteps(String rowJson, List<String> host) {
        JsonObject r = row(rowJson);
        CrashFixPlan.fill(r, null, FAMILIES, host);
        return strings(r.getAsJsonObject("fix_plan").getAsJsonArray("steps"));
    }

    @Test
    void heapAndNativeCardsEndWithTheHostLinesAfterTheirOwnSteps() {
        List<String> host = dev.mcstatus.watchtower.core.panel.HostMemorySteps.forHost(
                dev.mcstatus.watchtower.core.panel.HostChoices.resolve("shockbyte", null));
        for (String category : List.of("OOM_heap", "OOM_native", "memory")) {
            List<String> own = planSteps("{\"failure_kind\":\"mod_runtime\",\"category\":\"" + category
                    + "\",\"fix_steps\":[\"Own step.\"]}", null);
            List<String> with = planSteps("{\"failure_kind\":\"mod_runtime\",\"category\":\"" + category
                    + "\",\"fix_steps\":[\"Own step.\"]}", host);
            assertEquals(own, with.subList(0, own.size()), category);
            assertEquals(host, with.subList(own.size(), with.size()), category);
        }
    }

    @Test
    void metaspaceCardsNeverGetHostLines() {
        List<String> host = List.of("Memory comes with your Shockbyte plan.");
        for (String json : List.of(
                "{\"failure_kind\":\"mod_runtime\",\"category\":\"OOM_metaspace\"}",
                "{\"failure_kind\":\"mod_runtime\",\"category\":\"memory\",\"oom_kind\":\"metaspace\"}")) {
            assertEquals(planSteps(json, null), planSteps(json, host), json);
        }
    }

    @Test
    void anOwnMachineGetsNoHostLines() {
        List<String> self = dev.mcstatus.watchtower.core.panel.HostMemorySteps.forHost(
                dev.mcstatus.watchtower.core.panel.HostChoices.resolve("self", null));
        assertTrue(self.isEmpty());
        String json = "{\"failure_kind\":\"mod_runtime\",\"category\":\"OOM_heap\"}";
        assertEquals(planSteps(json, null), planSteps(json, self));
    }

    @Test
    void hostLinesAreDedupedOnNormalisedTextAndCapAtThreeOutsideTheCardCap() {
        String json = "{\"failure_kind\":\"mod_runtime\",\"category\":\"OOM_heap\",\"fix_steps\":[\"Own step.\"]}";
        List<String> base = planSteps(json, null);
        List<String> host = List.of("OWN STEP", "Line one.", "line  one", "Line two.", "Line three.", "Line four.");
        List<String> out = planSteps(json, host);
        assertEquals(base.size() + 3, out.size(), out.toString());
        assertEquals(List.of("Line one.", "Line two.", "Line three."), out.subList(base.size(), out.size()));
        assertEquals(1, out.stream().filter(s -> s.equals("Own step.")).count());
    }

    @Test
    void oomCategoryIsHost() {
        JsonObject plan = CrashFixPlan.build(row("{\"failure_kind\":\"mod_runtime\",\"category\":\"OOM_heap\"}"), null, FAMILIES);
        assertEquals("Host", plan.get("chip_label").getAsString());
        assertEquals("danger", plan.get("chip_tone").getAsString());
        assertEquals(List.of("mod", "host"), strings(plan.getAsJsonArray("filters")));
    }

    @Test
    void externalKillChipIsKilled() {
        JsonObject plan = CrashFixPlan.build(row("{\"failure_kind\":\"external_kill\"}"), null, FAMILIES);
        assertEquals("Killed", plan.get("chip_label").getAsString());
        assertEquals("danger", plan.get("chip_tone").getAsString());
        assertEquals(List.of("host"), strings(plan.getAsJsonArray("filters")));
    }

    @Test
    void watchdogIsHangOnly() {
        JsonObject plan = CrashFixPlan.build(row("{\"failure_kind\":\"watchdog\",\"category\":\"host_stall\"}"), null, FAMILIES);
        assertEquals("Hang", plan.get("chip_label").getAsString());
        assertEquals(List.of("hang"), strings(plan.getAsJsonArray("filters")));
    }

    private static final String CREATE_MODS =
            "[{\"id\":\"create\",\"version\":\"6.0.0\",\"modrinth_compatible_version_number\":\"6.0.1\"}]";

    private static JsonArray arr(String json) {
        return JsonParser.parseString(json).getAsJsonArray();
    }

    @Test
    void serverHeadlineUsed() {
        JsonObject plan = CrashFixPlan.build(row("{\"failure_kind\":\"watchdog\",\"plain_english\":\"Something else\","
                + "\"fix_headline\":\"Read the dump first\",\"fix_headline_first\":true}"), null, FAMILIES);
        assertEquals("Read the dump first", plan.get("headline").getAsString());
    }

    @Test
    void catalogueHeadlineStays() {
        JsonObject plan = CrashFixPlan.build(row("{\"failure_kind\":\"mod_load_mixin_conflict\",\"primary_mod_id\":\"create\","
                + "\"plain_english\":\"A mixin clashed\"}"), arr(CREATE_MODS), FAMILIES);
        assertEquals("Update Create from 6.0.0 to 6.0.1, then restart", plan.get("headline").getAsString());
    }

    @Test
    void mixinVersionBeatsServerHeadline() {
        JsonObject plan = CrashFixPlan.build(row("{\"failure_kind\":\"mod_load_mixin_conflict\",\"primary_mod_id\":\"create\","
                + "\"fix_headline\":\"Server headline that must lose\",\"fix_headline_first\":false}"), arr(CREATE_MODS), FAMILIES);
        assertEquals("Update Create from 6.0.0 to 6.0.1, then restart", plan.get("headline").getAsString());
        assertEquals(List.of("Update Create from 6.0.0 to 6.0.1 (Modrinth build for your loader)"),
                strings(plan.getAsJsonArray("steps")));
    }

    @Test
    void mixinHeadlineBeatsServerFirst() {
        // Marked first by the server, it still loses to the version headline.
        JsonObject plan = CrashFixPlan.build(row("{\"failure_kind\":\"mod_load_mixin_conflict\",\"primary_mod_id\":\"create\","
                + "\"fix_headline\":\"Server headline that must lose\",\"fix_headline_first\":true}"), arr(CREATE_MODS), FAMILIES);
        assertEquals("Update Create from 6.0.0 to 6.0.1, then restart", plan.get("headline").getAsString());
    }

    @Test
    void oldPackFallsBackToRawWords() {
        JsonObject plan = CrashFixPlan.build(
                row("{\"failure_kind\":\"mod_load_config\",\"fix_hints\":[\"Delete the config file\"]}"), null, FAMILIES);
        assertEquals("mod load config", plan.get("headline").getAsString());
        assertEquals(List.of("Delete the config file"), strings(plan.getAsJsonArray("steps")));
    }

    @Test
    void oldRowRawHintsBecomeSteps() {
        JsonObject plan = CrashFixPlan.build(row("{\"failure_kind\":\"mod_runtime\",\"primary_mod_id\":\"sodium\","
                + "\"mod_fix\":{\"mod_id\":\"sodium\",\"action_detail\":\"Open the sodium page\",\"fix\":\"Remove sodium for now\","
                + "\"install_hint\":\"Reinstall later\"},\"fix_hints\":[\"Delete the config file\",\"Restart twice\"]}"),
                null, FAMILIES);
        assertEquals(List.of("Open the sodium page", "Remove sodium for now", "Reinstall later",
                "Delete the config file", "Restart twice"), strings(plan.getAsJsonArray("steps")));
        JsonObject cause = CrashFixPlan.build(
                row("{\"failure_kind\":\"mod_runtime\",\"likely_cause\":\"A bad texture pack\"}"), null, FAMILIES);
        assertEquals(List.of("A bad texture pack"), strings(cause.getAsJsonArray("steps")));
    }

    /** An addon whose jar asks for create. Create is installed at 6.0.4 with 6.0.8 on offer; the addon has no target. */
    private static JsonObject addonPlan(String inRange) {
        String range = inRange == null ? "" : ",\"in_range\":\"" + inRange + "\"";
        JsonObject r = row("{\"failure_kind\":\"mod_load_mixin_conflict\",\"primary_mod_id\":\"createaddition\","
                + "\"mod_fix\":{\"mod_id\":\"createaddition\",\"action\":\"check\",\"related_mods\":[\"create\"]}}");
        JsonArray mods = arr("[{\"id\":\"createaddition\",\"version\":\"1.0.0\",\"dependencies\":"
                + "[{\"mod_id\":\"create\",\"mandatory\":true" + range + "}]},"
                + "{\"id\":\"create\",\"version\":\"6.0.4\",\"modrinth_compatible_version_number\":\"6.0.8\"}]");
        return CrashFixPlan.build(r, mods, FAMILIES);
    }

    private static boolean pullsPartner(JsonObject plan) {
        return strings(plan.getAsJsonArray("steps"))
                .contains("Then update Create from 6.0.4 to 6.0.8 to satisfy jar dependencies");
    }

    @Test
    void inRangeNoPullsThePartner() {
        assertTrue(pullsPartner(addonPlan("no")));
    }

    @Test
    void inRangeYesLeavesPartner() {
        assertFalse(pullsPartner(addonPlan("yes")));
    }

    @Test
    void inRangeUnknownLeavesPartner() {
        assertFalse(pullsPartner(addonPlan("unknown")));
    }

    @Test
    void inRangeMissingLeavesPartner() {
        // An old server sent no verdict: nothing is worked out from the version strings.
        assertFalse(pullsPartner(addonPlan(null)));
    }

    /** The primary has its own newer build, so a partner outside its range is not pulled in. Desk truth from the frozen copy. */
    @Test
    void primaryWithTargetLeavesOutOfRangePartner() {
        JsonObject r = row("{\"failure_kind\":\"mod_load_mixin_conflict\",\"primary_mod_id\":\"createaddition\","
                + "\"mod_fix\":{\"mod_id\":\"createaddition\",\"action\":\"check\",\"related_mods\":[\"create\"]}}");
        JsonArray mods = arr("[{\"id\":\"createaddition\",\"version\":\"1.0.0\",\"modrinth_compatible_version_number\":\"1.1.0\","
                + "\"dependencies\":[{\"mod_id\":\"create\",\"mandatory\":true,\"in_range\":\"no\"}]},"
                + "{\"id\":\"create\",\"version\":\"6.0.4\",\"modrinth_compatible_version_number\":\"6.0.8\"}]");
        JsonObject plan = CrashFixPlan.build(r, mods, FAMILIES);
        assertEquals("Update Create Additions 1.0.0 → 1.1.0 (mixin conflicts with Create 6.0.4)",
                plan.get("headline").getAsString());
        assertFalse(pullsPartner(plan));
        assertTrue(strings(plan.getAsJsonArray("steps")).contains(
                "Update Create Additions from 1.0.0 to 1.1.0 (Modrinth build for your loader)"));
    }
    @Test
    void noVerdictNoPartnerUpdate() {
        assertTrue(strings(addonPlan(null).getAsJsonArray("steps")).stream()
                .noneMatch(t -> t.contains("satisfy jar dependencies")));
    }

    @Test
    void pairUpdateOnMixinUpdatesPartner() {
        JsonObject r = row("{\"failure_kind\":\"mod_load_mixin_conflict\",\"primary_mod_id\":\"createaddition\","
                + "\"mod_fix\":{\"mod_id\":\"createaddition\",\"action\":\"pair_update\",\"related_mods\":[\"create\"]}}");
        JsonArray mods = arr("[{\"id\":\"createaddition\",\"version\":\"1.0.0\"},"
                + "{\"id\":\"create\",\"version\":\"6.0.4\",\"modrinth_compatible_version_number\":\"6.0.8\"}]");
        assertTrue(pullsPartner(CrashFixPlan.build(r, mods, FAMILIES)));
    }

    @Test
    void familyIsTheChipKey() {
        assertEquals("host", CrashFixPlan.build(
                row("{\"failure_kind\":\"mod_runtime\",\"category\":\"OOM_heap\"}"), null, FAMILIES).get("family").getAsString());
        assertEquals("killed", CrashFixPlan.build(
                row("{\"failure_kind\":\"external_kill\"}"), null, FAMILIES).get("family").getAsString());
        assertEquals("other", CrashFixPlan.build(
                row("{\"failure_kind\":\"unknown\"}"), null, FAMILIES).get("family").getAsString());
    }

    /** The facts crash summaries carry the plan: the second writer of fix_plan. */
    @Test
    void factsCrashSummariesCarryFixPlan() {
        JsonArray summaries = new JsonArray();
        summaries.add(row("{\"file\":\"crash-1.txt\",\"failure_kind\":\"watchdog\"}"));
        summaries.add(row("{\"file\":\"crash-2.txt\",\"failure_kind\":\"mod_runtime\",\"primary_mod_id\":\"sodium\"}"));
        JsonObject optional = new JsonObject();
        optional.add("crash_summaries", summaries);
        FactsBuilder.factCrashPlans(optional, FAMILIES);
        JsonObject first = summaries.get(0).getAsJsonObject().getAsJsonObject("fix_plan");
        assertEquals("Hang", first.get("chip_label").getAsString());
        assertEquals("hang", first.get("family").getAsString());
        JsonObject second = summaries.get(1).getAsJsonObject().getAsJsonObject("fix_plan");
        assertEquals("Mod", second.get("chip_label").getAsString());
        assertTrue(second.has("headline") && second.has("steps") && second.has("filters"));
    }

    /** The whole facts build writes it too, through the real step order. */
    @Test
    void builtFactsCarryFixPlanOnEveryCrashSummary() {
        JsonObject staging = new JsonObject();
        JsonObject mc = new JsonObject();
        JsonArray crashes = new JsonArray();
        JsonObject crash = new JsonObject();
        crash.addProperty("file", "crash-a.txt");
        crash.addProperty("time", "2020-01-01T00:00:00Z");
        crash.addProperty("summary", "test crash");
        crash.addProperty("exception", "java.lang.IllegalStateException: test");
        crashes.add(crash);
        mc.add("new_crash_reports", crashes);
        staging.add("minecraft", mc);
        JsonObject facts = FactsBuilder.buildFacts(staging,
                dev.mcstatus.watchtower.core.rulebook.LimitResolver.bookOnly(RulebookService.builtin().current()));
        JsonArray summaries = facts.getAsJsonObject("optional").getAsJsonArray("crash_summaries");
        assertTrue(summaries.size() > 0);
        for (JsonElement e : summaries) {
            JsonObject plan = e.getAsJsonObject().getAsJsonObject("fix_plan");
            assertTrue(plan != null && plan.has("chip_label"), "fix_plan on " + e);
        }
    }

    @Test
    void groupedMembersCarryFixPlan() {
        JsonArray rows = new JsonArray();
        JsonObject r = row("{\"file\":\"crash-1.txt\",\"failure_kind\":\"watchdog\",\"time\":\"2026-11-01T10:00:00Z\"}");
        CrashFixPlan.fill(r, null, FAMILIES);
        rows.add(r);
        JsonObject grouped = CrashFingerprintGrouper.group(rows, new JsonObject());
        JsonObject member = grouped.getAsJsonArray("groups").get(0).getAsJsonObject()
                .getAsJsonArray("members").get(0).getAsJsonObject();
        assertEquals("Hang", member.getAsJsonObject("fix_plan").get("chip_label").getAsString());
    }
}
