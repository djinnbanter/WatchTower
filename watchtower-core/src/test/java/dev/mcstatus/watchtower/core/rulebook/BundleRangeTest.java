package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import dev.mcstatus.watchtower.core.update.RulebookUpdate;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R15 T6 (ruling D9, D18): the official copy's {@code min_watchtower} / {@code max_watchtower} range is checked on
 * every load, boot included, not only on download. Out of range: the official book is not loaded, the loader's
 * usual bad-official diagnostic is raised with the download's wording, and the built-in book carries on.
 */
class BundleRangeTest {

    @TempDir
    Path server;

    private static final String BUILTIN_ID = "issue.lag.mspt-high";
    private static final String OFFICIAL_ID = "issue.lag.other";
    private static final String JAR = "1.2.0-beta.2";

    private static String rule(String id) {
        return """
                id: %s
                shows_on: issues
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                priority: 50
                when: { fact: mc.tps.overworld.mspt, above: 50 }
                result: { severity: warning }
                text: { summary: Tick lag detected }
                """.formatted(id);
    }

    private static byte[] bundle(String version, String id, String min, String max) {
        return RulebookBundleWriter.write(new RulebookBundleWriter.Header("test", version, Map.of(), Map.of(),
                Map.of(), min, max), List.of(new RulebookBundleWriter.RuleFile(
                        "rules/" + id.replace('.', '/') + ".yaml", rule(id))));
    }

    private InputStream builtin() {
        return new ByteArrayInputStream(bundle("1", BUILTIN_ID, "", ""));
    }

    private void writeOfficial(String min, String max) throws Exception {
        Path p = server.resolve(RulebookSources.OFFICIAL_FILE);
        Files.createDirectories(p.getParent());
        Files.write(p, bundle("2", OFFICIAL_ID, min, max));
    }

    private static List<String> ids(Rulebook book) {
        return book.rules().stream().map(Rule::id).toList();
    }

    private static Rulebook merged(LoadedSources s) {
        return RulebookSources.mergeWith(s, null, new InMemoryStateStore(), RebuildInputs.defaults());
    }

    /** The wording the download uses for the same refusal (text.outbound.rulebook_jar). */
    private static String downloadWording() throws Exception {
        return RulebookText.say("text.outbound.rulebook_jar", RulebookText.values());
    }

    private static void assertRefused(LoadedSources s, String why) throws Exception {
        assertTrue(s.official().book().rules().isEmpty(), why + ": official book loaded");
        List<Diagnostic> errors = s.official().diagnostics().stream().filter(d -> d.level() == Level.ERROR).toList();
        assertEquals(1, errors.size(), why + ": diagnostics " + s.official().diagnostics());
        assertEquals(RulebookSources.OFFICIAL_FILE, errors.get(0).file(), why);
        assertEquals(downloadWording(), errors.get(0).message(), why);
        Rulebook book = merged(s);
        assertEquals(List.of(BUILTIN_ID), ids(book), why + ": built-in book should carry on");
    }

    @Test
    void checkedAtBoot() throws Exception {
        writeOfficial("9.0.0", "");
        assertRefused(RulebookSources.load(server, builtin(), JAR), "jar below min_watchtower");

        writeOfficial("", "1.0.0");
        assertRefused(RulebookSources.load(server, builtin(), JAR), "jar above max_watchtower");

        writeOfficial("not a version", "");
        assertRefused(RulebookSources.load(server, builtin(), JAR), "min_watchtower cannot be compared");
    }

    @Test
    void inRangeLoads() throws Exception {
        writeOfficial("1.0.0", "3.0.0");
        LoadedSources s = RulebookSources.load(server, builtin(), JAR);
        assertEquals(List.of(OFFICIAL_ID), ids(s.official().book()));
        assertTrue(s.official().diagnostics().stream().noneMatch(d -> d.level() == Level.ERROR));
        assertTrue(ids(merged(s)).contains(OFFICIAL_ID));
    }

    /** No running version known (tests, old callers): the range is not checked and the copy loads as before. */
    @Test
    void blankVersionSkipsCheck() throws Exception {
        writeOfficial("9.0.0", "1.0.0");
        for (String v : new String[] {null, "", "  "}) {
            LoadedSources s = RulebookSources.load(server, builtin(), v);
            assertEquals(List.of(OFFICIAL_ID), ids(s.official().book()), "version " + v);
        }
        assertEquals(List.of(OFFICIAL_ID), ids(RulebookSources.load(server, builtin()).official().book()));
        assertFalse(ids(merged(RulebookSources.load(server, builtin()))).isEmpty());
    }

    /** A reload (after an install or a rollback to previous/) checks the range too: it carries the jar version. */
    @Test
    void reloadChecksRange() throws Exception {
        writeOfficial("9.0.0", "");
        Path conf = WatchtowerFiles.conf(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "RULEBOOK_SOURCE=official\n");
        byte[] builtinBytes = bundle("1", BUILTIN_ID, "", "");
        RulebookUpdate.Handles h = new RulebookUpdate.Handles(server, new RulebookService(new Rulebook("", "", List.of(), Map.of(), Map.of(),
                        Map.of(), java.util.Set.of()), false),
                new InMemoryStateStore(), new InMemoryOpsStore(), () -> new ByteArrayInputStream(builtinBytes),
                List.of(), JAR);
        Rulebook book = RulebookUpdate.reload(h);
        assertEquals(List.of(BUILTIN_ID), ids(book), "an out-of-range official copy must not load on reload");
    }

    /** The mod jar's version carries a Minecraft tag (1.2.0-beta.2+mc1.21). The tag must not move the range answer. */
    @Test
    void mcTaggedJarVersion() throws Exception {
        String tagged = "1.2.0-beta.2+mc1.21";
        writeOfficial("1.0.0", "3.0.0");
        assertEquals(List.of(OFFICIAL_ID), ids(RulebookSources.load(server, builtin(), tagged).official().book()),
                "in range with a +mc tag");
        assertEquals(null, RulebookSources.rangeRefusal(
                RulebookSources.load(server, builtin(), tagged).official().book(), tagged));

        writeOfficial("9.0.0", "");
        assertRefused(RulebookSources.load(server, builtin(), tagged), "+mc jar below min_watchtower");

        writeOfficial("", "1.1.0");
        assertRefused(RulebookSources.load(server, builtin(), tagged), "+mc jar above max_watchtower");
    }
}
