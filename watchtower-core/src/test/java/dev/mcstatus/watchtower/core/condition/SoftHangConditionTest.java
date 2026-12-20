package dev.mcstatus.watchtower.core.condition;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.LiveRuleSupport;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SoftHangConditionTest {

    @Test
    void activeHangEmitsSoftHangAndInactiveIsEmpty() {
        JsonObject cache = new JsonObject();
        JsonObject soft = new JsonObject();
        soft.addProperty(OpsCacheSchema.SOFT_HANG_ACTIVE, true);
        soft.addProperty(OpsCacheSchema.SOFT_HANG_PHASE, "ticking");
        soft.addProperty(OpsCacheSchema.SOFT_HANG_STALL_SECONDS, 48);
        soft.addProperty(OpsCacheSchema.SOFT_HANG_STARTED_AT, "2026-08-02T00:00:00Z");
        cache.add(OpsCacheSchema.SOFT_HANG, soft);

        List<IssuesLiveRecord> on = LiveRuleSupport.raise(cache);
        assertEquals("issue.server.soft-hang", on.get(0).id());
        assertEquals("critical", on.get(0).severity());
        assertTrue(on.get(0).message().contains("48s"));

        soft.addProperty(OpsCacheSchema.SOFT_HANG_ACTIVE, false);
        assertTrue(LiveRuleSupport.raise(cache).isEmpty());
    }

    @Test
    void packNoLongerReplacesSoftHangWords() {
        IntelligencePackCatalog.install(new IntelligencePackSchema.LoadResult(
                "published", "2",
                java.util.List.of(new IntelligencePackSchema.Rule(
                        "pack-rule", "issue", "NOT_A_SWITCH", "SOFT_HANG",
                        "Pack summary.", java.util.List.of("Pack step."))),
                java.util.List.of()));
        try {
            JsonObject cache = new JsonObject();
            JsonObject soft = new JsonObject();
            soft.addProperty(OpsCacheSchema.SOFT_HANG_ACTIVE, true);
            soft.addProperty(OpsCacheSchema.SOFT_HANG_PHASE, "ticking");
            soft.addProperty(OpsCacheSchema.SOFT_HANG_STALL_SECONDS, 48);
            soft.addProperty(OpsCacheSchema.SOFT_HANG_STARTED_AT, "2026-08-02T00:00:00Z");
            cache.add(OpsCacheSchema.SOFT_HANG, soft);

            List<IssuesLiveRecord> on = LiveRuleSupport.raise(cache);
            assertEquals("issue.server.soft-hang", on.get(0).id());
            assertEquals("critical", on.get(0).severity());
            assertEquals("Server tick frozen for 48s (phase: ticking)", on.get(0).message());

            soft.addProperty(OpsCacheSchema.SOFT_HANG_ACTIVE, false);
            assertTrue(LiveRuleSupport.raise(cache).isEmpty());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }
}
