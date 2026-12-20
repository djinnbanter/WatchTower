package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FactsBuilderClockTest {

    @Test
    void fixedClockStampsTheSafeRestartCheck() {
        Instant fixed = Instant.parse("2026-07-28T15:00:00Z");
        JsonObject facts = FactsBuilder.buildFacts(staging(), fixed, limits());
        JsonObject safe = facts.getAsJsonObject("optional").getAsJsonObject("safe_restart");
        assertEquals("2026-07-28T15:00:00Z", safe.get("checked_at").getAsString());
    }

    @Test
    void sameClockGivesSameSafeRestartAsTheOldMethod() {
        Instant fixed = Instant.parse("2026-07-28T15:00:00Z");
        JsonObject withClock = FactsBuilder.buildFacts(staging(), fixed, limits()).getAsJsonObject("optional")
                .getAsJsonObject("safe_restart");
        JsonObject old = FactsBuilder.buildFacts(staging(), limits()).getAsJsonObject("optional")
                .getAsJsonObject("safe_restart");
        withClock.remove("checked_at");
        old.remove("checked_at");
        assertEquals(withClock, old);
    }

    private static JsonObject staging() {
        JsonObject staging = new JsonObject();
        JsonObject flags = new JsonObject();
        flags.addProperty("java_running", true);
        staging.add("flags", flags);
        staging.add("minecraft", new JsonObject());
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
