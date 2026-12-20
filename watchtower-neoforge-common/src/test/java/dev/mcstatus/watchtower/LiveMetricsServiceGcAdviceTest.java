package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.GcAdvisor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class LiveMetricsServiceGcAdviceTest {

    private static JsonObject jvmSample() {
        JsonObject sample = new JsonObject();
        sample.addProperty("java_major", 21);
        JsonObject flags = new JsonObject();
        flags.addProperty("xmx_gb", 12.0);
        flags.addProperty("xms_equals_xmx", true);
        flags.addProperty("large_heap_overrides_ok", true);
        sample.add("flags", flags);
        return sample;
    }

    @Test
    void gcAdvisorSeesCpuCount() {
        JsonObject sys = new JsonObject();
        sys.addProperty("cpu_count", 8);
        // The snapshot object has no cpu_count yet: it is copied in from sys only after the advisor runs.
        JsonObject snapshot = new JsonObject();
        JsonObject input = LiveMetricsService.advisorInputFor(sys, jvmSample(), snapshot, 12.0, 40.0, "1.21.1");
        assertEquals(8, input.get("cpu_count").getAsInt());

        JsonObject expected = new JsonObject();
        expected.addProperty("cpu_count", 8);
        expected.addProperty("java_major", 21);
        expected.addProperty("xmx_gb", 12.0);
        expected.addProperty("xms_equals_xmx", true);
        expected.addProperty("large_heap_overrides_ok", true);
        expected.addProperty("mspt", 40.0);
        expected.addProperty("mc_version", "1.21.1");
        expected.addProperty("loader", "neoforge");
        assertEquals(
                GcAdvisor.buildJvmHealth(jvmSample(), expected, RulebookRuntime.limits()),
                GcAdvisor.buildJvmHealth(jvmSample(), input, RulebookRuntime.limits()));
    }

    @Test
    void missingCpuCountStaysOut() {
        JsonObject input = LiveMetricsService.advisorInputFor(
                new JsonObject(), jvmSample(), new JsonObject(), 12.0, 40.0, "1.21.1");
        assertFalse(input.has("cpu_count"));
    }
}
