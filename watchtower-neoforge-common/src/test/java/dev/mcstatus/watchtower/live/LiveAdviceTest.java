package dev.mcstatus.watchtower.live;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins for LiveAdvice beyond the cpu_count case in LiveMetricsServiceGcAdviceTest (R65 close, group 15-19 minor 7). */
class LiveAdviceTest {

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    @Test
    void advisorInputCarriesTheFlagsHeapAndGcFieldsItIsGiven() {
        JsonObject jvm = json("""
                {"java_major":21,
                 "flags":{"flags_profile":"aikar","xms_equals_xmx":false,"large_heap_overrides_ok":true,"xmx_gb":10.0,
                          "missing_flags":["-XX:+AlwaysPreTouch"],"flags_coverage":{"have":5,"want":8}},
                 "heap":{"after_gc_pct":61.5,"pressure_pct":88.0}}""");
        JsonObject snapshot = json("{\"jvm_gc\":{\"pause_pct_of_wall\":1.4,\"pause_source\":\"mx_bean\"}}");
        JsonObject sys = json("{\"cpu_count\":6}");

        JsonObject in = LiveAdvice.advisorInput(sys, jvm, snapshot, 4.0, 33.5, "1.21.1");

        assertEquals(json("""
                {"java_major":21,"flags_profile":"aikar","xms_equals_xmx":false,"large_heap_overrides_ok":true,
                 "xmx_gb":10.0,"missing_flags":["-XX:+AlwaysPreTouch"],"flags_coverage":{"have":5,"want":8},
                 "heap_pressure_pct":61.5,"gc_pause_pct_of_wall":1.4,"pause_source":"mx_bean","mspt":33.5,
                 "cpu_count":6,"mc_version":"1.21.1","loader":"neoforge"}"""), in);
    }

    @Test
    void advisorInputLeavesOutWhatItIsNotGiven() {
        // no after-GC heap: the sawtooth pressure_pct must not stand in (spec 9.2, Q2); NaN mspt and a blank
        // version stay out; the heap hint fills xmx_gb only when the flags carry none, rounded to two places
        JsonObject jvm = json("{\"flags\":{\"flags_profile\":\"none\"},\"heap\":{\"pressure_pct\":90.0}}");
        JsonObject in = LiveAdvice.advisorInput(null, jvm, new JsonObject(), 7.126, Double.NaN, " ");
        assertEquals(json("{\"flags_profile\":\"none\",\"xmx_gb\":7.13,\"loader\":\"neoforge\"}"), in);
        assertFalse(in.has("heap_pressure_pct"));
    }

    @Test
    void ramEnvelopeIsAddedOnlyWhenTheHostAndHeapSaySomething() {
        JsonObject empty = new JsonObject();
        LiveAdvice.attachRamEnvelope(empty);
        assertFalse(empty.has("ram_envelope"), "no memory numbers, no envelope");
        LiveAdvice.attachRamEnvelope(null);

        JsonObject body = json("{\"latest\":{\"mem_total_gb\":32.0,\"java_xmx_gb\":8.0}}");
        LiveAdvice.attachRamEnvelope(body);
        assertTrue(body.has("ram_envelope"), body.toString());
        assertTrue(body.getAsJsonObject("ram_envelope").has("envelope"), body.toString());
        assertFalse(body.getAsJsonObject("latest").has("ram_envelope"), "it goes on the response, not on latest");

        // the heap max in MB (8192 = 8 GB) stands in for a missing xmx
        JsonObject viaHeap = json("{\"mem_total_gb\":32.0,\"heap_mb\":{\"max\":8192}}");
        JsonObject viaXmx = json("{\"mem_total_gb\":32.0,\"java_xmx_gb\":8.0}");
        LiveAdvice.attachRamEnvelope(viaHeap);
        LiveAdvice.attachRamEnvelope(viaXmx);
        assertEquals(viaXmx.get("ram_envelope"), viaHeap.get("ram_envelope"));
    }
}
