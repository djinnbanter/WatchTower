package dev.mcstatus.watchtower.core.ops.issues;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Who raises each built-in issue id. The live pass raises an id from a
 * rulebook rule; the report raisers stay in Java and write ids from the shared move table.
 */
class IssueWindowTest {

    /** Ids both a live rule and a report raiser write, and the maintainer approved as one condition each side. */
    private static final Set<String> SAME_CONDITION_BOTH_SIDES = Set.of(
            "issue.log.stale", "issue.disk.fill-projected", "issue.backup.not-found", "issue.backup.stale",
            "issue.server.abnormal-stop");

    /**
     * Move targets nothing raises yet: no rule file, no report raiser, and no Java raiser for the old key either
     * (DISK_LOW and CONNECTOR_PRESENT are written nowhere). They are new ids. The
     * test requires this list to stay exact, so writing either rule shows up as a failure that asks to remove the id.
     */
    private static final Set<String> NO_EMITTER_YET = Set.of("issue.disk.low", "issue.mod.connector-present");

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

    /**
     * The ids of the built-in rules the live pass runs: every rule file except a {@code window: report} one, which
     * only the report seam runs (R15b D37); its id is written by its Java report raiser instead.
     */
    private static Set<String> builtinRuleIds() throws IOException {
        Set<String> ids = new TreeSet<>();
        Pattern id = Pattern.compile("(?m)^id:\\s*(\\S+)\\s*$");
        Pattern reportOnly = Pattern.compile("\\bwindow:\\s*report\\b");
        try (Stream<Path> files = Files.walk(root("rulebook/rules"))) {
            for (Path f : (Iterable<Path>) files.filter(x -> x.toString().endsWith(".yaml"))::iterator) {
                if (reportOnly.matcher(Files.readString(f, StandardCharsets.UTF_8)).find()) {
                    continue;
                }
                ids.addAll(scan(f, id));
            }
        }
        return ids;
    }

    /** The ids the Java report raisers write: each old id they name, through the shared table. */
    private static Set<String> reportRaiserIds() throws IOException {
        Path src = root("watchtower-core/src/main/java/dev/mcstatus/watchtower/core");
        Pattern addIssue = Pattern.compile("addIssue\\(\\s*\"([A-Z][A-Z0-9_]+)\"");
        Pattern idProp = Pattern.compile("reportId\\(\"([A-Z][A-Z0-9_]+)\"\\)");
        Set<String> olds = new TreeSet<>();
        olds.addAll(scan(src.resolve("analyze/FactsBuilder.java"), addIssue));
        olds.addAll(scan(src.resolve("analyze/FactsBuilder.java"), idProp));
        olds.addAll(scan(src.resolve("collect/ModForensicsCollector.java"), idProp));
        // R15b D37: raisers that ask the report seam name their rule id as a literal ("issue.<group>.<name>"), read
        // back as the old id it moved from. Since task 7, addRebootIssue names its rule id as a literal too, so this
        // scan sees it.
        Pattern ruleId = Pattern.compile("\"(issue\\.[a-z0-9-]+\\.[a-z0-9-]+)\"");
        for (String file : List.of("analyze/FactsBuilder.java", "collect/ModForensicsCollector.java",
                "report/dr/DrCrashLoopAnalyzer.java", "report/dr/DrModListDiffAnalyzer.java")) {
            for (String id : scan(src.resolve(file), ruleId)) {
                olds.add(IssueIdMoves.oldReportId(id));
            }
        }
        assertTrue(olds.size() >= 30, "source scan found too few ids: " + olds);
        Set<String> ids = new TreeSet<>();
        for (String old : olds) {
            ids.add(IssueIdMoves.reportId(old));
        }
        return ids;
    }

    @Test
    void oneConditionPerId() throws IOException {
        Set<String> live = new TreeSet<>(builtinRuleIds());
        live.removeIf(id -> !id.startsWith("issue."));
        Set<String> both = new TreeSet<>(reportRaiserIds());
        both.retainAll(live);

        assertEquals(new TreeSet<>(SAME_CONDITION_BOTH_SIDES), both,
                "an id both a live rule and a report raiser write must be on the approved list");
    }

    @Test
    void everyMoveTargetHasAnEmitter() throws IOException {
        Set<String> targets = new TreeSet<>(IssueIdMoves.fixedTargets());
        for (String familyKey : List.of("MOD-create", "MOD_LOG:create", "MOD_JAR_DRIFT:create.jar",
                "CLIENT_ON_SERVER:iris", "EXTERNAL_KILL:oom", "SILENT_FAIL:kubejs|a.js", "WORLD_PRESSURE:item-storm",
                "JOIN_SYNC:missing_mod|jei", "WORLD_RISK_DISABLED:biomes")) {
            IssueIdMoves.live(familyKey).ifPresent(m -> targets.add(m.ruleId()));
        }
        assertTrue(targets.size() > 40, targets.toString());
        Set<String> emitters = new TreeSet<>(builtinRuleIds());
        emitters.addAll(reportRaiserIds());
        Set<String> orphans = new TreeSet<>(targets);
        orphans.removeAll(emitters);
        assertEquals(NO_EMITTER_YET, orphans,
                "a move target no built-in rule and no report raiser writes must be on the no-emitter-yet list");
        // Neither old key is raised by any Java raiser, so no carried row is orphaned by a raiser that still emits it.
        Path src = root("watchtower-core/src/main");
        try (Stream<Path> files = Files.walk(src)) {
            for (Path f : (Iterable<Path>) files.filter(x -> x.toString().endsWith(".java"))::iterator) {
                if (f.getFileName().toString().equals("IssueIdMoves.java")) {
                    continue;
                }
                String text = Files.readString(f, StandardCharsets.UTF_8);
                assertTrue(!text.contains("\"DISK_LOW\"") && !text.contains("\"CONNECTOR_PRESENT\""),
                        "a Java raiser still writes an old key whose target has no emitter: " + f);
            }
        }
    }
}
