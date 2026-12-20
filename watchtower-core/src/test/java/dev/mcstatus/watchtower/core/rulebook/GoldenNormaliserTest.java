package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GoldenNormaliserTest {

    private static JsonElement json(String s) {
        return JsonParser.parseString(s);
    }

    @Test
    void maskedKeyBecomesPlaceholderAtAnyDepth() {
        JsonElement in = json("{\"matched_at\":\"2026-07-28T15:00:00Z\",\"inner\":{\"matched_at\":\"x\",\"keep\":1}}");
        String out = GoldenNormaliser.normalise(in, List.of("matched_at"));
        assertTrue(out.contains("\"matched_at\": \"<masked>\""), out);
        assertFalse(out.contains("2026-07-28"), out);
        assertTrue(out.contains("\"keep\": 1"), out);
    }

    @Test
    void keysComeOutSorted() {
        JsonElement in = json("{\"b\":1,\"a\":{\"z\":1,\"c\":2},\"m\":[{\"y\":1,\"x\":2}]}");
        String out = GoldenNormaliser.normalise(in, List.of());
        assertTrue(out.indexOf("\"a\"") < out.indexOf("\"b\""), out);
        assertTrue(out.indexOf("\"c\"") < out.indexOf("\"z\""), out);
        assertTrue(out.indexOf("\"x\"") < out.indexOf("\"y\""), out);
        assertTrue(out.indexOf("\"b\"") < out.indexOf("\"m\""), out);
    }

    @Test
    void sameKeysInAnyOrderGiveIdenticalText() {
        String a = GoldenNormaliser.normalise(json("{\"a\":1,\"b\":2}"), List.of());
        String b = GoldenNormaliser.normalise(json("{\"b\":2,\"a\":1}"), List.of());
        assertEquals(a, b);
    }

    @Test
    void numbersWithinToleranceAreSame() {
        assertTrue(GoldenNormaliser.sameWithin(json("1.0000000001"), json("1.0"), 1e-9));
        assertFalse(GoldenNormaliser.sameWithin(json("1.001"), json("1.0"), 1e-9));
        assertTrue(GoldenNormaliser.sameWithin(json("{\"a\":[1.0000000001]}"), json("{\"a\":[1.0]}"), 1e-9));
        assertFalse(GoldenNormaliser.sameWithin(json("{\"a\":1}"), json("{\"b\":1}"), 1e-9));
        assertFalse(GoldenNormaliser.sameWithin(json("[1,2]"), json("[1]"), 1e-9));
    }

    @Test
    void windowsLineEndingsBecomeNewlines() {
        JsonElement withCrLf = new com.google.gson.JsonPrimitive("a\r\nb");
        JsonElement withLf = new com.google.gson.JsonPrimitive("a\nb");
        assertEquals(GoldenNormaliser.normalise(withLf, List.of()), GoldenNormaliser.normalise(withCrLf, List.of()));
        assertTrue(GoldenNormaliser.normalise(withCrLf, List.of()).contains("a\\nb"));
        assertTrue(GoldenNormaliser.sameWithin(withCrLf, withLf, 1e-9));
    }
}
