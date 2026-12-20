package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RedactionSettingUserTest {

    private static String r(String s, RedactionReport.Counter c) {
        return RedactionRules.standard().redactLine(s, null, c);
    }

    @Test void settingUserNameHidden() {
        Map<String, Integer> hits = new HashMap<>();
        String out = r("[12:00:00] [Render thread/INFO]: Setting user: Alice_01", (k, n) -> hits.merge(k, n, Integer::sum));
        assertEquals("[12:00:00] [Render thread/INFO]: Setting user: <player>", out);
        assertEquals(1, hits.get(RedactionReport.RULE_SETTING_USER));
    }

    @Test void otherLinesUntouched() {
        Map<String, Integer> hits = new HashMap<>();
        assertEquals("Setting username field", r("Setting username field", (k, n) -> hits.merge(k, n, Integer::sum)));
        assertEquals(Map.of(), hits);
    }

    @Test void runningTwiceDoesNotCountAgain() {
        String once = r("Setting user: Alice_01", RedactionReport.Counter.NONE);
        Map<String, Integer> hits = new HashMap<>();
        assertEquals(once, r(once, (k, n) -> hits.merge(k, n, Integer::sum)));
        assertEquals(Map.of(), hits);
    }

    @Test void sharedFixtureCases() throws Exception {
        Path p = Path.of("..", "samples", "fixtures", "redactor", "setting-user.json");
        if (!Files.isRegularFile(p)) {
            p = Path.of("samples", "fixtures", "redactor", "setting-user.json");
        }
        JsonArray cases = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonArray("cases");
        for (JsonElement e : cases) {
            var o = e.getAsJsonObject();
            assertEquals(o.get("expected").getAsString(),
                    r(o.get("input").getAsString(), RedactionReport.Counter.NONE), o.get("name").getAsString());
        }
    }
}
