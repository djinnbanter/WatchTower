package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.condition.ConditionSuppress;
import dev.mcstatus.watchtower.core.report.SupportFactsMapper;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.RuleFacts;
import dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.rulebook.Text;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rulebook sink writing rule findings into the issue ledger, once per ops store adapter. */
class RuleFindingsSinkOpsTest {

    private static final String NOW = "2026-11-01T12:00:00Z";

    @TempDir
    Path temp;

    static Stream<OpsStoreContractTest.Adapter> adapters() throws IOException {
        return OpsStoreContractTest.adapters();
    }

    private static Finding finding(String id, Source src, Map<String, Object> result) {
        return new Finding(id, "issues", 50, result,
                new Text("Title", "Disk is filling up.", "", List.of("Free some space.")),
                Map.of(), src, "7", Map.of());
    }

    private static Finding warn(String id, Source src) {
        return finding(id, src, Map.of("severity", "warning"));
    }

    private static Facts noFacts() {
        return Facts.builder(FactCatalogue.builtin()).build();
    }

    private static Facts kill(String subtype) {
        return Facts.builder(FactCatalogue.builtin()).put("external_kill.subtype", subtype).build();
    }

    /** One pass the way refreshIssuesLive runs it: inside a single save, then write. */
    private static JsonObject pass(OpsStore store, List<Finding> findings, Facts facts) throws IOException {
        RuleFindingsSink sink = new RuleFindingsSink();
        return store.save(save -> {
            JsonObject doc = save.document();
            List<IssuesLiveRecord> ledger = IssuesLiveStore.readAll(doc);
            List<IssuesLiveRecord> merged = sink.toIssues(findings, facts, doc, ledger, NOW);
            IssuesLiveStore.writeAll(doc, merged, NOW);
        });
    }

    private static IssuesLiveRecord row(JsonObject doc, String key) {
        for (IssuesLiveRecord r : IssuesLiveStore.readAll(doc)) {
            if (r.key().equalsIgnoreCase(key)) {
                return r;
            }
        }
        return null;
    }

    private static int openCount(JsonObject doc) {
        int n = 0;
        for (IssuesLiveRecord r : IssuesLiveStore.readAll(doc)) {
            if (IssuesLiveSchema.STATUS_OPEN.equals(r.status())) {
                n++;
            }
        }
        return n;
    }

    private static JsonArray statusIssues(JsonObject doc) {
        SupportFactsMapper.Context ctx = new SupportFactsMapper.Context("srv", "host", "neoforge", "none", true, 5);
        return SupportFactsMapper.fromOpsCache(doc, ctx).getAsJsonArray("issues");
    }

    /**
     * R44 (D3): a rule row's clean scans are its {@code clear_passes}; the old doc key is never written.
     * Returns the row's count, or 0 when the row is gone or counts nothing, and checks the doc key is absent.
     */
    private static int cleanScans(JsonObject doc, String key) {
        assertFalse(doc.has(RuleFindingsSink.CLEAN_SCANS), "rulebook_clean_scans must not be written");
        IssuesLiveRecord r = row(doc, key);
        return r == null ? 0 : r.clearPasses();
    }

    /** No row counts a clean scan, and the old doc key is absent. */
    private static void assertNoCounts(JsonObject doc) {
        assertFalse(doc.has(RuleFindingsSink.CLEAN_SCANS), "rulebook_clean_scans must not be written");
        for (IssuesLiveRecord r : IssuesLiveStore.readAll(doc)) {
            assertEquals(0, r.clearPasses(), r.id());
        }
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void opensRuleMadeIssue(OpsStoreContractTest.Adapter a) throws Exception {
        pass(a.store(), List.of(warn("issue.example.demo", Source.LOCAL)), noFacts());
        IssuesLiveRecord r = row(a.store().readDocument(), "issue.example.demo");
        assertNotNull(r);
        assertEquals(IssuesLiveSchema.STATUS_OPEN, r.status());
        assertEquals("issue.example.demo", r.id());
        assertEquals("issue.example.demo", r.key());
        assertEquals("issue.example.demo", r.ruleId());
        assertEquals("local", r.ruleSource());
        assertEquals(50, r.rulePriority());
        assertEquals(IssuesLiveSchema.SOURCE_OPS, r.source());
        assertEquals("Disk is filling up.", r.message());
        assertEquals(List.of("Free some space."), r.fixSteps());
        assertEquals("issue.example.demo@7", r.evidenceFingerprint());
        assertEquals("warning", r.severity());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void cappedWarningIsTheWorstOpenSeverity(OpsStoreContractTest.Adapter a) throws Exception {
        List<Finding> capped = RuleFindingsSink.capSeverity(
                List.of(finding("issue.example.demo", Source.LOCAL, Map.of("severity", "critical"))));
        pass(a.store(), capped, noFacts());
        JsonObject doc = a.store().readDocument();
        IssuesLiveRecord r = row(doc, "issue.example.demo");
        assertEquals("warning", r.severity());
        assertTrue(r.message().endsWith(" " + RuleFindingsSink.CAP_NOTE), r.message());
        assertTrue(r.message().startsWith("Disk is filling up."));
        // R64 12a: an issue row no longer sets the status; it names the worst open severity.
        assertEquals("warning", dev.mcstatus.watchtower.core.status.StatusRows.of(statusIssues(doc), 0, false).worstOpenSeverity());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void builtinCriticalIsTheWorstOpenSeverity(OpsStoreContractTest.Adapter a) throws Exception {
        List<Finding> kept = RuleFindingsSink.capSeverity(
                List.of(finding("issue.example.demo", Source.BUILTIN, Map.of("severity", "critical"))));
        pass(a.store(), kept, noFacts());
        JsonObject doc = a.store().readDocument();
        assertEquals("critical", row(doc, "issue.example.demo").severity());
        assertEquals("critical", dev.mcstatus.watchtower.core.status.StatusRows.of(statusIssues(doc), 0, false).worstOpenSeverity());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void resolvesOnSecondCleanScan(OpsStoreContractTest.Adapter a) throws Exception {
        pass(a.store(), List.of(warn("issue.example.demo", Source.LOCAL)), noFacts());
        pass(a.store(), List.of(), noFacts());
        JsonObject doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(doc, "issue.example.demo").status());
        assertEquals(1, cleanScans(doc, "issue.example.demo"));
        pass(a.store(), List.of(), noFacts());
        doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, row(doc, "issue.example.demo").status());
        assertNoCounts(doc);
    }

    /** Like pass, but tells the sink which rules this run did not check. */
    private static JsonObject passUnchecked(OpsStore store, List<Finding> findings, Facts facts,
            java.util.Set<String> unchecked, boolean partial) throws IOException {
        RuleFindingsSink sink = new RuleFindingsSink();
        return store.save(save -> {
            JsonObject doc = save.document();
            List<IssuesLiveRecord> ledger = IssuesLiveStore.readAll(doc);
            List<IssuesLiveRecord> merged = sink.toIssues(findings, facts, doc, ledger, NOW, unchecked, partial);
            IssuesLiveStore.writeAll(doc, merged, NOW);
        });
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void partialRunKeepsTheCount(OpsStoreContractTest.Adapter a) throws Exception {
        pass(a.store(), List.of(warn("issue.example.demo", Source.LOCAL)), noFacts());
        pass(a.store(), List.of(), noFacts());
        assertEquals(1, cleanScans(a.store().readDocument(), "issue.example.demo"));
        for (int i = 0; i < 3; i++) {
            passUnchecked(a.store(), List.of(), noFacts(), java.util.Set.of(), true);
        }
        JsonObject doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(doc, "issue.example.demo").status());
        assertEquals(1, cleanScans(doc, "issue.example.demo"));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void skippedRuleKeepsTheCount(OpsStoreContractTest.Adapter a) throws Exception {
        pass(a.store(), List.of(warn("issue.example.demo", Source.LOCAL),
                warn("issue.example.other", Source.LOCAL)), noFacts());
        pass(a.store(), List.of(), noFacts());
        for (int i = 0; i < 3; i++) {
            passUnchecked(a.store(), List.of(), noFacts(), java.util.Set.of("issue.example.demo"), false);
        }
        JsonObject doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(doc, "issue.example.demo").status());
        assertEquals(1, cleanScans(doc, "issue.example.demo"));
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, row(doc, "issue.example.other").status());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void checkedRunStillResolvesOnSecondCleanScan(OpsStoreContractTest.Adapter a) throws Exception {
        pass(a.store(), List.of(warn("issue.example.demo", Source.LOCAL)), noFacts());
        passUnchecked(a.store(), List.of(), noFacts(), java.util.Set.of("issue.example.other"), false);
        passUnchecked(a.store(), List.of(), noFacts(), java.util.Set.of("issue.example.other"), false);
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED,
                row(a.store().readDocument(), "issue.example.demo").status());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void storeFormWritesNowIsoAsUpdatedAt(OpsStoreContractTest.Adapter a) throws Exception {
        new RuleFindingsSink().toIssues(List.of(warn("issue.example.demo", Source.LOCAL)), noFacts(),
                a.store(), NOW);
        assertEquals(NOW, a.store().readDocument().get(OpsCacheSchema.UPDATED_AT).getAsString());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void unknownSeverityWordBecomesWarning(OpsStoreContractTest.Adapter a) throws Exception {
        pass(a.store(), List.of(finding("issue.example.demo", Source.LOCAL, Map.of("severity", "oom")),
                finding("issue.example.info", Source.LOCAL, Map.of("severity", " INFO "))), noFacts());
        JsonObject doc = a.store().readDocument();
        assertEquals("warning", row(doc, "issue.example.demo").severity());
        assertEquals("info", row(doc, "issue.example.info").severity());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void seenAgainClearsTheCount(OpsStoreContractTest.Adapter a) throws Exception {
        Finding f = warn("issue.example.demo", Source.LOCAL);
        pass(a.store(), List.of(f), noFacts());
        pass(a.store(), List.of(), noFacts());
        assertEquals(1, cleanScans(a.store().readDocument(), "issue.example.demo"));
        pass(a.store(), List.of(f), noFacts());
        JsonObject doc = a.store().readDocument();
        assertNoCounts(doc);
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(doc, "issue.example.demo").status());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void resolveAfterOneResolvesOnFirstMiss(OpsStoreContractTest.Adapter a) throws Exception {
        pass(a.store(), List.of(finding("issue.example.demo", Source.LOCAL,
                Map.of("severity", "warning", "resolve_after_scans", 1))), noFacts());
        pass(a.store(), List.of(), noFacts());
        JsonObject doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, row(doc, "issue.example.demo").status());
        assertNoCounts(doc);
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void outOfRangeUsesTwo(OpsStoreContractTest.Adapter a) throws Exception {
        for (Object bad : new Object[] {0, 11, "3", -4}) {
            pass(a.store(), List.of(finding("issue.example.demo", Source.LOCAL,
                    Map.of("severity", "warning", "resolve_after_scans", bad))), noFacts());
            pass(a.store(), List.of(), noFacts());
            JsonObject doc = a.store().readDocument();
            assertEquals(IssuesLiveSchema.STATUS_OPEN, row(doc, "issue.example.demo").status(), String.valueOf(bad));
            pass(a.store(), List.of(), noFacts());
            doc = a.store().readDocument();
            assertEquals(IssuesLiveSchema.STATUS_RESOLVED, row(doc, "issue.example.demo").status(),
                    String.valueOf(bad));
        }
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void resolveAfterThreeNeedsThreeMisses(OpsStoreContractTest.Adapter a) throws Exception {
        pass(a.store(), List.of(finding("issue.example.demo", Source.LOCAL,
                Map.of("severity", "warning", "resolve_after_scans", 3))), noFacts());
        pass(a.store(), List.of(), noFacts());
        pass(a.store(), List.of(), noFacts());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(a.store().readDocument(), "issue.example.demo").status());
        pass(a.store(), List.of(), noFacts());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, row(a.store().readDocument(), "issue.example.demo").status());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void doesNotResolveJavaRow(OpsStoreContractTest.Adapter a) throws Exception {
        a.store().save(save -> IssuesLiveStore.writeAll(save.document(), List.of(
                IssuesLiveRecord.builder().id("DISK_HIGH").key("DISK_HIGH").message("Disk high").build()), NOW));
        pass(a.store(), List.of(), noFacts());
        pass(a.store(), List.of(), noFacts());
        pass(a.store(), List.of(), noFacts());
        JsonObject doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(doc, "DISK_HIGH").status());
        assertNoCounts(doc);
    }

    private static List<Finding> locals(int n) {
        List<Finding> out = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            out.add(finding(String.format("issue.cap.r%02d", i), Source.LOCAL,
                    Map.of("severity", "warning", "resolve_after_scans", 1)));
        }
        return out;
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void twentyFirstIsHeldBack(OpsStoreContractTest.Adapter a) throws Exception {
        pass(a.store(), locals(21), noFacts());
        JsonObject doc = a.store().readDocument();
        assertNull(row(doc, "issue.cap.r21"));
        assertNotNull(row(doc, "issue.cap.r20"));
        IssuesLiveRecord held = row(doc, RuleFindingsSink.HELD_BACK_ID);
        assertNotNull(held);
        assertEquals(IssuesLiveSchema.STATUS_OPEN, held.status());
        assertEquals("info", held.severity());
        assertEquals(IssuesLiveSchema.SOURCE_OPS, held.source());
        assertEquals(RuleFindingsSink.HELD_BACK_ID, held.id());
        assertEquals("Some rules were held back. A source already has 20 open rule-made issues.", held.message());
        assertEquals(21, openCount(doc));

        // The cap is per source: a built-in finding still opens while local is full.
        List<Finding> more = new ArrayList<>(locals(21));
        more.add(warn("issue.cap.builtin", Source.BUILTIN));
        pass(a.store(), more, noFacts());
        doc = a.store().readDocument();
        assertNotNull(row(doc, "issue.cap.builtin"));
        assertEquals("builtin", row(doc, "issue.cap.builtin").ruleSource());
        assertNull(row(doc, "issue.cap.r21"));

        // An already-open key keeps updating at the cap.
        List<Finding> changed = new ArrayList<>(locals(20));
        changed.set(0, finding("issue.cap.r01", Source.LOCAL, Map.of("severity", "info")));
        changed.add(locals(21).get(20));
        pass(a.store(), changed, noFacts());
        assertEquals("info", row(a.store().readDocument(), "issue.cap.r01").severity());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void heldBackNoticeLeavesGradeOk(OpsStoreContractTest.Adapter a) throws Exception {
        pass(a.store(), locals(21), noFacts());
        IssuesLiveRecord held = row(a.store().readDocument(), RuleFindingsSink.HELD_BACK_ID);
        JsonObject only = new JsonObject();
        IssuesLiveStore.writeAll(only, List.of(held), NOW);
        // The word ignores issue rows now, so show the notice is only an info row and cannot raise the worst severity.
        var heldStatus = dev.mcstatus.watchtower.core.status.StatusRows.of(statusIssues(only), 0, false);
        assertEquals("info", heldStatus.worstOpenSeverity());
        assertEquals("ok", heldStatus.status());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void heldBackResolves(OpsStoreContractTest.Adapter a) throws Exception {
        pass(a.store(), locals(21), noFacts());
        assertEquals(IssuesLiveSchema.STATUS_OPEN,
                row(a.store().readDocument(), RuleFindingsSink.HELD_BACK_ID).status());
        List<Finding> fewer = locals(21);
        fewer.remove(0);
        fewer.remove(fewer.size() - 1);
        pass(a.store(), fewer, noFacts());
        JsonObject doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, row(doc, "issue.cap.r01").status());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, row(doc, RuleFindingsSink.HELD_BACK_ID).status());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void casedSuppressionMutes(OpsStoreContractTest.Adapter a) throws Exception {
        IssueSuppressionStore sup = IssueSuppressionStore.load(
                temp.resolve("state-" + a.name() + ".json"), "ISSUE.EXAMPLE.DEMO", "");
        RuleFindingsSink sink = new RuleFindingsSink();
        a.store().save(save -> {
            JsonObject doc = save.document();
            List<IssuesLiveRecord> merged = sink.toIssues(List.of(warn("issue.example.demo", Source.LOCAL)),
                    noFacts(), doc, IssuesLiveStore.readAll(doc), NOW);
            merged = ConditionSuppress.applyToLedger(merged, sup, NOW);
            IssuesLiveStore.writeAll(doc, merged, NOW);
        });
        JsonObject doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_SUPPRESSED, row(doc, "issue.example.demo").status());
        // The word is ok for any rows now, so the suppressed row must be shown not to count as open.
        var suppressedStatus = dev.mcstatus.watchtower.core.status.StatusRows.of(statusIssues(doc), 0, false);
        assertEquals(0, suppressedStatus.openIssueCount());
        assertNull(suppressedStatus.worstOpenSeverity());
        assertEquals("ok", suppressedStatus.status());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void emptyMapOmitted(OpsStoreContractTest.Adapter a) throws Exception {
        pass(a.store(), List.of(), noFacts());
        assertFalse(a.store().readDocument().has(RuleFindingsSink.CLEAN_SCANS));
        pass(a.store(), List.of(warn("issue.example.demo", Source.LOCAL)), noFacts());
        assertFalse(a.store().readDocument().has(RuleFindingsSink.CLEAN_SCANS));
    }

    /** A pre-R44 doc: one open rule row, no window, with its clean scans counted in the old doc key. */
    private static void seedOldCount(OpsStore store, int count) throws IOException {
        store.save(save -> {
            JsonObject doc = save.document();
            IssuesLiveStore.writeAll(doc, List.of(IssuesLiveRecord.builder().id("issue.example.demo")
                    .key("issue.example.demo").ruleId("issue.example.demo").ruleSource("local")
                    .ruleResolveAfter(3).status(IssuesLiveSchema.STATUS_OPEN).message("m").build()), NOW);
            JsonObject counts = new JsonObject();
            counts.addProperty("issue.example.demo", count);
            doc.add(RuleFindingsSink.CLEAN_SCANS, counts);
        });
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void oldCleanScanCountMovesOntoTheRowOnce(OpsStoreContractTest.Adapter a) throws Exception {
        seedOldCount(a.store(), 2);
        pass(a.store(), List.of(), noFacts());
        JsonObject doc = a.store().readDocument();
        // two old clean scans plus this one reach the rule's three
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, row(doc, "issue.example.demo").status());
        assertFalse(doc.has(RuleFindingsSink.CLEAN_SCANS));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void oldCleanScanCountIsReadOnlyOnce(OpsStoreContractTest.Adapter a) throws Exception {
        seedOldCount(a.store(), 1);
        pass(a.store(), List.of(), noFacts());
        JsonObject doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(doc, "issue.example.demo").status());
        assertEquals(2, cleanScans(doc, "issue.example.demo"));
        assertEquals("live", row(doc, "issue.example.demo").window());
        pass(a.store(), List.of(), noFacts());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, row(a.store().readDocument(), "issue.example.demo").status());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void windowlessRuleRowIsUpdatedNotDuplicated(OpsStoreContractTest.Adapter a) throws Exception {
        seedOldCount(a.store(), 1);
        pass(a.store(), List.of(warn("issue.example.demo", Source.LOCAL)), noFacts());
        JsonObject doc = a.store().readDocument();
        List<IssuesLiveRecord> rows = IssuesLiveStore.readAll(doc).stream()
                .filter(r -> "issue.example.demo".equals(r.id())).toList();
        assertEquals(1, rows.size());
        assertEquals("live", rows.get(0).window());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, rows.get(0).status());
        assertEquals(2, rows.get(0).ruleResolveAfter());
        assertEquals(0, rows.get(0).clearPasses());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void ruleRowInAnotherWindowIsNotTheSameRow(OpsStoreContractTest.Adapter a) throws Exception {
        // An open report-window row of the same key does not make the rule row "already open", so the cap
        // still holds a new rule row back.
        pass(a.store(), locals(20), noFacts());
        a.store().save(save -> {
            List<IssuesLiveRecord> rows = new ArrayList<>(IssuesLiveStore.readAll(save.document()));
            rows.add(IssuesLiveRecord.builder().id("issue.cap.r21").key("issue.cap.r21").window("report")
                    .status(IssuesLiveSchema.STATUS_OPEN).message("report row").build());
            IssuesLiveStore.writeAll(save.document(), rows, NOW);
        });
        pass(a.store(), locals(21), noFacts());
        JsonObject doc = a.store().readDocument();
        List<IssuesLiveRecord> r21 = IssuesLiveStore.readAll(doc).stream()
                .filter(r -> "issue.cap.r21".equals(r.id())).toList();
        assertEquals(1, r21.size());
        assertEquals("report", r21.get(0).window());
        assertEquals("", r21.get(0).ruleId());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(doc, RuleFindingsSink.HELD_BACK_ID).status());
    }

    @Test
    void oldCountSurvivesARulePassThatThrows() {
        // refreshIssuesLive catches a rule-side fault and saves the doc, so the old counts must still be there.
        JsonObject doc = new JsonObject();
        IssuesLiveStore.writeAll(doc, List.of(IssuesLiveRecord.builder().id("issue.example.demo")
                .key("issue.example.demo").ruleId("issue.example.demo").ruleSource("local")
                .ruleResolveAfter(3).status(IssuesLiveSchema.STATUS_OPEN).message("m").build()), NOW);
        JsonObject counts = new JsonObject();
        counts.addProperty("issue.example.demo", 2);
        doc.add(RuleFindingsSink.CLEAN_SCANS, counts);
        List<Finding> boom = new java.util.AbstractList<>() {
            @Override
            public Finding get(int index) {
                throw new IllegalStateException("boom");
            }

            @Override
            public int size() {
                return 1;
            }
        };
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () ->
                new RuleFindingsSink().toIssues(boom, noFacts(), doc, IssuesLiveStore.readAll(doc), NOW));
        assertTrue(doc.has(RuleFindingsSink.CLEAN_SCANS));
        assertEquals(2, doc.getAsJsonObject(RuleFindingsSink.CLEAN_SCANS).get("issue.example.demo").getAsInt());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void suffixChangesKey(OpsStoreContractTest.Adapter a) throws Exception {
        Finding f = finding("issue.example.demo", Source.LOCAL,
                Map.of("severity", "warning", "key_suffix", List.of("external_kill.subtype")));
        pass(a.store(), List.of(f), kill("Notch"));
        JsonObject doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(doc, "issue.example.demo.notch").status());
        assertEquals("issue.example.demo", row(doc, "issue.example.demo.notch").ruleId());
        pass(a.store(), List.of(f), kill("Steve"));
        doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(doc, "issue.example.demo.steve").status());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(doc, "issue.example.demo.notch").status());
        assertEquals(1, cleanScans(doc, "issue.example.demo.notch"));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void reviewedRowIsNotCountedOrResolved(OpsStoreContractTest.Adapter a) throws Exception {
        pass(a.store(), List.of(warn("issue.example.demo", Source.LOCAL)), noFacts());
        a.store().save(save -> {
            JsonObject doc = save.document();
            IssuesLiveStore.writeAll(doc, IssuesLiveStore.markReviewed(
                    IssuesLiveStore.readAll(doc), "issue.example.demo", NOW), NOW);
        });
        for (int i = 0; i < 4; i++) {
            pass(a.store(), List.of(), noFacts());
        }
        JsonObject doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_REVIEWED, row(doc, "issue.example.demo").status());
        assertNoCounts(doc);
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void nonIssueFindingsAreIgnored(OpsStoreContractTest.Adapter a) throws Exception {
        Finding insight = new Finding("insight.example.demo", "insights", 50, Map.of("severity", "warning"),
                new Text("t", "s", "", List.of()), Map.of(), Source.LOCAL, "1", Map.of());
        pass(a.store(), List.of(insight), noFacts());
        assertEquals(0, IssuesLiveStore.readAll(a.store().readDocument()).size());
    }

    /** Counts save calls and passes everything else through. */
    private static final class CountingStore implements OpsStore {
        final OpsStore inner;
        final AtomicInteger saves = new AtomicInteger();

        CountingStore(OpsStore inner) {
            this.inner = inner;
        }

        @Override
        public JsonObject readDocument() throws IOException {
            return inner.readDocument();
        }

        @Override
        public JsonElement readSection(String section) throws IOException {
            return inner.readSection(section);
        }

        @Override
        public JsonObject save(OpsChange change) throws IOException {
            saves.incrementAndGet();
            return inner.save(change);
        }

        @Override
        public void flush() throws IOException {
            inner.flush();
        }

        @Override
        public void close() throws IOException {
            inner.close();
        }
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void inDocumentFormDoesNotSave(OpsStoreContractTest.Adapter a) throws Exception {
        CountingStore spy = new CountingStore(a.store());
        RuleFindingsSink sink = new RuleFindingsSink();
        JsonObject doc = new JsonObject();
        List<IssuesLiveRecord> out = sink.toIssues(List.of(warn("issue.example.demo", Source.LOCAL)), noFacts(),
                doc, List.of(), NOW);
        assertEquals(0, spy.saves.get());
        assertEquals(1, out.size());

        sink.toIssues(List.of(warn("issue.example.demo", Source.LOCAL)), noFacts(), spy, NOW);
        assertEquals(1, spy.saves.get());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(a.store().readDocument(), "issue.example.demo").status());
    }

    private static JsonObject resource(String name) throws IOException {
        try (InputStream in = RuleFindingsSinkOpsTest.class.getResourceAsStream("/rulebook-findings/" + name)) {
            assertNotNull(in, name);
            try (Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                return JsonParser.parseReader(r).getAsJsonObject();
            }
        }
    }

    @Test
    void builtinBookRaisesOnlyTheLiveRules() throws Exception {
        JsonObject ops = resource("ops-cache.json");
        Facts facts = RuleFacts.forIssues(ops, FactCatalogue.builtin());
        List<Finding> found = RuleFindingsSink.raising(RulebookService.builtin().run(facts).findings());
        RuleFindingsSink sink = new RuleFindingsSink();
        List<IssuesLiveRecord> before = IssuesLiveStore.readAll(ops);
        List<IssuesLiveRecord> after = sink.toIssues(found, facts, ops, before, NOW);
        java.util.Set<String> raisedIds = new java.util.TreeSet<>();
        for (IssuesLiveRecord r : after) {
            if (!r.ruleId().isBlank()) {
                raisedIds.add(r.ruleId());
            }
        }
        assertEquals(java.util.Set.of("issue.log.stale", "issue.disk.jump", "issue.backup.verify-failed", "issue.lag.tick"),
                raisedIds);
        long raised = after.stream().filter(r -> !r.ruleId().isBlank()).count();
        assertEquals(before.size() + raised, after.size());
        assertFalse(ops.has(RuleFindingsSink.CLEAN_SCANS));
    }

    /** A book with one issue rule that reads the disk fact. */
    static Rulebook diskBook(Path dir) throws IOException {
        Path p = dir.resolve("rules").resolve("issue/example/disk.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, "id: issue.example.disk\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: system.disk_use_pct, above: 80 }\n"
                + "result: { severity: warning }\n"
                + "text: { title: Disk, summary: Disk is filling up. }\n", StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(dir, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        return new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead());
    }

    @Test
    void nonUtcZoneSameRows() throws Exception {
        TimeZone saved = TimeZone.getDefault();
        Rulebook book = diskBook(temp);
        JsonObject sample = resource("ops-cache.json");
        JsonObject jump = sample.has("disk_jump") ? sample.getAsJsonObject("disk_jump") : new JsonObject();
        jump.addProperty("disk_use_pct", 91);
        sample.add("disk_jump", jump);
        Map<String, String> byZone = new LinkedHashMap<>();
        try {
            for (String zone : List.of("UTC", "America/New_York", "Pacific/Kiritimati")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone));
                JsonObject doc = sample.deepCopy();
                Facts facts = RuleFacts.forIssues(doc, FactCatalogue.builtin());
                List<Finding> found = RuleFindingsSink.raising(new RulebookService(book).run(facts).findings());
                assertEquals(1, found.size());
                RuleFindingsSink sink = new RuleFindingsSink();
                List<IssuesLiveRecord> first = sink.toIssues(found, facts, doc, IssuesLiveStore.readAll(doc), NOW);
                IssuesLiveStore.writeAll(doc, first, NOW);
                List<IssuesLiveRecord> second = sink.toIssues(List.of(), facts, doc, IssuesLiveStore.readAll(doc), NOW);
                IssuesLiveStore.writeAll(doc, second, NOW);
                byZone.put(zone, doc.getAsJsonArray("issues_live").toString() + doc.has(RuleFindingsSink.CLEAN_SCANS));
            }
        } finally {
            TimeZone.setDefault(saved);
        }
        String utc = byZone.get("UTC");
        assertTrue(utc.contains("issue.example.disk"));
        assertEquals(utc, byZone.get("America/New_York"));
        assertEquals(utc, byZone.get("Pacific/Kiritimati"));
    }
}
