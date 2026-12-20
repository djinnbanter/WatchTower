package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.JvmFlagsClassifier;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Reproduced the pasted-flag defect, which is now fixed. */
class FlagPasteTest {

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    private static JsonObject gcBoundInput(int javaMajor) {
        JsonObject in = new JsonObject();
        in.addProperty("heap_pressure_pct", 50);
        in.addProperty("gc_pause_pct_of_wall", 15);
        in.addProperty("mspt", 40);
        in.addProperty("flags_profile", JvmFlagsClassifier.PROFILE_AIKARS);
        in.addProperty("java_major", javaMajor);
        in.addProperty("xms_equals_xmx", true);
        in.addProperty("large_heap_overrides_ok", true);
        in.addProperty("xmx_gb", 16);
        in.addProperty("pause_source", "delta");
        return in;
    }

    @Test
    void zgenerationalOnlyBelow23() {
        JsonObject java21 = GcAdvisor.evaluate(gcBoundInput(21), limits());
        assertTrue(java21.get("optional_zgc_flags").getAsString().contains("-XX:+ZGenerational"),
                "JDK 21 keeps the flag: " + java21.get("optional_zgc_flags"));
        for (int major : new int[]{23, 24, 25}) {
            JsonObject r = GcAdvisor.evaluate(gcBoundInput(major), limits());
            String paste = r.has("optional_zgc_flags") && !r.get("optional_zgc_flags").isJsonNull()
                    ? r.get("optional_zgc_flags").getAsString() : "";
            assertFalse(paste.contains("ZGenerational"), "java " + major + " paste: " + paste);
            assertFalse(r.get("advice").getAsString().contains("ZGenerational"),
                    "java " + major + " advice: " + r.get("advice"));
        }
    }

    private static String paste(int major) {
        JsonObject r = GcAdvisor.evaluate(gcBoundInput(major), limits());
        assertTrue(r.has("optional_zgc_flags"), "java " + major + " has no ZGC paste: " + r);
        return r.get("optional_zgc_flags").getAsString();
    }

    @Test
    void jdk22KeepsTheFlag() {
        assertEquals("-Xms16G -Xmx16G -XX:+UseZGC -XX:+ZGenerational", paste(22));
        assertTrue(GcAdvisor.evaluate(gcBoundInput(22), limits()).get("advice").getAsString()
                .contains("-XX:+ZGenerational"));
    }

    @Test
    void jdk23DropsTheFlagButKeepsZgc() {
        assertEquals("-Xms16G -Xmx16G -XX:+UseZGC", paste(23));
        String advice = GcAdvisor.evaluate(gcBoundInput(23), limits()).get("advice").getAsString();
        assertTrue(advice.contains("-XX:+UseZGC"), advice);
        assertFalse(advice.contains("ZGenerational"), advice);
    }

    @Test
    void jdk25DropsTheFlagButKeepsZgc() {
        assertEquals("-Xms16G -Xmx16G -XX:+UseZGC", paste(25));
    }

    @Test
    void zgenerationalLimitIsTheOnlyCutoff() {
        LimitResolver wide = LimitResolver.bookOnly(RulebookService.builtin().current());
        assertEquals(22.0, wide.value("limit.gc.zgenerational_max_java"));
    }

    /** The rule path and the frozen matrix paste the same thing on every Java version, known or not. */
    @Test
    void ruleAndFrozenAgreeOnTheFlagAcrossJavaVersions() {
        for (int java : new int[]{17, 21, 22, 23, 25, -1}) {
            for (String profile : List.of(JvmFlagsClassifier.PROFILE_AIKARS, JvmFlagsClassifier.PROFILE_G1_BASIC,
                    JvmFlagsClassifier.PROFILE_G1_BRUCE, JvmFlagsClassifier.PROFILE_DEFAULT)) {
                for (double xmx : new double[]{8, 16, 32}) {
                    for (int cpu : new int[]{0, 4, 8}) {
                        String where = "java " + java + " " + profile + " xmx " + xmx + " cpu " + cpu;
                        GcAdvisor.Recommendation rule = GcAdvisor.resolveRecommendation(
                                GcAdvisor.VERDICT_GC_BOUND, profile, java, "1.21.1", "neoforge", xmx, true, true,
                                15, cpu, new com.google.gson.JsonArray(), limits());
                        GcAdvisor.Recommendation frozen = GcAdvisor.frozenRecommendation(
                                GcAdvisor.VERDICT_GC_BOUND, profile, java, "1.21.1", xmx, true, true,
                                15, cpu, new com.google.gson.JsonArray(), limits());
                        assertEquals(frozen.action, rule.action, where);
                        assertEquals(frozen.optionalZgcFlags, rule.optionalZgcFlags, where);
                        if (rule.optionalZgcFlags != null) {
                            assertEquals(java <= 22, rule.optionalZgcFlags.contains("ZGenerational"), where);
                        }
                    }
                }
            }
        }
    }

    /** The pasted missing flags keep the order of the missing list, deduplicated. */
    @Test
    void missingFlagsPasteKeepsItsOrder() {
        com.google.gson.JsonArray keys = new com.google.gson.JsonArray();
        for (String k : List.of("UseG1GC", "G1NewSizePercent=30",
                "UnlockExperimentalVMOptions", "G1MixedGCLiveThresholdPercent=90", "Xms=Xmx", "aikars.marker")) {
            keys.add(k);
        }
        assertEquals("[\"-XX:+UseG1GC\",\"-XX:G1NewSizePercent=30\","
                        + "\"-XX:+UnlockExperimentalVMOptions\","
                        + "\"-XX:G1MixedGCLiveThresholdPercent=90\","
                        + "\"-Dusing.aikars.flags=https://mcflags.emc.gs\",\"-Daikars.new.flags=true\"]",
                JvmFlagsClassifier.missingFlagsToPaste(keys).toString());
    }

    /** A server with no tuning flags at all is told to paste every gap, in the classifier's own order. */
    @Test
    void bareServerPasteOrderIsPinned() {
        JsonObject r = JvmFlagsClassifier.classify(List.of("-Xmx8G"));
        assertEquals("[\"-XX:+UseG1GC\",\"-XX:G1NewSizePercent=30\","
                + "\"-XX:G1MaxNewSizePercent=40\",\"-XX:G1HeapRegionSize=8M\",\"-XX:G1ReservePercent=20\","
                + "\"-XX:InitiatingHeapOccupancyPercent=15\","
                + "\"-XX:+DisableExplicitGC\",\"-XX:+AlwaysPreTouch\",\"-XX:+UnlockExperimentalVMOptions\","
                + "\"-XX:G1MixedGCLiveThresholdPercent=90\",\"-XX:G1RSetUpdatingPauseTimePercent=5\","
                + "\"-XX:SurvivorRatio=32\",\"-XX:+PerfDisableSharedMem\",\"-XX:MaxTenuringThreshold=1\","
                + "\"-Dusing.aikars.flags=https://mcflags.emc.gs\",\"-Daikars.new.flags=true\"]",
                r.getAsJsonArray("missing_flags_paste").toString());
    }

    @Test
    void unlockComesFirst() {
        List<String> experimental = List.of(
                "-XX:G1NewSizePercent", "-XX:G1MaxNewSizePercent", "-XX:G1MixedGCLiveThresholdPercent",
                "-XX:G1MixedGCCountTarget");
        for (String paste : List.of(
                GcAdvisor.aikarsSnippetForHeapGb(8),
                GcAdvisor.aikarsSnippetForHeapGb(16),
                GcAdvisor.aikarsSnippet(false),
                GcAdvisor.aikarsSnippet(true))) {
            int unlock = paste.indexOf("-XX:+UnlockExperimentalVMOptions");
            assertTrue(unlock >= 0, "paste has no unlock flag: " + paste);
            for (String flag : experimental) {
                int at = paste.indexOf(flag);
                assertTrue(at >= 0, flag + " missing: " + paste);
                assertTrue(unlock < at, flag + " comes before the unlock flag: " + paste);
            }
        }
    }
}
