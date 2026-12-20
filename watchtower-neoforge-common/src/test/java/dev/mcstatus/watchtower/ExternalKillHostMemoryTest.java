package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ExternalKillDetector;
import dev.mcstatus.watchtower.core.analyze.ExternalKillHostMemory;
import dev.mcstatus.watchtower.core.collect.host.KernelOomProbe;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B17: the host memory split (Java, other programs, free) is stamped on each heartbeat and read by the post-mortem. */
class ExternalKillHostMemoryTest {

    private static final Instant B0 = Instant.parse("2026-11-20T10:00:00Z");
    private static final Instant T1 = Instant.parse("2026-11-20T11:00:00Z");
    private static final Instant T2 = Instant.parse("2026-11-20T11:05:00Z");

    @TempDir
    Path dir;

    @AfterEach
    void forgetRolled() {
        ExternalKillSessionWriter.resetForTests();
    }

    private static JsonObject latest(Double total, Double rss, Double available, Double xmx) {
        JsonObject o = new JsonObject();
        if (total != null) {
            o.addProperty("mem_total_gb", total);
        }
        if (rss != null) {
            o.addProperty("java_rss_gb", rss);
        }
        if (available != null) {
            o.addProperty("mem_available_gb", available);
        }
        if (xmx != null) {
            JsonObject jvm = new JsonObject();
            jvm.addProperty("xmx_gb", xmx);
            o.add("jvm_health_live", jvm);
        }
        return o;
    }

    @Test
    void theSplitAddsUpAndOtherIsWhatIsLeft() {
        JsonObject m = ExternalKillHostMemory.build(latest(32.0, 14.2, 6.8, 12.0), T1).orElseThrow();
        assertEquals(32.0, m.get("total_gb").getAsDouble());
        assertEquals(14.2, m.get("java_gb").getAsDouble());
        assertEquals(6.8, m.get("free_gb").getAsDouble());
        assertEquals(11.0, m.get("other_gb").getAsDouble(), 0.001);
        assertEquals(12.0, m.get("xmx_gb").getAsDouble());
        assertEquals(T1.toString(), m.get("at").getAsString());
    }

    @Test
    void otherIsNeverBelowZero() {
        JsonObject m = ExternalKillHostMemory.build(latest(16.0, 12.0, 6.0, null), T1).orElseThrow();
        assertEquals(0.0, m.get("other_gb").getAsDouble());
        assertFalse(m.has("xmx_gb"), "an unknown heap limit is left out, not sent as null");
    }

    @Test
    void aSampleWithoutTotalOrJavaOrFreeGivesNothing() {
        assertTrue(ExternalKillHostMemory.build(latest(null, 4.0, 4.0, null), T1).isEmpty());
        assertTrue(ExternalKillHostMemory.build(latest(16.0, null, 4.0, null), T1).isEmpty());
        assertTrue(ExternalKillHostMemory.build(latest(16.0, 4.0, null, null), T1).isEmpty());
        assertTrue(ExternalKillHostMemory.build(latest(0.0, 4.0, 4.0, null), T1).isEmpty());
        assertTrue(ExternalKillHostMemory.build(null, T1).isEmpty());
    }

    @Test
    void theHeartbeatStampsTheLastSampleAndALaterOneReplacesIt() throws Exception {
        Path statePath = dir.resolve(".watchtower-state.json");
        ExternalKillSessionWriter.rollForward(statePath, B0, 0);
        ExternalKillSessionWriter.heartbeat(statePath, T1, 0,
                ExternalKillHostMemory.build(latest(32.0, 14.0, 7.0, 12.0), T1).orElseThrow());
        ExternalKillSessionWriter.heartbeat(statePath, T2, 0,
                ExternalKillHostMemory.build(latest(32.0, 15.5, 2.5, 12.0), T2).orElseThrow());
        JsonObject s = StateManager.getExternalKillSession(statePath);
        JsonObject m = s.getAsJsonObject("host_memory");
        assertEquals(15.5, m.get("java_gb").getAsDouble());
        assertEquals(T2.toString(), m.get("at").getAsString());
    }

    @Test
    void aHeartbeatWithNoSampleKeepsTheLastOneAndStillStampsTheTime() throws Exception {
        Path statePath = dir.resolve(".watchtower-state.json");
        ExternalKillSessionWriter.rollForward(statePath, B0, 0);
        ExternalKillSessionWriter.heartbeat(statePath, T1, 0,
                ExternalKillHostMemory.build(latest(32.0, 14.0, 7.0, 12.0), T1).orElseThrow());
        ExternalKillSessionWriter.heartbeat(statePath, T2, 0, null);
        JsonObject s = StateManager.getExternalKillSession(statePath);
        assertEquals(T2.toString(), s.get("last_alive_at").getAsString());
        assertEquals(14.0, s.getAsJsonObject("host_memory").get("java_gb").getAsDouble());
    }

    @Test
    void theThreeArgumentHeartbeatStillWorks() throws Exception {
        Path statePath = dir.resolve(".watchtower-state.json");
        ExternalKillSessionWriter.rollForward(statePath, B0, 0);
        ExternalKillSessionWriter.heartbeat(statePath, T1, 3);
        JsonObject s = StateManager.getExternalKillSession(statePath);
        assertEquals(3, s.get("cgroup_oom_kill").getAsLong());
        assertFalse(s.has("host_memory"));
    }

    @Test
    void theNextBootsRollForwardDropsTheOldSampleSoItNeverLooksCurrent() throws Exception {
        Path statePath = dir.resolve(".watchtower-state.json");
        ExternalKillSessionWriter.rollForward(statePath, B0, 0);
        ExternalKillSessionWriter.heartbeat(statePath, T1, 0,
                ExternalKillHostMemory.build(latest(32.0, 14.0, 7.0, 12.0), T1).orElseThrow());
        ExternalKillSessionWriter.resetForTests();
        ExternalKillSessionWriter.rollForward(statePath, T2, 0);
        assertFalse(StateManager.getExternalKillSession(statePath).has("host_memory"));
    }

    private static JsonObject killedSession(JsonObject hostMemory) {
        JsonObject s = new JsonObject();
        s.addProperty("boot_at", B0.toString());
        s.addProperty("last_alive_at", T1.toString());
        s.addProperty("cgroup_oom_kill", 0);
        if (hostMemory != null) {
            s.add("host_memory", hostMemory);
        }
        return s;
    }

    @Test
    void thePostmortemVerdictCarriesTheLastSample() {
        JsonObject m = ExternalKillHostMemory.build(latest(32.0, 14.2, 0.4, 12.0), T1).orElseThrow();
        JsonObject verdict = ExternalKillDetector.detect(killedSession(m), null,
                new KernelOomProbe.Result(true, new JsonArray()), 1, new JsonArray(), "2026-11-20T11:30:00Z");
        assertTrue(ExternalKillDetector.isVerdict(verdict));
        assertNotNull(verdict.getAsJsonObject("host_memory"));
        assertEquals(m, verdict.getAsJsonObject("host_memory"));
    }

    @Test
    void aSessionWithNoSampleGivesAVerdictWithoutTheField() {
        JsonObject verdict = ExternalKillDetector.detect(killedSession(null), null,
                new KernelOomProbe.Result(true, new JsonArray()), 1, new JsonArray(), "2026-11-20T11:30:00Z");
        assertTrue(ExternalKillDetector.isVerdict(verdict));
        assertFalse(verdict.has("host_memory"));
        assertNull(verdict.get("host_memory"));
    }
}
