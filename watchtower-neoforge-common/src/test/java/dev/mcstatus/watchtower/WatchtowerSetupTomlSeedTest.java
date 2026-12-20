package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WatchtowerSetupTomlSeedTest {

    private static final String NL = System.lineSeparator();

    @TempDir Path temp;

    @Test
    void tomlValueMovedOnce() throws IOException {
        Path conf = temp.resolve("watchtower.conf");
        Files.writeString(conf, "MSPT_WARN=50" + NL, StandardCharsets.UTF_8);
        WatchtowerConfStore store = WatchtowerConfStore.forConfFile(conf);
        List<String> log = new ArrayList<>();

        WatchtowerSetup.moveTomlIntoConf(store, 48, false, 720, log::add);

        WatchtowerConf after = WatchtowerConf.read(conf);
        assertEquals("48", after.present().get("LOOKBACK_HOURS"));
        assertEquals("false", after.present().get("INCREMENTAL"));
        assertEquals("720", after.present().get("LIVE_RETENTION_HOURS"));
        assertEquals("50", after.present().get("MSPT_WARN"));
        assertEquals(List.of(
                "Moved lookbackHours from the NeoForge config to watchtower.conf.",
                "Moved incremental from the NeoForge config to watchtower.conf.",
                "Moved liveRetentionHours from the NeoForge config to watchtower.conf."), log);

        // the TOML value changes later: the conf is the only home now, so nothing is copied or logged
        List<String> second = new ArrayList<>();
        WatchtowerSetup.moveTomlIntoConf(store, 96, true, 100, second::add);
        WatchtowerConf again = WatchtowerConf.read(conf);
        assertEquals("48", again.present().get("LOOKBACK_HOURS"));
        assertEquals("false", again.present().get("INCREMENTAL"));
        assertEquals("720", again.present().get("LIVE_RETENTION_HOURS"));
        assertTrue(second.isEmpty());
    }

    @Test
    void onlyTheMissingKeysAreMovedAndLogged() throws IOException {
        Path conf = temp.resolve("watchtower.conf");
        Files.writeString(conf, "LOOKBACK_HOURS=168" + NL + "INCREMENTAL=true" + NL, StandardCharsets.UTF_8);
        List<String> log = new ArrayList<>();

        WatchtowerSetup.moveTomlIntoConf(WatchtowerConfStore.forConfFile(conf), 48, false, 90, log::add);

        WatchtowerConf after = WatchtowerConf.read(conf);
        assertEquals("168", after.present().get("LOOKBACK_HOURS"));
        assertEquals("true", after.present().get("INCREMENTAL"));
        assertEquals("90", after.present().get("LIVE_RETENTION_HOURS"));
        assertEquals(List.of("Moved liveRetentionHours from the NeoForge config to watchtower.conf."), log);
    }

    @Test
    void freshConfSeedLogsOnlyValuesThatDifferFromTheDefault() {
        List<String> log = new ArrayList<>();
        List<String> moved = WatchtowerSetup.logSeededTomlValues(48, true, 2160, log::add);
        assertEquals(List.of("lookbackHours"), moved);
        assertEquals(List.of("Moved lookbackHours from the NeoForge config to watchtower.conf."), log);

        List<String> all = new ArrayList<>();
        WatchtowerSetup.logSeededTomlValues(24, false, 720, all::add);
        assertEquals(List.of(
                "Moved incremental from the NeoForge config to watchtower.conf.",
                "Moved liveRetentionHours from the NeoForge config to watchtower.conf."), all);
    }

    @Test
    void freshConfSeedWithDefaultsLogsNothing() {
        List<String> log = new ArrayList<>();
        assertTrue(WatchtowerSetup.logSeededTomlValues(24, true, 2160, log::add).isEmpty());
        assertTrue(log.isEmpty());
    }

    @Test
    void leavesExistingLookbackIncrementalAndRetentionAlone() {
        String conf = """
                # saved by wizard
                LOOKBACK_HOURS=168
                INCREMENTAL=false
                LIVE_RETENTION_HOURS=720
                MSPT_WARN=50
                """;
        String out = WatchtowerSetup.seedTomlDefaultsIfAbsent(conf, 24, true, 2160);
        assertTrue(out.contains("LOOKBACK_HOURS=168"));
        assertFalse(out.contains("LOOKBACK_HOURS=24"));
        assertTrue(out.contains("INCREMENTAL=false"));
        assertFalse(out.contains("INCREMENTAL=true"));
        assertTrue(out.contains("LIVE_RETENTION_HOURS=720"));
        assertFalse(out.contains("LIVE_RETENTION_HOURS=2160"));
    }

    @Test
    void seedsMissingKeysFromTomlDefaults() {
        String conf = """
                # sparse conf
                MSPT_WARN=50
                """;
        String out = WatchtowerSetup.seedTomlDefaultsIfAbsent(conf, 24, true, 2160);
        assertTrue(out.contains("LOOKBACK_HOURS=24"));
        assertTrue(out.contains("INCREMENTAL=true"));
        assertTrue(out.contains("LIVE_RETENTION_HOURS=2160"));
        assertTrue(out.contains("MSPT_WARN=50"));
    }

    @Test
    void warnsWhenTheTomlDiffersFromTheConfAndLeavesTheConfAlone() throws IOException {
        Path conf = temp.resolve("watchtower.conf");
        String text = "LIVE_RETENTION_HOURS=2160" + NL + "LOOKBACK_HOURS=24" + NL + "INCREMENTAL=true" + NL;
        Files.writeString(conf, text, StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(conf);
        List<String> log = new ArrayList<>();

        WatchtowerSetup.warnTomlDiffers(WatchtowerConf.read(conf), 48, false, 168, log::add);

        assertEquals(List.of(
                "lookbackHours in the NeoForge config is 48 but watchtower.conf has LOOKBACK_HOURS=24."
                        + " WatchTower uses watchtower.conf. Edit LOOKBACK_HOURS there to change it.",
                "incremental in the NeoForge config is false but watchtower.conf has INCREMENTAL=true."
                        + " WatchTower uses watchtower.conf. Edit INCREMENTAL there to change it.",
                "liveRetentionHours in the NeoForge config is 168 but watchtower.conf has"
                        + " LIVE_RETENTION_HOURS=2160. WatchTower uses watchtower.conf. Edit LIVE_RETENTION_HOURS"
                        + " there to change it."), log);
        assertArrayEquals(before, Files.readAllBytes(conf));
    }

    @Test
    void noWarningWhenTheTomlIsDefaultOrEqual() throws IOException {
        Path conf = temp.resolve("watchtower.conf");
        Files.writeString(conf, "LIVE_RETENTION_HOURS=100" + NL + "LOOKBACK_HOURS=48" + NL + "INCREMENTAL=false" + NL,
                StandardCharsets.UTF_8);
        List<String> log = new ArrayList<>();
        // defaults in the TOML
        assertTrue(WatchtowerSetup.warnTomlDiffers(WatchtowerConf.read(conf), 24, true, 2160, log::add).isEmpty());
        // equal to the conf
        assertTrue(WatchtowerSetup.warnTomlDiffers(WatchtowerConf.read(conf), 48, false, 100, log::add).isEmpty());
        // keys absent from the conf
        assertTrue(WatchtowerSetup.warnTomlDiffers(WatchtowerConf.empty(), 48, false, 100, log::add).isEmpty());
        assertTrue(log.isEmpty());
    }
}
