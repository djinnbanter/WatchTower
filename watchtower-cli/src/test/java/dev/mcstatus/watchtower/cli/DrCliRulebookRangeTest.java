package dev.mcstatus.watchtower.cli;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R15 D33: the rulebook line {@code watchtower dr} prints checks the official copy's WatchTower range, as the
 * main load does. Out of range it names no official copy; a blank version skips the check.
 */
class DrCliRulebookRangeTest {

    private static final String JAR = "1.2.0-beta.2";

    @TempDir
    Path server;

    /** The signed test book with {@code min_watchtower} set, as CliRuntimeRangeTest builds it. */
    private KeyPair installWithMin(String min) throws Exception {
        KeyPair keys = InstalledRulebook.newKeys();
        String json;
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(InstalledRulebook.validBook()))) {
            json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        root.addProperty("min_watchtower", min);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(root.toString().getBytes(StandardCharsets.UTF_8));
        }
        byte[] gz = out.toByteArray();
        InstalledRulebook.installRaw(server, gz, InstalledRulebook.sign(keys, gz));
        return keys;
    }

    @Test
    void rulebookLineChecksTheRange() throws Exception {
        KeyPair inRange = installWithMin("1.0.0");
        String ok = DrCliMain.rulebookLine(server, InstalledRulebook.publicKeys(inRange), JAR);
        assertTrue(ok.contains("official 7)"), "in range: the official copy is named: " + ok);

        KeyPair outOfRange = installWithMin("9.0.0");
        String refused = DrCliMain.rulebookLine(server, InstalledRulebook.publicKeys(outOfRange), JAR);
        assertTrue(refused.contains("official none)"), "out of range: no official copy may be named: " + refused);

        String unchecked = DrCliMain.rulebookLine(server, InstalledRulebook.publicKeys(outOfRange), "");
        assertTrue(unchecked.contains("official 7)"), "blank version: the range is not checked: " + unchecked);
    }
}
