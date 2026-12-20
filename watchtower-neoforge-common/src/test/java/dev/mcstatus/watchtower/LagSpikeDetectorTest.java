package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class LagSpikeDetectorTest {

    @Test
    void autoSparkOnlyOnCriticalSeverity() {
        assertTrue(LagSpikeDetector.shouldScheduleAutoSpark("critical"));
        assertFalse(LagSpikeDetector.shouldScheduleAutoSpark("warning"));
        assertFalse(LagSpikeDetector.shouldScheduleAutoSpark("ok"));
        assertFalse(LagSpikeDetector.shouldScheduleAutoSpark(null));
    }

    @Test
    void criticalAtLimit() {
        var limits = RulebookRuntime.limits();
        assertEquals(15.0, limits.value("limit.lag.critical_tps"));
        assertEquals("critical", LagSpikeDetector.severity(40.0, 14.9, 50.0, limits));
        assertEquals("warning", LagSpikeDetector.severity(40.0, 15.0, 50.0, limits));
        assertEquals("critical", LagSpikeDetector.severity(101.0, 19.0, 50.0, limits));
        assertEquals("warning", LagSpikeDetector.severity(100.0, 19.0, 50.0, limits));
    }

    private static LimitResolver resolver(Path root, String limitsYaml) throws Exception {
        Files.writeString(root.resolve("rulebook.yaml"), "id: t\nversion: 1\nlimits: {}\nlists: {}\ntext: {}\n");
        Files.createDirectories(root.resolve("rules"));
        if (limitsYaml != null) {
            Files.createDirectories(root.resolve("limits"));
            Files.writeString(root.resolve("limits/lag.yaml"), limitsYaml);
        }
        var loaded = RulebookLoader.loadFolder(root, Source.BUILTIN);
        assertEquals(java.util.List.of(), loaded.diagnostics());
        return LimitResolver.bookOnly(loaded.book());
    }

    @Test
    void criticalAtLimitFollowsTheBookValue(@TempDir Path root) throws Exception {
        LimitResolver ten = resolver(root, "- name: limit.lag.critical_tps\n  value: 10\n");
        assertEquals(10.0, ten.value("limit.lag.critical_tps"));
        assertEquals("warning", LagSpikeDetector.severity(40.0, 12.0, 50.0, ten));
        assertEquals("critical", LagSpikeDetector.severity(40.0, 9.0, 50.0, ten));
    }

    @Test
    void missingLimitFallsBackToFifteen(@TempDir Path root) throws Exception {
        LimitResolver none = resolver(root, null);
        assertTrue(Double.isNaN(none.value("limit.lag.critical_tps")));
        assertEquals("critical", LagSpikeDetector.severity(40.0, 14.9, 50.0, none));
        assertEquals("warning", LagSpikeDetector.severity(40.0, 15.0, 50.0, none));
    }
}
