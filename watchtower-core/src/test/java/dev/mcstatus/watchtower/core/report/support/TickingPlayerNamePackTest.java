package dev.mcstatus.watchtower.core.report.support;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.RedactingWriter;
import dev.mcstatus.watchtower.core.report.RedactionRules;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Set;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R66: a crash row now carries {@code ticking.player_name} and a {@code rule_summary} sentence that can name the
 * player. A pack that hides names must show the player token in both places, never the name.
 */
class TickingPlayerNamePackTest {

    @TempDir
    Path tmp;

    private static JsonObject crashRow() {
        return JsonParser.parseString("""
                {"file":"crash-2026-11-20_10.00.00-server.txt",
                 "ticking":{"kind":"entity","type":"minecraft:player","pos":"1, 64, -4","player":true,"player_name":"Hana_Sky"},
                 "rule_summary":"The server crashed while ticking the player Hana_Sky at 1, 64, -4."}
                """).getAsJsonObject();
    }

    private JsonObject pack(PlayerTokens players) throws IOException {
        Path zip = tmp.resolve("pack.zip");
        try (RedactingWriter w = new RedactingWriter(zip, RedactionRules.standard(), players, Set.of())) {
            w.addJson("facts/crash-row.json", crashRow());
            w.commit();
        }
        try (ZipFile z = new ZipFile(zip.toFile())) {
            String text = new String(z.getInputStream(z.getEntry("facts/crash-row.json")).readAllBytes(),
                    StandardCharsets.UTF_8);
            return JsonParser.parseString(text).getAsJsonObject();
        }
    }

    @Test
    void tickingPlayerNameHiddenInPack() throws IOException {
        JsonObject out = pack(PlayerTokens.hiding().addPlayer("Hana_Sky", null));
        assertEquals("player-1", out.getAsJsonObject("ticking").get("player_name").getAsString());
        String sentence = out.get("rule_summary").getAsString();
        assertFalse(sentence.contains("Hana_Sky"), sentence);
        assertTrue(sentence.contains("player-1"), sentence);
        assertFalse(out.toString().contains("Hana_Sky"));
    }

    @Test
    void namesStayWhenThePackKeepsThem() throws IOException {
        JsonObject out = pack(PlayerTokens.keepNames());
        assertEquals("Hana_Sky", out.getAsJsonObject("ticking").get("player_name").getAsString());
    }
}
