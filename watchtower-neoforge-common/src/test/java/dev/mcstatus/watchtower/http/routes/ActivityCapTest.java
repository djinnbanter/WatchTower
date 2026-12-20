package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The activity list is cut to a cap after it is sorted newest first, so the cut drops the oldest events. */
class ActivityCapTest {

    private static final Instant BASE = Instant.parse("2026-11-20T00:00:00Z");

    private static JsonObject event(int minute) {
        JsonObject ev = new JsonObject();
        ev.addProperty("time", BASE.plusSeconds(60L * minute).toString());
        ev.addProperty("type", "x");
        ev.addProperty("detail", "m" + minute);
        return ev;
    }

    @Test
    void capKeepsNewest() {
        ReportRoutes.NewestEvents acc = new ReportRoutes.NewestEvents(3);
        acc.offerAll(source(0, 10), CUTOFF);
        JsonArray out = acc.toNewestFirst();
        assertEquals(3, out.size());
        assertEquals("m9", out.get(0).getAsJsonObject().get("detail").getAsString());
        assertEquals("m7", out.get(2).getAsJsonObject().get("detail").getAsString());
    }

    @Test
    void capRunsAfterSort() {
        ReportRoutes.NewestEvents acc = new ReportRoutes.NewestEvents(2);
        // oldest first on input, as an older report would list them
        acc.offerAll(source(0, 6), CUTOFF);
        // a newer event arrives last, as a later report would add it
        acc.offerAll(source(100, 101), CUTOFF);
        JsonArray out = acc.toNewestFirst();
        assertEquals("m100", out.get(0).getAsJsonObject().get("detail").getAsString());
        assertEquals("m5", out.get(1).getAsJsonObject().get("detail").getAsString());
    }

    private static final long CUTOFF = BASE.getEpochSecond() - 1;

    private static JsonArray source(int from, int to) {
        JsonArray arr = new JsonArray();
        for (int i = from; i < to; i++) {
            arr.add(event(i));
        }
        return arr;
    }

    @Test
    void collectorHoldsAtMostTheCapWhileCollecting() {
        ReportRoutes.NewestEvents acc = new ReportRoutes.NewestEvents(2000);
        acc.offerAll(source(0, 2500), CUTOFF);
        assertEquals(2000, acc.size());
        JsonArray out = acc.toNewestFirst();
        assertEquals(2000, out.size());
        assertEquals("m2499", out.get(0).getAsJsonObject().get("detail").getAsString());
        assertEquals("m500", out.get(1999).getAsJsonObject().get("detail").getAsString());
    }

    @Test
    void laterSourceWithNewerEventsStillWinsWhenTheCapIsFull() {
        ReportRoutes.NewestEvents acc = new ReportRoutes.NewestEvents(3);
        acc.offerAll(source(0, 10), CUTOFF);
        acc.offerAll(source(100, 102), CUTOFF);
        JsonArray out = acc.toNewestFirst();
        assertEquals(3, out.size());
        assertEquals("m101", out.get(0).getAsJsonObject().get("detail").getAsString());
        assertEquals("m100", out.get(1).getAsJsonObject().get("detail").getAsString());
        assertEquals("m9", out.get(2).getAsJsonObject().get("detail").getAsString());
    }

    @Test
    void collectorDropsRepeatsAndEventsOutsideTheWindow() {
        ReportRoutes.NewestEvents acc = new ReportRoutes.NewestEvents(10);
        acc.offerAll(source(0, 4), CUTOFF);
        acc.offerAll(source(2, 6), CUTOFF);
        assertEquals(6, acc.size());
        ReportRoutes.NewestEvents late = new ReportRoutes.NewestEvents(10);
        late.offerAll(source(0, 4), BASE.getEpochSecond() + 60L * 2);
        assertEquals(2, late.size());
    }

    @Test
    void collectorKeepsInsertionOrderForEqualTimes() {
        ReportRoutes.NewestEvents acc = new ReportRoutes.NewestEvents(10);
        JsonArray arr = new JsonArray();
        for (String d : new String[] {"a", "b", "c"}) {
            JsonObject ev = new JsonObject();
            ev.addProperty("time", BASE.toString());
            ev.addProperty("type", "x");
            ev.addProperty("detail", d);
            arr.add(ev);
        }
        acc.offerAll(arr, CUTOFF);
        JsonArray out = acc.toNewestFirst();
        assertEquals("a", out.get(0).getAsJsonObject().get("detail").getAsString());
        assertEquals("c", out.get(2).getAsJsonObject().get("detail").getAsString());
    }
}
