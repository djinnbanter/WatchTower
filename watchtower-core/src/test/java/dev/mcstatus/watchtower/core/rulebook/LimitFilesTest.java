package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The built-in rulebook folder's limit and list files hold the spec 3.1 and 3.3 names and values. */
class LimitFilesTest {

    private static Rulebook book;

    @BeforeAll
    static void load() {
        Path p = Path.of("").toAbsolutePath();
        Path real = null;
        for (int i = 0; i < 4 && p != null; i++, p = p.getParent()) {
            if (real == null && Files.isRegularFile(p.resolve("rulebook/rulebook.yaml"))) {
                real = p.resolve("rulebook");
            }
        }
        assertNotNull(real, "repo rulebook/ folder not found");
        LoadResult r = RulebookLoader.loadFolder(real, Source.BUILTIN);
        assertFalse(r.diagnostics().stream().anyMatch(d -> d.level() == Level.ERROR), r.diagnostics().toString());
        book = r.book();
    }

    private static LimitDef def(String name) {
        LimitDef d = book.limitDefs().get(name);
        assertNotNull(d, name);
        return d;
    }

    @Test
    void bandsAndNamedLimits() {
        assertEquals(18, def("limit.band.tps.warn").value());
        assertEquals("TPS_WARN", def("limit.band.tps.warn").conf());
        assertEquals(16, def("limit.band.tps.danger").value());
        assertEquals(50, def("limit.band.mspt.danger").value());
        assertEquals("MSPT_WARN", def("limit.band.mspt.danger").conf());
        assertEquals(85, def("limit.band.thermal_c.warn").value());
        assertEquals(95, def("limit.band.thermal_c.danger").value());
        assertEquals(15.0, def("limit.memory.warn_available_pct").value());
        assertEquals(90, def("limit.band.heap_pct.danger").value());
        assertEquals(85, def("limit.band.disk_pct.danger").value());
        assertEquals("DISK_WARN_PCT", def("limit.band.disk_pct.danger").conf());
        assertEquals(24, def("limit.backup.stale_hours").value());
        assertEquals(1.0, def("limit.backup.stale_hours").min());
        assertEquals(720.0, def("limit.backup.stale_hours").max());
        assertEquals(14, def("limit.disk.fill_warn_days").value());
        assertEquals(3, def("limit.disk.fill_warning_days").value());
        assertNull(def("limit.disk.fill_warning_days").conf(), "the warning edge has no conf key");
        assertEquals(1.5, def("limit.restart.backup_soft_mult").value());
        assertEquals(0.20, def("limit.restart.gc_rise_rel").value());
    }

    @Test
    void displayOnlyOnBands() {
        // R61 plan (2026-11-22-sprint-r61-honest-screens.md, GAP-01): "Add display: true to the six limits"
        // (the six limit.spark.tick_* values), so the Desk can colour Spark tick bands from the route.
        Set<String> sparkTick = Set.of("limit.spark.tick_tps_critical", "limit.spark.tick_tps_warn",
                "limit.spark.tick_mspt_critical", "limit.spark.tick_mspt_warn",
                "limit.spark.tick_hitch_critical_ms", "limit.spark.tick_hitch_warn_ms");
        for (var e : book.limitDefs().entrySet()) {
            assertEquals(e.getKey().startsWith("limit.band.") || e.getKey().equals("limit.backup.verify_warn_files")
                    || sparkTick.contains(e.getKey()), e.getValue().display(), e.getKey());
        }
        assertEquals(19, book.limitDefs().values().stream().filter(LimitDef::display).count());
    }

    @Test
    void lists() {
        assertTrue(book.lists().get("list.mods.security_denylist").isEmpty());
        assertEquals(List.of("connector", "connectormod"), book.lists().get("list.mods.connector"));
        assertEquals(Set.of("create", "flywheel", "registrate"),
                Set.copyOf(book.lists().get("list.mods.server_required")));
        assertEquals(Set.of("kubejs", "create", "ae2"), Set.copyOf(book.lists().get("list.mods.tech")));
    }

    @Test
    void confKeysMatchTable() {
        Set<String> got = new TreeSet<>();
        book.limitDefs().values().forEach(d -> {
            if (d.conf() != null) {
                got.add(d.conf());
            }
        });
        assertEquals(new TreeSet<>(Set.of("TPS_WARN", "MSPT_WARN", "DISK_WARN_PCT", "BACKUP_STALE_HOURS",
                "LOG_STALE_MINUTES", "SPARK_FRESH_HOURS", "DISK_FILL_WARN_DAYS", "ISSUE_KEEP_RESOLVED_DAYS",
                "CHUNK_WRITE_GROWTH_CHUNKS", "CHUNK_WRITE_SUSTAINED_SCANS",
                "BACKUP_WARN_DAYS", "MEM_WARN_AVAIL_GB", "CANT_KEEP_UP_WARN", "CPU_THROTTLE_PCT",
                "TICK_LAG_THROTTLE_MS", "CHUNKY_STALL_MINUTES", "CHUNKY_DEGRADED_CPS",
                "CHUNK_GEN_FAIL_THRESHOLD", "DISK_IO_LATENCY_WARN_MS", "SOFT_HANG_SECONDS",
                "DISK_JUMP_PCT", "DISK_JUMP_GB", "RSS_HEAP_RATIO_WARN",
                "BASELINE_REGRESSION_THRESHOLD_PCT", "SCORECARD_LOW_TPS_MINUTES_24H",
                "BACKUP_RUNNING_MAX_HOURS", "BACKUP_VERIFY_WARN_FILES")), got);
        assertEquals("limit.backup.running_max_hours", nameOf("BACKUP_RUNNING_MAX_HOURS"));
        assertEquals("limit.backup.verify_warn_files", nameOf("BACKUP_VERIFY_WARN_FILES"));
        assertEquals(12.0, book.limitDefs().get("limit.backup.running_max_hours").value());
        assertEquals(50000.0, book.limitDefs().get("limit.backup.verify_warn_files").value());
        assertEquals("limit.baseline.regression_pct", nameOf("BASELINE_REGRESSION_THRESHOLD_PCT"));
        assertEquals("limit.scorecard.low_tps_minutes_24h", nameOf("SCORECARD_LOW_TPS_MINUTES_24H"));
        assertEquals("limit.backup.warn_days", nameOf("BACKUP_WARN_DAYS"));
        assertEquals("limit.memory.warn_available_gb", nameOf("MEM_WARN_AVAIL_GB"));
        assertEquals("limit.tick.cant_keep_up_warn", nameOf("CANT_KEEP_UP_WARN"));
        assertEquals("limit.cpu.throttle_pct", nameOf("CPU_THROTTLE_PCT"));
        assertEquals("limit.tick.lag_throttle_ms", nameOf("TICK_LAG_THROTTLE_MS"));
        assertEquals("limit.pregen.chunky_stall_minutes", nameOf("CHUNKY_STALL_MINUTES"));
        assertEquals("limit.pregen.chunky_degraded_cps", nameOf("CHUNKY_DEGRADED_CPS"));
        assertEquals("limit.pregen.chunk_gen_fail_count", nameOf("CHUNK_GEN_FAIL_THRESHOLD"));
        assertEquals("limit.disk.io_latency_warn_ms", nameOf("DISK_IO_LATENCY_WARN_MS"));
        assertEquals("limit.hang.soft_seconds", nameOf("SOFT_HANG_SECONDS"));
        assertEquals("limit.disk.jump_pct", nameOf("DISK_JUMP_PCT"));
        assertEquals("limit.disk.jump_gb", nameOf("DISK_JUMP_GB"));
        assertEquals("limit.memory.rss_heap_ratio_warn", nameOf("RSS_HEAP_RATIO_WARN"));
        assertEquals(15.0, def("limit.lag.critical_tps").value());
        assertNull(def("limit.lag.critical_tps").conf(), "critical TPS has no conf key");
    }

    /** R14 T5: the scorecard minutes clamp to 1 and default to 5; the baseline percent clamps to the settings range 1..100. */
    @Test
    void scorecardMinutesClamp() {
        String name = "limit.scorecard.low_tps_minutes_24h";
        LimitResolver zero = new LimitResolver(book, java.util.Map.of("SCORECARD_LOW_TPS_MINUTES_24H", "0"));
        assertEquals(1.0, zero.value(name));
        assertEquals(LimitResolver.LimitSource.CONF, zero.source(name));
        LimitResolver none = new LimitResolver(book, java.util.Map.<String, String>of());
        assertEquals(5.0, none.value(name));
        assertEquals(LimitResolver.LimitSource.BUILTIN, none.source(name));
        assertEquals(10.0, none.value("limit.baseline.regression_pct"));
        // confDefaultsAndRangesEqualConfKeys makes the book carry the ConfKeys range 1..100.
        assertEquals(1.0, def("limit.baseline.regression_pct").min());
        assertEquals(100.0, def("limit.baseline.regression_pct").max());
        LimitResolver base = new LimitResolver(book, java.util.Map.of("BASELINE_REGRESSION_THRESHOLD_PCT", "15"));
        assertEquals(15.0, base.value("limit.baseline.regression_pct"));
        assertEquals(LimitResolver.LimitSource.CONF, base.source("limit.baseline.regression_pct"));
    }

    /** R12 T5: conf wins over the book for the RSS ratio, and with no conf the book's 1.25 answers. */
    @Test
    void rssRatioConfWins() {
        LimitResolver withConf = new LimitResolver(book, java.util.Map.of("RSS_HEAP_RATIO_WARN", "1.5"));
        assertEquals(1.5, withConf.value("limit.memory.rss_heap_ratio_warn"));
        assertEquals(LimitResolver.LimitSource.CONF, withConf.source("limit.memory.rss_heap_ratio_warn"));
        LimitResolver noConf = new LimitResolver(book, java.util.Map.<String, String>of());
        assertEquals(1.25, noConf.value("limit.memory.rss_heap_ratio_warn"));
        assertEquals(LimitResolver.LimitSource.BUILTIN, noConf.source("limit.memory.rss_heap_ratio_warn"));
    }

    /** R12 T5: every new limit holds today's literal, so no output moves. */
    @Test
    void r12LimitsHoldTodaysLiterals() {
        java.util.Map<String, Double> want = new java.util.TreeMap<>();
        want.put("limit.memory.rss_heap_ratio_warn", 1.25);
        want.put("limit.ram.min_samples", 1440.0);
        want.put("limit.gc.zgc_min_java", 21.0);
        want.put("limit.gc.zgc_min_cores", 8.0);
        want.put("limit.gc.zgenerational_max_java", 22.0);
        want.put("limit.disk.stable_fill_gb_day", 0.01);
        want.put("limit.disk.projection_ok_hours", 24.0);
        want.put("limit.properties.view_distance.fine_min", 6.0);
        want.put("limit.properties.view_distance.fine_max", 10.0);
        want.put("limit.properties.view_distance.raise_max", 3.0);
        want.put("limit.properties.view_distance.lower_above", 10.0);
        want.put("limit.properties.simulation_distance.fine_min", 4.0);
        want.put("limit.properties.simulation_distance.fine_max", 8.0);
        want.put("limit.properties.simulation_distance.raise_max", 3.0);
        want.put("limit.properties.simulation_distance.lower_above", 10.0);
        want.put("limit.properties.max_tick_time.fine_min", 60000.0);
        want.put("limit.properties.compression.fine_min", 64.0);
        want.put("limit.properties.compression.fine_max", 512.0);
        want.put("limit.properties.compression.lower_above", 1024.0);
        want.put("limit.properties.entity_broadcast.fine_min", 50.0);
        want.put("limit.properties.entity_broadcast.lower_above", 100.0);
        java.util.Map<String, Double> got = new java.util.TreeMap<>();
        for (String name : want.keySet()) {
            LimitDef d = book.limitDefs().get(name);
            got.put(name, d == null ? Double.NaN : d.value());
        }
        assertEquals(want, got);
        assertEquals("RSS_HEAP_RATIO_WARN", def("limit.memory.rss_heap_ratio_warn").conf());
        assertEquals(12.0, def("limit.gc.large_heap_gb").value());
        assertEquals(16.0, def("limit.gc.zgc_min_gb").value());
    }

    /** R13 T5: the Spark cuts hold today's literals, so no output moves. */
    @Test
    void r13LimitsHoldTodaysLiterals() {
        java.util.Map<String, Double> want = new java.util.TreeMap<>();
        want.put("limit.spark.own_share_pct", 8.0);
        want.put("limit.spark.own_share_warn_pct", 15.0);
        want.put("limit.spark.tick_tps_critical", 15.0);
        want.put("limit.spark.tick_tps_warn", 18.0);
        want.put("limit.spark.tick_mspt_critical", 100.0);
        want.put("limit.spark.tick_mspt_warn", 60.0);
        want.put("limit.spark.tick_hitch_critical_ms", 1000.0);
        want.put("limit.spark.tick_hitch_warn_ms", 250.0);
        want.put("limit.spark.wait_hint_pct", 5.0);
        want.put("limit.spark.hotspot_floor_entities", 64.0);
        want.put("limit.spark.distance_margin_chunks", 8.0);
        want.put("limit.spark.distance_min_chunks", 24.0);
        want.put("limit.spark.distance_no_setting_chunks", 32.0);
        java.util.Map<String, Double> got = new java.util.TreeMap<>();
        for (String name : want.keySet()) {
            LimitDef d = book.limitDefs().get(name);
            got.put(name, d == null ? Double.NaN : d.value());
        }
        assertEquals(want, got);
    }

    private static String nameOf(String conf) {
        return book.limitDefs().entrySet().stream()
                .filter(e -> conf.equals(e.getValue().conf()))
                .map(java.util.Map.Entry::getKey)
                .findFirst().orElse("missing:" + conf);
    }

    @Test
    void confDefaultsAndRangesEqualConfKeys() {
        book.limitDefs().forEach((name, d) -> {
            if (d.conf() == null) {
                return;
            }
            ConfKey k = ConfKeys.find(d.conf()).orElseThrow(() -> new AssertionError(d.conf()));
            assertEquals(Double.parseDouble(k.defaultValue()), d.value(), name + " default");
            assertEquals(k.min(), d.min(), name + " min");
            assertEquals(k.max(), d.max(), name + " max");
        });
    }
}
