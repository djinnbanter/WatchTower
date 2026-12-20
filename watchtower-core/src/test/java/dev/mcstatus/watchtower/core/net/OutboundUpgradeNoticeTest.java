package dev.mcstatus.watchtower.core.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.report.StateWriteRace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OutboundUpgradeNoticeTest {

    @TempDir
    Path temp;

    private Path racePath() {
        return temp.resolve("race").resolve(WatchtowerFiles.STATE_FILENAME);
    }

    @Test
    void onBootKeepsAnotherProcessWriteAndStillReportsTheCalls() throws Exception {
        AtomicReference<List<String>> calls = new AtomicReference<>();
        JsonObject doc = StateWriteRace.keepsOtherProcessWrite(racePath(),
                p -> calls.set(OutboundUpgradeNotice.onBoot(p, WatchtowerConf.parse(""), false)));
        assertTrue(doc.has("other_process"));
        assertTrue(doc.has(OutboundUpgradeNotice.STATE_KEY));
        assertEquals(List.of(OutboundUpgradeNotice.CALL_UPDATE_CHECK, OutboundUpgradeNotice.CALL_MOD_DOWNLOADS),
                calls.get());
    }

    @Test
    void onBootSaysNothingWhenTheOtherProcessAlreadyWroteTheFlag() throws Exception {
        JsonObject seed = new JsonObject();
        JsonObject flag = new JsonObject();
        flag.addProperty("pending", false);
        flag.add("calls", new JsonArray());
        seed.add(OutboundUpgradeNotice.STATE_KEY, flag);
        AtomicReference<List<String>> calls = new AtomicReference<>();
        StateWriteRace.keepsOtherProcessWrite(racePath(), seed,
                p -> calls.set(OutboundUpgradeNotice.onBoot(p, WatchtowerConf.parse(""), false)));
        assertEquals(List.of(), calls.get());
    }

    @Test
    void markShownKeepsAnotherProcessWrite() throws Exception {
        JsonObject seed = new JsonObject();
        JsonObject flag = new JsonObject();
        flag.addProperty("pending", true);
        JsonArray names = new JsonArray();
        names.add(OutboundUpgradeNotice.CALL_UPDATE_CHECK);
        flag.add("calls", names);
        seed.add(OutboundUpgradeNotice.STATE_KEY, flag);
        JsonObject doc = StateWriteRace.keepsOtherProcessWrite(racePath(), seed,
                p -> OutboundUpgradeNotice.markShown(p));
        assertTrue(doc.has("other_process"));
        assertFalse(doc.getAsJsonObject(OutboundUpgradeNotice.STATE_KEY).get("pending").getAsBoolean());
    }

    @Test
    void markShownWithNoNoticeWritesNothing() throws Exception {
        Path statePath = temp.resolve("noop").resolve(WatchtowerFiles.STATE_FILENAME);
        OutboundUpgradeNotice.markShown(statePath);
        assertFalse(java.nio.file.Files.exists(statePath), "no notice to dismiss, so no state file is made");
    }
}
