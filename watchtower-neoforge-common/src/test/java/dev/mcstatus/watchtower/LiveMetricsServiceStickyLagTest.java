package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine;
import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * R14 T6 (F9). The sticky-lag activity hook feeds the service's own 24 h of rollups to
 * {@code PerformanceInsightEngine.analyze} and writes each episode as an activity event.
 * A rollup gap in the middle of an idle spell must not split the episode into none.
 */
class LiveMetricsServiceStickyLagTest {

    private static JsonObject row(Instant ts, int players, Double mspt) {
        JsonObject r = new JsonObject();
        r.addProperty("ts", ts.toString());
        r.addProperty("players_max", players);
        if (mspt != null) {
            r.addProperty("mspt_avg", mspt);
        }
        return r;
    }

    @Test
    void gapInAnIdleSpellStillRecordsOneActivityEvent() throws Exception {
        InMemoryMetricsStore memory = new InMemoryMetricsStore();
        memory.configureRollups(null, 7, true);
        LiveMetricsService service = new LiveMetricsService(memory);

        // 5 busy minutes, 20 idle slow minutes (one with no mspt_avg), then a player returns
        // 2 minutes ago, so the episode ended inside the 10-minute window the writer accepts.
        Instant t = Instant.now().truncatedTo(ChronoUnit.MINUTES).minus(30, ChronoUnit.MINUTES);
        for (int i = 0; i < 5; i++, t = t.plus(1, ChronoUnit.MINUTES)) {
            service.metrics().appendRollup(row(t, 2, 12.0));
        }
        for (int k = 0; k < 20; k++, t = t.plus(1, ChronoUnit.MINUTES)) {
            service.metrics().appendRollup(row(t, 0, k == 10 ? null : 65.0));
        }
        service.metrics().appendRollup(row(t, 1, 12.0));

        JsonObject insights = PerformanceInsightEngine.analyze(
                service.metrics().rollupsForHours(24), "7d", 50, 19.5, RulebookRuntime.limits());
        JsonArray sticky = insights.getAsJsonArray("sticky_lag");
        assertEquals(1, sticky.size(), "one episode across the gap");

        InMemoryOpsStore ops = new InMemoryOpsStore();
        OpsCacheWriter.applyPerformanceSpikeEvents(ops, sticky);
        JsonArray events = ops.readDocument()
                .getAsJsonObject(OpsCacheSchema.ACTIVITY)
                .getAsJsonArray(OpsCacheSchema.ACTIVITY_EVENTS);
        assertEquals(1, events.size());
        assertEquals("performance_spike",
                events.get(0).getAsJsonObject().get(OpsCacheSchema.EVENT_TYPE).getAsString());

        // the same episode on the next flush is the same event (key = time|type|detail)
        OpsCacheWriter.applyPerformanceSpikeEvents(ops, sticky);
        assertEquals(1, ops.readDocument()
                .getAsJsonObject(OpsCacheSchema.ACTIVITY)
                .getAsJsonArray(OpsCacheSchema.ACTIVITY_EVENTS).size());
    }
}
