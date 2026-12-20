package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RulebookLoaderTest {

    @TempDir
    Path root;

    private static final String GOOD = """
            id: issue.lag.mspt-high
            shows_on: issues
            applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
            priority: 50
            when: { fact: mc.tps.overworld.mspt, above: 50 }
            result: { severity: warning }
            text: { summary: Tick lag detected }
            """;

    private void put(String rel, String content) throws IOException {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    private LoadResult load() {
        return RulebookLoader.loadFolder(root, Source.LOCAL);
    }

    private static List<Diagnostic> at(LoadResult r, Level level) {
        return r.diagnostics().stream().filter(d -> d.level() == level).toList();
    }

    private static String named(String id) {
        return GOOD.replace("issue.lag.mspt-high", id);
    }

    @Test
    void goodFileLoadsOneRule() throws Exception {
        put("rules/issue/lag/mspt-high.yaml", GOOD);
        LoadResult r = load();
        assertEquals(List.of(), at(r, Level.ERROR));
        assertEquals(1, r.book().rules().size());
        assertEquals("issue.lag.mspt-high", r.book().rules().get(0).id());
        assertEquals(Source.LOCAL, r.book().rules().get(0).source());
        assertTrue(r.book().factsRead().contains("mc.tps.overworld.mspt"));
    }

    @Test
    void badIndentIsASyntaxErrorWithPosition() throws Exception {
        put("rules/issue/lag/mspt-high.yaml", GOOD.replace("priority: 50", "  priority: 50"));
        LoadResult r = load();
        assertEquals(0, r.book().rules().size());
        Diagnostic d = at(r, Level.ERROR).get(0);
        assertEquals("rules/issue/lag/mspt-high.yaml", d.file());
        assertTrue(d.line() > 0);
        assertTrue(d.message().contains("YAML syntax"), d.message());
        assertTrue(d.message().contains("column"), d.message());
    }

    @Test
    void unknownKeyGetsASuggestion() throws Exception {
        put("rules/issue/lag/mspt-high.yaml", GOOD.replace("shows_on:", "shwos_on:") + "shows_on: issues\n");
        LoadResult r = load();
        assertEquals(0, r.book().rules().size());
        assertTrue(at(r, Level.ERROR).stream().anyMatch(d -> d.message().contains("Did you mean 'shows_on'")));
    }

    @Test
    void bannedWordIsAnError() throws Exception {
        put("rules/issue/lag/mspt-high.yaml", GOOD.replace("Tick lag detected", "Please run exec now"));
        LoadResult r = load();
        assertEquals(0, r.book().rules().size());
        assertTrue(at(r, Level.ERROR).stream().anyMatch(d -> d.message().contains("exec")));
    }

    @Test
    void unknownFactSkipsTheRuleWithAWarning() throws Exception {
        put("rules/issue/lag/mspt-high.yaml",
                GOOD.replace("mc.tps.overworld.mspt, above: 50", "crash.text.combnied, contains: oom"));
        LoadResult r = load();
        assertEquals(0, r.book().rules().size());
        assertEquals(List.of(), at(r, Level.ERROR));
        Diagnostic w = at(r, Level.WARNING).get(0);
        assertTrue(w.message().startsWith(Diagnostic.UNKNOWN_FACT), w.message());
        assertTrue(w.message().contains("Did you mean 'crash.text.combined'"), w.message());
    }

    @Test
    void duplicateIdKeepsTheFirst() throws Exception {
        put("rules/issue/lag/mspt-high.yaml", GOOD);
        put("rules/issue/lag/zzz-copy.yaml", GOOD);
        LoadResult r = load();
        assertEquals(1, r.book().rules().size());
        List<Diagnostic> errs = at(r, Level.ERROR);
        assertEquals(1, errs.size());
        assertEquals("rules/issue/lag/zzz-copy.yaml", errs.get(0).file());
        assertTrue(errs.get(0).message().contains("already used"), errs.get(0).message());
        assertEquals(1, errs.get(0).line());
    }

    @Test
    void duplicateKeyInOneMapIsAnError() throws Exception {
        put("rules/issue/lag/mspt-high.yaml", GOOD + "priority: 60\n");
        LoadResult r = load();
        assertEquals(0, r.book().rules().size());
        assertFalse(at(r, Level.ERROR).isEmpty());
    }

    @Test
    void aliasesAreRefused() throws Exception {
        put("rules/issue/lag/mspt-high.yaml", GOOD + "group: &g abc\nreplaces: *g\n");
        LoadResult r = load();
        assertEquals(0, r.book().rules().size());
        assertTrue(at(r, Level.ERROR).stream().anyMatch(d -> d.message().contains("alias")
                || d.message().contains("anchor")));
    }

    @Test
    void customTagsAreRefused() throws Exception {
        put("rules/issue/lag/mspt-high.yaml", GOOD.replace("Tick lag detected", "!!java.lang.Runtime x"));
        LoadResult r = load();
        assertEquals(0, r.book().rules().size());
        assertTrue(at(r, Level.ERROR).stream().anyMatch(d -> d.message().contains("tag")), r.diagnostics().toString());
    }

    @Test
    void oversizedFileIsOneErrorAndOthersStillLoad() throws Exception {
        put("rules/issue/lag/mspt-high.yaml", GOOD);
        put("rules/issue/lag/huge.yaml", "# " + "a".repeat(RulebookLoader.MAX_FILE_CODE_POINTS) + "\n" + GOOD);
        LoadResult r = load();
        assertEquals(1, r.book().rules().size());
        List<Diagnostic> errs = at(r, Level.ERROR);
        assertEquals(1, errs.size());
        assertEquals("rules/issue/lag/huge.yaml", errs.get(0).file());
    }

    @Test
    void oneBadFileDoesNotStopOthers() throws Exception {
        put("rules/issue/lag/a-one.yaml", named("issue.lag.a-one"));
        put("rules/issue/lag/b-two.yaml", "id: [unclosed\n  nonsense: : :\n");
        put("rules/issue/lag/c-three.yaml", named("issue.lag.c-three"));
        LoadResult r = load();
        assertEquals(List.of("issue.lag.a-one", "issue.lag.c-three"),
                r.book().rules().stream().map(Rule::id).toList());
        assertEquals(1, at(r, Level.ERROR).size());
    }

    @Test
    void filePathMustMatchTheId() throws Exception {
        put("rules/issue/lag/wrong-name.yaml", GOOD);
        LoadResult r = load();
        assertEquals(0, r.book().rules().size());
        Diagnostic d = at(r, Level.ERROR).get(0);
        assertTrue(d.message().contains("rules/issue/lag/mspt-high.yaml"), d.message());
        assertEquals(1, d.line());
    }

    @Test
    void limitTimesAccepted() throws Exception {
        put("rules/issue/lag/mspt-high.yaml", GOOD.replace("mc.tps.overworld.mspt, above: 50",
                "mc.tps.overworld.mspt, above: { limit: limit.disk.warn_free_gb, times: 0.5 }"));
        LoadResult r = load();
        assertEquals(List.of(), at(r, Level.ERROR));
        assertEquals(1, r.book().rules().size());
    }

    @Test
    void timesOnAListOrParamOrBadNumberIsAnError() throws Exception {
        for (String bad : List.of("{ list: names, times: 2 }", "{ param: x, times: 2 }", "{ limit: x, times: 0 }",
                "{ limit: x, times: -1 }", "{ limit: x, times: .inf }", "{ limit: x, times: abc }")) {
            put("rules/issue/lag/mspt-high.yaml", GOOD.replace("above: 50", "above: " + bad));
            LoadResult r = load();
            assertEquals(0, r.book().rules().size(), bad);
            assertFalse(at(r, Level.ERROR).isEmpty(), bad);
        }
    }

    @Test
    void testHookFailureDropsBuiltinRulesAndWarnsOnLocalOnes() throws Exception {
        put("rules/issue/lag/mspt-high.yaml", GOOD);
        RulebookLoader.TestHook failing = (rule, node) -> List.of("must_match sample-a gave no finding");

        LoadResult local = RulebookLoader.loadFolder(root, Source.LOCAL, failing);
        assertEquals(1, local.book().rules().size());
        assertEquals(List.of(), at(local, Level.ERROR));
        Diagnostic w = at(local, Level.WARNING).get(0);
        assertTrue(w.message().contains("issue.lag.mspt-high") && w.message().contains("sample-a"), w.message());

        LoadResult builtin = RulebookLoader.loadFolder(root, Source.BUILTIN, failing);
        assertEquals(0, builtin.book().rules().size());
        assertEquals(1, at(builtin, Level.ERROR).size());
    }

    @Test
    void missingFolderIsAnError() {
        LoadResult r = RulebookLoader.loadFolder(root.resolve("nope"), Source.LOCAL);
        assertEquals(0, r.book().rules().size());
        assertEquals(1, at(r, Level.ERROR).size());
    }

    @Test
    void legacyKeyCannotSkipThePathCheck() throws Exception {
        put("rules/issue/lag/wrong-name.yaml", GOOD + "legacy: true\n");
        LoadResult r = load();
        assertEquals(0, r.book().rules().size());
        assertTrue(at(r, Level.ERROR).stream().anyMatch(d -> d.message().contains("Unknown key 'legacy'")),
                r.diagnostics().toString());
    }

    @Test
    void aThrowingCheckOnOneFileDoesNotStopTheOthers() throws Exception {
        put("rules/issue/lag/a-one.yaml", named("issue.lag.a-one"));
        put("rules/issue/lag/b-two.yaml", named("issue.lag.b-two"));
        put("rules/issue/lag/c-three.yaml", named("issue.lag.c-three"));
        RulebookLoader.TestHook boom = (rule, node) -> {
            if (rule.id().equals("issue.lag.b-two")) {
                throw new IllegalStateException("boom");
            }
            return List.of();
        };
        LoadResult r = RulebookLoader.loadFolder(root, Source.LOCAL, boom);
        assertEquals(List.of("issue.lag.a-one", "issue.lag.c-three"),
                r.book().rules().stream().map(Rule::id).toList());
        List<Diagnostic> errs = at(r, Level.ERROR);
        assertEquals(1, errs.size());
        assertEquals("rules/issue/lag/b-two.yaml", errs.get(0).file());

        RulebookLoader.TestHook overflow = (rule, node) -> {
            if (rule.id().equals("issue.lag.b-two")) {
                throw new StackOverflowError();
            }
            return List.of();
        };
        assertEquals(2, RulebookLoader.loadFolder(root, Source.LOCAL, overflow).book().rules().size());
    }

    @Test
    void codePointCapCountsCodePointsNotChars() throws Exception {
        String atCap = withAstralComment(RulebookLoader.MAX_FILE_CODE_POINTS);
        assertEquals(RulebookLoader.MAX_FILE_CODE_POINTS, atCap.codePointCount(0, atCap.length()));
        put("rules/issue/lag/mspt-high.yaml", atCap);
        LoadResult ok = load();
        assertEquals(List.of(), at(ok, Level.ERROR));
        assertEquals(1, ok.book().rules().size());

        put("rules/issue/lag/mspt-high.yaml", withAstralComment(RulebookLoader.MAX_FILE_CODE_POINTS + 1));
        LoadResult over = load();
        assertEquals(0, over.book().rules().size());
        assertEquals(1, at(over, Level.ERROR).size());
        assertTrue(at(over, Level.ERROR).get(0).message().contains("longer than"));
    }

    private static String withAstralComment(int totalCodePoints) {
        int pad = totalCodePoints - GOOD.codePointCount(0, GOOD.length()) - 2;
        return GOOD + "#" + new String(Character.toChars(0x1F600)).repeat(pad) + "\n";
    }

    // ---- bundle ----

    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bo)) {
            gz.write(raw);
        }
        return bo.toByteArray();
    }

    private static String bundleOf(List<String> ids) {
        StringBuilder sb = new StringBuilder("{ \"id\": \"b\", \"version\": \"1\", \"rules\": [");
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            sb.append(i == 0 ? "" : ",").append("{ \"file\": \"rules/").append(id.replace('.', '/'))
                    .append(".yaml\", \"rule\": { \"id\": \"").append(id).append("\", \"shows_on\": \"issues\","
                    + " \"applies_to\": { \"minecraft\": [\"all versions\"], \"loader\": [\"all loaders\"] },"
                    + " \"priority\": 50, \"when\": { \"fact\": \"mc.tps.overworld.mspt\", \"above\": 50 },"
                    + " \"result\": { \"severity\": \"warning\" }, \"text\": { \"summary\": \"x\" } } }");
        }
        return sb.append("] }").toString();
    }

    private static LoadResult bundle(String json, Source source, RulebookLoader.TestHook hook) throws IOException {
        return RulebookLoader.loadBundle(new ByteArrayInputStream(gzip(json.getBytes(StandardCharsets.UTF_8))),
                source, hook);
    }

    @Test
    void bundleOverTwoMegabytesIsRefused() throws Exception {
        byte[] noise = new byte[3 * 1024 * 1024];
        new Random(7).nextBytes(noise);
        byte[] big = gzip(noise);
        assertTrue(big.length > 2 * 1024 * 1024);
        LoadResult r = RulebookLoader.loadBundle(new ByteArrayInputStream(big), Source.OFFICIAL);
        assertEquals(0, r.book().rules().size());
        assertEquals(1, at(r, Level.ERROR).size());
        assertTrue(r.diagnostics().get(0).message().contains("2 MB"));
    }

    @Test
    void bundleTextEntryWithBadFormatOrUnknownFactIsAnError() throws Exception {
        String json = """
                { "id": "official", "version": "1", "limits": {}, "lists": {},
                  "text": { "k": "{mc.tps.overworld.mspt:bad}", "j": "{no.such.fact}", "ok": "{mc.tps.overworld.mspt:1dp}" },
                  "rules": [] }
                """;
        LoadResult r = bundle(json, Source.OFFICIAL, RulebookLoader.TestHook.NONE);
        List<Diagnostic> errors = r.diagnostics().stream().filter(d -> d.level() == Diagnostic.Level.ERROR).toList();
        assertEquals(2, errors.size(), errors.toString());
        assertTrue(errors.get(0).message().contains("bad"), errors.get(0).message());
        assertTrue(errors.get(1).message().contains("no.such.fact"), errors.get(1).message());
    }

    @Test
    void gzipBombIsRefusedAtTheUnpackedCap() throws Exception {
        byte[] packed = gzip(new byte[20 * 1024 * 1024]);
        assertTrue(packed.length < 2 * 1024 * 1024);
        LoadResult r = RulebookLoader.loadBundle(new ByteArrayInputStream(packed), Source.OFFICIAL);
        assertEquals(0, r.book().rules().size());
        assertEquals(1, r.diagnostics().size());
        assertEquals(Level.ERROR, r.diagnostics().get(0).level());
        assertTrue(r.diagnostics().get(0).message().contains("8 MB"), r.diagnostics().get(0).message());
    }

    @Test
    void notGzipIsAnError() {
        LoadResult r = RulebookLoader.loadBundle(
                new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8)), Source.OFFICIAL);
        assertEquals(0, r.book().rules().size());
        assertEquals(1, at(r, Level.ERROR).size());
    }

    @Test
    void handBuiltBundleLoadsItsRule() throws Exception {
        String json = """
                { "id": "official", "version": "2026.10.31",
                  "limits": { "limit.disk.warn_free_gb": 10, "ratio": 0.5 },
                  "lists": { "bad-mods": ["a", "b"] },
                  "text": { "k": "words" },
                  "facts": ["mc.tps.overworld.mspt"],
                  "rules": [ { "file": "rules/issue/lag/mspt-high.yaml", "rule": {
                      "id": "issue.lag.mspt-high", "shows_on": "issues",
                      "applies_to": { "minecraft": ["all versions"], "loader": ["all loaders"] },
                      "priority": 50,
                      "when": { "fact": "mc.tps.overworld.mspt", "above": 50 },
                      "result": { "severity": "warning" },
                      "text": { "summary": "Tick lag detected" } } } ] }
                """;
        LoadResult r = bundle(json, Source.OFFICIAL, RulebookLoader.TestHook.NONE);
        assertEquals(List.of(), r.diagnostics());
        assertEquals("official", r.book().id());
        assertEquals("2026.10.31", r.book().version());
        assertEquals(1, r.book().rules().size());
        assertEquals("issue.lag.mspt-high", r.book().rules().get(0).id());
        assertEquals(Source.OFFICIAL, r.book().rules().get(0).source());
        assertEquals(List.of("a", "b"), r.book().lists().get("bad-mods"));
        assertEquals("words", r.book().text().get("k"));
        assertEquals(10L, r.book().limits().get("limit.disk.warn_free_gb"));
        assertEquals(0.5, r.book().limits().get("ratio"));
    }

    @Test
    void bundleRuleWithBadFileIsSkippedOthersLoad() throws Exception {
        String ok = bundleOf(List.of("issue.lag.mspt-high"));
        String rule = ok.substring(ok.indexOf("\"rule\": ") + 8, ok.length() - 4);
        String json = "{ \"id\": \"b\", \"version\": \"1\", \"rules\": ["
                + "{ \"file\": \"rules/issue/lag/other.yaml\", \"rule\": " + rule + " },"
                + "{ \"file\": \"rules/issue/lag/mspt-high.yaml\", \"rule\": " + rule + " } ] }";
        LoadResult r = bundle(json, Source.OFFICIAL, RulebookLoader.TestHook.NONE);
        assertEquals(1, r.book().rules().size());
        assertEquals(1, at(r, Level.ERROR).size());
    }

    @Test
    void aThrowingCheckOnOneBundleRuleDoesNotStopTheOthers() throws Exception {
        String json = bundleOf(List.of("issue.lag.a-one", "issue.lag.b-two", "issue.lag.c-three"));
        RulebookLoader.TestHook boom = (rule, node) -> {
            if (rule.id().equals("issue.lag.b-two")) {
                throw new IllegalStateException("boom");
            }
            return List.of();
        };
        LoadResult r = bundle(json, Source.OFFICIAL, boom);
        assertEquals(2, r.book().rules().size());
        assertEquals(1, at(r, Level.ERROR).size());
    }

    @Test
    void aRuleDroppedByTheTestHookDoesNotBlockALaterValidCopy() throws Exception {
        String json = bundleOf(List.of("issue.lag.a-one", "issue.lag.a-one"));
        int[] calls = {0};
        RulebookLoader.TestHook firstFails = (rule, node) -> calls[0]++ == 0 ? List.of("sample failed") : List.of();
        LoadResult r = bundle(json, Source.OFFICIAL, firstFails);
        assertEquals(1, r.book().rules().size());
        assertEquals(1, at(r, Level.ERROR).size());
        assertFalse(at(r, Level.ERROR).get(0).message().contains("already used"));
    }

    // ---- bundle writer and rule tests ----

    private static final String WITH_TESTS = GOOD + "tests:\n  - must_match: [hot]\n  - must_not_match: [cool]\n";

    private void putSamples(double hot, double cool) throws IOException {
        put("samples/hot.json", "{ \"facts\": { \"mc.tps.overworld.mspt\": " + hot + " } }");
        put("samples/cool.json", "{ \"facts\": { \"mc.tps.overworld.mspt\": " + cool + " } }");
    }

    @Test
    void bundleRoundTripOfGoodFolderMatches() throws Exception {
        put("rules/issue/lag/mspt-high.yaml", GOOD);
        put("rules/issue/lag/other-lag.yaml", named("issue.lag.other-lag").replace("above: 50", "above: 80.5"));
        LoadResult folder = RulebookLoader.loadFolder(root, Source.OFFICIAL, RulebookLoader.TestHook.NONE);
        assertEquals(List.of(), folder.diagnostics());
        byte[] packed = RulebookBundleWriter.write(
                new RulebookBundleWriter.Header("folder", "", null, null, null),
                List.of(new RulebookBundleWriter.RuleFile("rules/issue/lag/mspt-high.yaml", GOOD),
                        new RulebookBundleWriter.RuleFile("rules/issue/lag/other-lag.yaml",
                                named("issue.lag.other-lag").replace("above: 50", "above: 80.5"))));
        LoadResult viaBundle = RulebookLoader.loadBundle(new ByteArrayInputStream(packed), Source.OFFICIAL);
        assertEquals(List.of(), viaBundle.diagnostics());
        assertEquals(folder.book().rules().size(), viaBundle.book().rules().size());
        assertEquals(folder.book().factsRead(), viaBundle.book().factsRead());
        for (int i = 0; i < folder.book().rules().size(); i++) {
            Rule a = folder.book().rules().get(i);
            Rule b = viaBundle.book().rules().get(i);
            assertEquals(a.id(), b.id());
            assertEquals(a.priority(), b.priority());
            assertEquals(a.resultSpec(), b.resultSpec());
            assertEquals(a.textSpec(), b.textSpec());
            assertEquals(a.factsRead(), b.factsRead());
        }
    }

    @Test
    void localRuleFailingTestWarns() throws Exception {
        // Spec line 141: a failing test is an ERROR and drops the rule for built-in and official rules;
        // for a local rule it is a WARNING and the rule is kept.
        put("rules/issue/lag/mspt-high.yaml", WITH_TESTS);
        putSamples(40, 40);
        LoadResult local = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), at(local, Level.ERROR));
        assertEquals(1, local.book().rules().size());
        List<Diagnostic> warns = at(local, Level.WARNING);
        assertEquals(1, warns.size(), local.diagnostics().toString());
        assertEquals("issue.lag.mspt-high", warns.get(0).ruleId());
        assertTrue(warns.get(0).message().contains("must_match hot"), warns.get(0).message());

        LoadResult official = RulebookLoader.loadFolder(root, Source.OFFICIAL);
        assertEquals(0, official.book().rules().size());
        assertEquals(1, at(official, Level.ERROR).size());

        putSamples(60, 40);
        LoadResult ok = RulebookLoader.loadFolder(root, Source.OFFICIAL);
        assertEquals(List.of(), ok.diagnostics());
        assertEquals(1, ok.book().rules().size());
    }
}
