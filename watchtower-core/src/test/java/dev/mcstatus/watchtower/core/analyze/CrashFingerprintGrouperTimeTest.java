package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** A member with no time must not clear or move first_at / last_at of a group. */
class CrashFingerprintGrouperTimeTest {

    private static final String T1 = "2026-10-11T10:00:00Z";
    private static final String T2 = "2026-10-11T12:00:00Z";

    private static JsonObject row(String file, String exception, String time) {
        JsonObject r = new JsonObject();
        r.addProperty("file", file);
        r.addProperty("failure_kind", "watchdog");
        r.addProperty("exception", exception);
        if (time != null) {
            r.addProperty("time", time);
        }
        return r;
    }

    private static JsonObject onlyGroup(JsonArray rows) {
        JsonObject out = CrashFingerprintGrouper.group(rows, new JsonObject());
        assertEquals(1, out.getAsJsonArray("groups").size());
        return out.getAsJsonArray("groups").get(0).getAsJsonObject();
    }

    @Test
    void timelessMemberAfterTimedLeavesBothTimesAlone() {
        JsonArray rows = new JsonArray();
        rows.add(row("a.txt", "java.lang.Boom: x", T1));
        rows.add(row("b.txt", "java.lang.Boom: x", T2));
        rows.add(row("c.txt", "java.lang.Boom: x", null));
        JsonObject g = onlyGroup(rows);
        assertEquals(T1, g.get("first_at").getAsString());
        assertEquals(T2, g.get("last_at").getAsString());
    }

    @Test
    void timelessMemberBeforeTimedTakesBothTimesFromTheTimedOne() {
        JsonArray rows = new JsonArray();
        rows.add(row("c.txt", "java.lang.Boom: x", null));
        rows.add(row("a.txt", "java.lang.Boom: x", T1));
        JsonObject g = onlyGroup(rows);
        assertEquals(T1, g.get("first_at").getAsString());
        assertEquals(T1, g.get("last_at").getAsString());
    }

    @Test
    void allTimelessKeepsBothNull() {
        JsonArray rows = new JsonArray();
        rows.add(row("a.txt", "java.lang.Boom: x", null));
        rows.add(row("b.txt", "java.lang.Boom: x", null));
        JsonObject g = onlyGroup(rows);
        assertFalse(g.has("first_at"), g.toString());
        assertFalse(g.has("last_at"), g.toString());
    }

    /**
     * 14 groups of one kind. The cap loop folds the smallest fingerprints into the kind's "other" bucket until 12
     * remain: E01, E02 and E03 (the first merge only creates the bucket). E03 has no time here.
     */
    private static JsonObject bucketFor(String t01, String t02) {
        JsonArray rows = new JsonArray();
        for (int i = 1; i <= 14; i++) {
            String name = String.format("com.example.E%02d", i);
            String time = i == 1 ? t01 : i == 2 ? t02 : i == 3 ? null : T2;
            rows.add(row("f" + i + ".txt", name + ": x", time));
        }
        JsonObject out = CrashFingerprintGrouper.group(rows, new JsonObject());
        for (JsonElement el : out.getAsJsonArray("groups")) {
            JsonObject g = el.getAsJsonObject();
            if ("watchdog|other|-|-".equals(g.get("fingerprint").getAsString())) {
                return g;
            }
        }
        assertNotNull(null, "no other bucket in " + out);
        return null;
    }

    @Test
    void mergeTimedThenTimelessKeepsTheTimedTimes() {
        JsonObject g = bucketFor(T1, null);
        assertEquals(T1, g.get("first_at").getAsString());
        assertEquals(T1, g.get("last_at").getAsString());
    }

    @Test
    void mergeTimelessThenTimedTakesTheTimedTimes() {
        JsonObject g = bucketFor(null, T1);
        assertEquals(T1, g.get("first_at").getAsString());
        assertEquals(T1, g.get("last_at").getAsString());
    }

    @Test
    void mergeKeepsMinAndMaxOverTheTimedMembers() {
        JsonObject g = bucketFor(T2, T1);
        assertEquals(T1, g.get("first_at").getAsString());
        assertEquals(T2, g.get("last_at").getAsString());
    }

    @Test
    void blankTimeIsTreatedAsNoTime() {
        JsonArray rows = new JsonArray();
        rows.add(row("a.txt", "java.lang.Boom: x", T1));
        rows.add(row("b.txt", "java.lang.Boom: x", "  "));
        rows.add(row("c.txt", "java.lang.Boom: x", ""));
        JsonObject g = onlyGroup(rows);
        assertEquals(T1, g.get("first_at").getAsString());
        assertEquals(T1, g.get("last_at").getAsString());
    }

    @Test
    void blankTimeBeforeTimedStillTakesTheTimedTimes() {
        JsonArray rows = new JsonArray();
        rows.add(row("b.txt", "java.lang.Boom: x", ""));
        rows.add(row("a.txt", "java.lang.Boom: x", T1));
        JsonObject g = onlyGroup(rows);
        assertEquals(T1, g.get("first_at").getAsString());
        assertEquals(T1, g.get("last_at").getAsString());
    }

    @Test
    void allBlankTimesKeepBothAbsent() {
        JsonArray rows = new JsonArray();
        rows.add(row("a.txt", "java.lang.Boom: x", ""));
        JsonObject g = onlyGroup(rows);
        assertFalse(g.has("first_at"), g.toString());
        assertFalse(g.has("last_at"), g.toString());
    }
}
