package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.world.ServerPropertiesReader;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ServerPropertiesAdvisorTest {

    @Test
    void highCpuPrefersLoweringSimulationFirst() {
        JsonObject props = props(
                "view-distance", "12",
                "simulation-distance", "10",
                "sync-chunk-writes", "true");
        ServerPropertiesAdvisor.HostSignals host = new ServerPropertiesAdvisor.HostSignals(
                85, 50, 40, 0, 64, 4, 48, 16);
        JsonArray advice = ServerPropertiesAdvisor.advise(props, host);

        JsonObject view = row(advice, "view-distance");
        JsonObject sim = row(advice, "simulation-distance");
        assertNotNull(view);
        assertNotNull(sim);

        int recView = Integer.parseInt(view.get("recommended").getAsString());
        int recSim = Integer.parseInt(sim.get("recommended").getAsString());
        assertTrue(recSim <= recView, "sim=" + recSim + " view=" + recView);
        assertTrue(recSim < 10, "expected sim to drop under CPU pressure, got " + recSim);
        assertEquals(ServerPropertiesAdvisor.VERDICT_CONSIDER_LOWERING, sim.get("verdict").getAsString());
        assertTrue(drivers(sim).contains("cpu") || drivers(sim).contains("mspt"));
    }

    @Test
    void swapPressureCutsViewAggressively() {
        JsonObject props = props(
                "view-distance", "16",
                "simulation-distance", "8");
        ServerPropertiesAdvisor.HostSignals host = new ServerPropertiesAdvisor.HostSignals(
                40, 60, 70, 25, 32, 8, 30, 19);
        JsonArray advice = ServerPropertiesAdvisor.advise(props, host);
        JsonObject view = row(advice, "view-distance");
        assertNotNull(view);
        int recView = Integer.parseInt(view.get("recommended").getAsString());
        assertTrue(recView <= 8, "expected aggressive view cut under swap, got " + recView);
        assertTrue(drivers(view).contains("swap"));
        assertTrue(recView >= 4);
    }

    @Test
    void calmHighRamKeepsHealthyDistances() {
        JsonObject props = props(
                "view-distance", "8",
                "simulation-distance", "5",
                "sync-chunk-writes", "false",
                "max-tick-time", "60000");
        ServerPropertiesAdvisor.HostSignals host = new ServerPropertiesAdvisor.HostSignals(
                20, 40, 35, 0, 64, 2, 25, 20);
        JsonArray advice = ServerPropertiesAdvisor.advise(props, host);
        JsonObject view = row(advice, "view-distance");
        JsonObject sim = row(advice, "simulation-distance");
        assertNotNull(view);
        assertNotNull(sim);
        assertEquals("8", view.get("recommended").getAsString());
        assertEquals("5", sim.get("recommended").getAsString());
        assertEquals(ServerPropertiesAdvisor.VERDICT_FINE, view.get("verdict").getAsString());
        assertEquals(ServerPropertiesAdvisor.VERDICT_FINE, row(advice, "sync-chunk-writes").get("verdict").getAsString());
    }

    @Test
    void enforcesSimNotAboveView() {
        JsonObject props = props(
                "view-distance", "6",
                "simulation-distance", "10");
        ServerPropertiesAdvisor.HostSignals host = new ServerPropertiesAdvisor.HostSignals(
                10, 20, 20, 0, 32, 1, 20, 20);
        JsonArray advice = ServerPropertiesAdvisor.advise(props, host);
        int recView = Integer.parseInt(row(advice, "view-distance").get("recommended").getAsString());
        int recSim = Integer.parseInt(row(advice, "simulation-distance").get("recommended").getAsString());
        assertTrue(recSim <= recView);
    }

    @Test
    void advisesExpandedKeysAndFlagsSyncTrue() {
        JsonObject props = props(
                "view-distance", "10",
                "network-compression-threshold", "0",
                "max-tick-time", "20000",
                "use-native-transport", "false",
                "sync-chunk-writes", "true",
                "player-idle-timeout", "0",
                "max-chained-neighbor-updates", "2000000");
        JsonArray advice = ServerPropertiesAdvisor.advise(props, ServerPropertiesAdvisor.HostSignals.empty());
        assertNotNull(row(advice, "network-compression-threshold"));
        assertEquals("256", row(advice, "network-compression-threshold").get("recommended").getAsString());
        assertEquals(ServerPropertiesAdvisor.VERDICT_FINE,
                row(advice, "sync-chunk-writes").get("verdict").getAsString());
        assertEquals("true", row(advice, "sync-chunk-writes").get("recommended").getAsString());
        assertEquals("30", row(advice, "player-idle-timeout").get("recommended").getAsString());
        assertEquals("1000000", row(advice, "max-chained-neighbor-updates").get("recommended").getAsString());
        assertEquals("60000", row(advice, "max-tick-time").get("recommended").getAsString());
        assertEquals("true", row(advice, "use-native-transport").get("recommended").getAsString());
    }

    @Test
    void adviceRowsComeOutInTheListedOrderEveryTime() {
        JsonObject p = props(
                "rate-limit", "0",
                "max-tick-time", "60000",
                "sync-chunk-writes", "true",
                "view-distance", "12",
                "simulation-distance", "10");
        JsonArray advice = ServerPropertiesAdvisor.advise(p, ServerPropertiesAdvisor.HostSignals.empty());
        java.util.List<String> keys = new java.util.ArrayList<>();
        for (var el : advice) {
            keys.add(el.getAsJsonObject().get("key").getAsString());
        }
        java.util.List<String> expected = java.util.List.of(
                "view-distance", "simulation-distance", "sync-chunk-writes", "max-tick-time", "rate-limit");
        assertEquals(expected, keys);
    }

    @Test
    void attachToProfileWritesSettingsAdvice() {
        JsonObject profile = new JsonObject();
        JsonObject capture = new JsonObject();
        JsonObject selected = props(
                "view-distance", "20",
                "simulation-distance", "10",
                "sync-chunk-writes", "true");
        capture.add("selected_server_properties", selected);
        profile.add("capture", capture);

        JsonObject context = new JsonObject();
        context.addProperty("players", 12);
        JsonObject heap = new JsonObject();
        heap.addProperty("used_mb", 12000);
        heap.addProperty("max_mb", 16000);
        context.add("jvm_heap", heap);
        context.addProperty("mspt_p95_1m", 55);
        profile.add("context", context);

        JsonObject system = new JsonObject();
        JsonObject cpu = new JsonObject();
        cpu.addProperty("usage_unit", "percent");
        cpu.addProperty("process_1m", 78);
        system.add("cpu", cpu);
        JsonObject memory = new JsonObject();
        memory.addProperty("physical_used_gb", 90);
        memory.addProperty("physical_total_gb", 120);
        system.add("memory", memory);
        profile.add("system", system);

        ServerPropertiesAdvisor.attachToProfile(profile);
        assertTrue(profile.has("settings_advice"));
        assertTrue(profile.getAsJsonArray("settings_advice").size() >= 3);
    }

    // ---- Wording pins. Every admin-facing sentence of the advisor, byte for byte. ----

    private static final String CALM_REASON = "Based on player count and host memory for a modded dedicated server.";

    private static String field(JsonArray advice, String key, String field) {
        return row(advice, key).get(field).getAsString();
    }

    private static JsonArray adviseCalm(String... kv) {
        return ServerPropertiesAdvisor.advise(props(kv), ServerPropertiesAdvisor.HostSignals.empty());
    }

    @Test
    void distanceSentencesWhenCalm() {
        JsonArray match = adviseCalm("view-distance", "8", "simulation-distance", "5");
        assertEquals("View distance", field(match, "view-distance", "title"));
        assertEquals("6–10", field(match, "view-distance", "band"));
        assertEquals("View distance 8 matches the adaptive target for this capture.",
                field(match, "view-distance", "detail"));
        assertEquals("Simulation distance", field(match, "simulation-distance", "title"));
        assertEquals("4–8", field(match, "simulation-distance", "band"));
        assertEquals("Simulation distance 5 matches the adaptive target for this capture.",
                field(match, "simulation-distance", "detail"));

        JsonArray off = adviseCalm("view-distance", "12", "simulation-distance", "10");
        assertEquals(CALM_REASON + " Suggested view-distance=8 (band 6–10).",
                field(off, "view-distance", "detail"));
        // 10 is fine on a calm host (audit band), so the row suggests no other number.
        assertEquals("Simulation distance 10 is fine. The usual range is 4–8.",
                field(off, "simulation-distance", "detail"));
    }

    @Test
    void distanceReasonsUnderEveryPressure() {
        ServerPropertiesAdvisor.HostSignals all = new ServerPropertiesAdvisor.HostSignals(
                85.5, 90.4, 90.6, 20.5, 64, 4, 48.5, 16);
        JsonArray advice = ServerPropertiesAdvisor.advise(
                props("view-distance", "16", "simulation-distance", "10"), all);
        String reason = "CPU 86% — prefer lowering simulation-distance first. "
                + "MSPT p95 49ms — prefer lowering simulation-distance first. "
                + "Memory pressure (heap 90%, RAM 91%) — lower view-distance. "
                + "Swap 21% in use — cut distances more aggressively.";
        assertEquals(reason + " Suggested view-distance=4 (band 6–10).", field(advice, "view-distance", "detail"));
        assertEquals(reason + " Suggested simulation-distance=3 (band 4–8). Keep sim ≤ view.",
                field(advice, "simulation-distance", "detail"));

        ServerPropertiesAdvisor.HostSignals tpsOnly = new ServerPropertiesAdvisor.HostSignals(
                10, 10, 10, 0, 8, 1, 10, 16.25);
        JsonArray tps = ServerPropertiesAdvisor.advise(
                props("view-distance", "20", "simulation-distance", "20"), tpsOnly);
        assertEquals("TPS 16.3 — prefer lowering simulation-distance first. Suggested view-distance=8 (band 6–10).",
                field(tps, "view-distance", "detail"));
    }

    @Test
    void syncChunkWritesSentences() {
        JsonArray on = adviseCalm("sync-chunk-writes", "true");
        assertEquals("Sync chunk writes", field(on, "sync-chunk-writes", "title"));
        assertEquals("sync-chunk-writes=true is the safe default: it protects the world if the server crashes. Turning it off can make saves faster on a slow disk, but a crash or power cut can then damage chunks. Only consider it if saves are lagging and you take regular backups.",
                field(on, "sync-chunk-writes", "detail"));
        assertEquals("sync-chunk-writes is false. Saves are faster, but a crash or power cut can damage chunks. Keep regular backups, and set it back to true if you see damaged chunks.",
                field(adviseCalm("sync-chunk-writes", "false"), "sync-chunk-writes", "detail"));
    }

    @Test
    void entityBroadcastSentences() {
        JsonArray high = adviseCalm("entity-broadcast-range-percentage", "150");
        assertEquals("Entity broadcast range", field(high, "entity-broadcast-range-percentage", "title"));
        assertEquals("Entity broadcast above 100% tracks farther than default and can cost more in dense areas.",
                field(high, "entity-broadcast-range-percentage", "detail"));
        assertEquals("With high view-distance/CPU pressure, consider lowering entity broadcast toward 75%.",
                field(adviseCalm("entity-broadcast-range-percentage", "100", "view-distance", "12"),
                        "entity-broadcast-range-percentage", "detail"));
        assertEquals("With high view-distance/CPU pressure, consider lowering entity broadcast toward 50%.",
                field(adviseCalm("entity-broadcast-range-percentage", "100", "view-distance", "16"),
                        "entity-broadcast-range-percentage", "detail"));
        assertEquals("Entity broadcast 80% is in a common range.",
                field(adviseCalm("entity-broadcast-range-percentage", "80"),
                        "entity-broadcast-range-percentage", "detail"));
    }

    @Test
    void idleTimeoutSentences() {
        JsonArray zero = adviseCalm("player-idle-timeout", "0");
        assertEquals("Player idle timeout", field(zero, "player-idle-timeout", "title"));
        assertEquals("player-idle-timeout=0 never kicks AFK players — they can keep chunks loaded. Consider 30–60 minutes.",
                field(zero, "player-idle-timeout", "detail"));
        assertEquals("Idle kick is enabled (45 minutes).",
                field(adviseCalm("player-idle-timeout", "45"), "player-idle-timeout", "detail"));
    }

    @Test
    void chainedNeighborSentences() {
        JsonArray high = adviseCalm("max-chained-neighbor-updates", "2000000");
        assertEquals("Max chained neighbor updates", field(high, "max-chained-neighbor-updates", "title"));
        assertEquals("max-chained-neighbor-updates is 2000000, above the default of 1000000. A long update chain is then allowed to run, which can freeze the server for a moment. Back up server.properties first. If you did not raise it on purpose, put it back to 1000000.",
                field(high, "max-chained-neighbor-updates", "detail"));
        assertEquals("Neighbor-update chain limit looks reasonable.",
                field(adviseCalm("max-chained-neighbor-updates", "1000000"), "max-chained-neighbor-updates", "detail"));
        assertEquals("max-chained-neighbor-updates is -1. A value below 0 turns the cap off, so chains of block updates have no limit. The default is 1000000. Back up server.properties first.",
                field(adviseCalm("max-chained-neighbor-updates", "-1"), "max-chained-neighbor-updates", "detail"));
        assertEquals("Neighbor-update chain limit looks reasonable.",
                field(adviseCalm("max-chained-neighbor-updates", "1000"), "max-chained-neighbor-updates", "detail"));
        // A value past the int range is still above the default, not a fallback to it.
        assertEquals("max-chained-neighbor-updates is 3000000000, above the default of 1000000. A long update chain is then allowed to run, which can freeze the server for a moment. Back up server.properties first. If you did not raise it on purpose, put it back to 1000000.",
                field(adviseCalm("max-chained-neighbor-updates", "3000000000"), "max-chained-neighbor-updates", "detail"));
    }

    // RFC E5: -1 is the way to turn compression off; it has its own sentence and stays fine.
    @Test
    void compressionMinusOneIsOffAndFine() {
        JsonArray off = adviseCalm("network-compression-threshold", "-1");
        assertEquals("fine", field(off, "network-compression-threshold", "verdict"));
        assertEquals("Compression is off (-1). Fine on a private network or behind a proxy on the same machine. On a public server it uses more bandwidth.",
                field(off, "network-compression-threshold", "detail"));
    }

    @Test
    void compressionSentences() {
        JsonArray off = adviseCalm("network-compression-threshold", "0");
        assertEquals("Network compression", field(off, "network-compression-threshold", "title"));
        assertEquals("Compression threshold is 0, so every packet is compressed. That costs CPU. The default is 256.",
                field(off, "network-compression-threshold", "detail"));
        assertEquals("2048 is high — packets compress less often. Consider 256.",
                field(adviseCalm("network-compression-threshold", "2048"), "network-compression-threshold", "detail"));
        assertEquals("2048 is high — packets compress less often. Consider 256.",
                field(adviseCalm("network-compression-threshold", "02048"), "network-compression-threshold", "detail"));
        assertEquals("Compression threshold 256 is in a common range.",
                field(adviseCalm("network-compression-threshold", "256"), "network-compression-threshold", "detail"));
    }

    @Test
    void maxTickTimeSentences() {
        JsonArray fine = adviseCalm("max-tick-time", "60000");
        assertEquals("Max tick time", field(fine, "max-tick-time", "title"));
        assertEquals("60000 or -1", field(fine, "max-tick-time", "band"));
        assertEquals("Watchdog headroom looks fine for modded dedicated servers.",
                field(fine, "max-tick-time", "detail"));
        assertEquals("The watchdog is off (-1). A frozen server will not stop or write a crash report by itself.",
                field(adviseCalm("max-tick-time", "-1"), "max-tick-time", "detail"));
        assertEquals("20000ms is below 60000 — the watchdog can kill a modded server during heavy ticks.",
                field(adviseCalm("max-tick-time", "20000"), "max-tick-time", "detail"));
        assertEquals("20000ms is below 60000 — the watchdog can kill a modded server during heavy ticks.",
                field(adviseCalm("max-tick-time", "020000"), "max-tick-time", "detail"));
    }

    @Test
    void nativeTransportAndRegionSentences() {
        JsonArray on = adviseCalm("use-native-transport", "true");
        assertEquals("Native transport", field(on, "use-native-transport", "title"));
        assertEquals("Native transport enabled — fine on Linux.", field(on, "use-native-transport", "detail"));
        assertEquals("Consider use-native-transport=true on Linux for optimized networking.",
                field(adviseCalm("use-native-transport", "false"), "use-native-transport", "detail"));

        JsonArray region = adviseCalm("region-file-compression", "lz4");
        assertEquals("Region file compression", field(region, "region-file-compression", "title"));
        assertEquals("deflate is the common default; lz4 is fine on modern JVMs.",
                field(region, "region-file-compression", "detail"));
    }

    @Test
    void spawnPauseAndRateSentences() {
        JsonArray spawn = adviseCalm("spawn-protection", "16");
        assertEquals("Spawn protection", field(spawn, "spawn-protection", "title"));
        assertEquals("Spawn protection 16 is an ops choice — not a primary lag lever.",
                field(spawn, "spawn-protection", "detail"));
        assertEquals("Large spawn-protection radii rarely help performance; 16 is a common default.",
                field(adviseCalm("spawn-protection", "64"), "spawn-protection", "detail"));

        JsonArray pause = adviseCalm("pause-when-empty-seconds", "-1");
        assertEquals("Pause when empty", field(pause, "pause-when-empty-seconds", "title"));
        assertEquals("60 or -1", field(pause, "pause-when-empty-seconds", "band"));
        assertEquals("Pause-when-empty is an ops choice for idle hosts.",
                field(pause, "pause-when-empty-seconds", "detail"));
        assertEquals("Consider pausing when empty to free idle CPU (e.g. 60 seconds).",
                field(adviseCalm("pause-when-empty-seconds", "0"), "pause-when-empty-seconds", "detail"));

        JsonArray rate = adviseCalm("rate-limit", "5");
        assertEquals("Rate limit", field(rate, "rate-limit", "title"));
        assertEquals("rate-limit is on at 5. Players who send more packets than that per second are kicked. 0 turns it off.",
                field(rate, "rate-limit", "detail"));
        assertEquals("Packet rate-limit 0 — leave alone unless you are mitigating connection abuse.",
                field(adviseCalm("rate-limit", "0"), "rate-limit", "detail"));
    }

    /**
     * R64 T11 (ANA-10): on a calm host the settings card and the startup audit give one verdict for the same
     * distance. Ruling of 22 Nov: the audit band wins, so 9 and 10 are fine and 11 asks for lowering.
     */
    @Test
    void simulationDistanceTenMatchesAudit() {
        for (int sim = 4; sim <= 14; sim++) {
            String v = String.valueOf(sim);
            ServerPropertiesReader.Result file = new ServerPropertiesReader.Result(true, null,
                    java.util.Map.of("simulation-distance", v), null);
            String audit = auditVerdict(file, "simulation-distance");
            JsonArray advice = ServerPropertiesAdvisor.advise(props("simulation-distance", v),
                    ServerPropertiesAdvisor.HostSignals.empty());
            assertEquals(audit, row(advice, "simulation-distance").get("verdict").getAsString(),
                    "simulation-distance=" + sim);
        }
        for (int view = 4; view <= 14; view++) {
            String v = String.valueOf(view);
            ServerPropertiesReader.Result file = new ServerPropertiesReader.Result(true, null,
                    java.util.Map.of("view-distance", v), null);
            JsonArray advice = ServerPropertiesAdvisor.advise(props("view-distance", v),
                    ServerPropertiesAdvisor.HostSignals.empty());
            assertEquals(auditVerdict(file, "view-distance"),
                    row(advice, "view-distance").get("verdict").getAsString(), "view-distance=" + view);
        }
    }

    /** R64 T11 fix: one raise band. The audit raises at 3 or less, and so does the settings advice. */
    @Test
    void simulationDistanceThreeRaisesInBoth() {
        for (int sim = 0; sim <= 4; sim++) {
            String v = String.valueOf(sim);
            ServerPropertiesReader.Result file = new ServerPropertiesReader.Result(true, null,
                    java.util.Map.of("simulation-distance", v), null);
            JsonArray advice = ServerPropertiesAdvisor.advise(props("simulation-distance", v),
                    ServerPropertiesAdvisor.HostSignals.empty());
            assertEquals(auditVerdict(file, "simulation-distance"),
                    row(advice, "simulation-distance").get("verdict").getAsString(), "simulation-distance=" + sim);
        }
        JsonArray three = ServerPropertiesAdvisor.advise(props("simulation-distance", "3"),
                ServerPropertiesAdvisor.HostSignals.empty());
        assertEquals("consider_raising", row(three, "simulation-distance").get("verdict").getAsString());
    }

    /** R64 T11 fix: a fine row never suggests a different number. */
    @Test
    void fineRowsSuggestNothingElse() {
        for (String key : new String[] {"simulation-distance", "view-distance"}) {
            for (int n = 4; n <= 14; n++) {
                JsonArray advice = ServerPropertiesAdvisor.advise(props(key, String.valueOf(n)),
                        ServerPropertiesAdvisor.HostSignals.empty());
                JsonObject r = row(advice, key);
                if ("fine".equals(r.get("verdict").getAsString())) {
                    assertFalse(r.get("detail").getAsString().contains("Suggested"), key + "=" + n + ": " + r.get("detail"));
                }
            }
        }
    }

    /** R64 T11 fix2 (I1): a fine row recommends what it already has. */
    @Test
    void fineRowsRecommendTheirOwnValue() {
        for (String key : new String[] {"simulation-distance", "view-distance"}) {
            for (int n = 0; n <= 14; n++) {
                JsonObject r = row(ServerPropertiesAdvisor.advise(props(key, String.valueOf(n)),
                        ServerPropertiesAdvisor.HostSignals.empty()), key);
                if ("fine".equals(r.get("verdict").getAsString())) {
                    assertEquals(r.get("value").getAsString(), r.get("recommended").getAsString(), key + "=" + n);
                }
            }
        }
    }

    /** R64 T11 fix2 (I2): a calm sim distance above the view distance still asks for lowering. */
    @Test
    void calmSimAboveViewStillLowers() {
        JsonObject p = props("view-distance", "6", "simulation-distance", "8");
        JsonObject r = row(ServerPropertiesAdvisor.advise(p, ServerPropertiesAdvisor.HostSignals.empty()), "simulation-distance");
        assertEquals("consider_lowering", r.get("verdict").getAsString());
        assertTrue(r.get("detail").getAsString().contains("Keep sim ≤ view."), r.get("detail").getAsString());
        assertEquals("6", r.get("recommended").getAsString());
    }

    /** R64 T11 fix2 (I3): a raise row recommends a number above the current one, calm and under pressure. */
    @Test
    void raiseRowsRecommendAboveCurrent() {
        ServerPropertiesAdvisor.HostSignals pressure = new ServerPropertiesAdvisor.HostSignals(
                85.5, 90.4, 90.6, 20.5, 64, 4, 48.5, 16);
        for (ServerPropertiesAdvisor.HostSignals host : new ServerPropertiesAdvisor.HostSignals[] {
                ServerPropertiesAdvisor.HostSignals.empty(), pressure}) {
            for (String key : new String[] {"simulation-distance", "view-distance"}) {
                for (int n = 0; n <= 3; n++) {
                    JsonObject r = row(ServerPropertiesAdvisor.advise(props(key, String.valueOf(n)), host), key);
                    assertEquals("consider_raising", r.get("verdict").getAsString(), key + "=" + n);
                    assertTrue(Integer.parseInt(r.get("recommended").getAsString()) > n,
                            key + "=" + n + " recommended " + r.get("recommended"));
                    assertTrue(r.get("detail").getAsString().contains("Suggested"), key + "=" + n);
                }
            }
        }
    }

    private static String auditVerdict(ServerPropertiesReader.Result file, String key) {
        JsonArray rows = ConfigLaunchAdvisor.build(file, null,
                java.time.Instant.parse("2026-07-28T15:00:00Z")).getAsJsonArray("properties");
        for (int i = 0; i < rows.size(); i++) {
            if (key.equals(rows.get(i).getAsJsonObject().get("key").getAsString())) {
                return rows.get(i).getAsJsonObject().get("verdict").getAsString();
            }
        }
        throw new AssertionError("no audit row for " + key);
    }

    private static JsonObject props(String... kv) {
        JsonObject o = new JsonObject();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            o.addProperty(kv[i], kv[i + 1]);
        }
        return o;
    }

    private static JsonObject row(JsonArray advice, String key) {
        for (int i = 0; i < advice.size(); i++) {
            JsonObject row = advice.get(i).getAsJsonObject();
            if (key.equals(row.get("key").getAsString())) {
                return row;
            }
        }
        return null;
    }

    private static java.util.List<String> drivers(JsonObject row) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (row.has("drivers") && row.get("drivers").isJsonArray()) {
            JsonArray arr = row.getAsJsonArray("drivers");
            for (int i = 0; i < arr.size(); i++) {
                out.add(arr.get(i).getAsString());
            }
        }
        return out;
    }
}
