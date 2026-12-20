package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.Source;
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
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackSchema;
import dev.mcstatus.watchtower.core.intel.IntelligencePackStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One scheduler wake with a fake body source: import first, then the daily check only when it is due. */
class RulebookSchedulerTest {

    private static final String JAR = "1.2.0-beta.2";
    private static final String NL = System.lineSeparator();
    private static final Instant NOW = Instant.parse("2026-11-01T10:00:00Z");

    @TempDir
    Path server;

    private KeyPair pair;
    private Handles h;
    private Counting source;

    private static final class Counting implements RulebookBodySource {
        final AtomicInteger reads = new AtomicInteger();

        @Override
        public byte[] read(String url) throws IOException {
            reads.incrementAndGet();
            throw new IOException("no network in this test");
        }
    }

    private static byte[] pack(String bookId, String version, String ruleId) throws IOException {
        Path root = Files.createTempDirectory("rb-scheduler-test");
        try {
            Files.writeString(root.resolve("rulebook.yaml"),
                    "id: " + bookId + NL + "version: \"" + version + "\"" + NL, StandardCharsets.UTF_8);
            Path rule = root.resolve("rules").resolve(ruleId.replace('.', '/') + ".yaml");
            Files.createDirectories(rule.getParent());
            Files.writeString(rule, """
                    id: %s
                    shows_on: issues
                    applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                    priority: 50
                    when: { fact: mc.tps.overworld.mspt, above: 50 }
                    result: { severity: warning }
                    text: { summary: Tick lag detected }
                    """.formatted(ruleId), StandardCharsets.UTF_8);
            Path out = root.resolve("out.json.gz");
            LoadResult r = RulebookLoader.bundleFolder(root, out);
            assertEquals(List.of(), r.diagnostics().stream()
                    .filter(d -> d.level() == Diagnostic.Level.ERROR).toList());
            return Files.readAllBytes(out);
        } finally {
            try (Stream<Path> walk = Files.walk(root)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] enc = pair.getPublic().getEncoded();
        byte[] raw = Arrays.copyOfRange(enc, enc.length - 32, enc.length);
        byte[] builtin = pack("builtin", "1", "issue.lag.built-in");
        RulebookService service = new RulebookService(RulebookLoader.loadBundle(
                new ByteArrayInputStream(builtin), Source.BUILTIN).book());
        h = new Handles(server, service, new InMemoryStateStore(), new InMemoryOpsStore(),
                () -> new ByteArrayInputStream(builtin), List.of(raw), JAR);
        source = new Counting();
        Path conf = WatchtowerFiles.conf(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "RULEBOOK_UPDATES=on\nRULEBOOK_SOURCE=official\n"
                + "RULEBOOK_DEV_URL=https://packs.test\n", StandardCharsets.UTF_8);
        // The scheduled check waits for setup (12 Dec 2026), so the tests below start from a finished setup.
        writeWizard("{\"completed\":true,\"completedAt\":1763330000000}");
    }

    private void writeWizard(String json) throws IOException {
        Path file = WatchtowerPaths.watchtowerRoot(server).resolve(SetupWizardStore.FILE);
        Files.createDirectories(file.getParent());
        Files.writeString(file, json, StandardCharsets.UTF_8);
    }

    private JsonObject statusFile() throws IOException {
        return JsonParser.parseString(Files.readString(WatchtowerFiles.rulebookStatus(server))).getAsJsonObject();
    }

    private void dropImport(String version) throws Exception {
        byte[] gz = pack("test", version, "issue.lag.mspt-high");
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(pair.getPrivate());
        s.update(gz);
        byte[] sig = HexFormat.of().formatHex(s.sign()).getBytes(StandardCharsets.UTF_8);
        Path dir = WatchtowerFiles.rulebookImport(server);
        Files.createDirectories(dir);
        Files.write(dir.resolve("rulebook.json.gz"), gz);
        Files.write(dir.resolve("rulebook.json.gz.sig"), sig);
    }

    private void writeStatus(String lastCheckAt) throws IOException {
        JsonObject st = new JsonObject();
        st.addProperty("last_check_at", lastCheckAt);
        Path p = WatchtowerFiles.rulebookStatus(server);
        Files.createDirectories(p.getParent());
        Files.writeString(p, st.toString(), StandardCharsets.UTF_8);
    }

    @Test
    void wakeImportsThenChecks() throws Exception {
        dropImport("2");
        RulebookScheduler.wake(h, NOW, source);
        assertEquals(0, source.reads.get(), "an installed import skips the network for that wake");
        assertTrue(Files.isRegularFile(WatchtowerFiles.rulebookCurrent(server).resolve("rulebook.json.gz")));
        assertFalse(Files.exists(WatchtowerFiles.rulebookImport(server).resolve("rulebook.json.gz")));
        JsonObject st = JsonParser.parseString(
                Files.readString(WatchtowerFiles.rulebookStatus(server))).getAsJsonObject();
        assertEquals("2", st.get("current_version").getAsString());
    }

    @Test
    void wakeChecksWhenNothingToImportAndDue() {
        RulebookScheduler.wake(h, NOW, source);
        // The fake fails the first read (the signature), so the check stops after one.
        assertEquals(1, source.reads.get(), "never checked and no import: the check reads the network");
    }

    @Test
    void wakeWaitsUntilSetupIsFinished() throws Exception {
        for (String json : new String[] {"{\"completed\":false,\"stepId\":\"options\"}", "{\"completed\":true}",
                "{\"completedAt\":0}", "{\"completedAt\":-5}", "{\"completedAt\":\"1763330000000\"}",
                "{\"completedAt\":null}", "not json"}) {
            writeWizard(json);
            source.reads.set(0);
            RulebookScheduler.wake(h, NOW, source);
            assertEquals(0, source.reads.get(), json);
            assertEquals("skipped", statusFile().get("last_result").getAsString(), json);
            assertEquals("Waiting until setup is finished.", statusFile().get("last_reason").getAsString(), json);
            assertFalse(statusFile().has("last_check_at"), json + ": waiting is not a check");
            assertTrue(RulebookUpdate.due(server, NOW), json);
        }
        Files.delete(WatchtowerPaths.watchtowerRoot(server).resolve(SetupWizardStore.FILE));
        RulebookScheduler.wake(h, NOW, source);
        assertEquals(0, source.reads.get(), "no wizard file at all");
        assertEquals("Waiting until setup is finished.", statusFile().get("last_reason").getAsString());
    }

    @Test
    void wakeChecksOnceSetupIsFinished() throws Exception {
        writeWizard("{\"completed\":false}");
        RulebookScheduler.wake(h, NOW, source);
        assertEquals(0, source.reads.get());
        writeWizard("{\"completed\":true,\"completedAt\":1}");
        RulebookScheduler.wake(h, NOW, source);
        assertEquals(1, source.reads.get(), "the first wake after setup checks at once");
        assertNotEquals("Waiting until setup is finished.", statusFile().get("last_reason").getAsString());
    }

    @Test
    void wakeBeforeSetupStillInstallsAnImportedPair() throws Exception {
        writeWizard("{\"completed\":false}");
        dropImport("2");
        RulebookScheduler.wake(h, NOW, source);
        assertEquals(0, source.reads.get());
        assertEquals("2", statusFile().get("current_version").getAsString(), "an import reads no network");
    }

    @Test
    void waitingForSetupDoesNotHideUpdatesOff() throws Exception {
        writeWizard("{\"completed\":false}");
        Files.writeString(WatchtowerFiles.conf(server), "RULEBOOK_UPDATES=off\n", StandardCharsets.UTF_8);
        RulebookScheduler.wake(h, NOW, source);
        assertEquals(0, source.reads.get());
        assertEquals("Rulebook updates are off.", statusFile().get("last_reason").getAsString());
    }

    @Test
    void wakeSkipsWhenNotDue() throws Exception {
        writeStatus(NOW.minusSeconds(3600).toString());
        RulebookScheduler.wake(h, NOW, source);
        assertEquals(0, source.reads.get());
        assertFalse(RulebookUpdate.due(server, NOW));
    }

    private static final String PACK = """
            {"pack_id":"published","version":"2","rules":[{"id":"a","kind":"issue","enabled_key":"WORLD_PRESSURE_ENABLED","when":{"field":"log.line"},"emit":{"type":"X","summary":"s","fix_steps":["f"]}}]}
            """;

    private void packInstalled(String confLines) throws Exception {
        Files.writeString(WatchtowerFiles.conf(server), "INTEL_PACK_URL=https://packs.example/pack.json\n"
                + confLines, StandardCharsets.UTF_8);
        IntelligencePackStore.writeActive(server, PACK);
        IntelligencePackCatalog.clearActive();
        assertTrue(IntelligencePackCatalog.activeRules().isEmpty());
    }

    @AfterEach
    void clearCatalog() {
        IntelligencePackCatalog.clearActive();
    }

    @Test
    void oldPackIsDroppedAtBootEvenWhileUpdatesOff() throws Exception {
        packInstalled("");
        IntelligencePackCatalog.install(IntelligencePackSchema.parse(PACK));
        assertEquals(1, IntelligencePackCatalog.activeRules().size());
        RulebookScheduler.bootOldPack(server);
        assertTrue(IntelligencePackCatalog.activeRules().isEmpty());
    }

    @Test
    void oldPackClearedWhenUpdatesOn() throws Exception {
        packInstalled("RULEBOOK_UPDATES=on\n");
        IntelligencePackCatalog.install(IntelligencePackSchema.parse(PACK));
        assertEquals(1, IntelligencePackCatalog.activeRules().size());
        RulebookScheduler.bootOldPack(server);
        assertTrue(IntelligencePackCatalog.activeRules().isEmpty());
    }

    @Test
    void oldPackFollowsTheLastDuplicateKey() throws Exception {
        packInstalled("RULEBOOK_UPDATES=off\nRULEBOOK_UPDATES=on\n");
        IntelligencePackCatalog.install(IntelligencePackSchema.parse(PACK));
        RulebookScheduler.bootOldPack(server);
        assertTrue(IntelligencePackCatalog.activeRules().isEmpty());
    }


    @Test
    void anOldPackFileOnDiskIsNamedOnceInTheBootLog() throws Exception {
        packInstalled("");
        List<String> lines = new java.util.ArrayList<>();
        RulebookScheduler.bootOldPack(server, lines::add);
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("active.json"), lines.get(0));
        assertTrue(lines.get(0).toLowerCase().contains("ignored"), lines.get(0));
    }

    @Test
    void noOldPackFileMeansNoBootLine() {
        List<String> lines = new java.util.ArrayList<>();
        RulebookScheduler.bootOldPack(server, lines::add);
        assertTrue(lines.isEmpty(), lines.toString());
    }
    @Test
    void anErrorInAWakeIsCaughtAndKeepsTheTimerAlive() {
        RulebookScheduler scheduler = RulebookScheduler.get();
        Throwable error = scheduler.runGuarded(() -> {
            throw new NoClassDefFoundError("a class the wake needed");
        });
        assertEquals(NoClassDefFoundError.class, error.getClass());
        assertEquals("a class the wake needed", error.getMessage());
        Throwable plain = scheduler.runGuarded(() -> {
            throw new IllegalStateException("plain failure");
        });
        assertEquals(IllegalStateException.class, plain.getClass());
        assertEquals("plain failure", plain.getMessage());
        boolean[] ran = {false};
        assertEquals(null, scheduler.runGuarded(() -> ran[0] = true), "a clean wake after two failures returns no error");
        assertTrue(ran[0], "the timer still runs the next wake");
    }

    @Test
    void schedulerHasNoConfWriter()throws Exception {
        Path module = Path.of("src/main/java/dev/mcstatus/watchtower/RulebookScheduler.java");
        Path src = Files.isRegularFile(module) ? module
                : Path.of("watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/RulebookScheduler.java");
        assertFalse(Files.readString(src).contains("WatchtowerConfWriter"));
    }
}
