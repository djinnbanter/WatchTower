package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The crash.text.scan parts. The DR twin (tools/test-scan-parts.mjs) reads the same file and must cut the same bounds. */
class ScanPartsTest {

    @Test
    void cutsTheSameBoundsAsTheSharedFile() throws Exception {
        JsonObject doc = JsonParser.parseString(Files.readString(root().resolve(
                "samples/rulebook-conformance/scan-parts.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonArray cases = doc.getAsJsonArray("cases");
        assertTrue(cases.size() >= 7);
        for (JsonElement el : cases) {
            JsonObject c = el.getAsJsonObject();
            String name = c.get("name").getAsString();
            String text = textOf(c);
            List<int[]> got = FactsBuilder.scanPartBounds(text);
            JsonArray want = c.getAsJsonArray("bounds");
            assertEquals(want.size(), got.size(), name + " part count");
            for (int i = 0; i < got.size(); i++) {
                assertEquals(want.get(i).getAsJsonArray().get(0).getAsInt(), got.get(i)[0], name + " part " + i + " start");
                assertEquals(want.get(i).getAsJsonArray().get(1).getAsInt(), got.get(i)[1], name + " part " + i + " end");
                assertTrue(got.get(i)[1] - got.get(i)[0] <= FactsBuilder.SCAN_PART_CHARS, name + " part fits");
            }
            List<String> parts = FactsBuilder.scanParts(text);
            assertEquals(text.substring(got.get(0)[0], got.get(0)[1]), parts.get(0), name);
        }
    }

    @Test
    void aShortTextIsOnePartOfItself() {
        assertEquals(List.of("abc\ndef"), FactsBuilder.scanParts("abc\ndef"));
        assertEquals(List.of(""), FactsBuilder.scanParts(""));
        assertEquals(List.of(""), FactsBuilder.scanParts(null));
    }

    private static String textOf(JsonObject c) {
        StringBuilder sb = new StringBuilder();
        for (JsonElement el : c.getAsJsonArray("segments")) {
            JsonObject s = el.getAsJsonObject();
            String one = s.get("unit").getAsString().repeat(s.get("times").getAsInt())
                    + (s.has("then") ? s.get("then").getAsString() : "");
            sb.append(one.repeat(s.get("count").getAsInt()));
        }
        return sb.toString();
    }

    private static Path root() {
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 5 && dir != null; i++, dir = dir.getParent()) {
            if (Files.exists(dir.resolve("samples/rulebook-conformance"))) {
                return dir;
            }
        }
        throw new IllegalStateException("repo root not found");
    }
}
