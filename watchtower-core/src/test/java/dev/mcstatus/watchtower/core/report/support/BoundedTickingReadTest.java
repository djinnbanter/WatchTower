package dev.mcstatus.watchtower.core.report.support;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.RedactionReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The crash file read that finds a ticking player is bounded: 2 MB of text, malformed bytes replaced. */
class BoundedTickingReadTest {

    private static final String NAME = "Hana_Sky";
    private static final String SECTION = "-- Entity being ticked --\nDetails:\n"
            + "\tEntity Type: minecraft:player (net.minecraft.server.level.ServerPlayer)\n"
            + "\tEntity ID: 12\n\tEntity Name: " + NAME + "\n\tEntity's Exact location: 1.50, 64.00, -3.70\n";
    private static final String FILLER_LINE = "\tat some.mod.Class.method(Class.java:1) filler filler filler filler\n";

    @TempDir
    Path temp;

    private static PlayerTokens hiding() {
        JsonObject dir = JsonParser.parseString("{\"players\":[]}").getAsJsonObject();
        return PlayerTokens.fromDirectory(dir, List.of(), true);
    }

    private Path write(int fillerBytes, boolean malformed) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write("---- Minecraft Crash Report ----\n".getBytes(StandardCharsets.UTF_8));
        if (malformed) {
            b.write(new byte[] {(byte) 0xFF, (byte) 0xFE, (byte) 0xC3, '\n'});
        }
        byte[] line = FILLER_LINE.getBytes(StandardCharsets.UTF_8);
        for (int n = 0; n < fillerBytes; n += line.length) {
            b.write(line);
        }
        b.write(SECTION.getBytes(StandardCharsets.UTF_8));
        Path p = temp.resolve("crash-" + fillerBytes + malformed + ".txt");
        Files.write(p, b.toByteArray());
        return p;
    }

    private static boolean hidden(PlayerTokens t) {
        return !t.replaceNames("saw " + NAME, RedactionReport.Counter.NONE).contains(NAME);
    }

    @Test
    void sectionNearTheEndOfALargeFileIsFound() throws Exception {
        PlayerTokens t = hiding();
        SupportComposer.addTickingPlayer(t, write(1_500_000, false));
        assertTrue(hidden(t));
    }

    @Test
    void sectionAfterTheCapIsNotReadAndNothingThrows() throws Exception {
        PlayerTokens t = hiding();
        SupportComposer.addTickingPlayer(t, write(2_600_000, false));
        assertFalse(hidden(t), "past 2 MB the file is not read");
    }

    @Test
    void malformedBytesAreReplacedNotThrown() throws Exception {
        PlayerTokens t = hiding();
        SupportComposer.addTickingPlayer(t, write(1000, true));
        assertTrue(hidden(t));
    }
}
