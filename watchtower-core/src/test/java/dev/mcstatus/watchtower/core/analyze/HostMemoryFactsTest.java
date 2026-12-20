package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.panel.HostMemorySteps;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import org.junit.jupiter.api.Test;

class HostMemoryFactsTest {

    private static final String NAME = "report.host.memory_steps";

    @Test
    void oomBagCarriesTheStepsForTheSetupInTheMeta() {
        JsonObject meta = new JsonObject();
        meta.addProperty("host_id", "shockbyte");
        meta.addProperty("host_kind", "host");
        meta.addProperty("host_name", "Shockbyte");
        Facts bag = FactsBuilder.oomReportBag("heap", meta);
        String steps = String.valueOf(bag.get(NAME).orElseThrow());
        assertEquals(HostMemorySteps.joined("shockbyte", "host", "Shockbyte"), steps);
        assertTrue(steps.startsWith("Memory comes with your Shockbyte plan"));
    }

    @Test
    void aReportWithNoSetupGetsTheUnknownStepsNeverBlank() {
        for (Facts bag : new Facts[] {
                FactsBuilder.oomReportBag(null, new JsonObject()),
                FactsBuilder.oomReportBag("native", null)}) {
            String steps = String.valueOf(bag.get(NAME).orElseThrow());
            assertFalse(steps.isBlank());
            assertEquals(HostMemorySteps.joined(null), steps);
            assertFalse(steps.contains("{"));
        }
    }

    private static final String[] OOM_IDS = {"issue.memory.oom", "issue.memory.oom-heap", "issue.memory.oom-native"};

    @Test
    void reportOomRowsEndWithTheHostStepsWithoutRepeats() {
        String steps = HostMemorySteps.joined("pterodactyl", "panel", "Pterodactyl");
        java.util.List<String> lines = java.util.List.of(steps.split("\\R"));
        for (String id : OOM_IDS) {
            java.util.List<String> base = FactsBuilder.actions(id);
            java.util.List<String> with = FactsBuilder.actions(id, steps);
            assertEquals(base, with.subList(0, base.size()), id);
            assertEquals(lines, with.subList(base.size(), with.size()), id);
            // Asking again with steps the row already holds adds nothing.
            assertEquals(with.size(), java.util.stream.Stream.concat(base.stream(), lines.stream()).distinct().count(), id);
        }
        // Metaspace never gets the host lines, whatever the setup.
        assertEquals(FactsBuilder.actions("issue.memory.oom-metaspace"), FactsBuilder.actions("issue.memory.oom-metaspace", steps));
        // A server on the owner's own machine has no lines, so nothing is added.
        assertEquals(FactsBuilder.actions("issue.memory.oom-native"),
                FactsBuilder.actions("issue.memory.oom-native", HostMemorySteps.joined("self", "none", "")));
        // Other rows, and no steps, change nothing.
        assertEquals(FactsBuilder.actions("issue.disk.high"), FactsBuilder.actions("issue.disk.high", steps));
        assertEquals(FactsBuilder.actions("issue.memory.oom"), FactsBuilder.actions("issue.memory.oom", null));
        assertEquals(FactsBuilder.actions("issue.memory.oom"), FactsBuilder.actions("issue.memory.oom", "  "));
    }

    @Test
    void theBriefOomActionsNameTheSetupFromTheMeta() {
        JsonObject facts = new JsonObject();
        JsonObject meta = new JsonObject();
        meta.addProperty("hostname", "h");
        meta.addProperty("host_id", "shockbyte");
        meta.addProperty("host_kind", "host");
        meta.addProperty("host_name", "Shockbyte");
        facts.add("meta", meta);
        JsonObject health = new JsonObject();
        health.addProperty("status", "warning");
        health.addProperty("current_status", "ok");
        health.addProperty("java_running", true);
        facts.add("health", health);
        JsonArray issues = new JsonArray();
        JsonObject i = new JsonObject();
        i.addProperty("id", "issue.memory.oom-heap");
        i.addProperty("severity", "critical");
        i.addProperty("message", "Out of memory");
        issues.add(i);
        facts.add("issues", issues);
        facts.add("events", new JsonArray());
        String brief = dev.mcstatus.watchtower.core.brief.BriefWriter.writeBrief(facts);
        assertTrue(brief.contains("Memory comes with your Shockbyte plan"), brief);
    }

    @Test
    void factsCrashPlansUseTheMetaSetupForMemoryCrashesOnly() {
        JsonObject meta = new JsonObject();
        meta.addProperty("host_id", "self");
        meta.addProperty("host_kind", "none");
        meta.addProperty("host_name", "No panel (start script or service)");
        JsonArray summaries = new JsonArray();
        JsonObject oom = new JsonObject();
        oom.addProperty("file", "crash-1.txt");
        oom.addProperty("failure_kind", "mod_runtime");
        oom.addProperty("category", "OOM_heap");
        JsonObject other = new JsonObject();
        other.addProperty("file", "crash-2.txt");
        other.addProperty("failure_kind", "mod_runtime");
        other.addProperty("category", "MOD_LOAD");
        summaries.add(oom);
        summaries.add(other);
        JsonObject optional = new JsonObject();
        optional.add("crash_summaries", summaries);
        FactsBuilder.factCrashPlans(optional, java.util.Map.of(), meta);
        // The own machine gets no lines on any plan.
        assertFalse(oom.getAsJsonObject("fix_plan").getAsJsonArray("steps").toString().contains("WatchTower could not tell"));
        meta.addProperty("host_id", "shockbyte");
        meta.addProperty("host_kind", "host");
        meta.addProperty("host_name", "Shockbyte");
        String selfFirst = HostMemorySteps.forHost(HostMemorySteps.resolvedOf("shockbyte", "host", "x")).get(0);
        FactsBuilder.factCrashPlans(optional, java.util.Map.of(), meta);
        assertTrue(oom.getAsJsonObject("fix_plan").getAsJsonArray("steps").toString().contains(selfFirst));
        assertFalse(other.getAsJsonObject("fix_plan").getAsJsonArray("steps").toString().contains(selfFirst));
        // A report that names no setup leaves the plans as they were.
        JsonObject plain = new JsonObject();
        plain.addProperty("file", "crash-3.txt");
        plain.addProperty("failure_kind", "mod_runtime");
        plain.addProperty("category", "OOM_heap");
        JsonArray s2 = new JsonArray();
        s2.add(plain);
        JsonObject opt2 = new JsonObject();
        opt2.add("crash_summaries", s2);
        FactsBuilder.factCrashPlans(opt2, java.util.Map.of(), new JsonObject());
        assertFalse(plain.getAsJsonObject("fix_plan").getAsJsonArray("steps").toString().contains(selfFirst));
    }
}
