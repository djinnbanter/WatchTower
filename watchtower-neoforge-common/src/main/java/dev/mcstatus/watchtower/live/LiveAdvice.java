package dev.mcstatus.watchtower.live;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.RulebookRuntime;
import dev.mcstatus.watchtower.core.analyze.RamSizingAdvisor;

/** Inputs the live response hands to the GC and RAM advisors. Pure functions of the rows they are given. */
public final class LiveAdvice {
    private LiveAdvice() {
    }

    /** The GC advisor's input for the live snapshot; same shape the report path builds. */
    public static JsonObject advisorInput(JsonObject sys, JsonObject jvmSample, JsonObject o, Double xmxHint,
                                          double mspt, String mcVer) {
        JsonObject advisorIn = new JsonObject();
        if (jvmSample.has("java_major")) {
            advisorIn.add("java_major", jvmSample.get("java_major"));
        }
        if (jvmSample.has("flags") && jvmSample.get("flags").isJsonObject()) {
            JsonObject flags = jvmSample.getAsJsonObject("flags");
            if (flags.has("flags_profile")) {
                advisorIn.add("flags_profile", flags.get("flags_profile"));
            }
            if (flags.has("xms_equals_xmx")) {
                advisorIn.add("xms_equals_xmx", flags.get("xms_equals_xmx"));
            }
            if (flags.has("large_heap_overrides_ok")) {
                advisorIn.add("large_heap_overrides_ok", flags.get("large_heap_overrides_ok"));
            }
            if (flags.has("xmx_gb")) {
                advisorIn.add("xmx_gb", flags.get("xmx_gb"));
            } else if (xmxHint != null) {
                advisorIn.addProperty("xmx_gb", LiveRows.round2(xmxHint));
            }
            if (flags.has("missing_flags")) {
                advisorIn.add("missing_flags", flags.get("missing_flags").deepCopy());
            }
            if (flags.has("flags_coverage")) {
                advisorIn.add("flags_coverage", flags.get("flags_coverage").deepCopy());
            }
        }
        // The verdict reads the heap after the last collection. The snapshot's pressure_pct is a sawtooth
        // reading, so with no after-GC number the heap stays missing (spec 9.2, Q2).
        if (jvmSample.has("heap") && jvmSample.get("heap").isJsonObject()
                && jvmSample.getAsJsonObject("heap").has("after_gc_pct")) {
            advisorIn.add("heap_pressure_pct", jvmSample.getAsJsonObject("heap").get("after_gc_pct"));
        }
        if (o.has(LiveKeys.JVM_GC) && o.getAsJsonObject(LiveKeys.JVM_GC).has(LiveKeys.PAUSE_PCT_OF_WALL)) {
            advisorIn.add("gc_pause_pct_of_wall", o.getAsJsonObject(LiveKeys.JVM_GC).get(LiveKeys.PAUSE_PCT_OF_WALL));
        }
        if (o.has(LiveKeys.JVM_GC) && o.getAsJsonObject(LiveKeys.JVM_GC).has("pause_source")) {
            advisorIn.add("pause_source", o.getAsJsonObject(LiveKeys.JVM_GC).get("pause_source"));
        }
        if (!Double.isNaN(mspt)) {
            advisorIn.addProperty("mspt", mspt);
        }
        // cpu_count lives in the cached system block; the snapshot copies it into o only later.
        if (sys != null && sys.has("cpu_count") && !sys.get("cpu_count").isJsonNull()) {
            advisorIn.add("cpu_count", sys.get("cpu_count"));
        }
        if (mcVer != null && !mcVer.isBlank()) {
            advisorIn.addProperty("mc_version", mcVer);
        }
        advisorIn.addProperty("loader", "neoforge");
        return advisorIn;
    }

    /** Adds {@code ram_envelope} to a live response when the host memory and the heap size say something. */
    public static void attachRamEnvelope(JsonObject body) {
        if (body == null) {
            return;
        }
        JsonObject latest = body.has("latest") && body.get("latest").isJsonObject()
                ? body.getAsJsonObject("latest") : body;
        double hostMem = Double.NaN;
        double xmx = Double.NaN;
        String ramSource = null;
        if (latest.has("mem_total_gb") && !latest.get("mem_total_gb").isJsonNull()) {
            hostMem = latest.get("mem_total_gb").getAsDouble();
        }
        if (latest.has("ram_source") && !latest.get("ram_source").isJsonNull()) {
            ramSource = latest.get("ram_source").getAsString();
        }
        if (latest.has("java_xmx_gb") && !latest.get("java_xmx_gb").isJsonNull()) {
            xmx = latest.get("java_xmx_gb").getAsDouble();
        }
        if (Double.isNaN(xmx) && latest.has("jvm_health_live") && latest.get("jvm_health_live").isJsonObject()) {
            JsonObject jh = latest.getAsJsonObject("jvm_health_live");
            if (jh.has("xmx_gb") && !jh.get("xmx_gb").isJsonNull()) {
                xmx = jh.get("xmx_gb").getAsDouble();
            } else if (jh.has("heap_max_gb") && !jh.get("heap_max_gb").isJsonNull()) {
                xmx = jh.get("heap_max_gb").getAsDouble();
            }
        }
        if (Double.isNaN(xmx) && latest.has(LiveKeys.HEAP_MB) && latest.get(LiveKeys.HEAP_MB).isJsonObject()) {
            JsonObject heap = latest.getAsJsonObject(LiveKeys.HEAP_MB);
            if (heap.has("max") && !heap.get("max").isJsonNull()) {
                xmx = heap.get("max").getAsDouble() / 1024.0;
            }
        }
        JsonObject snap = RamSizingAdvisor.envelopeSnapshot(hostMem, xmx, ramSource, RulebookRuntime.limits());
        if (snap.has("envelope")
                && !RamSizingAdvisor.ENVELOPE_UNKNOWN.equals(snap.get("envelope").getAsString())) {
            body.add("ram_envelope", snap);
        }
    }
}
