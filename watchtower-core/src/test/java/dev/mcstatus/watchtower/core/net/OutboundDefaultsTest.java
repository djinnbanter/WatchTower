package dev.mcstatus.watchtower.core.net;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R52 T7a (D-87): the three calls that used to be on are off now, a key never set takes the new default, and an
 * upgraded server hears about it once.
 */
class OutboundDefaultsTest {

    @TempDir
    Path dir;

    private Path state() {
        return dir.resolve(".watchtower-state.json");
    }

    @Test
    void unsetKeyTakesOff() {
        WatchtowerConf conf = WatchtowerConf.empty();
        assertFalse(OutboundCalls.UPDATE_CHECK.isOn(conf));
        assertFalse(OutboundCalls.MODRINTH_FILE.isOn(conf));
        assertFalse(OutboundCalls.MOD_METADATA.isOn(conf));
    }

    @Test
    void setKeyKeepsItsValue() {
        WatchtowerConf conf = WatchtowerConf.parse("UPDATE_CHECK=true\nMOD_MUTATE_ENABLED=true\n");
        assertTrue(OutboundCalls.UPDATE_CHECK.isOn(conf));
        assertTrue(OutboundCalls.MODRINTH_FILE.isOn(conf));
        assertTrue(OutboundCalls.MOD_METADATA.isOn(conf));
        WatchtowerConf off = WatchtowerConf.parse("UPDATE_CHECK=false\nMOD_MUTATE_ENABLED=false\n");
        assertFalse(OutboundCalls.UPDATE_CHECK.isOn(off));
        assertFalse(OutboundCalls.MODRINTH_FILE.isOn(off));
    }

    @Test
    void everyDeclaredDefaultMatchesItsConfKeyDefault() {
        for (OutboundCall c : OutboundCalls.ALL) {
            if (c.gate() == OutboundCall.Gate.BOOL) {
                assertEquals(String.valueOf(c.defaultOn()), c.confKey().defaultValue(), c.name());
            }
        }
    }

    @Test
    void aBlankKeyCountsAsNeverSet() throws IOException {
        WatchtowerConf conf = WatchtowerConf.parse("UPDATE_CHECK=\nMOD_MUTATE_ENABLED=   \n");
        assertEquals(List.of(OutboundUpgradeNotice.CALL_UPDATE_CHECK, OutboundUpgradeNotice.CALL_MOD_DOWNLOADS),
                OutboundUpgradeNotice.onBoot(state(), conf, false));
    }

    @Test
    void noticeNamesOnlyTheKeysTheServerNeverSet() throws IOException {
        WatchtowerConf conf = WatchtowerConf.parse("UPDATE_CHECK=false\n");
        List<String> calls = OutboundUpgradeNotice.onBoot(state(), conf, false);
        assertEquals(List.of(OutboundUpgradeNotice.CALL_MOD_DOWNLOADS), calls);
        assertEquals(calls, OutboundUpgradeNotice.pending(state()));
    }

    @Test
    void noticeComesOnceAfterAnUpgrade() throws IOException {
        List<String> first = OutboundUpgradeNotice.onBoot(state(), WatchtowerConf.empty(), false);
        assertEquals(List.of(OutboundUpgradeNotice.CALL_UPDATE_CHECK, OutboundUpgradeNotice.CALL_MOD_DOWNLOADS),
                first);
        assertEquals(List.of(), OutboundUpgradeNotice.onBoot(state(), WatchtowerConf.empty(), false),
                "the second boot says nothing");
        assertEquals(first, OutboundUpgradeNotice.pending(state()), "the Overview notice still waits");
    }

    @Test
    void freshInstallGetsNoNotice() throws IOException {
        assertEquals(List.of(), OutboundUpgradeNotice.onBoot(state(), WatchtowerConf.empty(), true));
        assertEquals(List.of(), OutboundUpgradeNotice.pending(state()));
        assertEquals(List.of(), OutboundUpgradeNotice.onBoot(state(), WatchtowerConf.empty(), false),
                "a fresh install is remembered, so a later boot does not call it an upgrade");
    }

    @Test
    void nothingToSayWhenEveryKeyIsSet() throws IOException {
        WatchtowerConf conf = WatchtowerConf.parse("UPDATE_CHECK=true\nMOD_MUTATE_ENABLED=false\n");
        assertEquals(List.of(), OutboundUpgradeNotice.onBoot(state(), conf, false));
        assertEquals(List.of(), OutboundUpgradeNotice.pending(state()));
    }

    @Test
    void markShownClearsThePendingNotice() throws IOException {
        OutboundUpgradeNotice.onBoot(state(), WatchtowerConf.empty(), false);
        assertFalse(OutboundUpgradeNotice.pending(state()).isEmpty());
        OutboundUpgradeNotice.markShown(state());
        assertEquals(List.of(), OutboundUpgradeNotice.pending(state()));
        assertEquals(List.of(), OutboundUpgradeNotice.onBoot(state(), WatchtowerConf.empty(), false));
    }

    @Test
    void theFlagLivesInTheStateStoreNotASeparateFile() throws IOException {
        OutboundUpgradeNotice.onBoot(state(), WatchtowerConf.empty(), false);
        JsonObject doc = StorageHandles.stateStore(state()).read();
        assertTrue(doc.has(OutboundUpgradeNotice.STATE_KEY));
    }

    @Test
    void theWordsComeFromTheRulebook() {
        List<String> calls = List.of(OutboundUpgradeNotice.CALL_UPDATE_CHECK, OutboundUpgradeNotice.CALL_MOD_DOWNLOADS);
        String log = OutboundUpgradeNotice.logLine(calls);
        String body = OutboundUpgradeNotice.body(calls);
        assertTrue(log.contains("Settings") && log.contains("Internet use"), log);
        assertTrue(body.contains("Internet use"), body);
        assertTrue(body.contains("new WatchTower version"), body);
        assertTrue(body.contains("mod"), body);
        assertFalse(OutboundUpgradeNotice.title().startsWith("text."), "title resolves");
        assertFalse(log.startsWith("text."), "log resolves");
    }
}
