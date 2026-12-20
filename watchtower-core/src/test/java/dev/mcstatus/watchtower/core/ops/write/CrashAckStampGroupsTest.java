package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The crashes block carries unreviewed_groups, so the nav badge, the crash issue card and the brief count crashes the
 * way the Crashes page does: reports with the same cause count once (AMP test server, 14 Dec 2026: 3 reports, 2 causes).
 */
class CrashAckStampGroupsTest {

    private static JsonObject row(String file, long mtime, String rule, String mod, String exception) {
        JsonObject r = new JsonObject();
        r.addProperty(OpsCacheSchema.ENTRY_FILE, file);
        r.addProperty(OpsCacheSchema.ENTRY_MTIME, mtime);
        r.addProperty("rule_id", rule);
        r.addProperty("primary_mod_id", mod);
        r.addProperty("exception", exception);
        return r;
    }

    private static JsonObject ampCrashes() {
        JsonArray entries = new JsonArray();
        entries.add(row("crash-2026-11-25_13.29.05-server.txt", 1795613345L, "crash.mod.runtime", "distanthorizons",
                "java.lang.IllegalStateException: Chunky is not loaded."));
        entries.add(row("crash-2026-11-25_13.28.06-server.txt", 1795613286L, "crash.mod.runtime", "distanthorizons",
                "java.lang.IllegalStateException: Chunky is not loaded."));
        entries.add(row("crash-2026-11-25_13.08.25-fml.txt", 1795612105L, "crash.mod.client-only", "flerovium",
                "net.neoforged.neoforge.logging.CrashReportExtender$ModLoadingCrashException"));
        JsonObject crashes = new JsonObject();
        crashes.add(OpsCacheSchema.CRASHES_ENTRIES, entries);
        return crashes;
    }

    private static JsonObject acked(String... files) {
        JsonObject acks = new JsonObject();
        for (String f : files) {
            JsonObject a = new JsonObject();
            a.addProperty("acknowledged_at", "2026-12-14T00:00:00Z");
            acks.add(f, a);
        }
        return acks;
    }

    @Test
    void sameCauseCountsOnce() {
        JsonObject crashes = ampCrashes();
        CrashAckStamp.stamp(crashes, new JsonObject());
        assertEquals(3, crashes.get(OpsCacheSchema.CRASHES_UNREVIEWED).getAsInt());
        assertEquals(2, crashes.get("unreviewed_groups").getAsInt());
    }

    @Test
    void aGroupStaysOpenUntilEveryReportInItIsReviewed() {
        JsonObject crashes = ampCrashes();
        CrashAckStamp.stamp(crashes, acked("crash-2026-11-25_13.29.05-server.txt"));
        assertEquals(2, crashes.get("unreviewed_groups").getAsInt());

        CrashAckStamp.stamp(crashes, acked("crash-2026-11-25_13.29.05-server.txt", "crash-2026-11-25_13.28.06-server.txt"));
        assertEquals(1, crashes.get("unreviewed_groups").getAsInt());
    }
}
