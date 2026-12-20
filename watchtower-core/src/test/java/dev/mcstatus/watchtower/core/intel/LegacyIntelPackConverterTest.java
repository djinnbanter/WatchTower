package dev.mcstatus.watchtower.core.intel;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RuleRunner;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RunLimits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyIntelPackConverterTest {

    private static final RunLimits LIMITS = new RunLimits(Duration.ofMillis(500), Duration.ofSeconds(5), 262_144);

    @TempDir
    Path temp;

    @AfterEach
    void clear() {
        IntelligencePackCatalog.clearActive();
    }

    private static final String PACK = """
            {"pack_id":"published","version":"7","rules":[
              {"id":"disk-words","kind":"issue","enabled_key":"DISK_IO_PROBE_ENABLED","when":{"field":"ops.issue_id"},
               "emit":{"type":"DISK_HIGH","summary":"Disk is nearly full.","fix_steps":["Free space.","Move backups."]}},
              {"id":"oom-words","kind":"crash","enabled_key":"MOD_ISSUES_ENABLED","when":{"field":"crash.text"},
               "emit":{"type":"oom","summary":"Out of memory.","fix_steps":["Raise -Xmx."]}}
            ]}
            """;

    private static JsonObject obj(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static Facts facts(String name, String value) {
        return Facts.builder(FactCatalogue.builtin()).put(name, value).build();
    }

    private static boolean fires(Rulebook book, String name, String value) {
        return !RuleRunner.run(book, facts(name, value), LIMITS, System::nanoTime).findings().isEmpty();
    }

    // ------------------------------------------------------------------ conversion

    @Test
    void issueAndCrashRulesBecomeWordingOnlyRules() {
        LoadResult lr = LegacyIntelPackConverter.convert(obj(PACK));
        assertTrue(lr.diagnostics().isEmpty(), lr.diagnostics().toString());
        List<Rule> rules = lr.book().rules();
        assertEquals(2, rules.size());

        Rule issue = rules.get(0);
        assertTrue(issue.legacy());
        assertEquals("issues", issue.showsOn());
        assertEquals("Disk is nearly full.", issue.textSpec().get("summary"));
        assertEquals(List.of("Free space.", "Move backups."), issue.textSpec().get("fix_steps"));

        Rule crash = rules.get(1);
        assertTrue(crash.legacy());
        assertEquals("crashes", crash.showsOn());
        assertEquals("Out of memory.", crash.textSpec().get("summary"));
        assertEquals(List.of("Raise -Xmx."), crash.textSpec().get("fix_steps"));
        assertEquals("published", lr.book().id());
        assertEquals("7", lr.book().version());
    }

    @Test
    void whenTestsTheIssueTypeOrTheCrashKind() {
        Rulebook book = LegacyIntelPackConverter.convert(obj(PACK)).book();
        assertTrue(fires(book, "issue.id", "DISK_HIGH"));
        assertFalse(fires(book, "issue.id", "OTHER"));
        assertTrue(fires(book, "crash.failure_kind", "oom"));
        assertFalse(fires(book, "crash.failure_kind", "mixin"));
    }

    @Test
    void convertedRulesStayInsideTheWordingOnlyKeys() {
        Rulebook book = LegacyIntelPackConverter.convert(obj(PACK)).book();
        for (Rule r : book.rules()) {
            for (String banned : List.of("details", "suspect", "fingerprint", "severity")) {
                assertFalse(r.resultSpec().containsKey(banned), banned);
            }
            assertFalse(String.valueOf(r.resultSpec().get("severity")).equals("none"));
            assertFalse(r.textSpec().containsKey("details"));
            assertTrue(r.replaces().isEmpty());
        }
    }

    // ------------------------------------------------------------------ notices

    @Test
    void anUnknownKeyIsANoticeAndTheFileStillLoads() {
        String json = """
                {"pack_id":"p","version":"1","colour":"red","rules":[
                  {"id":"a","kind":"issue","enabled_key":"DISK_IO_PROBE_ENABLED","extra":1,
                   "when":{"field":"ops.issue_id","also":true},
                   "emit":{"type":"T","summary":"s","fix_steps":["f"],"tone":"calm"}}]}
                """;
        LoadResult lr = LegacyIntelPackConverter.convert(obj(json));
        assertEquals(1, lr.book().rules().size());
        assertFalse(lr.diagnostics().isEmpty());
        for (Diagnostic d : lr.diagnostics()) {
            assertEquals(Diagnostic.Level.NOTICE, d.level(), d.toString());
        }
        String all = lr.diagnostics().toString();
        assertTrue(all.contains("colour"), all);
        assertTrue(all.contains("extra"), all);
        assertTrue(all.contains("also"), all);
        assertTrue(all.contains("tone"), all);
    }

    @Test
    void anUnknownSwitchAndAnUncollectedFieldAreNoticesNotFailures() {
        String json = """
                {"pack_id":"p","version":"1","rules":[
                  {"id":"a","kind":"issue","enabled_key":"NOT_A_SWITCH",
                   "when":{"field":"nothing.here"},
                   "emit":{"type":"T","summary":"s","fix_steps":[]}}]}
                """;
        LoadResult lr = LegacyIntelPackConverter.convert(obj(json));
        assertEquals(1, lr.book().rules().size());
        assertTrue(lr.diagnostics().stream().allMatch(d -> d.level() == Diagnostic.Level.NOTICE));
        assertFalse(lr.diagnostics().isEmpty());
    }

    @Test
    void aRuleWithAForbiddenKeyIsSkippedWithANoticeAndTheOthersLoad() {
        String json = """
                {"pack_id":"p","version":"1","rules":[
                  {"id":"bad","kind":"issue","enabled_key":"DISK_IO_PROBE_ENABLED","when":{"field":"log.line"},
                   "emit":{"type":"T","summary":"s","fix_steps":[],"exec":"calc"}},
                  {"id":"ok","kind":"issue","enabled_key":"DISK_IO_PROBE_ENABLED","when":{"field":"log.line"},
                   "emit":{"type":"U","summary":"s2","fix_steps":["f"]}}]}
                """;
        LoadResult lr = LegacyIntelPackConverter.convert(obj(json));
        assertEquals(1, lr.book().rules().size());
        assertEquals("s2", lr.book().rules().get(0).textSpec().get("summary"));
        assertTrue(lr.diagnostics().stream().allMatch(d -> d.level() == Diagnostic.Level.NOTICE));
    }

    // ------------------------------------------------------------------ odd shapes never throw

    @Test
    void oddJsonShapesNeverThrow() {
        List<String> shapes = List.of(
                "{}",
                "{\"pack_id\":null,\"version\":null,\"rules\":null}",
                "{\"pack_id\":5,\"version\":{},\"rules\":{}}",
                "{\"pack_id\":\"p\",\"version\":\"1\",\"rules\":[null,1,\"x\",[],{}]}",
                "{\"pack_id\":\"p\",\"version\":\"1\",\"rules\":[{\"id\":{\"a\":1},\"kind\":[],\"enabled_key\":7,\"when\":\"x\",\"emit\":[]}]}",
                "{\"pack_id\":\"p\",\"version\":\"1\",\"rules\":[{\"id\":\"a\",\"kind\":\"issue\",\"enabled_key\":null,\"when\":null,\"emit\":{\"type\":{},\"summary\":null,\"fix_steps\":\"no\"}}]}",
                "{\"pack_id\":\"p\",\"version\":\"1\",\"rules\":[{\"id\":\"a\",\"kind\":\"issue\",\"emit\":{\"type\":\"T\",\"summary\":\"s\",\"fix_steps\":[1,null,{},[\"x\"],\"ok\"]}}]}",
                "{\"pack_id\":\"p\",\"version\":\"1\",\"rules\":[{\"id\":\"a\",\"kind\":\"weird\",\"emit\":{\"type\":\"T\",\"summary\":\"s\",\"fix_steps\":[]}}]}");
        for (String s : shapes) {
            JsonObject o = obj(s);
            LoadResult lr = assertDoesNotThrow(() -> LegacyIntelPackConverter.convert(o), s);
            assertNotNull(lr.book(), s);
            assertNotNull(lr.diagnostics(), s);
        }
        assertDoesNotThrow(() -> LegacyIntelPackConverter.convert((JsonObject) null));
    }

    @Test
    void aWronglyTypedFixStepIsDroppedWithANotice() {
        String json = """
                {"pack_id":"p","version":"1","rules":[{"id":"a","kind":"issue","enabled_key":"DISK_IO_PROBE_ENABLED",
                 "when":{"field":"log.line"},
                 "emit":{"type":"T","summary":"s","fix_steps":[1,"ok"]}}]}
                """;
        LoadResult lr = LegacyIntelPackConverter.convert(obj(json));
        assertEquals(1, lr.book().rules().size());
        assertEquals(List.of("ok"), lr.book().rules().get(0).textSpec().get("fix_steps"));
        assertFalse(lr.diagnostics().isEmpty());
    }

    @Test
    void veryDeepJsonDoesNotOverflowTheStack() {
        StringBuilder open = new StringBuilder();
        StringBuilder close = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            open.append("[");
            close.append("]");
        }
        JsonObject o = new JsonObject();
        o.addProperty("pack_id", "p");
        o.addProperty("version", "1");
        // Gson refuses to parse nesting this deep, so build it by hand.
        JsonElement deep = new com.google.gson.JsonArray();
        JsonElement cur = deep;
        for (int i = 0; i < 5000; i++) {
            com.google.gson.JsonArray next = new com.google.gson.JsonArray();
            cur.getAsJsonArray().add(next);
            cur = next;
        }
        o.add("rules", deep);
        assertDoesNotThrow(() -> LegacyIntelPackConverter.convert(o));
    }

    // ------------------------------------------------------------------ words survive exactly

    @Test
    void wordsSurviveTheRoundTripExactly() {
        List<IntelligencePackSchema.Rule> in = List.of(
                new IntelligencePackSchema.Rule("r1", "issue", "DISK_IO_PROBE_ENABLED", "123", "true", List.of("null", "")),
                new IntelligencePackSchema.Rule("r1", "crash", "", "x: y", "multi\nline {not_a_fact} \"q\" 'a' #c", List.of()),
                new IntelligencePackSchema.Rule("r2", "issue", "K", "~", "", List.of("a", "b")),
                new IntelligencePackSchema.Rule("r3", "issue", "K", "T", "café — ✓	tab  two  spaces ", List.of("  lead", "trail  ", "- dash", "&amp *star !bang")));
        IntelligencePackCatalog.install(new IntelligencePackSchema.LoadResult("p", "1", in, List.of()));
        assertEquals(in, IntelligencePackCatalog.activeRules());
    }

    // ------------------------------------------------------------------ the live book

    @Test
    void installLeavesOtherRulesInTheLiveBookAndReplacesTheOldPack() {
        RulebookService live = IntelligencePackCatalog.service();
        Rulebook before = live.current();
        int base = before.rules().size();
        IntelligencePackCatalog.install(IntelligencePackSchema.parse(PACK));
        assertEquals(base + 2, live.current().rules().size());
        IntelligencePackCatalog.install(IntelligencePackSchema.parse(PACK));
        assertEquals(base + 2, live.current().rules().size());
        // a rule that did not come from a pack survives a later install
        Rule other = before.rules().isEmpty() ? null : before.rules().get(0);
        if (other != null) {
            assertTrue(live.current().rules().stream().anyMatch(r -> r.id().equals(other.id())));
        }
        IntelligencePackCatalog.clearActive();
        assertEquals(base, live.current().rules().size());
    }

    @Test
    void aBadPackNeverBreaksTheLiveBook() {
        IntelligencePackCatalog.install(null);
        assertTrue(IntelligencePackCatalog.activeRules().isEmpty());
        assertNotNull(IntelligencePackCatalog.service().current());
    }

    @Test
    void anOversizeRuleIsDroppedWithAWarningAndTheNormalRuleStays() {
        String big = "x".repeat(210_000);
        String json = "{\"pack_id\":\"bigpack\",\"version\":\"1\",\"rules\":["
                + "{\"id\":\"huge\",\"kind\":\"issue\",\"enabled_key\":\"DISK_IO_PROBE_ENABLED\","
                + "\"when\":{\"field\":\"log.line\"},\"emit\":{\"type\":\"A\",\"summary\":\"" + big
                + "\",\"fix_steps\":[]}},"
                + "{\"id\":\"small\",\"kind\":\"issue\",\"enabled_key\":\"DISK_IO_PROBE_ENABLED\","
                + "\"when\":{\"field\":\"log.line\"},\"emit\":{\"type\":\"B\",\"summary\":\"ok\",\"fix_steps\":[]}}]}";
        IntelligencePackSchema.LoadResult parsed = IntelligencePackSchema.parse(json);
        assertTrue(parsed.warnings().stream().anyMatch(w -> w.contains("bigpack") && w.contains("huge")),
                parsed.warnings().toString());
        IntelligencePackCatalog.install(parsed);
        List<IntelligencePackSchema.Rule> active = IntelligencePackCatalog.activeRules();
        assertEquals(1, active.size());
        assertEquals("small", active.get(0).id());
    }

    private static List<Rule> intelRules(Rulebook book) {
        List<Rule> out = new ArrayList<>();
        for (Rule r : book.rules()) {
            if (r.legacy() && r.resultSpec().containsKey("intel_pack")) {
                out.add(r);
            }
        }
        return out;
    }
}
