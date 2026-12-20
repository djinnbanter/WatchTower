package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.SupportFactsMapper;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import dev.mcstatus.watchtower.core.update.RulebookBodySource;
import dev.mcstatus.watchtower.core.update.RulebookUpdate;
import dev.mcstatus.watchtower.core.update.RulebookUpdate.Handles;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** The seven-day update-failure notice in the issue ledger, once per ops store adapter. */
class RulebookNoticeOpsTest {

    /** A swap installs its book as the live text; give the next test the built-in text again. */
    @AfterEach
    void resetLiveText() {
        RulebookText.install(null);
    }

    private static final String JAR = "1.2.0-beta.2";
    private static final String NOTICE = "issue.rulebook.update-failed";
    private static final String MESSAGE =
            "Rulebook updates have been failing for 7 days. The last good copy is still in use.";
    private static final Instant NOW = Instant.parse("2026-11-09T10:00:00Z");
    private static final String NL = System.lineSeparator();

    @TempDir
    Path temp;

    static Stream<OpsStoreContractTest.Adapter> adapters() throws IOException {
        return OpsStoreContractTest.adapters();
    }

    // ------------------------------------------------------------------ helpers

    private static byte[] pack(String version) throws IOException {
        Path root = Files.createTempDirectory("rb-notice-test");
        Files.writeString(root.resolve("rulebook.yaml"),
                "id: test" + NL + "version: \"" + version + "\"" + NL, StandardCharsets.UTF_8);
        Path rule = root.resolve("rules").resolve("issue/lag/mspt-high.yaml");
        Files.createDirectories(rule.getParent());
        Files.writeString(rule, """
                id: issue.lag.mspt-high
                shows_on: issues
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                priority: 50
                when: { fact: mc.tps.overworld.mspt, above: 50 }
                result: { severity: warning }
                text: { summary: Tick lag detected }
                """, StandardCharsets.UTF_8);
        Path out = root.resolve("out.json.gz");
        LoadResult r = RulebookLoader.bundleFolder(root, out);
        assertEquals(List.of(), r.diagnostics().stream()
                .filter(d -> d.level() == Diagnostic.Level.ERROR).toList());
        return Files.readAllBytes(out);
    }

    private static final class Setup {
        final Path server;
        final KeyPair pair;
        final Handles h;

        Setup(Path server, OpsStore ops, Rulebook builtin) throws Exception {
            this.server = server;
            this.pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            byte[] enc = pair.getPublic().getEncoded();
            byte[] raw = Arrays.copyOfRange(enc, enc.length - 32, enc.length);
            byte[] bundle = pack("1");
            this.h = new Handles(server, new RulebookService(builtin), new InMemoryStateStore(), ops,
                    () -> new ByteArrayInputStream(bundle), List.of(raw), JAR);
        }

        void conf(String... lines) throws IOException {
            Path conf = WatchtowerFiles.conf(server);
            Files.createDirectories(conf.getParent());
            Files.writeString(conf, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
        }

        void confOn() throws IOException {
            conf("RULEBOOK_UPDATES=on", "RULEBOOK_SOURCE=official", "RULEBOOK_DEV_URL=https://packs.test");
        }

        void firstFailure(Instant at) throws IOException {
            Path p = WatchtowerFiles.rulebookStatus(server);
            Files.createDirectories(p.getParent());
            Files.writeString(p, "{\"consecutive_failures\":3,\"first_failure_at\":\"" + at + "\"}",
                    StandardCharsets.UTF_8);
        }

        RulebookUpdate.Attempt fail() {
            return RulebookUpdate.attempt(h, NOW, url -> {
                throw new IOException("down");
            });
        }

        RulebookUpdate.Attempt good() throws Exception {
            byte[] gz = pack("5");
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(pair.getPrivate());
            s.update(gz);
            byte[] sig = HexFormat.of().formatHex(s.sign()).getBytes(StandardCharsets.UTF_8);
            RulebookBodySource src = url -> url.endsWith(".sig") ? sig : gz;
            return RulebookUpdate.attempt(h, NOW, src);
        }
    }

    private Setup setup(OpsStore ops) throws Exception {
        return new Setup(temp.resolve("server"), ops, diskBook(temp.resolve("builtin-unused"), 0, "none"));
    }

    private static Rulebook diskBook(Path dir, int count, String prefix) throws IOException {
        Files.createDirectories(dir);
        for (int i = 1; i <= count; i++) {
            String id = String.format("issue.%s.r%02d", prefix, i);
            Path p = dir.resolve("rules").resolve(id.replace('.', '/') + ".yaml");
            Files.createDirectories(p.getParent());
            Files.writeString(p, "id: " + id + "\n"
                    + "shows_on: issues\n"
                    + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                    + "priority: 50\n"
                    + "when: { fact: system.disk_use_pct, above: 80 }\n"
                    + "result: { severity: warning }\n"
                    + "text: { title: Disk, summary: Disk is filling up. }\n", StandardCharsets.UTF_8);
        }
        Files.createDirectories(dir.resolve("rules"));
        LoadResult r = RulebookLoader.loadFolder(dir, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        return new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead());
    }

    private static IssuesLiveRecord row(JsonObject doc, String key) {
        for (IssuesLiveRecord r : IssuesLiveStore.readAll(doc)) {
            if (r.key().equalsIgnoreCase(key)) {
                return r;
            }
        }
        return null;
    }

    private static long count(JsonObject doc, String key) {
        return IssuesLiveStore.readAll(doc).stream().filter(r -> r.key().equalsIgnoreCase(key)).count();
    }

    private IssueSuppressionStore noSuppressions(String name) {
        return IssueSuppressionStore.load(temp.resolve(name + "-state.json"), "", "");
    }

    private static void seedDisk(OpsStore store, int pct) throws IOException {
        store.save(save -> {
            JsonObject jump = new JsonObject();
            jump.addProperty("disk_use_pct", pct);
            save.document().add("disk_jump", jump);
        });
    }

    private void refresh(OpsStoreContractTest.Adapter a, RulebookService service) throws IOException {
        OpsCacheWriter.refreshIssuesLive(a.store(), true, 7.0, null, 48.0, noSuppressions(a.name()), service);
    }

    // ------------------------------------------------------------------ tests

    @ParameterizedTest
    @MethodSource("adapters")
    void sevenDaysOfFailuresOpenOneInfoNotice(OpsStoreContractTest.Adapter a) throws Exception {
        Setup s = setup(a.store());
        s.confOn();
        s.firstFailure(NOW.minus(8, ChronoUnit.DAYS));
        s.fail();
        s.fail();
        JsonObject doc = a.store().readDocument();
        assertEquals(1, count(doc, NOTICE));
        IssuesLiveRecord r = row(doc, NOTICE);
        assertEquals(NOTICE, r.id());
        assertEquals("info", r.severity());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, r.status());
        assertEquals(MESSAGE, r.message());
        assertEquals("", r.ruleId());
        assertTrue(RuleFindingsSink.isRulebookNotice(r.id()));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void youngFailureDoesNotOpen(OpsStoreContractTest.Adapter a) throws Exception {
        Setup s = setup(a.store());
        s.confOn();
        s.firstFailure(NOW.minus(1, ChronoUnit.DAYS));
        s.fail();
        assertNull(row(a.store().readDocument(), NOTICE));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void noticeDoesNotMoveTheGrade(OpsStoreContractTest.Adapter a) throws Exception {
        Setup s = setup(a.store());
        s.confOn();
        s.firstFailure(NOW.minus(8, ChronoUnit.DAYS));
        s.fail();
        assertNotNull(row(a.store().readDocument(), NOTICE));
        SupportFactsMapper.Context ctx = new SupportFactsMapper.Context("srv", "host", "neoforge", "none", true, 5);
        JsonArray issues = SupportFactsMapper.fromOpsCache(a.store().readDocument(), ctx).getAsJsonArray("issues");
        assertEquals("ok", dev.mcstatus.watchtower.core.status.StatusRows.of(issues, 0, false).status());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void noticeSurvivesRefreshAndIsNotCounted(OpsStoreContractTest.Adapter a) throws Exception {
        Setup s = setup(a.store());
        s.confOn();
        s.firstFailure(NOW.minus(8, ChronoUnit.DAYS));
        s.fail();
        RulebookService many = new RulebookService(diskBook(temp.resolve("many"), 21, "cap"));
        seedDisk(a.store(), 90);
        refresh(a, many);
        JsonObject doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(doc, NOTICE).status());
        long openRules = IssuesLiveStore.readAll(doc).stream()
                .filter(r -> !r.ruleId().isBlank() && IssuesLiveSchema.STATUS_OPEN.equals(r.status())).count();
        assertEquals(RuleFindingsSink.OPEN_CAP, openRules);
        IssuesLiveRecord held = row(doc, RuleFindingsSink.HELD_BACK_ID);
        assertNotNull(held);
        assertEquals(IssuesLiveSchema.STATUS_OPEN, held.status());
        // A second refresh keeps the same picture.
        refresh(a, many);
        doc = a.store().readDocument();
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(doc, NOTICE).status());
        assertEquals(1, count(doc, NOTICE));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void goodCheckResolvesTheNotice(OpsStoreContractTest.Adapter a) throws Exception {
        Setup s = setup(a.store());
        s.confOn();
        s.firstFailure(NOW.minus(8, ChronoUnit.DAYS));
        s.fail();
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(a.store().readDocument(), NOTICE).status());
        assertEquals("ok", s.good().result());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, row(a.store().readDocument(), NOTICE).status());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void updatesOffResolvesTheNotice(OpsStoreContractTest.Adapter a) throws Exception {
        Setup s = setup(a.store());
        s.confOn();
        s.firstFailure(NOW.minus(8, ChronoUnit.DAYS));
        s.fail();
        s.conf("RULEBOOK_UPDATES=off");
        assertEquals("skipped", s.fail().result());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, row(a.store().readDocument(), NOTICE).status());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void skippedChecksNeverOpen(OpsStoreContractTest.Adapter a) throws Exception {
        Setup s = setup(a.store());
        s.conf("RULEBOOK_UPDATES=off", "RULEBOOK_SOURCE=official");
        for (int day = 0; day < 9; day++) {
            RulebookUpdate.attempt(s.h, NOW.minus(8, ChronoUnit.DAYS).plus(day, ChronoUnit.DAYS), url -> {
                throw new IOException("no network expected");
            });
        }
        assertNull(row(a.store().readDocument(), NOTICE));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void removedRuleRowResolvesAndKeepsSource(OpsStoreContractTest.Adapter a) throws Exception {
        Rulebook withRule = diskBook(temp.resolve("one"), 1, "example");
        RulebookService service = new RulebookService(withRule);
        seedDisk(a.store(), 90);
        refresh(a, service);
        IssuesLiveRecord open = row(a.store().readDocument(), "issue.example.r01");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, open.status());
        assertEquals("local", open.ruleSource());

        service.swap(new Rulebook("b", "2", List.of(), Map.of(), Map.of(), Map.of(), withRule.factsRead()));
        refresh(a, service);
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row(a.store().readDocument(), "issue.example.r01").status());
        refresh(a, service);
        IssuesLiveRecord done = row(a.store().readDocument(), "issue.example.r01");
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, done.status());
        assertEquals("issue.example.r01", done.ruleId());
        assertEquals("local", done.ruleSource());
        assertFalse(done.ruleId().isBlank());
    }
}
