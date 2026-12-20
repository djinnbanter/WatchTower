package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.findings.FactInputs;
import dev.mcstatus.watchtower.core.findings.FindingSet;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The CLI loads the rulebook installed on the server, or says it did not and uses the built-in one. */
class CliRuntimeTest {

    @TempDir
    Path server;

    private KeyPair keys;
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private PrintStream err;

    @BeforeEach
    void setUp() throws Exception {
        keys = InstalledRulebook.newKeys();
        err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
    }

    @AfterEach
    void clearInstalledText() {
        RulebookText.install(null);
    }

    private FindingSet adviceFor(CliRuntime runtime) {
        FactInputs in = new FactInputs(new ServerScope("1.21.1", "neoforge", "", ""), null, null,
                JsonParser.parseString("{\"safe_restart\":{\"verdict\":\"go\"}}").getAsJsonObject(), null);
        return runtime.findings().evaluate(runtime.factSupply().apply(in));
    }

    @Test
    void loadsInstalledRulebook() throws Exception {
        InstalledRulebook.install(server, keys, false);
        InstalledRulebook.useOfficial(server);

        CliRuntime runtime = CliRuntime.forServer(server, InstalledRulebook.publicKeys(keys), err);

        assertTrue(adviceFor(runtime).advice().stream().anyMatch(f -> f.ruleId().equals(InstalledRulebook.RULE_ID)),
                "the installed rule did not run");
        assertEquals("", errBytes.toString(StandardCharsets.UTF_8));
    }

    @Test
    void cliFallsBackToBuiltin() throws Exception {
        InstalledRulebook.install(server, keys, true);
        InstalledRulebook.useOfficial(server);

        CliRuntime runtime = CliRuntime.forServer(server, InstalledRulebook.publicKeys(keys), err);

        assertFalse(adviceFor(runtime).advice().stream().anyMatch(f -> f.ruleId().equals(InstalledRulebook.RULE_ID)),
                "a tampered rulebook must not run");
        String stderr = errBytes.toString(StandardCharsets.UTF_8);
        assertEquals(1, stderr.lines().count(), stderr);
        assertTrue(stderr.contains("built-in"), stderr);
    }

    /**
     * A real {@code dr} run prints no regex clock line on stderr. The CLI sets up no logging, so the JVM's console
     * handler would print the regex clock's one INFO record ("Rule regex time is measured as CPU time.") to the
     * terminal. That record is logged once per JVM, so the run happens in a fresh JVM (this test's class path, the
     * real {@code DrCliMain} entry) on a small server folder with an empty local rules folder, and its stderr
     * is read whole.
     */
    @Test
    void drRunPrintsNoRegexClockLine() throws Exception {
        Path logs = server.resolve("logs");
        Path crashes = server.resolve("crash-reports");
        Files.createDirectories(logs);
        Files.createDirectories(crashes);
        // An empty local rules folder, as a server has once WatchTower ran: loading it builds the rule test hook
        // and with it the regex clock, before the CLI runtime is made.
        Files.createDirectories(server.resolve("config/watchtower/rules"));
        Files.writeString(logs.resolve("latest.log"),
                "[12Nov2026 10:00:00.000] [main/INFO]: Starting minecraft server version 1.21.1\n",
                StandardCharsets.UTF_8);
        Files.writeString(crashes.resolve("crash-test-server.txt"), """
                ---- Minecraft Crash Report ----
                Description: Mod loading error has occurred
                java.lang.RuntimeException: Mod loading has failed
                """, StandardCharsets.UTF_8);
        Path out = Files.createTempDirectory("wt-dr-out");
        Path zip = out.resolve("bundle.zip");
        Path javaBin = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win") ? "java.exe" : "java");
        Process p = new ProcessBuilder(javaBin.toString(), "-cp", System.getProperty("java.class.path"),
                DrCliMain.class.getName(), "dr", "--server", server.toString(), "--out", zip.toString(),
                "--minutes", "30")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
        p.getOutputStream().close();
        String stderr = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(120, java.util.concurrent.TimeUnit.SECONDS), "dr finished");
        assertEquals(0, p.exitValue(), stderr);
        assertTrue(Files.isRegularFile(zip), "the bundle was written");
        assertFalse(stderr.contains("Rule regex time"), stderr);
        assertFalse(stderr.contains("dev.mcstatus.watchtower.core.rulebook.RegexClock"), stderr);
    }

    @Test
    void noInstalledRulebookIsSilent() {
        CliRuntime runtime = CliRuntime.forServer(server, InstalledRulebook.publicKeys(keys), err);

        assertFalse(adviceFor(runtime).advice().stream().anyMatch(f -> f.ruleId().equals(InstalledRulebook.RULE_ID)));
        assertEquals("", errBytes.toString(StandardCharsets.UTF_8));
    }

    @Test
    void textOfARuleMadeFindingShowsTheRulesWording() throws Exception {
        InstalledRulebook.install(server, keys, false);
        InstalledRulebook.useOfficial(server);

        CliRuntime runtime = CliRuntime.forServer(server, InstalledRulebook.publicKeys(keys), err);

        Finding found = adviceFor(runtime).advice().stream()
                .filter(f -> f.ruleId().equals(InstalledRulebook.RULE_ID)).findFirst().orElseThrow();
        assertEquals(InstalledRulebook.TITLE, found.text().title());
        // Java wording read from the installed book (amendment 14).
        assertEquals(InstalledRulebook.TEXT_WORDS, RulebookText.template(InstalledRulebook.TEXT_ID));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CliFindings.print(new PrintStream(out, true, StandardCharsets.UTF_8), adviceFor(runtime));
        assertTrue(out.toString(StandardCharsets.UTF_8).contains(InstalledRulebook.TITLE));
    }

    private boolean installedRuleRuns(CliRuntime runtime) {
        return adviceFor(runtime).advice().stream().anyMatch(f -> f.ruleId().equals(InstalledRulebook.RULE_ID));
    }

    private String stderr() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    private void assertFellBack(CliRuntime runtime, String reasonPart) {
        assertFalse(installedRuleRuns(runtime), "the installed rule must not run");
        assertEquals(1, stderr().lines().count(), stderr());
        assertTrue(stderr().contains("Using the built-in rulebook."), stderr());
        assertTrue(stderr().contains(reasonPart), stderr());
    }

    /** RC A6 L343: the limits the CLI runs on follow watchtower.conf, the way the mod's do. */
    @Test
    void theConfLimitsReachTheResolver() throws Exception {
        assertEquals(85.0, CliRuntime.forServer(server, InstalledRulebook.publicKeys(keys), err)
                .findings().limitResolver().value("limit.band.disk_pct.danger"), "no conf: the book's limit");
        Path conf = dev.mcstatus.watchtower.core.WatchtowerFiles.conf(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "DISK_WARN_PCT=95" + System.lineSeparator());

        CliRuntime runtime = CliRuntime.forServer(server, InstalledRulebook.publicKeys(keys), err);

        assertEquals(95.0, runtime.findings().limitResolver().value("limit.band.disk_pct.danger"));
        assertEquals(dev.mcstatus.watchtower.core.rulebook.LimitResolver.LimitSource.CONF,
                runtime.findings().limitResolver().source("limit.band.disk_pct.danger"));
    }

    @Test
    void sourceBuiltinIgnoresTheInstalledCopy() throws Exception {
        InstalledRulebook.install(server, keys, false);
        // The source is official when the key is missing (12 Dec 2026), so the owner's builtin choice must be written.
        Path conf = dev.mcstatus.watchtower.core.WatchtowerFiles.conf(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "RULEBOOK_SOURCE=builtin" + System.lineSeparator());

        CliRuntime runtime = CliRuntime.forServer(server, InstalledRulebook.publicKeys(keys), err);

        assertFalse(installedRuleRuns(runtime), "RULEBOOK_SOURCE is builtin, so the copy must not run");
        assertEquals("", stderr());
    }

    @Test
    void aRuleSwitchedOffInTheDashboardDoesNotRunInTheCli() throws Exception {
        InstalledRulebook.install(server, keys, false);
        InstalledRulebook.useOfficial(server);
        Path state = dev.mcstatus.watchtower.core.WatchtowerFiles.state(server);
        Files.createDirectories(state.getParent());
        String saved = "{\"rulebook_switches\":{\"" + InstalledRulebook.RULE_ID + "\":false}}";
        Files.writeString(state, saved);

        CliRuntime runtime = CliRuntime.forServer(server, InstalledRulebook.publicKeys(keys), err);

        assertFalse(installedRuleRuns(runtime), "a switched-off rule ran");
        assertEquals(saved, Files.readString(state), "the CLI must not write state.json");
    }

    @Test
    void theSwitchesAreReadFromTheStateFileTheCallerNames() throws Exception {
        InstalledRulebook.install(server, keys, false);
        InstalledRulebook.useOfficial(server);
        Path copy = server.resolve("report/state.json");
        Files.createDirectories(copy.getParent());
        Files.writeString(copy, "{\"rulebook_switches\":{\"" + InstalledRulebook.RULE_ID + "\":false}}");

        CliRuntime off = CliRuntime.forServer(server, copy, InstalledRulebook.publicKeys(keys), err);
        CliRuntime on = CliRuntime.forServer(server, InstalledRulebook.publicKeys(keys), err);

        assertFalse(installedRuleRuns(off), "the named state copy says off");
        assertTrue(installedRuleRuns(on), "the live state has no switch, so the rule runs");
    }

    @Test
    void theSignedBytesAreTheLoadedBytes() throws Exception {
        byte[] good = InstalledRulebook.validBook();
        InstalledRulebook.install(server, keys, false);
        InstalledRulebook.useOfficial(server);
        // The disk now holds other bytes than the ones that were signed. Only the one read counts.
        byte[] other = good.clone();
        other[other.length - 1] ^= 1;
        Files.write(server.resolve("watchtower/rulebook/current/rulebook.json.gz"), other);
        int[] reads = {0};

        CliRuntime runtime = CliRuntime.forServer(server, dev.mcstatus.watchtower.core.WatchtowerFiles.state(server),
                InstalledRulebook.publicKeys(keys), err, file -> {
                    reads[0]++;
                    return good;
                });

        assertEquals(1, reads[0], "the official file must be read once");
        assertTrue(installedRuleRuns(runtime), "the verified bytes were not the ones loaded");
        assertEquals("", stderr());
    }

    @Test
    void missingSignatureFileFallsBack() throws Exception {
        InstalledRulebook.installRaw(server, InstalledRulebook.validBook(), null);
        InstalledRulebook.useOfficial(server);

        assertFellBack(CliRuntime.forServer(server, InstalledRulebook.publicKeys(keys), err), "no signature file");
    }

    @Test
    void badHexSignatureFallsBack() throws Exception {
        InstalledRulebook.installRaw(server, InstalledRulebook.validBook(), "not-hex-at-all");
        InstalledRulebook.useOfficial(server);

        assertFellBack(CliRuntime.forServer(server, InstalledRulebook.publicKeys(keys), err), "could not be checked");
    }

    @Test
    void emptyKeyListFallsBack() throws Exception {
        InstalledRulebook.install(server, keys, false);
        InstalledRulebook.useOfficial(server);

        assertFellBack(CliRuntime.forServer(server, java.util.List.of(), err), "signature does not match");
    }

    @Test
    void aSignedBookWithAnErrorDiagnosticFallsBack() throws Exception {
        java.io.ByteArrayOutputStream gz = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream z = new java.util.zip.GZIPOutputStream(gz)) {
            z.write("{\"rules\": \"this is not a rule list\"}".getBytes(StandardCharsets.UTF_8));
        }
        InstalledRulebook.installRaw(server, gz.toByteArray(), InstalledRulebook.sign(keys, gz.toByteArray()));
        InstalledRulebook.useOfficial(server);

        assertFellBack(CliRuntime.forServer(server, InstalledRulebook.publicKeys(keys), err), "did not load");
    }

    @Test
    void aRuleSwitchedOffInTheWorldsStorageHandleDoesNotRun() throws Exception {
        InstalledRulebook.install(server, keys, false);
        InstalledRulebook.useOfficial(server);
        var handle = dev.mcstatus.watchtower.core.storage.StorageHandles.of(server);
        try {
            var doc = JsonParser.parseString("{\"rulebook_switches\":{\"" + InstalledRulebook.RULE_ID
                    + "\":false}}").getAsJsonObject();
            handle.install(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.STATE,
                    dev.mcstatus.watchtower.core.report.InMemoryStateStore.seeded(doc));

            CliRuntime runtime = CliRuntime.forServer(server, InstalledRulebook.publicKeys(keys), err);

            assertFalse(installedRuleRuns(runtime), "the switch in the handle's state store was ignored");
        } finally {
            handle.close();
        }
    }
}
