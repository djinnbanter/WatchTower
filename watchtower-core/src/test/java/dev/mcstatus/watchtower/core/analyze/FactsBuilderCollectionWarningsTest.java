package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.world.ServerPropertiesReader;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FactsBuilderCollectionWarningsTest {

    private static final Instant FIXED = Instant.parse("2026-07-28T15:00:00Z");

    @Test
    void configAuditFailureAddsWarning() {
        Map<String, String> broken = new HashMap<>() {
            @Override
            public String get(Object key) {
                throw new IllegalStateException("properties unreadable");
            }
        };
        JsonObject facts = build(staging(), new ServerPropertiesReader.Result(true, null, broken, null));
        assertFalse(facts.getAsJsonObject("optional").has("config_launch_audit"));
        assertTrue(warnings(facts).contains("The config check did not run this time. The server log has the details."), warnings(facts));
        assertFalse(warnings(facts).contains("properties unreadable"), warnings(facts));
    }

    @Test
    void safeRestartFailureAddsWarning() {
        JsonObject optional = new JsonObject();
        JsonObject meta = new JsonObject();
        JsonObject healthy = new JsonObject();
        healthy.addProperty("status", "ok");
        JsonObject card = FactsStatusStep.safeRestart(optional, new JsonObject(), new JsonObject(), new JsonObject(),
                meta, healthy, FIXED, limits(), input -> {
                    throw new IllegalStateException("advisor broke");
                });
        assertNull(card);
        String w = meta.get("collection_warnings").toString();
        assertTrue(w.contains("The restart advice did not run this time. The server log has the details."), w);
        assertFalse(w.contains("advisor broke"), w);
    }

    @Test
    void configAuditUsesInputClock() {
        ServerPropertiesReader.Result props =
                new ServerPropertiesReader.Result(true, null, Map.of("simulation-distance", "10"), null);
        JsonObject facts = build(staging(), props);
        assertEquals("2026-07-28T15:00:00Z",
                facts.getAsJsonObject("optional").getAsJsonObject("config_launch_audit")
                        .get("updated_at").getAsString());
    }

    private static String warnings(JsonObject facts) {
        JsonObject meta = facts.getAsJsonObject("meta");
        return meta != null && meta.has("collection_warnings") ? meta.get("collection_warnings").toString() : "";
    }

    private static JsonObject build(JsonObject staging, ServerPropertiesReader.Result props) {
        GatheredInputs g = FactsGather.gather(staging, FIXED, limits());
        GatheredInputs in = new GatheredInputs(g.staging(), g.now(), g.limits(), g.suppressions(), g.classifyIndex(),
                g.crashRules(), g.logLatest(), g.logStderr(), g.preCrashLogLines(), g.crashFileEpochs(),
                g.jvmSample(), props, g.forensics(), g.modrinthInfo(), g.rulebook());
        return FactsBuilder.build(in);
    }

    private static JsonObject staging() {
        JsonObject staging = new JsonObject();
        JsonObject flags = new JsonObject();
        flags.addProperty("java_running", true);
        staging.add("flags", flags);
        staging.add("minecraft", new JsonObject());
        staging.add("system", new JsonObject());
        JsonObject optional = new JsonObject();
        JsonObject sample = new JsonObject();
        sample.add("heap", new JsonObject());
        sample.addProperty("current_flags", "-Xms8G -Xmx8G");
        sample.addProperty("sampled_at", "2026-07-28T15:00:00Z");
        optional.add("jvm_health_sample", sample);
        staging.add("optional", optional);
        return staging;
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
