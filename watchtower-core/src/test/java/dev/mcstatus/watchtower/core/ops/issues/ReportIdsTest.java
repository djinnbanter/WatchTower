package dev.mcstatus.watchtower.core.ops.issues;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R11 T12 (D5 A): the report raisers stay in Java and emit the rule ids from the shared table. Every id they
 * raise has a rule id, a row def in the report window, and a place in the id map.
 */
class ReportIdsTest {

    private static final Instant T0 = Instant.parse("2026-11-09T12:00:00Z");
    private static final IssueLifecycle LIFE =
            new IssueLifecycle(LimitResolver.bookOnly(RulebookService.builtin().current()));

    /** Raised by Java only, with no rule id and no move: they keep their names. */
    private static final Set<String> JAVA_ONLY = Set.of("DH_PREGEN_INFO", "STORAGE_FALLBACK");

    /** Rule ids raised by a report raiser that were born after the rulebook move, so they have no old id. */
    private static final Set<String> NEW_SINCE_RULEBOOK = Set.of("issue.memory.oom-metaspace");

    /**
     * DR command rows, the viewer keeps its own names (spec 6, D42(4)): they move like any report id, but the DR
     * viewer's map in {@code bundleIngest.js} does not list them, so they are left out of its expected map only.
     */
    private static final Set<String> DR_ONLY = Set.of("CRASH_LOOP", "MISSING_CRASH_REPORT", "MOD_SET_CHANGED");

    private static Path root(String rel) {
        Path p = Path.of(rel);
        if (!Files.exists(p)) {
            p = Path.of("..", rel);
        }
        assertTrue(Files.exists(p), "missing: " + p.toAbsolutePath());
        return p;
    }

    private static Set<String> scan(Path file, Pattern p) throws IOException {
        Set<String> out = new TreeSet<>();
        Matcher m = p.matcher(Files.readString(file, StandardCharsets.UTF_8));
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    /** The old ids the report raisers name: addIssue("X"), the collector's reportId("X"), and the reboot row. */
    private static Set<String> reportRaiserIds() throws IOException {
        Path src = root("watchtower-core/src/main/java/dev/mcstatus/watchtower/core");
        Set<String> ids = new TreeSet<>();
        ids.addAll(scan(src.resolve("analyze/FactsBuilder.java"),
                Pattern.compile("addIssue\\(\\s*\"([A-Z][A-Z0-9_]+)\"")));
        ids.addAll(scan(src.resolve("analyze/FactsBuilder.java"),
                Pattern.compile("reportId\\(\"([A-Z][A-Z0-9_]+)\"\\)")));
        ids.addAll(scan(src.resolve("collect/ModForensicsCollector.java"),
                Pattern.compile("reportId\\(\"([A-Z][A-Z0-9_]+)\"\\)")));
        // R15b D36: raisers that ask the report seam name their rule id as a literal ("issue.<group>.<name>"). Each
        // is read back as the old id it moved from; a rule id with no old id stays as it is, so it fails below.
        Pattern ruleId = Pattern.compile("\"(issue\\.[a-z0-9-]+\\.[a-z0-9-]+)\"");
        for (String file : List.of("analyze/FactsBuilder.java", "collect/ModForensicsCollector.java",
                "report/dr/DrCrashLoopAnalyzer.java", "report/dr/DrModListDiffAnalyzer.java")) {
            for (String id : scan(src.resolve(file), ruleId)) {
                ids.add(IssueIdMoves.oldReportId(id));
            }
        }
        return ids;
    }

    @Test
    void everyReportIdHasARule() throws IOException {
        Set<String> ids = reportRaiserIds();
        assertTrue(ids.size() >= 33, "source scan found too few ids, a pattern may have rotted: " + ids);
        Set<String> map = new HashSet<>();
        for (String line : Files.readAllLines(root("rulebook/id-map.tsv"), StandardCharsets.UTF_8)) {
            String[] cols = line.split("\t");
            if (!line.startsWith("#") && cols.length >= 2) {
                map.add(cols[1].trim());
            }
        }
        Set<String> shipped = new HashSet<>();
        for (String line : Files.readAllLines(root("rulebook/shipped-ids.txt"), StandardCharsets.UTF_8)) {
            shipped.add(line.trim());
        }
        for (String old : ids) {
            if (JAVA_ONLY.contains(old)) {
                assertTrue(IssueIdMoves.report(old).isEmpty(), old + " is Java only but the table moves it");
                continue;
            }
            if (NEW_SINCE_RULEBOOK.contains(old)) {
                assertTrue(IssueIdMoves.report(old).isEmpty(), old + " is new but the table moves it");
                assertTrue(shipped.contains(old), old + " is not in shipped-ids.txt");
                assertTrue(IssueKeys.find(old, IssueKeys.REPORT).isPresent(), old + " has no report-window def");
                continue;
            }
            IssueIdMoves.Move move = IssueIdMoves.report(old)
                    .orElseThrow(() -> new AssertionError("report raiser " + old + " has no rule id"));
            // The two split ids (DISK_HIGH, TICK_LAG): the id map names the old id and its live half, and the table names
            // the report half.
            boolean splitHalf = IssueIdMoves.live(old).map(l -> !l.key().equals(move.key())).orElse(false);
            assertTrue(map.contains(move.key()) || shipped.contains(move.key()) || shipped.contains(move.ruleId())
                            || splitHalf,
                    old + " moves to " + move.key() + ", which is in neither id-map.tsv nor shipped-ids.txt");
            assertTrue(IssueKeys.find(move.key(), IssueKeys.REPORT).isPresent(),
                    move.key() + " has no report-window def");
        }
    }

    @Test
    void everyEmittedReportIdIsTheTableId() throws IOException {
        for (String old : reportRaiserIds()) {
            assertEquals(IssueIdMoves.report(old).map(IssueIdMoves.Move::key).orElse(old), IssueIdMoves.reportId(old));
            assertEquals(old, IssueIdMoves.oldReportId(IssueIdMoves.reportId(old)), old);
        }
    }

    @Test
    void reportWindowHasADefForEveryNewReportId() {
        for (String old : List.of("SERVER_DOWN", "ABNORMAL_STOP", "SESSION_ATTACH", "SESSION_ATTACH_HISTORICAL", "OOM",
                "OOM_HEAP", "OOM_NATIVE", "SECURITY_BACKDOOR_MOD", "MOD_LOAD_FAILED", "MOD_UPDATE_CONFLICT",
                "CRASH_REPORT", "LOG_STALE", "PANEL_DOWN", "MANUAL_REBOOT", "BACKUP_NOT_FOUND",
                "BACKUP_NOT_CONFIGURED", "BACKUP_STALE", "DISK_HIGH", "DISK_FILL_PROJECTED", "MEM_LOW", "GC_PRESSURE",
                "TICK_LAG", "MSPT_HIGH", "TPS_LOW", "DH_PREGEN_STALL", "DH_PREGEN_THROTTLE", "CHUNKY_PREGEN_STALL",
                "CHUNKY_PREGEN_DEGRADED", "CHUNKY_PREGEN_THROTTLE", "CHUNK_GEN_DURING_PREGEN", "CORRUPTED_MOD_JAR",
                "CONFIG_CORRUPT", "FORENSICS_INDEX_STALE")) {
            String id = IssueIdMoves.reportId(old);
            assertTrue(id.startsWith("issue."), old + " -> " + id);
            IssueKeyDef def = IssueKeys.find(id, IssueKeys.REPORT).orElseThrow(
                    () -> new AssertionError("no report def for " + id));
            assertEquals(IssueKeys.REPORT, def.window(), id);
            assertTrue(def.allows(IssueKeys.REPORT), id);
        }
        // The two splits: the report half is its own id.
        assertEquals("issue.disk.high", IssueIdMoves.reportId("DISK_HIGH"));
        assertEquals("issue.lag.cant-keep-up", IssueIdMoves.reportId("TICK_LAG"));
        // A Java-only id keeps its name.
        assertEquals("DH_PREGEN_INFO", IssueIdMoves.reportId("DH_PREGEN_INFO"));
        // R15b D44: the DR command ids moved.
        assertEquals("issue.server.crash-loop", IssueIdMoves.reportId("CRASH_LOOP"));
    }

    private static IssuesLiveRecord reportRow(String id) {
        return IssuesLiveRecord.builder().id(id).key(id).severity("warning").message("m")
                .status(IssuesLiveSchema.STATUS_OPEN).window("report").source(IssuesLiveSchema.SOURCE_CATCHUP)
                .firstSeen(T0.minusSeconds(3600).toString()).lastSeen(T0.minusSeconds(60).toString())
                .evidenceFingerprint("fp").build();
    }

    @Test
    void carriedReportWindowRowIsClaimedWithNoDuplicateLogStale() {
        IssuesLiveRecord carried = reportRow("issue.log.stale");
        IssuesLiveRecord looked = IssuesLiveRecord.builder().id("issue.log.stale").key("issue.log.stale")
                .ruleId("issue.log.stale").ruleSource("builtin").ruleResolveAfter(1).severity("warning").message("m2")
                .status(IssuesLiveSchema.STATUS_OPEN).window("live").build();
        JsonObject ops = new JsonObject();
        ops.add("log_stale", new JsonObject());
        List<IssuesLiveRecord> after = LIFE.apply(List.of(carried),
                Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, T0.toString()).ops(ops).detected(List.of(looked))
                        .evaluatedKeys(Set.of("ISSUE.LOG.STALE")).build());
        List<IssuesLiveRecord> rows = after.stream()
                .filter(r -> r.normalizedKey().equals("ISSUE.LOG.STALE")).toList();
        assertEquals(1, rows.size(), "one row for issue.log.stale, got " + rows.size());
        assertEquals("live", rows.get(0).window());
        assertEquals(T0.minusSeconds(3600).toString(), rows.get(0).firstSeen(), "first_seen carried");
    }

    @Test
    void anOfficialRuleRowDoesNotClaimAReportRow() {
        IssuesLiveRecord carried = reportRow("issue.some.official");
        IssuesLiveRecord official = IssuesLiveRecord.builder().id("issue.some.official").key("issue.some.official")
                .ruleId("issue.some.official").ruleSource("official").severity("warning").message("m")
                .status(IssuesLiveSchema.STATUS_OPEN).window("live").build();
        List<IssuesLiveRecord> after = LIFE.apply(List.of(carried),
                Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, T0.toString()).detected(List.of(official)).build());
        assertEquals(2, after.size(), "a catch-all rule row never claims another window's row");
    }

    @Test
    void oldIdConfRegexMutesAReportRow(@TempDir Path tmp) {
        IssueSuppressionStore store =
                IssueSuppressionStore.load(tmp.resolve("state.json"), "", "^SERVER_DOWN$|^OOM_.*");
        JsonArray issues = new JsonArray();
        for (String id : List.of("issue.server.down", "issue.memory.oom-heap", "issue.memory.oom", "issue.panel.down")) {
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("message", "m");
            issues.add(o);
        }
        Set<String> left = new TreeSet<>();
        store.filterActive(issues).forEach(e -> left.add(e.getAsJsonObject().get("id").getAsString()));
        assertEquals(Set.of("issue.memory.oom", "issue.panel.down"), left);
        assertEquals(2, store.filterSuppressedOnly(issues).size());
        assertEquals("conf", store.mutedBy("issue.server.down", "SERVER_DOWN"));
        assertFalse("conf".equals(store.mutedBy("issue.panel.down", "PANEL_DOWN")));
    }

    /** Three live passes six minutes apart over one report-window row, nothing detected. */
    private static IssuesLiveRecord livePasses(String key, JsonObject ops, boolean tracking,
            List<IssuesLiveRecord> others) {
        List<IssuesLiveRecord> cur = new java.util.ArrayList<>(others);
        cur.add(reportRow(key));
        for (int i = 0; i < 3; i++) {
            Instant now = T0.plusSeconds(360L * i);
            cur = new java.util.ArrayList<>(LIFE.apply(cur,
                    Pass.builder(IssueKeys.LIVE, IssueKeys.LIVE, now.toString()).ops(ops).backupTracking(tracking)
                            .build()));
        }
        return cur.stream().filter(r -> r.key().equals(key)).findFirst().orElseThrow();
    }

    private static JsonObject blocks(String... names) {
        JsonObject o = new JsonObject();
        for (String n : names) {
            o.add(n, new JsonObject());
        }
        return o;
    }

    /** Old report key and the id it moved to. The old key's behaviour is what HEAD did. */
    private static final String[][] PAIRS = {
            {"BACKUP_STALE", "issue.backup.stale"}, {"BACKUP_NOT_FOUND", "issue.backup.not-found"},
            {"LOG_STALE", "issue.log.stale"}, {"MSPT_HIGH", "issue.lag.mspt-high"}, {"TPS_LOW", "issue.lag.tps-low"},
            {"TICK_LAG", "issue.lag.cant-keep-up"}, {"DISK_HIGH", "issue.disk.high"},
            {"DISK_FILL_PROJECTED", "issue.disk.fill-projected"}};

    @Test
    void reportBackupRowsCloseAsDetectorOffWhenTrackingIsOff() {
        for (String[] p : new String[][]{PAIRS[0], PAIRS[1]}) {
            IssuesLiveRecord old = livePasses(p[0], blocks("backups_live"), false, List.of());
            IssuesLiveRecord now = livePasses(p[1], blocks("backups_live"), false, List.of());
            assertEquals("resolved", old.status(), p[0]);
            assertEquals(old.status(), now.status(), p[1]);
            assertEquals(old.resolvedReason(), now.resolvedReason(), p[1]);
            assertEquals("detector_off", now.resolvedReason(), p[1]);
        }
    }

    @Test
    void reportRowStaysOpenWhenItsInputBlockIsMissing() {
        for (String[] p : PAIRS) {
            IssuesLiveRecord old = livePasses(p[0], blocks(), true, List.of());
            IssuesLiveRecord now = livePasses(p[1], blocks(), true, List.of());
            assertEquals(old.status(), now.status(), p[0] + " vs " + p[1]);
            assertEquals("open", now.status(), p[1] + " must stay open with its block missing");
        }
    }

    @Test
    void aMissingBackupKeepsTheReportStaleRowOpen() {
        IssuesLiveRecord notFound = IssuesLiveRecord.builder().id("issue.backup.not-found")
                .key("issue.backup.not-found").ruleId("issue.backup.not-found").ruleSource("builtin")
                .ruleResolveAfter(1).severity("warning").message("m").status(IssuesLiveSchema.STATUS_OPEN)
                .window("live").build();
        IssuesLiveRecord stale = livePasses("issue.backup.stale", blocks("backups_live"), true, List.of(notFound));
        assertEquals("open", stale.status(), "the backup check ended early, so the stale row was not looked at");
        IssuesLiveRecord alone = livePasses("issue.backup.stale", blocks("backups_live"), true, List.of());
        assertEquals("resolved", alone.status(), "with no missing backup the stale row still clears");
    }

    /** The DR viewer keeps its own copy of the table, to show old names. It must equal the shared table. */
    @Test
    void drViewerIdMapMatchesTheSharedTable() throws IOException {
        String js = Files.readString(root("web/dr-viewer/analyze/bundleIngest.js"), StandardCharsets.UTF_8);
        int start = js.indexOf("REPORT_ID_TO_VIEWER_ID = {");
        assertTrue(start >= 0, "map not found in bundleIngest.js");
        String body = js.substring(start, js.indexOf("};", start));
        java.util.Map<String, String> viewer = new java.util.TreeMap<>();
        Matcher m = Pattern.compile("'(issue[.][a-z.-]+)':[ ]*'([A-Z_]+)'").matcher(body);
        while (m.find()) {
            viewer.put(m.group(1), m.group(2));
        }
        java.util.Map<String, String> expected = new java.util.TreeMap<>();
        assertTrue(reportRaiserIds().containsAll(DR_ONLY), "a DR_ONLY id is no longer raised: " + DR_ONLY);
        for (String old : reportRaiserIds()) {
            if (!JAVA_ONLY.contains(old) && !DR_ONLY.contains(old) && !NEW_SINCE_RULEBOOK.contains(old)) {
                expected.put(IssueIdMoves.reportId(old), old);
            }
        }
        assertEquals(expected, viewer);
    }
}
