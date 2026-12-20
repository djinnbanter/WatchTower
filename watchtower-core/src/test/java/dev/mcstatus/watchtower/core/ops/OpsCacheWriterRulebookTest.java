package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.findings.Findings;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpsCacheWriterRulebookTest {

    @TempDir
    Path temp;

    static Stream<OpsStoreContractTest.Adapter> adapters() throws IOException {
        return OpsStoreContractTest.adapters();
    }

    private static void seedDisk(OpsStore store, int pct) throws IOException {
        store.save(save -> {
            JsonObject jump = new JsonObject();
            jump.addProperty("disk_use_pct", pct);
            save.document().add("disk_jump", jump);
        });
    }

    /** A lag block with no entries: the lag check runs and finds nothing (R44: no block means not checked). */
    private static void seedEmptyLag(OpsStore store) throws IOException {
        store.save(save -> {
            JsonObject lag = new JsonObject();
            lag.add("entries", new com.google.gson.JsonArray());
            save.document().add("lag_issues", lag);
        });
    }

    private IssueSuppressionStore noSuppressions(String name) {
        return IssueSuppressionStore.load(temp.resolve(name + "-state.json"), "", "");
    }

    private static List<String> javaRows(JsonObject doc) {
        List<String> out = new ArrayList<>();
        for (IssuesLiveRecord r : IssuesLiveStore.readAll(doc)) {
            if (r.ruleId().isBlank()) {
                out.add(r.id() + "|" + r.severity() + "|" + r.status() + "|" + r.message());
            }
        }
        return out;
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void ruleRowSurvivesRefresh(OpsStoreContractTest.Adapter a) throws Exception {
        RulebookService service = new RulebookService(RuleFindingsSinkOpsTest.diskBook(temp));
        seedDisk(a.store(), 90);
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name()), service);

        JsonObject doc = a.store().readDocument();
        IssuesLiveRecord rule = find(doc, "issue.example.disk");
        assertNotNull(rule);
        assertEquals("issue.example.disk", rule.ruleId());
        assertEquals("local", rule.ruleSource());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, rule.status());
        assertEquals("Disk is filling up.", rule.message());

        InMemoryOpsStore plain = new InMemoryOpsStore();
        seedDisk(plain, 90);
        OpsCacheWriter.refreshIssuesLive(plain, true, 7.0, null, 48.0, noSuppressions("plain"), null);
        assertEquals(javaRows(plain.readDocument()), javaRows(doc));

        // A second refresh with the rule still true keeps one open row.
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name()), service);
        long count = IssuesLiveStore.readAll(a.store().readDocument()).stream()
                .filter(r -> "issue.example.disk".equals(r.ruleId())).count();
        assertEquals(1, count);
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void ruleRowResolvesAfterTwoCleanRefreshes(OpsStoreContractTest.Adapter a) throws Exception {
        RulebookService service = new RulebookService(RuleFindingsSinkOpsTest.diskBook(temp));
        seedDisk(a.store(), 90);
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name()), service);
        seedDisk(a.store(), 10);
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name()), service);
        JsonObject doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_OPEN, find(doc, "issue.example.disk").status());
        // R44 (D3): the clean-scan count lives on the row as clear_passes; the doc key is gone.
        assertEquals(1, find(doc, "issue.example.disk").clearPasses());
        assertFalse(doc.has(RuleFindingsSink.CLEAN_SCANS));
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name()), service);
        doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, find(doc, "issue.example.disk").status());
        assertEquals(0, find(doc, "issue.example.disk").clearPasses());
        assertFalse(doc.has(RuleFindingsSink.CLEAN_SCANS));
    }

    private static Rulebook countBook(Path dir) throws IOException {
        Path p = dir.resolve("rules").resolve("issue/example/many.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, "id: issue.example.many\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: issues.open_count, at_least: 3 }\n"
                + "result: { severity: warning }\n"
                + "text: { title: Many, summary: Many issues are open. }\n", StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(dir, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        return new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead());
    }

    private static void seedJavaRows(OpsStore store, String... keys) throws IOException {
        store.save(save -> {
            List<IssuesLiveRecord> rows = new ArrayList<>(IssuesLiveStore.readAll(save.document()));
            for (String k : keys) {
                rows.add(IssuesLiveRecord.builder().id(k).key(k).message(k + " open").build());
            }
            IssuesLiveStore.writeAll(save.document(), rows, "2026-11-01T12:00:00Z");
        });
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void openCountRuleDoesNotCountItsOwnRow(OpsStoreContractTest.Adapter a) throws Exception {
        RulebookService service = new RulebookService(countBook(temp));
        seedJavaRows(a.store(), "CUSTOM_A", "CUSTOM_B", "CUSTOM_C", "CUSTOM_D");
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name()), service);
        assertEquals(IssuesLiveSchema.STATUS_OPEN, find(a.store().readDocument(), "issue.example.many").status());

        a.store().save(save -> {
            List<IssuesLiveRecord> rows = IssuesLiveStore.readAll(save.document());
            rows = IssuesLiveStore.resolve(rows, "CUSTOM_C", "2026-11-01T12:00:00Z");
            rows = IssuesLiveStore.resolve(rows, "CUSTOM_D", "2026-11-01T12:00:00Z");
            IssuesLiveStore.writeAll(save.document(), rows, "2026-11-01T12:00:00Z");
        });
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name()), service);
        assertEquals(IssuesLiveSchema.STATUS_OPEN, find(a.store().readDocument(), "issue.example.many").status());
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name()), service);
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, find(a.store().readDocument(), "issue.example.many").status());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void failingRulePassKeepsJavaRowsAndCounts(OpsStoreContractTest.Adapter a) throws Exception {
        RulebookService service = new RulebookService(RuleFindingsSinkOpsTest.diskBook(temp));
        seedDisk(a.store(), 90);
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name()), service);
        seedDisk(a.store(), 10);
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name()), service);
        JsonObject before = a.store().readDocument();
        assertEquals(1, find(before, "issue.example.disk").clearPasses());
        seedJavaRows(a.store(), "TICK_LAG");
        seedEmptyLag(a.store());

        Findings boom = new Findings(service, () -> {
            throw new IllegalStateException("boom");
        });
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name()), boom,
                ServerScope.empty());
        JsonObject doc = a.store().readDocument();
        // The Java evaluators still ran and saved: lag was checked and TICK_LAG is not detected, so it resolved.
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, find(doc, "TICK_LAG").status());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, find(doc, "issue.example.disk").status());
        assertEquals(find(before, "issue.example.disk").clearPasses(), find(doc, "issue.example.disk").clearPasses());
        assertFalse(doc.has(RuleFindingsSink.CLEAN_SCANS));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void faultInsideTheRuleRunKeepsJavaRowsAndCounts(OpsStoreContractTest.Adapter a) throws Exception {
        RulebookService service = new RulebookService(RuleFindingsSinkOpsTest.diskBook(temp));
        seedDisk(a.store(), 90);
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name()), service);
        seedDisk(a.store(), 10);
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name()), service);
        JsonObject before = a.store().readDocument();
        assertEquals(1, find(before, "issue.example.disk").clearPasses());
        seedJavaRows(a.store(), "TICK_LAG");
        seedEmptyLag(a.store());

        // The first clock read starts the run. The next one comes from inside the run, while a rule is being checked.
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        Findings midRun = new Findings(service, () -> {
            if (reads.incrementAndGet() > 1) {
                throw new IllegalStateException("fault inside the run");
            }
            return 0L;
        });
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name()), midRun,
                ServerScope.empty());
        assertTrue(reads.get() > 1, "the fault must have been thrown from inside the run");
        JsonObject doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, find(doc, "TICK_LAG").status());
        assertEquals(find(before, "issue.example.disk").clearPasses(), find(doc, "issue.example.disk").clearPasses());
        assertFalse(doc.has(RuleFindingsSink.CLEAN_SCANS));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void ruleForOneVersionFollowsTheServerScope(OpsStoreContractTest.Adapter a) throws Exception {
        Path p = temp.resolve("rules").resolve("issue/example/only121.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, "id: issue.example.only121\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"1.21.x\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: system.disk_use_pct, above: 80 }\n"
                + "result: { severity: warning }\n"
                + "text: { title: Disk, summary: Only on 1.21. }\n", StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(temp, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        RulebookService service = new RulebookService(
                new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead()));
        Findings findings = new Findings(service, System::nanoTime);

        seedDisk(a.store(), 90);
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name() + "-a"),
                findings, new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0"));
        IssuesLiveRecord on121 = find(a.store().readDocument(), "issue.example.only121");
        assertNotNull(on121);
        assertEquals(IssuesLiveSchema.STATUS_OPEN, on121.status());

        InMemoryOpsStore other = new InMemoryOpsStore();
        seedDisk(other, 90);
        OpsCacheWriter.refreshIssuesLive(other, true, 7.0, null, 48.0, noSuppressions("other"),
                findings, new ServerScope("1.20.1", "neoforge", "47.1.0", "2.0.0"));
        assertEquals(null, find(other.readDocument(), "issue.example.only121"));
    }

    /** A built-in rule row, open since long before the test clock. */
    private static IssuesLiveRecord builtinOpenRow(String id) {
        return IssuesLiveRecord.builder().id(id).key(id).ruleId(id).ruleSource("builtin").ruleResolveAfter(1)
                .severity("warning").message("m").status(IssuesLiveSchema.STATUS_OPEN).window("live")
                .firstSeen("2026-11-01T10:00:00Z").lastSeen("2026-11-01T12:00:00Z").build();
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void builtinRuleRowSeesTheLiveInputsInTheRulePass(OpsStoreContractTest.Adapter a) throws Exception {
        a.store().save(save -> {
            JsonObject doc = save.document();
            doc.add("disk_jump", new JsonObject());
            JsonObject boot = new JsonObject();
            boot.addProperty("status", "ok");
            boot.addProperty("done_at", "2026-11-02T08:00:00Z");
            boot.add("errors", new com.google.gson.JsonArray());
            doc.add(OpsCacheSchema.STARTUP_PROFILE, boot);
            IssuesLiveStore.writeAll(doc, List.of(
                    builtinOpenRow("issue.disk.jump"),
                    builtinOpenRow("issue.mod.client-on-server"),
                    builtinOpenRow("issue.backup.stale"),
                    builtinOpenRow("issue.mod.load-failed")), "2026-11-01T12:00:00Z");
        });
        DetectorSettings clientOff = new DetectorSettings(false, true, true, true, true, true);
        OpsCacheWriter.refreshIssuesLive(a.store(), false, 7.0, clientOff, 48.0, noSuppressions(a.name()),
                new Findings(RulebookService.builtin(), System::nanoTime), ServerScope.empty());
        JsonObject doc = a.store().readDocument();
        // The input block is present, so the row was evaluated and counts down.
        assertEquals(1, find(doc, "issue.disk.jump").clearPasses());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, find(doc, "issue.disk.jump").status());
        // The detectors, the backup switch and the startup profile reach the rule pass too.
        assertEquals("detector_off", find(doc, "issue.mod.client-on-server").resolvedReason());
        assertEquals("detector_off", find(doc, "issue.backup.stale").resolvedReason());
        assertEquals("clean_boot", find(doc, "issue.mod.load-failed").resolvedReason());
    }

    private static IssuesLiveRecord find(JsonObject doc, String id) {
        for (IssuesLiveRecord r : IssuesLiveStore.readAll(doc)) {
            if (id.equals(r.id())) {
                return r;
            }
        }
        return null;
    }

    private static String normalised(JsonObject doc) {
        return doc.toString().replaceAll("\\d{4}-\\d{2}-\\d{2}T[0-9:.]+(Z|[+-]\\d{2}:\\d{2})", "T");
    }

    @Test
    void nullServiceIsToday() throws Exception {
        InMemoryOpsStore six = new InMemoryOpsStore();
        InMemoryOpsStore seven = new InMemoryOpsStore();
        seedDisk(six, 90);
        seedDisk(seven, 90);
        OpsCacheWriter.refreshIssuesLive(six, true, 7.0, null, 48.0, noSuppressions("six"));
        OpsCacheWriter.refreshIssuesLive(seven, true, 7.0, null, 48.0, noSuppressions("seven"), null);
        assertEquals(normalised(six.readDocument()), normalised(seven.readDocument()));
        assertFalse(six.readDocument().has(RuleFindingsSink.CLEAN_SCANS));
    }

    // ---- R11 T5 / A11: each finding reads the facts of the bag that raised it

    private static dev.mcstatus.watchtower.core.findings.FactProducer killEntity(String subtype) {
        return new dev.mcstatus.watchtower.core.findings.FactProducer() {
            @Override
            public java.util.Set<String> produces() {
                return java.util.Set.of("external_kill.subtype");
            }

            @Override
            public void produce(dev.mcstatus.watchtower.core.findings.FactInputs in,
                    dev.mcstatus.watchtower.core.rulebook.Facts.Builder out) {
                out.put("external_kill.subtype", subtype);
            }
        };
    }

    @Test
    void eachFindingReadsItsOwnBag() throws Exception {
        Path p = temp.resolve("rules/issue/example/demo.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, "id: issue.example.demo\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: external_kill.subtype, present: true }\n"
                + "result: { severity: warning, key_suffix: [external_kill.subtype] }\n"
                + "text: { title: T, summary: S }\n", StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(temp, Source.OFFICIAL);
        assertEquals(List.of(), r.diagnostics());
        Rulebook book = new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead());
        Findings findings = new Findings(new RulebookService(book), System::nanoTime);

        // The server bag has no kill subtype; two entity bags carry different ones.
        JsonObject cache = new JsonObject();
        cache.add("disk_jump", new JsonObject());
        List<IssuesLiveRecord> rows = OpsCacheWriter.applyRulePass(cache, new ArrayList<>(), findings,
                new ServerScope("1.21.1", "neoforge"), "2026-11-09T12:00:00Z", RuleFindingsSink.PassInputs.DEFAULT,
                List.of(killEntity("oom"), killEntity("panel_watchdog")));
        List<String> keys = rows.stream().filter(x -> "issue.example.demo".equals(x.ruleId()))
                .map(IssuesLiveRecord::key).sorted().toList();
        assertEquals(List.of("issue.example.demo.oom", "issue.example.demo.panel-watchdog"), keys);
    }

    @org.junit.jupiter.api.Test
    void aPassIsPartialOnlyWhenARuleWasHeldBackForTime() {
        var over = new dev.mcstatus.watchtower.core.findings.RunStats(3, 1, 2_100_000_000L, true);
        var allRan = new dev.mcstatus.watchtower.core.findings.FindingSet(null, null, null, null, List.of(), over);
        assertFalse(OpsCacheWriter.isPartial(allRan), "every rule ran, just slowly");
        var held = new dev.mcstatus.watchtower.core.findings.FindingSet(null, null, null, null,
                List.of(new dev.mcstatus.watchtower.core.findings.SkippedRule("issue.x.y", List.of(),
                        dev.mcstatus.watchtower.core.findings.SkippedRule.BUDGET, "out of time")), over);
        assertTrue(OpsCacheWriter.isPartial(held));
    }

    /** Guard (spec 5.8): a stalled skip leaves the row unchecked, but never makes the pass partial. */
    @org.junit.jupiter.api.Test
    void stalledIsUncheckedNotPartial() {
        var stats = new dev.mcstatus.watchtower.core.findings.RunStats(3, 1, 10_000_000L, false);
        var stalled = new dev.mcstatus.watchtower.core.findings.FindingSet(null, null, null, null,
                List.of(new dev.mcstatus.watchtower.core.findings.SkippedRule("issue.x.y", List.of(),
                        dev.mcstatus.watchtower.core.findings.SkippedRule.STALLED, "server was busy")), stats);
        assertFalse(OpsCacheWriter.isPartial(stalled), "a stall is not a budget cut");
    }

    // ---- R11 T14 / A30: a pass that did not really look at the rows never closes them or counts them clean

    /** An open disk rule row that has one clean scan counted on it (clear_passes = 1), then the state to test. */
    private InMemoryOpsStore storeWithOneCleanScan(RulebookService service) throws Exception {
        InMemoryOpsStore store = new InMemoryOpsStore();
        seedDisk(store, 90);
        OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, noSuppressions("a30"), service);
        seedDisk(store, 10);
        OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, noSuppressions("a30"), service);
        IssuesLiveRecord row = find(store.readDocument(), "issue.example.disk");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row.status());
        assertEquals(1, row.clearPasses());
        return store;
    }

    private static void assertUntouched(InMemoryOpsStore store) {
        IssuesLiveRecord row = find(store.readDocument(), "issue.example.disk");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row.status(), "the row stays open");
        assertEquals(1, row.clearPasses(), "the clean-scan count is not moved");
    }

    @Test
    void ruleRunErrorKeepsOpenRowsOpen() throws Exception {
        RulebookService service = new RulebookService(RuleFindingsSinkOpsTest.diskBook(temp));
        InMemoryOpsStore store = storeWithOneCleanScan(service);
        Findings boom = new Findings(service, () -> {
            throw new IllegalStateException("boom");
        });
        OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, noSuppressions("a30"), boom,
                ServerScope.empty());
        assertUntouched(store);
    }

    @Test
    void noRulebookKeepsOpenRowsOpen() throws Exception {
        RulebookService service = new RulebookService(RuleFindingsSinkOpsTest.diskBook(temp));
        InMemoryOpsStore store = storeWithOneCleanScan(service);
        OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, noSuppressions("a30"), null);
        assertUntouched(store);
    }

    @Test
    void budgetCutPassKeepsNotEvaluatedRowsAsTheyWere() throws Exception {
        RulebookService service = new RulebookService(RuleFindingsSinkOpsTest.diskBook(temp));
        InMemoryOpsStore store = storeWithOneCleanScan(service);
        // Every clock read jumps 3 s against the 2 s budget, so the budget is gone before the disk rule runs.
        java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong();
        Findings cut = new Findings(service, () -> now.getAndAdd(3_000_000_000L));
        OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, noSuppressions("a30"), cut,
                ServerScope.empty());
        assertUntouched(store);
    }

    private static IssuesLiveRecord byRule(List<IssuesLiveRecord> rows, String ruleId) {
        return rows.stream().filter(x -> ruleId.equals(x.ruleId())).findFirst().orElseThrow();
    }

    @Test
    void budgetCutPassKeepsAnEntityRowWhoseRuleNeverReachedABag() throws Exception {
        String head = "issue.example.@ID@\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n";
        String tail = "result: { severity: warning@KEY }\n"
                + "text: { title: T, summary: S }\n";
        Path d = temp.resolve("rules/issue/example");
        Files.createDirectories(d);
        Files.writeString(d.resolve("demo.yaml"), "id: " + head.replace("@ID@", "demo")
                + "when: { fact: external_kill.subtype, present: true }\n"
                + tail.replace("@KEY", ", key_suffix: [external_kill.subtype]"), StandardCharsets.UTF_8);
        Files.writeString(d.resolve("disk.yaml"), "id: " + head.replace("@ID@", "disk")
                + "when: { fact: system.disk_use_pct, above: 80 }\n"
                + tail.replace("@KEY", ""), StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(temp, Source.OFFICIAL);
        assertEquals(List.of(), r.diagnostics());
        RulebookService service = new RulebookService(
                new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead()));
        ServerScope scope = new ServerScope("1.21.1", "neoforge");
        JsonObject cache = new JsonObject();
        JsonObject jump = new JsonObject();
        jump.addProperty("disk_use_pct", 90);
        cache.add("disk_jump", jump);

        // Pass 1 raises the entity row. Pass 2 is complete and the entity bag is gone: one clean scan counted.
        List<IssuesLiveRecord> rows = OpsCacheWriter.applyRulePass(cache, new ArrayList<>(),
                new Findings(service, System::nanoTime), scope, "2026-11-09T12:00:00Z",
                RuleFindingsSink.PassInputs.DEFAULT, List.of(killEntity("oom")));
        rows = OpsCacheWriter.applyRulePass(cache, rows, new Findings(service, System::nanoTime), scope,
                "2026-11-09T12:01:00Z", RuleFindingsSink.PassInputs.DEFAULT, List.of());
        IssuesLiveRecord before = byRule(rows, "issue.example.demo");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, before.status());
        assertEquals(1, before.clearPasses(), "setup: one clean scan counted");

        // Pass 3 is cut by the budget at the disk rule. The demo rule has no bag, so it is never listed as
        // skipped: only the partial flag keeps its row from counting a clean scan.
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        rows = OpsCacheWriter.applyRulePass(cache, rows, new Findings(service, () -> clock.getAndAdd(3_000_000_000L)),
                scope, "2026-11-09T12:02:00Z", RuleFindingsSink.PassInputs.DEFAULT, List.of());
        IssuesLiveRecord after = byRule(rows, "issue.example.demo");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, after.status(), after.resolvedReason());
        assertEquals(1, after.clearPasses(), "a partial pass leaves the count alone");
    }

    @Test
    void budgetCutWarningLogsAgainOnlyAfterACompletePassEndsTheEpisode() throws Exception {
        Path d = temp.resolve("rules/issue/example");
        Files.createDirectories(d);
        for (String id : new String[] {"a", "b"}) {
            Files.writeString(d.resolve(id + ".yaml"), "id: issue.example." + id + "\n"
                    + "shows_on: issues\n"
                    + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                    + "priority: 50\n"
                    + "when: { fact: system.disk_use_pct, above: 80 }\n"
                    + "result: { severity: warning }\n"
                    + "text: { title: T, summary: S }\n", StandardCharsets.UTF_8);
        }
        LoadResult r = RulebookLoader.loadFolder(temp, Source.OFFICIAL);
        assertEquals(List.of(), r.diagnostics());
        RulebookService service = new RulebookService(
                new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead()));
        ServerScope scope = new ServerScope("1.21.1", "neoforge");
        JsonObject cache = new JsonObject();
        JsonObject jump = new JsonObject();
        jump.addProperty("disk_use_pct", 90);
        cache.add("disk_jump", jump);
        List<String> lines = new ArrayList<>();
        java.util.logging.Handler h = new java.util.logging.Handler() {
            @Override public void publish(java.util.logging.LogRecord rec) { lines.add(rec.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        java.util.logging.Logger log = java.util.logging.Logger.getLogger(OpsCacheWriter.class.getName());
        log.addHandler(h);
        try {
            OpsCacheWriter.clearHeldBackLogForTest();
            java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
            List<IssuesLiveRecord> rows = new ArrayList<>();
            rows = OpsCacheWriter.applyRulePass(cache, rows,
                    new Findings(service, () -> clock.getAndAdd(3_000_000_000L)), scope, "2026-11-09T12:00:00Z",
                    RuleFindingsSink.PassInputs.DEFAULT, List.of());
            rows = OpsCacheWriter.applyRulePass(cache, rows,
                    new Findings(service, () -> clock.getAndAdd(3_000_000_000L)), scope, "2026-11-09T12:01:00Z",
                    RuleFindingsSink.PassInputs.DEFAULT, List.of());
            assertEquals(1, lines.size(), "one line for the whole episode: " + lines);
            rows = OpsCacheWriter.applyRulePass(cache, rows, new Findings(service, System::nanoTime), scope,
                    "2026-11-09T12:02:00Z", RuleFindingsSink.PassInputs.DEFAULT, List.of());
            OpsCacheWriter.applyRulePass(cache, rows,
                    new Findings(service, () -> clock.getAndAdd(3_000_000_000L)), scope, "2026-11-09T12:03:00Z",
                    RuleFindingsSink.PassInputs.DEFAULT, List.of());
            assertEquals(2, lines.size(), "a complete pass ended the episode, so a new cut logs again: " + lines);
        } finally {
            log.removeHandler(h);
            OpsCacheWriter.clearHeldBackLogForTest();
        }
    }

    @Test
    void budgetCutPassKeepsTheRowsOfRulesAfterTheFirstCutRule() throws Exception {
        for (String id : new String[] {"a", "b"}) {
            Path p = temp.resolve("rules/issue/example/" + id + ".yaml");
            Files.createDirectories(p.getParent());
            Files.writeString(p, "id: issue.example." + id + "\n"
                    + "shows_on: issues\n"
                    + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                    + "priority: " + (id.equals("a") ? 40 : 50) + "\n"
                    + "when: { fact: system.disk_use_pct, above: 80 }\n"
                    + "result: { severity: warning }\n"
                    + "text: { title: T, summary: S }\n", StandardCharsets.UTF_8);
        }
        LoadResult r = RulebookLoader.loadFolder(temp, Source.OFFICIAL);
        assertEquals(List.of(), r.diagnostics());
        RulebookService service = new RulebookService(
                new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead()));
        InMemoryOpsStore store = new InMemoryOpsStore();
        seedDisk(store, 90);
        OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, noSuppressions("two"), service);
        seedDisk(store, 10);
        OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, noSuppressions("two"), service);
        for (String id : new String[] {"a", "b"}) {
            IssuesLiveRecord row = find(store.readDocument(), "issue.example." + id);
            assertEquals(1, row.clearPasses(), "setup: one clean scan on " + id);
        }

        java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong();
        Findings cut = new Findings(service, () -> now.getAndAdd(3_000_000_000L));
        OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, noSuppressions("two"), cut,
                ServerScope.empty());
        for (String id : new String[] {"a", "b"}) {
            IssuesLiveRecord row = find(store.readDocument(), "issue.example." + id);
            assertEquals(IssuesLiveSchema.STATUS_OPEN, row.status(), id);
            assertEquals(1, row.clearPasses(), "the cut pass did not look at " + id);
        }
    }
}
