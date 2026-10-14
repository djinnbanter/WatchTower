package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LiveSeriesCodesTest {

    private static final Map<String, Integer> PINNED = Map.ofEntries(
            Map.entry("mspt", 1), Map.entry("tps", 2), Map.entry("host_cpu", 3),
            Map.entry("cpu_cores", 4), Map.entry("players", 5), Map.entry("heap_mb", 6),
            Map.entry("gc_pause_pct", 7), Map.entry("mem_available_gb", 8),
            Map.entry("mem_used_gb", 9), Map.entry("mem_total_gb", 10),
            Map.entry("disk_use_pct", 11), Map.entry("net_rx_mbps", 12),
            Map.entry("net_tx_mbps", 13), Map.entry("disk_read_mb_s", 14),
            Map.entry("disk_write_mb_s", 15), Map.entry("thermal_package", 16),
            Map.entry("thermal_ambient", 17));

    @Test
    void codesArePinned() {
        assertEquals(17, PINNED.size());
        assertEquals(17, LiveSeriesCodes.NAMES.size());
        for (Map.Entry<String, Integer> e : PINNED.entrySet()) {
            assertEquals(e.getValue(), LiveSeriesCodes.code(e.getKey()), e.getKey());
        }
    }

    @Test
    void noDuplicateCodesOrNames() {
        assertEquals(17, new HashSet<>(LiveSeriesCodes.NAMES).size());
        HashSet<Integer> codes = new HashSet<>();
        for (String n : LiveSeriesCodes.NAMES) {
            codes.add(LiveSeriesCodes.code(n));
        }
        assertEquals(17, codes.size());
    }

    @Test
    void orderMatchesTheEngine() {
        JsonObject root = LiveHistoryStore.toJson(new LiveHistoryStore().snapshotForFlush());
        List<String> engine = new ArrayList<>(root.getAsJsonObject("series").keySet());
        assertEquals(engine, LiveSeriesCodes.NAMES);
    }

    @Test
    void unknownCodeIsEmpty() {
        assertTrue(LiveSeriesCodes.name(0).isEmpty());
        assertTrue(LiveSeriesCodes.name(18).isEmpty());
        assertTrue(LiveSeriesCodes.name(-1).isEmpty());
    }

    @Test
    void unknownNameThrows() {
        assertThrows(IllegalArgumentException.class, () -> LiveSeriesCodes.code("nope"));
    }

    @Test
    void seriesMapRoundTrips() {
        JsonObject map = LiveSeriesCodes.seriesMapJson();
        assertEquals(17, map.size());
        for (String k : map.keySet()) {
            assertEquals(map.get(k).getAsString(), LiveSeriesCodes.name(Integer.parseInt(k)).orElseThrow());
        }
    }
}
