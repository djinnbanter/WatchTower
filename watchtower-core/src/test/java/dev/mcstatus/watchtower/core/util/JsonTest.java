package dev.mcstatus.watchtower.core.util;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.OptionalDouble;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R53 T2: one rule for every JSON read. Missing, null and wrong type all read as empty (D-14). */
class JsonTest {

    private static JsonObject o(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    void missingEmpty() {
        JsonObject j = o("{\"a\":1}");
        assertEquals(Optional.empty(), Json.str(j, "x"));
        assertEquals(OptionalDouble.empty(), Json.num(j, "x"));
        assertEquals(Optional.empty(), Json.bool(j, "x"));
        assertEquals(Optional.empty(), Json.arr(j, "x"));
        assertEquals(Optional.empty(), Json.obj(j, "x"));
        assertEquals(Optional.empty(), Json.str(null, "x"));
    }

    @Test
    void nullEmpty() {
        JsonObject j = o("{\"s\":null,\"n\":null,\"b\":null,\"a\":null,\"o\":null}");
        assertEquals(Optional.empty(), Json.str(j, "s"));
        assertEquals(OptionalDouble.empty(), Json.num(j, "n"));
        assertEquals(Optional.empty(), Json.bool(j, "b"));
        assertEquals(Optional.empty(), Json.arr(j, "a"));
        assertEquals(Optional.empty(), Json.obj(j, "o"));
        assertEquals("d", Json.str(j, "s", "d"));
    }

    @Test
    void wrongTypeEmpty() {
        JsonObject j = o("{\"s\":\"text\",\"n\":4,\"b\":true,\"a\":[1],\"o\":{\"k\":1}}");
        assertEquals(Optional.empty(), Json.str(j, "a"));
        assertEquals(Optional.empty(), Json.str(j, "o"));
        assertEquals(Optional.empty(), Json.str(j, "b"));
        assertEquals(OptionalDouble.empty(), Json.num(j, "s"));
        assertEquals(OptionalDouble.empty(), Json.num(j, "b"));
        assertEquals(Optional.empty(), Json.bool(j, "n"));
        assertEquals(Optional.empty(), Json.bool(j, "s"));
        assertEquals(Optional.empty(), Json.arr(j, "o"));
        assertEquals(Optional.empty(), Json.obj(j, "a"));
        assertEquals(Optional.empty(), Json.obj(j, "s"));
    }

    @Test
    void numericStringNotNumber() {
        JsonObject j = o("{\"n\":\"12\",\"b\":\"true\"}");
        assertEquals(OptionalDouble.empty(), Json.num(j, "n"));
        assertEquals(7.5, Json.num(j, "n", 7.5), 0.0);
        assertEquals(Optional.empty(), Json.bool(j, "b"));
        assertFalse(Json.bool(j, "b", false));
        assertEquals(Optional.of("12"), Json.str(j, "n"));
    }

    @Test
    void dottedPath() {
        JsonObject j = o("{\"a\":{\"b\":{\"c\":\"deep\",\"n\":2.5,\"f\":false,\"l\":[1,2],\"o\":{\"z\":1}}}}");
        assertEquals(Optional.of("deep"), Json.str(j, "a.b.c"));
        assertEquals(OptionalDouble.of(2.5), Json.num(j, "a.b.n"));
        assertEquals(Optional.of(false), Json.bool(j, "a.b.f"));
        assertEquals(2, Json.arr(j, "a.b.l").map(JsonArray::size).orElse(-1));
        assertTrue(Json.obj(j, "a.b.o").isPresent());
        assertTrue(Json.obj(j, "a.b").isPresent());
        assertEquals(Optional.empty(), Json.str(j, "a.x.c"));
        assertEquals(Optional.empty(), Json.str(j, "a.b.c.d"));
    }

    /** Dotted paths walk objects only: a path that has to step through an array reads as empty. */
    @Test
    void dottedPathThroughArrayIsEmpty() {
        JsonObject j = o("{\"a\":[{\"b\":\"x\"}],\"m\":{\"list\":[{\"k\":1}]}}");
        assertEquals(Optional.empty(), Json.str(j, "a.b"));
        assertEquals(Optional.empty(), Json.str(j, "a.0.b"));
        assertEquals(OptionalDouble.empty(), Json.num(j, "m.list.k"));
        assertEquals(OptionalDouble.empty(), Json.num(j, "m.list.0.k"));
        assertTrue(Json.arr(j, "m.list").isPresent());
    }

    @Test
    void defaults() {
        JsonObject j = o("{\"s\":\"v\",\"n\":3,\"b\":true}");
        assertEquals("v", Json.str(j, "s", "d"));
        assertEquals("d", Json.str(j, "none", "d"));
        assertEquals(3.0, Json.num(j, "n", -1), 0.0);
        assertEquals(-1.0, Json.num(j, "none", -1), 0.0);
        assertTrue(Json.bool(j, "b", false));
        assertTrue(Json.bool(j, "none", true));
        assertEquals("d", Json.str(null, "s", "d"));
    }

    @Test
    void numOrNullIsNullWhenEmpty() {
        JsonObject j = o("{\"n\":2.5,\"s\":\"3\",\"z\":null}");
        assertEquals(2.5, Json.numOrNull(j, "n"), 0.0);
        assertEquals(null, Json.numOrNull(j, "s"));
        assertEquals(null, Json.numOrNull(j, "z"));
        assertEquals(null, Json.numOrNull(j, "none"));
        assertEquals(null, Json.numOrNull(null, "n"));
    }
}
