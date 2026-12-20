package dev.mcstatus.watchtower.core.findings;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.LogStaleEvaluator;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.LimitDef;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R11 T5: the server facts the issue rules read from the ops cache. */
class IssueFactsProducerTest {

    private static final FactCatalogue CAT = FactCatalogue.builtin();

    private static Facts facts(String opsJson) {
        JsonObject ops = JsonParser.parseString(opsJson).getAsJsonObject();
        Facts.Builder b = Facts.builder(CAT);
        new IssueFactsProducer().produce(new FactInputs(null, ops, null, null, List.of()), b);
        return b.build();
    }

    private static double num(Facts f, String name) {
        return ((Number) f.get(name).orElseThrow(() -> new AssertionError(name + " is absent"))).doubleValue();
    }

    private static void absent(Facts f, String name) {
        assertTrue(f.get(name).isEmpty(), name + " should be absent");
    }

    // ---- log gap

    @Test
    void logGapMinutesComesFromTheLogStaleBlock() {
        Facts f = facts("{\"log_stale\":{\"active\":true,\"gap_minutes\":16.5}}");
        assertEquals(16.5, num(f, "log.gap_minutes"));
        absent(facts("{\"log_stale\":{\"active\":false}}"), "log.gap_minutes");
        absent(facts("{}"), "log.gap_minutes");
    }

    @Test
    void parsedLineDoesNotShrinkGap(@TempDir Path dir) throws IOException {
        Instant now = Instant.parse("2026-11-09T12:00:00Z");
        Path latest = dir.resolve("latest.log");
        Files.writeString(latest, "[11:40:00] [Server thread/INFO]: old line\n");
        Files.setLastModifiedTime(latest, FileTime.from(now.minusSeconds(20 * 60)));
        // A line from another file, two minutes old, must not make the gap look smaller.
        Path other = dir.resolve("debug.log");
        Files.writeString(other, "[11:58:00] [Server thread/INFO]: fresh line\n");
        Files.setLastModifiedTime(other, FileTime.from(now.minusSeconds(2 * 60)));

        JsonObject stale = LogStaleEvaluator.evaluate(latest, true, 15, now);
        JsonObject ops = new JsonObject();
        ops.add("log_stale", stale);
        Facts.Builder b = Facts.builder(CAT);
        new IssueFactsProducer().produce(new FactInputs(null, ops, null, null, List.of()), b);
        assertEquals(20.0, num(b.build(), "log.gap_minutes"));
    }

    @Test
    void missingLatestLogLeavesNoGap(@TempDir Path dir) {
        JsonObject stale = LogStaleEvaluator.evaluate(dir.resolve("latest.log"), true, 15,
                Instant.parse("2026-11-09T12:00:00Z"));
        JsonObject ops = new JsonObject();
        ops.add("log_stale", stale);
        Facts.Builder b = Facts.builder(CAT);
        new IssueFactsProducer().produce(new FactInputs(null, ops, null, null, List.of()), b);
        absent(b.build(), "log.gap_minutes");
    }

    /** L462: the stale-log row says what to do, with the report's own sentence, byte for byte. */
    @Test
    void logStaleHasFixStep() {
        RulebookService builtin = RulebookService.builtin();
        String step = builtin.current().text().get("text.brief.facts.action.log_stale_1");
        assertTrue(step != null && !step.isBlank(), "text.brief.facts.action.log_stale_1 is in the built-in book");
        Rule rule = builtin.current().rules().stream().filter(r -> "issue.log.stale".equals(r.id()))
                .findFirst().orElseThrow();
        assertEquals(List.of(step), rule.textSpec().get("fix_steps"), "the rule's fix steps");
        // The live row carries it too.
        Facts bag = Facts.builder(CAT).scope(SCOPE).put("log.stale", true)
                .put("log.stale_summary", "22 minutes since latest.log was last written").build();
        List<Finding> rows = new Findings(builtin, System::nanoTime)
                .evaluate(new FactSet(SCOPE, List.of(), List.of(bag), null, null)).issues().stream()
                .filter(f -> "issue.log.stale".equals(f.ruleId())).toList();
        assertEquals(1, rows.size(), "one stale-log row");
        assertEquals(List.of(step), rows.getFirst().text().fixSteps(), "the live row's fix steps");
    }

    // ---- disk

    @Test
    void diskJumpActive() {
        assertEquals(Boolean.TRUE, facts("{\"disk_jump\":{\"active\":true,\"disk_use_pct\":71}}")
                .get("disk.jump_active").orElseThrow());
        assertEquals(Boolean.FALSE, facts("{\"disk_jump\":{\"active\":false}}").get("disk.jump_active").orElseThrow());
        absent(facts("{}"), "disk.jump_active");
        absent(facts("{\"disk_jump\":{\"active\":\"yes\"}}"), "disk.jump_active");
    }

    @Test
    void diskProjectionFacts() {
        Facts f = facts("{\"disk_projection\":{\"verdict\":\"filling\",\"days_until_full\":3.0,"
                + "\"fill_rate_gb_per_day\":12.5,\"confidence\":\"ok\",\"sample_minutes\":1440}}");
        assertEquals("filling", f.get("disk_projection.verdict").orElseThrow());
        assertEquals(3.0, num(f, "disk_projection.days_until_full"));
        assertEquals(12.5, num(f, "disk_projection.fill_rate_gb_per_day"));
        assertEquals("ok", f.get("disk_projection.confidence").orElseThrow());
        assertEquals(1440.0, num(f, "disk_projection.sample_minutes"));
        // A stable disk has no days-to-full: the fact is absent, not zero.
        Facts stable = facts("{\"disk_projection\":{\"verdict\":\"stable\",\"confidence\":\"ok\"}}");
        absent(stable, "disk_projection.days_until_full");
        assertEquals("stable", stable.get("disk_projection.verdict").orElseThrow());
        absent(facts("{}"), "disk_projection.verdict");
    }

    @Test
    void daysToFullKeepsTheFractionSoThreeDaysIsSeparableFromJustOver() {
        assertEquals(3.0, num(facts("{\"disk_projection\":{\"days_until_full\":3.0}}"), "disk_projection.days_until_full"));
        assertEquals(3.1, num(facts("{\"disk_projection\":{\"days_until_full\":3.1}}"), "disk_projection.days_until_full"));
    }

    @Test
    void liveDiskUsePctIsTheProjectionsCurrentReading() {
        Facts f = facts("{\"disk_projection\":{\"disk_use_pct\":82.4},\"disk_jump\":{\"disk_use_pct\":91.0}}");
        assertEquals(82.4, num(f, "live.disk_use_pct"));
        absent(facts("{\"disk_jump\":{\"disk_use_pct\":91.0}}"), "live.disk_use_pct");
    }

    @Test
    void systemDiskUsePctKeepsItsMeaning() {
        // It still reads the disk-jump block, as it did before R11. It is not the report value.
        Facts f = facts("{\"disk_jump\":{\"disk_use_pct\":91.0},\"disk_projection\":{\"disk_use_pct\":82.4}}");
        assertEquals(91.0, num(f, "system.disk_use_pct"));
    }

    // ---- the disk-fill cut (R15b spec 5.5): the rule picks the severity, the producer keeps the old fact

    private static final String FILL_RULE = "issue.disk.fill-projected";
    private static final ServerScope SCOPE = new ServerScope("1.21.1", "neoforge");

    /** The built-in book with {@code limit.disk.fill_warning_days} set to this number, as a local book would. */
    private static RulebookService withFillWarningDays(double days) {
        Rulebook book = RulebookService.builtin().current();
        Map<String, LimitDef> defs = new LinkedHashMap<>(book.limitDefs());
        LimitDef old = defs.get("limit.disk.fill_warning_days");
        defs.put("limit.disk.fill_warning_days", new LimitDef(days, old.conf(), old.display(), old.min(), old.max()));
        return new RulebookService(new Rulebook(book.id(), book.version(), book.rules(), book.limits(), book.lists(),
                book.text(), book.factsRead(), book.minWatchtower(), book.maxWatchtower(), defs, book.limitSources(),
                book.listSources(), book.textSources(), book.textArgs(), book.declaredFacts()));
    }

    /** The bag the producer builds from a filling projection, with the service's own limits. */
    private static Facts fillBag(double days, RulebookService svc) {
        JsonObject ops = JsonParser.parseString("{\"disk_projection\":{\"verdict\":\"filling\",\"days_until_full\":"
                + days + ",\"confidence\":\"ok\",\"message\":\"Fills soon.\"}}").getAsJsonObject();
        Facts.Builder b = Facts.builder(CAT).scope(SCOPE);
        new IssueFactsProducer().produce(new FactInputs(SCOPE, ops, null, null, List.of(), List.of(),
                svc.limitResolver()), b);
        return b.build();
    }

    /** The same facts by hand, without {@code disk_projection.severity}. */
    private static Facts fillBagWithoutSeverityFact(double days) {
        return Facts.builder(CAT).scope(SCOPE).put("disk_projection.verdict", "filling")
                .put("disk_projection.days_until_full", days).put("disk_projection.confidence", "ok")
                .put("disk_projection.summary", "Fills soon.").build();
    }

    private static String fillSeverity(Facts bag, RulebookService svc) {
        List<Finding> rows = new Findings(svc, System::nanoTime)
                .evaluate(new FactSet(SCOPE, List.of(), List.of(bag), null, null)).issues().stream()
                .filter(f -> FILL_RULE.equals(f.ruleId())).toList();
        assertEquals(1, rows.size(), "one disk-fill row for " + bag);
        return String.valueOf(rows.getFirst().result().get("severity"));
    }

    @Test
    void fillSeverityFromRule() {
        RulebookService builtin = RulebookService.builtin();
        assertEquals("warning", fillSeverity(fillBag(2.9, builtin), builtin), "2.9 days at the default edge of 3");
        assertEquals("info", fillSeverity(fillBag(3.1, builtin), builtin), "3.1 days at the default edge of 3");
        // The rule reads the limit itself: the same answers with no severity fact in the bag.
        assertEquals("warning", fillSeverity(fillBagWithoutSeverityFact(2.9), builtin));
        assertEquals("info", fillSeverity(fillBagWithoutSeverityFact(3.1), builtin));
        // Exactly on the edge is still a warning (at_most).
        assertEquals("warning", fillSeverity(fillBag(3.0, builtin), builtin), "3.0 days at the default edge of 3");
        assertEquals("warning", fillSeverity(fillBagWithoutSeverityFact(3.0), builtin), "3.0 days, no severity fact");
        // A local book with the limit at 5 moves the cut.
        RulebookService five = withFillWarningDays(5);
        assertEquals("warning", fillSeverity(fillBag(4.0, five), five), "4 days with the edge at 5");
        assertEquals("info", fillSeverity(fillBag(5.1, five), five), "5.1 days with the edge at 5");
        assertEquals("warning", fillSeverity(fillBagWithoutSeverityFact(4.0), five));
    }

    @Test
    void severityFactKept() {
        // Still published, with the same words, for local rules.
        assertTrue(new IssueFactsProducer().produces().contains("disk_projection.severity"));
        RulebookService builtin = RulebookService.builtin();
        assertEquals("warning", fillBag(2.9, builtin).get("disk_projection.severity").orElseThrow());
        assertEquals("warning", fillBag(3.0, builtin).get("disk_projection.severity").orElseThrow());
        assertEquals("info", fillBag(3.1, builtin).get("disk_projection.severity").orElseThrow());
        RulebookService five = withFillWarningDays(5);
        assertEquals("warning", fillBag(4.0, five).get("disk_projection.severity").orElseThrow());
        absent(facts("{\"disk_projection\":{\"verdict\":\"stable\"}}"), "disk_projection.severity");
        // Nothing built-in reads it.
        List<String> readers = builtin.current().rules().stream()
                .filter(r -> r.factsRead().contains("disk_projection.severity")).map(Rule::id).toList();
        assertEquals(List.of(), readers, "built-in rules that read disk_projection.severity");
    }

    // ---- backup

    @Test
    void backupStatusAndAgeFromLastBackup() {
        Facts f = facts("{\"backups_live\":{\"last_backup\":{\"status\":\"ok\",\"age_hours\":5.5}}}");
        assertEquals("ok", f.get("backup.status").orElseThrow());
        assertEquals(5.5, num(f, "backup.age_hours"));
        absent(f, "backup.stale");
    }

    @Test
    void backupAgeFromDaysAndStaleFlag() {
        Facts f = facts("{\"backups_live\":{\"last_backup\":{\"status\":\"stale\",\"age_days\":2,\"stale\":true}}}");
        assertEquals("stale", f.get("backup.status").orElseThrow());
        assertEquals(48.0, num(f, "backup.age_hours"));
        assertEquals(Boolean.TRUE, f.get("backup.stale").orElseThrow());
    }

    @Test
    void backupLegacyTopLevelUsesOverallWhenThereIsNoLastBackup() {
        Facts f = facts("{\"backups_live\":{\"overall\":\"missing\",\"age_hours\":9}}");
        assertEquals("missing", f.get("backup.status").orElseThrow());
        assertEquals(9.0, num(f, "backup.age_hours"));
        // With a last_backup block, overall is not used.
        absent(facts("{\"backups_live\":{\"overall\":\"missing\",\"last_backup\":{\"age_hours\":1}}}"), "backup.status");
        absent(facts("{}"), "backup.status");
        absent(facts("{}"), "backup.age_hours");
    }

    /** Board data 9.5: a cloud source in state ok counts as a recent backup, so no stale and no not-found facts. */
    @Test
    void aCloudSourceInStateOkCountsAsARecentBackup() {
        String base = "\"backups_live\":{\"last_backup\":{\"status\":\"not_found\",\"age_days\":9,\"stale\":true}}";
        Facts without = facts("{" + base + "}");
        assertEquals(Boolean.TRUE, without.get("backup.stale").orElseThrow());
        assertEquals(Boolean.TRUE, without.get("backup.not_found").orElseThrow());
        Facts cloudOff = facts("{" + base + ",\"backup_cloud_ok\":false}");
        assertEquals(Boolean.TRUE, cloudOff.get("backup.stale").orElseThrow());
        Facts with = facts("{" + base + ",\"backup_cloud_ok\":true}");
        assertEquals(Boolean.FALSE, with.get("backup.stale").orElseThrow());
        assertEquals(Boolean.FALSE, with.get("backup.not_found").orElseThrow());
    }

    // ---- lag

    private static final String LAG = "{\"lag_issues\":{\"entries\":["
            + "{\"severity\":\"warning\",\"time\":\"2026-11-09T10:00:00Z\",\"title\":\"older warning\",\"resolved\":false},"
            + "{\"severity\":\"critical\",\"time\":\"2026-11-09T11:00:00Z\",\"title\":\"newest open\",\"resolved\":false},"
            + "{\"severity\":\"critical\",\"time\":\"2026-11-09T11:30:00Z\",\"title\":\"newest but resolved\",\"resolved\":true}"
            + "]}}";

    @Test
    void lagStreakSecondsIsPublishedEvenWithNoEntries() {
        assertEquals(15.0, num(facts("{\"lag_issues\":{\"streak_seconds\":15}}"), "lag.streak_seconds"));
        assertEquals(0.0, num(facts("{\"lag_issues\":{\"streak_seconds\":0,\"entries\":[]}}"),
                "lag.streak_seconds"));
        assertEquals(30.0, num(facts("{\"lag_issues\":{\"streak_seconds\":30,\"entries\":[]}}"),
                "lag.streak_seconds"));
        absent(facts("{\"lag_issues\":{\"entries\":[]}}"), "lag.streak_seconds");
        absent(facts("{}"), "lag.streak_seconds");
    }

    @Test
    void lagOpenCountsUnresolvedEntries() {
        assertEquals(2.0, num(facts(LAG), "lag.open"));
        assertEquals(0.0, num(facts("{\"lag_issues\":{\"entries\":[]}}"), "lag.open"));
        absent(facts("{}"), "lag.open");
    }

    @Test
    void lagCriticalIsAnyOpenCriticalOrError() {
        assertEquals(Boolean.TRUE, facts(LAG).get("lag.critical").orElseThrow());
        assertEquals(Boolean.FALSE, facts("{\"lag_issues\":{\"entries\":["
                + "{\"severity\":\"warning\",\"resolved\":false},{\"severity\":\"critical\",\"resolved\":true}]}}")
                .get("lag.critical").orElseThrow());
        assertEquals(Boolean.TRUE, facts("{\"lag_issues\":{\"entries\":[{\"severity\":\"error\"}]}}")
                .get("lag.critical").orElseThrow());
        absent(facts("{}"), "lag.critical");
    }

    @Test
    void lagIncidentLastMessageIsTheNewestOpenTitle() {
        assertEquals("newest open", facts(LAG).get("lag.incident.last_message").orElseThrow());
        // No time on the entries: the last open entry in the list wins.
        assertEquals("second", facts("{\"lag_issues\":{\"entries\":[{\"title\":\"first\"},{\"title\":\"second\"}]}}")
                .get("lag.incident.last_message").orElseThrow());
        // Nothing open, or no title: absent, so the rule falls back to the report sentence.
        absent(facts("{\"lag_issues\":{\"entries\":[{\"title\":\"gone\",\"resolved\":true}]}}"),
                "lag.incident.last_message");
        absent(facts("{\"lag_issues\":{\"entries\":[{\"severity\":\"warning\"}]}}"), "lag.incident.last_message");
        absent(facts("{}"), "lag.incident.last_message");
    }

    // ---- soft hang

    @Test
    void softHangActive() {
        assertEquals(Boolean.TRUE, facts("{\"soft_hang\":{\"active\":true,\"stall_seconds\":40}}")
                .get("soft_hang.active").orElseThrow());
        assertEquals(Boolean.FALSE, facts("{\"soft_hang\":{\"active\":false}}").get("soft_hang.active").orElseThrow());
        absent(facts("{}"), "soft_hang.active");
    }

    // ---- what the producer names

    @Test
    void producesNamesTheNewFacts() {
        assertTrue(new IssueFactsProducer().produces().containsAll(List.of(
                "log.gap_minutes", "disk.jump_active", "disk_projection.verdict", "disk_projection.days_until_full",
                "disk_projection.fill_rate_gb_per_day", "disk_projection.confidence", "disk_projection.sample_minutes",
                "live.disk_use_pct", "backup.status", "backup.age_hours", "backup.stale", "lag.open", "lag.critical",
                "lag.incident.last_message", "soft_hang.active")));
    }
}
