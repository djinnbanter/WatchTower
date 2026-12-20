package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.report.support.PlayerTokens;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Set;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** RFC Task 5 review fix: player names the new known rows keep in silent_fail examples and sample lines are redacted. */
class RedactingWriterSilentFailExamplesTest {

    @TempDir
    Path tmp;

    @Test
    void playerNamesInSilentFailExamplesAreRedacted() throws IOException {
        Path zip = tmp.resolve("p.zip");
        PlayerTokens players = PlayerTokens.hiding();
        players.addPlayer("Herobrine99", null);
        players.addPlayer("Steve1", null);
        String json = "{\"silent_fail\":[{\"kind\":\"known.player-timeouts\",\"count\":3,"
                + "\"examples\":[\"Herobrine99\",\"Steve1\"],\"mod_id\":\"herobrine99\","
                + "\"sample_line\":\"[07:30:06] [Server thread/INFO]: Herobrine99 lost connection: Timed out\"}]}";
        try (RedactingWriter w = new RedactingWriter(zip, RedactionRules.standard(), players, Set.of())) {
            w.addJsonText("ops/silent-fail.json", json);
            w.commit();
        }
        String out;
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            out = new String(zf.getInputStream(zf.getEntry("ops/silent-fail.json")).readAllBytes(), StandardCharsets.UTF_8);
        }
        assertFalse(out.toLowerCase().contains("herobrine99"), out);
        assertFalse(out.toLowerCase().contains("steve1"), out);
        assertTrue(out.contains("known.player-timeouts"), out);
    }
}
