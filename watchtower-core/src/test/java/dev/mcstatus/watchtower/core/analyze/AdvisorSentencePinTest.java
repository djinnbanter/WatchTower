package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.world.ServerPropertiesReader;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R12 T4: the English of the three advisors is pinned byte for byte, so moving it into text ids
 * cannot change a sentence. These are pins: they were green on the inline Java and stay green on text ids.
 */
class AdvisorSentencePinTest {

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    private static JsonObject stats(double peakGb, double pressureP95) {
        JsonObject s = new JsonObject();
        s.addProperty("sufficient_data", true);
        s.addProperty("span_days", 7.5);
        s.addProperty("sample_minutes", 10000);
        s.addProperty("heap_used_gb_avg", peakGb * 0.9);
        s.addProperty("heap_used_gb_p95", peakGb);
        s.addProperty("heap_used_gb_peak", peakGb);
        s.addProperty("heap_pressure_pct_avg", pressureP95 * 0.9);
        s.addProperty("heap_pressure_pct_p95", pressureP95);
        return s;
    }

    private static String ram(JsonObject stats, double xmx, String gc, double host, String source) {
        JsonObject out = RamSizingAdvisor.evaluate("7d", stats, xmx, "live", gc, host, source, limits());
        return out.get("verdict").getAsString() + " | " + out.get("advice").getAsString();
    }

    @Test
    void pinRamSizingSentences() {
        double nan = Double.NaN;
        JsonObject notEnough = new JsonObject();
        notEnough.addProperty("sufficient_data", false);

        assertEquals("insufficient_data | Need at least 7 days of live heap history before WatchTower can right-size -Xmx.",
                ram(notEnough, 12.0, GcAdvisor.VERDICT_HEALTHY, nan, null));
        assertEquals("right_sized | Tick time is high while the heap looks fine — more RAM will not fix this. "
                        + "Check Live MSPT / Spark before changing the panel plan.",
                ram(stats(11.0, 92.0), 12.0, GcAdvisor.VERDICT_SINGLE_THREAD, nan, null));
        assertEquals("right_sized | GC pause share is high while heap pressure is not full — fix JVM flags "
                        + "(Insights → Configs) before buying more RAM.",
                ram(stats(6.0, 40.0), 12.0, GcAdvisor.VERDICT_GC_BOUND, nan, null));
        assertEquals("under_provisioned | Heap pressure stayed high over this window (peak ~10.6 GB of 13 GB). "
                        + "Raising -Xmx toward 14–16 GB may help — leave OS/container headroom.",
                ram(stats(10.55, 92.0), 12.5, GcAdvisor.VERDICT_HEAP_BOUND, nan, null));
        assertEquals("under_provisioned | Heap pressure stayed high over this window — more -Xmx (with OS headroom) may help.",
                ram(stats(10.55, 92.0), nan, GcAdvisor.VERDICT_HEAP_BOUND, nan, null));
        assertEquals("over_provisioned | Heap stayed near 4.5 GB of 12 GB over this week — you could likely drop toward ~7 GB. "
                        + "Confirm after a busy week before changing the panel plan.",
                ram(stats(4.5, 30.0), 12.0, GcAdvisor.VERDICT_HEALTHY, nan, null));
        assertEquals("right_sized | Heap peaked around 3.0 GB of 6 GB — sizing looks fine for this window.",
                ram(stats(3.0, 30.0), 6.0, GcAdvisor.VERDICT_HEALTHY, nan, null));
        assertEquals("right_sized | Heap peaked around 7.0 GB of 12 GB — sizing looks about right for this window.",
                ram(stats(7.0, 40.0), 12.0, GcAdvisor.VERDICT_HEALTHY, nan, null));
        assertEquals("right_sized | Heap sizing looks about right for this window.",
                ram(stats(7.0, 40.0), nan, GcAdvisor.VERDICT_HEALTHY, nan, null));
        assertEquals("envelope_tight | Host memory ~16 GB (cgroup). Java heap (-Xmx) 15.5 GB leaves little room outside Java — "
                        + "risk of an external OOM kill. Try -Xmx11G–12G on this host, or a larger plan.",
                ram(stats(7.0, 40.0), 15.5, GcAdvisor.VERDICT_HEALTHY, 16.0, "cgroup_v2"));
        assertEquals("envelope_tight | Host memory ~7.5 GB (host). Java heap (-Xmx) 6.5 GB leaves little room outside Java — "
                        + "risk of an external OOM kill. Try -Xmx4G–5G on this host, or a larger plan.",
                ram(null, 6.5, GcAdvisor.VERDICT_HEALTHY, 7.5, "proc"));
        assertEquals("envelope_tight | Host memory ~7.5 GB (host). Java heap (-Xmx) 6.5 GB leaves little room outside Java — "
                        + "risk of an external OOM kill. Try -Xmx4G–5G on this host, or a larger plan.",
                ram(null, 6.5, GcAdvisor.VERDICT_HEALTHY, 7.5, null));
        assertEquals("envelope_tight | Host memory ~7.5 GB (lxc). Java heap (-Xmx) 6.5 GB leaves little room outside Java — "
                        + "risk of an external OOM kill. Try -Xmx4G–5G on this host, or a larger plan.",
                ram(null, 6.5, GcAdvisor.VERDICT_HEALTHY, 7.5, "lxc"));
    }

    private static List<String> audit(Map<String, String> values) {
        ServerPropertiesReader.Result props = new ServerPropertiesReader.Result(true, null, values, null);
        JsonObject out = ConfigLaunchAdvisor.build(props, null, Instant.parse("2026-07-28T15:00:00Z"));
        List<String> lines = new ArrayList<>();
        JsonArray rows = out.getAsJsonArray("properties");
        for (int i = 0; i < rows.size(); i++) {
            JsonObject r = rows.get(i).getAsJsonObject();
            lines.add(r.get("key").getAsString() + " = " + r.get("verdict").getAsString()
                    + " | " + r.get("detail").getAsString());
        }
        return lines;
    }

    private static Map<String, String> props(String view, String sim, String tick, String comp, String sync, String entity) {
        Map<String, String> m = new LinkedHashMap<>();
        if (view != null) m.put("view-distance", view);
        if (sim != null) m.put("simulation-distance", sim);
        if (tick != null) m.put("max-tick-time", tick);
        if (comp != null) m.put("network-compression-threshold", comp);
        if (sync != null) m.put("sync-chunk-writes", sync);
        if (entity != null) m.put("entity-broadcast-range-percentage", entity);
        return m;
    }

    // RFC E5: -1 turns compression off; the launch audit says so in its own sentence.
    @Test
    void pinCompressionMinusOne() {
        assertEquals(List.of(
                "network-compression-threshold = fine | Compression is off (-1). Fine on a private network or behind a proxy on the same machine. On a public server it uses more bandwidth."),
                audit(props(null, null, null, "-1", null, null)).stream()
                        .filter(s -> s.startsWith("network-compression-threshold")).toList());
    }

    @Test
    void pinConfigLaunchSentences() {
        assertEquals(List.of(
                "view-distance = fine | View distance 8 is in the usual range for modded dedicated servers.",
                "simulation-distance = fine | Simulation distance 6 is in the usual range for modded dedicated servers.",
                "max-tick-time = fine | max-tick-time 60000ms gives the server room before a watchdog kill.",
                "network-compression-threshold = fine | Compression threshold 256 is in a common range.",
                "sync-chunk-writes = fine | sync-chunk-writes is false. Saves are faster, but a crash or power cut can damage chunks. Keep regular backups, and set it back to true if you see damaged chunks.",
                "entity-broadcast-range-percentage = fine | Entity broadcast 100% is in a common range."),
                audit(props("8", "6", "60000", "256", "false", "100")));

        assertEquals(List.of(
                "view-distance = consider_lowering | 16 is above the usual 6–10 range for modded dedicated servers. "
                        + "Higher view-distance loads more chunks per player — often the first place modded servers cut lag.",
                "simulation-distance = consider_lowering | 12 is above the usual 4–8 range for modded dedicated servers. "
                        + "Higher simulation-distance keeps more chunks ticking — consider lowering on busy modded servers.",
                "max-tick-time = fine | The watchdog is off (-1). A frozen server will not stop or write a crash report by itself. A higher value such as 120000 keeps the safety net.",
                "network-compression-threshold = consider_lowering | 2000 is high — packets compress less often. Consider lowering toward 256.",
                "sync-chunk-writes = fine | sync-chunk-writes=true is the safe default: it protects the world if the server crashes. Turning it off can make saves faster on a slow disk, but a crash or power cut can then damage chunks. Only consider it if saves are lagging and you take regular backups.",
                "entity-broadcast-range-percentage = consider_lowering | 150% sends entity updates farther than default. "
                        + "Consider lowering toward 100 or below on busy servers."),
                audit(props("16", "12", "-1", "2000", "true", "150")));

        assertEquals(List.of(
                "view-distance = consider_raising | 2 is very low. "
                        + "Very low view-distance can feel abrupt for players; consider raising if intentional.",
                "simulation-distance = consider_raising | 3 is very low. "
                        + "Very low simulation-distance can stall farms and redstone; consider raising if intentional.",
                "max-tick-time = consider_raising | 5000ms is below 60000 — the watchdog can kill a modded server during heavy ticks. "
                        + "Consider raising it toward 60000.",
                "network-compression-threshold = consider_raising | Compression threshold is 0, so every packet is compressed. That costs CPU. The default is 256.",
                "sync-chunk-writes = fine | sync-chunk-writes is false. Saves are faster, but a crash or power cut can damage chunks. Keep regular backups, and set it back to true if you see damaged chunks.",
                "entity-broadcast-range-percentage = fine | Entity broadcast 20% is low — fine if intentional for performance."),
                audit(props("2", "3", "5000", "0", "off", "20")));

        assertEquals(List.of(
                "view-distance = fine | View distance 5 is a bit below the common 6–10 band but fine for many packs.",
                "simulation-distance = fine | Simulation distance 9 is a bit above the common 4–8 band but fine for many packs.",
                "max-tick-time = unknown | This max-tick-time value is unusual. The default is 60000. 0 or below turns the watchdog off, and then a frozen server stays frozen.",
                "network-compression-threshold = fine | Compression threshold 30 is acceptable.",
                "sync-chunk-writes = unknown | Could not parse sync-chunk-writes.",
                "entity-broadcast-range-percentage = fine | Entity broadcast 70% is in a common range."),
                audit(props("5", "9", "0", "30", "maybe", "70")));

        assertEquals(List.of(
                "view-distance = unknown | Could not parse view-distance as a number.",
                "simulation-distance = unknown | Could not parse simulation-distance as a number.",
                "max-tick-time = unknown | Could not parse max-tick-time.",
                "network-compression-threshold = unknown | Could not parse network-compression-threshold.",
                "sync-chunk-writes = unknown | Could not parse sync-chunk-writes.",
                "entity-broadcast-range-percentage = unknown | Could not parse entity-broadcast-range-percentage."),
                audit(props("abc", "x", "x", "x", "x", "x")));

        assertEquals(List.of(
                "view-distance = missing | View distance is not set in server.properties.",
                "simulation-distance = missing | Simulation distance is not set in server.properties.",
                "max-tick-time = missing | max-tick-time is not set.",
                "network-compression-threshold = missing | network-compression-threshold is not set.",
                "sync-chunk-writes = missing | sync-chunk-writes is not set.",
                "entity-broadcast-range-percentage = unknown | Could not parse entity-broadcast-range-percentage."),
                audit(props("", "", "", "", "", "")));

        assertEquals(List.of(
                "view-distance = missing | View distance is not set in server.properties.",
                "max-tick-time = missing | max-tick-time is not set.",
                "network-compression-threshold = missing | network-compression-threshold is not set.",
                "sync-chunk-writes = missing | sync-chunk-writes is not set."),
                audit(props(null, null, null, null, null, null)));

        assertEquals(List.of(
                "view-distance = fine | View distance 6 is in the usual range for modded dedicated servers.",
                "max-tick-time = consider_raising | 59999ms is below 60000 — the watchdog can kill a modded server during heavy ticks. "
                        + "Consider raising it toward 60000.",
                "network-compression-threshold = fine | Compression threshold 1024 is acceptable.",
                "sync-chunk-writes = fine | sync-chunk-writes=true is the safe default: it protects the world if the server crashes. Turning it off can make saves faster on a slow disk, but a crash or power cut can then damage chunks. Only consider it if saves are lagging and you take regular backups.",
                "entity-broadcast-range-percentage = fine | Entity broadcast 50% is in a common range."),
                audit(props("6", null, "59999", "1024", "yes", "50")));
    }

    @Test
    void pinConfigLaunchFallbackSentences() {
        JsonObject noFile = ConfigLaunchAdvisor.build(
                new ServerPropertiesReader.Result(false, null, Map.of(), null), null);
        assertEquals("Could not read server.properties", noFile.get("detail").getAsString());
        assertEquals("Run a report or open Live to load JVM flag advice.",
                noFile.getAsJsonObject("jvm").get("advice").getAsString());
        JsonObject withError = ConfigLaunchAdvisor.build(
                new ServerPropertiesReader.Result(false, null, Map.of(), "Access denied"), null);
        assertEquals("Access denied", withError.get("detail").getAsString());
        JsonObject nullProps = ConfigLaunchAdvisor.build(null, new JsonObject());
        assertEquals("Could not read server.properties", nullProps.get("detail").getAsString());
        assertEquals(false, nullProps.getAsJsonObject("jvm").has("advice"));
    }

    private static List<JsonObject> diskRows(Instant now, int hours, double freeAtStart, double perHour) {
        List<JsonObject> rows = new ArrayList<>();
        for (int h = hours; h >= 0; h--) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minus(h, ChronoUnit.HOURS).toString());
            row.addProperty("disk_free_gb_avg", freeAtStart - (hours - h) * perHour);
            rows.add(row);
        }
        return rows;
    }

    @Test
    void pinDiskProjectionSentences() {
        Instant now = Instant.parse("2026-07-28T15:00:00Z");
        List<JsonObject> filling = diskRows(now, 24, 36.0, 0.5);

        assertEquals("insufficient | Not enough disk history to project fill rate.",
                msg(DiskProjectionAnalyzer.analyze(List.of(), 30.0, 50.0, 24, 6, 5.0, null, now)));
        assertEquals("insufficient | Need at least 6h of disk history (have 3.0h).",
                msg(DiskProjectionAnalyzer.analyze(diskRows(now, 3, 36.0, 0.5), 30.0, 50.0, 24, 6, 5.0, null, now)));
        assertEquals("stable | Disk free space is stable / not filling at current growth.",
                msg(DiskProjectionAnalyzer.analyze(diskRows(now, 24, 40.0, 0.0), 40.0, 50.0, 24, 6, 5.0, null, now)));
        assertEquals("filling | The disk has no free space left.",
                msg(DiskProjectionAnalyzer.analyze(filling, 0.0, 99.0, 24, 6, 5.0, null, now)));
        assertEquals("filling | ≈3 days until full at current growth",
                msg(DiskProjectionAnalyzer.analyze(filling, 30.0, 50.0, 24, 6, 5.0, null, now)));
        assertEquals("filling | ≈2 days until full at current growth",
                msg(DiskProjectionAnalyzer.analyze(filling, 24.0, 50.0, 24, 6, 5.0, null, now)));
    }

    private static String summaryOf(String ruleId) {
        for (var rule : RulebookService.builtinBook().rules()) {
            if (rule.id().equals(ruleId)) {
                return String.valueOf(rule.textSpec().get("summary"));
            }
        }
        throw new AssertionError("no rule " + ruleId);
    }

    @Test
    void modAdviceWording() {
        assertEquals("A mod logged errors in the lookback window. Many are harmless. Look at them if the server "
                + "crashes or players report problems.", summaryOf("advice.mod.logger-error"));
        assertEquals("A loot table that uses a mod failed to load, so some drops or chest loot may be missing.",
                summaryOf("advice.mod.loot-parse"));
        String fix = dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.advice.mod.missing_migration_fix",
                dev.mcstatus.watchtower.core.rulebook.RulebookText.values());
        assertEquals("Back up the world. If you removed a mod on purpose, nothing to do. If not, put the mod back "
                + "before the next save.", fix);
        assertTrue(dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.dradvice.action_format",
                dev.mcstatus.watchtower.core.rulebook.RulebookText.values("mod", "x"))
                .endsWith(" If the file comes from a datapack or a KubeJS script, fix that file instead. Back up the file before you change it."));
        assertFalse(summaryOf("advice.mod.missing-migration").contains("MOD LOG HEALTH"));
    }

    @Test
    void diskFullWording() {
        assertEquals("The disk has no free space left.", summaryOf("advice.disk.full"));
        assertEquals("The disk has no free space left.", dev.mcstatus.watchtower.core.rulebook.RulebookText.say(
                "text.advice.disk.full", dev.mcstatus.watchtower.core.rulebook.RulebookText.values()));
    }

    private static String msg(JsonObject o) {
        return o.get("verdict").getAsString() + " | " + o.get("message").getAsString();
    }
}
