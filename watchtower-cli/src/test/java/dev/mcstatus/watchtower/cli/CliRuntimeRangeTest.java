package dev.mcstatus.watchtower.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.findings.FactInputs;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R15 T6 (D9, D18): with official updates on, the CLI's signature re-check must not undo the WatchTower range
 * check. A signed copy that this WatchTower is outside the range of falls back to the built-in book, as on the
 * server.
 */
class CliRuntimeRangeTest {

    private static final String JAR = "1.2.0-beta.2";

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

    /** The valid test book with {@code key: value} added to its header, signed by the test key. */
    private void installWithHeader(String key, String value) throws Exception {
        String json;
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(InstalledRulebook.validBook()))) {
            json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        root.addProperty(key, value);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(root.toString().getBytes(StandardCharsets.UTF_8));
        }
        byte[] gz = out.toByteArray();
        InstalledRulebook.installRaw(server, gz, InstalledRulebook.sign(keys, gz));
        InstalledRulebook.useOfficial(server);
    }

    private CliRuntime runtime(String jarVersion) {
        return CliRuntime.forServer(server, WatchtowerFiles.state(server), InstalledRulebook.publicKeys(keys), err,
                Files::readAllBytes, jarVersion);
    }

    private static boolean installedRuleRuns(CliRuntime runtime) {
        FactInputs in = new FactInputs(new ServerScope("1.21.1", "neoforge", "", ""), null, null,
                JsonParser.parseString("{\"safe_restart\":{\"verdict\":\"go\"}}").getAsJsonObject(), null);
        return runtime.findings().evaluate(runtime.factSupply().apply(in)).advice().stream()
                .anyMatch(f -> f.ruleId().equals(InstalledRulebook.RULE_ID));
    }

    private String stderr() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    void outOfRangeFallsBackToBuiltin() throws Exception {
        installWithHeader("min_watchtower", "9.0.0");

        CliRuntime runtime = runtime(JAR);

        assertFalse(installedRuleRuns(runtime), "an out-of-range rulebook must not run in the CLI");
        assertEquals(1, stderr().lines().count(), stderr());
        assertTrue(stderr().contains("This WatchTower cannot load that rulebook."), stderr());
        assertTrue(stderr().contains("Using the built-in rulebook."), stderr());
    }

    @Test
    void inRangeLoads() throws Exception {
        installWithHeader("max_watchtower", "3.0.0");

        CliRuntime runtime = runtime(JAR);

        assertTrue(installedRuleRuns(runtime), stderr());
        assertEquals("", stderr());
    }

    /** A CLI run from classes has no manifest version: the range is not checked, as before. */
    @Test
    void blankVersionSkipsCheck() throws Exception {
        installWithHeader("min_watchtower", "9.0.0");

        CliRuntime runtime = runtime("");

        assertTrue(installedRuleRuns(runtime), stderr());
        assertEquals("", stderr());
    }
}
