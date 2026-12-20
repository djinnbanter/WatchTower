package dev.mcstatus.watchtower;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RC A5 (L326): OVERLAP_MINUTES, LOG_TAIL_LINES and REPORT_DIR are read by no Java code, so the confs WatchtowerSetup
 * writes and the repo ships must not offer them. Old confs that still hold them keep working (the keys are ignored).
 */
class ShippedConfDeadKeysTest {

    private static final List<String> DEAD = List.of("OVERLAP_MINUTES", "LOG_TAIL_LINES", "REPORT_DIR");

    @TempDir
    Path server;

    @AfterEach
    void unbind() {
        dev.mcstatus.watchtower.runtime.ModRuntime.clear();
    }

    private static Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.isDirectory(p.resolve("mods/neoforge-1.21"))) {
            p = p.getParent();
        }
        if (p == null) {
            throw new IllegalStateException("repo root not found from " + Path.of("").toAbsolutePath());
        }
        return p;
    }

    private static void assertNoDeadKeys(String label, String text) {
        for (String line : text.split("\r\n|\n|\r")) {
            String s = line.strip();
            if (s.startsWith("#")) {
                continue;
            }
            for (String key : DEAD) {
                assertFalse(s.startsWith(key + "="), label + " still ships " + key + ": " + s);
            }
        }
    }

    @Test
    void theBundleConfHasNoDeadKeys() throws Exception {
        Path conf = repoRoot().resolve("mods/neoforge-1.21/bundle/watchtower.conf");
        assertNoDeadKeys("bundle conf", Files.readString(conf, StandardCharsets.UTF_8));
    }

    @Test
    void theExampleConfHasNoDeadKeys() throws Exception {
        Path conf = repoRoot().resolve("tools/watchtower.conf.example");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isRegularFile(conf), "tools/ is not in this tree");
        assertNoDeadKeys("watchtower.conf.example", Files.readString(conf, StandardCharsets.UTF_8));
    }

    @Test
    void theFirstBootConfHasNoDeadKeys() throws Exception {
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        WatchtowerSetup.ensureUserConfig(ctx);
        Path conf = WatchtowerPaths.confPath(ctx);
        assertTrue(Files.isRegularFile(conf));
        String text = Files.readString(conf, StandardCharsets.UTF_8);
        assertTrue(text.contains("LOOKBACK_HOURS="), text);
        assertNoDeadKeys("first-boot conf", text);
    }
}
