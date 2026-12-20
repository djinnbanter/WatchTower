package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.Optional;

/**
 * The host memory split kept on the external-kill session: how much of the machine's RAM the Java process held,
 * how much other programs held, and how much was still free, as of the last heartbeat before a kill. Read only:
 * the numbers come from the live sample, nothing here touches the host.
 */
public final class ExternalKillHostMemory {

    private ExternalKillHostMemory() {
    }

    /**
     * Builds {@code {total_gb, java_gb, other_gb, free_gb, xmx_gb?, at}} from the live {@code latest} object.
     * Free is the memory the host reports as available. Other is what is left of the total after Java and free, and
     * never below zero. Empty when the total, the Java size or the free figure is missing or not a usable number.
     * The heap limit is left out when unknown.
     */
    public static Optional<JsonObject> build(JsonObject latest, Instant at) {
        if (latest == null || at == null) {
            return Optional.empty();
        }
        Double total = number(latest, "mem_total_gb");
        Double java = number(latest, "java_rss_gb");
        Double free = number(latest, "mem_available_gb");
        if (total == null || java == null || free == null || total <= 0 || java < 0 || free < 0) {
            return Optional.empty();
        }
        double other = Math.max(0.0, total - java - free);
        JsonObject out = new JsonObject();
        out.addProperty("total_gb", round2(total));
        out.addProperty("java_gb", round2(java));
        out.addProperty("other_gb", round2(other));
        out.addProperty("free_gb", round2(free));
        Double xmx = xmx(latest);
        if (xmx != null && xmx > 0) {
            out.addProperty("xmx_gb", round2(xmx));
        }
        out.addProperty("at", at.toString());
        return Optional.of(out);
    }

    private static Double xmx(JsonObject latest) {
        JsonElement jvm = latest.get("jvm_health_live");
        if (jvm != null && jvm.isJsonObject()) {
            Double v = number(jvm.getAsJsonObject(), "xmx_gb");
            if (v != null) {
                return v;
            }
        }
        return number(latest, "java_xmx_gb");
    }

    private static Double number(JsonObject o, String key) {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        double v = e.getAsDouble();
        return Double.isFinite(v) ? v : null;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
