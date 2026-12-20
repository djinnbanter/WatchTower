package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver.LimitSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LimitResolverTest {

    private static Rulebook book(Map<String, LimitDef> defs, Map<String, Source> src, Map<String, List<String>> lists) {
        Map<String, Object> nums = new LinkedHashMap<>();
        defs.forEach((k, v) -> nums.put(k, v.value()));
        return new Rulebook("b", "1", List.of(), nums, lists, Map.of(), Set.of(), "", "",
                defs, src, null, null);
    }

    private static Rulebook tpsBook() {
        return book(Map.of("limit.band.tps.warn", new LimitDef(19.5, "TPS_WARN", true, 1.0, 20.0)), Map.of(), Map.of());
    }

    @Test
    void confBeatsBook() {
        LimitResolver r = new LimitResolver(tpsBook(), Map.of("TPS_WARN", "18"));
        assertEquals(18.0, r.value("limit.band.tps.warn"));
        assertEquals(LimitSource.CONF, r.source("limit.band.tps.warn"));
    }

    @Test
    void tpsWarnConfOverrideStillWins() {
        LimitResolver conf = new LimitResolver(RulebookService.builtinBook(), WatchtowerConf.parse("TPS_WARN=19.5\n"));
        assertEquals(19.5, conf.value("limit.band.tps.warn"));
        assertEquals(LimitSource.CONF, conf.source("limit.band.tps.warn"));
        LimitResolver plain = new LimitResolver(RulebookService.builtinBook(), WatchtowerConf.parse(""));
        assertEquals(18.0, plain.value("limit.band.tps.warn"));
        assertEquals(LimitSource.BUILTIN, plain.source("limit.band.tps.warn"));
    }

    @Test
    void missingKeyUsesBook() {
        LimitResolver r = new LimitResolver(tpsBook(), Map.of("OTHER", "1"));
        assertEquals(19.5, r.value("limit.band.tps.warn"));
        assertEquals(LimitSource.BUILTIN, r.source("limit.band.tps.warn"));
        assertEquals(19.5, LimitResolver.bookOnly(tpsBook()).value("limit.band.tps.warn"));
    }

    @Test
    void officialSourceIsReported() {
        Rulebook b = book(Map.of("limit.b", LimitDef.plain(20), "limit.c", LimitDef.plain(30)),
                Map.of("limit.b", Source.OFFICIAL), Map.of());
        LimitResolver r = LimitResolver.bookOnly(b);
        assertEquals(20.0, r.value("limit.b"));
        assertEquals(LimitSource.OFFICIAL, r.source("limit.b"));
        assertEquals(LimitSource.BUILTIN, r.source("limit.c"));
    }

    @Test
    void blankOrUnparseableConfIsUnset() {
        for (String v : new String[] {"", "  ", "abc", "NaN"}) {
            LimitResolver r = new LimitResolver(tpsBook(), Map.of("TPS_WARN", v));
            assertEquals(19.5, r.value("limit.band.tps.warn"), v);
            assertEquals(LimitSource.BUILTIN, r.source("limit.band.tps.warn"), v);
        }
    }

    @Test
    void confClampedLikeReportConfig() {
        Rulebook b = book(Map.of("limit.backup.stale_hours", new LimitDef(24, "BACKUP_STALE_HOURS", false, 1.0, 720.0)), Map.of(), Map.of());
        LimitResolver hi = new LimitResolver(b, Map.of("BACKUP_STALE_HOURS", "5000"));
        assertEquals(720.0, hi.value("limit.backup.stale_hours"));
        assertEquals(LimitSource.CONF, hi.source("limit.backup.stale_hours"));
        assertEquals(1.0, new LimitResolver(b, Map.of("BACKUP_STALE_HOURS", "0")).value("limit.backup.stale_hours"));
    }

    @Test
    void backupRunningAndVerifyLimitsConfBeatsBookAndClamp() {
        Rulebook b = book(Map.of(
                "limit.backup.running_max_hours", new LimitDef(12, "BACKUP_RUNNING_MAX_HOURS", true, 1.0, 720.0),
                "limit.backup.verify_warn_files", new LimitDef(50000, "BACKUP_VERIFY_WARN_FILES", true, 1000.0, 10000000.0)),
                Map.of(), Map.of());
        LimitResolver book = LimitResolver.bookOnly(b);
        assertEquals(12.0, book.value("limit.backup.running_max_hours"));
        assertEquals(50000.0, book.value("limit.backup.verify_warn_files"));
        LimitResolver r = new LimitResolver(b, Map.of("BACKUP_RUNNING_MAX_HOURS", "6", "BACKUP_VERIFY_WARN_FILES", "200000"));
        assertEquals(6.0, r.value("limit.backup.running_max_hours"));
        assertEquals(200000.0, r.value("limit.backup.verify_warn_files"));
        assertEquals(LimitSource.CONF, r.source("limit.backup.running_max_hours"));
        LimitResolver clamped = new LimitResolver(b, Map.of("BACKUP_RUNNING_MAX_HOURS", "0", "BACKUP_VERIFY_WARN_FILES", "5"));
        assertEquals(1.0, clamped.value("limit.backup.running_max_hours"));
        assertEquals(1000.0, clamped.value("limit.backup.verify_warn_files"));
    }

    @Test
    void confForLimitWithoutConfKeyIsIgnored() {
        Rulebook b = book(Map.of("limit.x", LimitDef.plain(5)), Map.of(), Map.of());
        LimitResolver r = new LimitResolver(b, Map.of("limit.x", "9", "X", "9"));
        assertEquals(5.0, r.value("limit.x"));
        assertEquals(LimitSource.BUILTIN, r.source("limit.x"));
    }

    @Test
    void unknownIsAbsent() {
        LimitResolver r = LimitResolver.bookOnly(tpsBook());
        assertTrue(Double.isNaN(r.value("limit.no.such")));
        assertEquals(LimitSource.ABSENT, r.source("limit.no.such"));
        assertTrue(r.list("list.no.such").isEmpty());
    }

    @Test
    void listCaseAndUnmodifiable() {
        Rulebook b = book(Map.of(), Map.of(), Map.of("list.mods.library", List.of("Lib_A", "lib_b")));
        LimitResolver r = LimitResolver.bookOnly(b);
        assertEquals(List.of("Lib_A", "lib_b"), r.list("list.mods.library"));
        assertThrows(UnsupportedOperationException.class, () -> r.list("list.mods.library").add("x"));
        assertThrows(UnsupportedOperationException.class, () -> r.list("list.no.such").add("x"));
    }

    @Test
    void confFromWatchtowerConf() {
        WatchtowerConf conf = WatchtowerConf.parse("TPS_WARN=17\n");
        LimitResolver r = new LimitResolver(tpsBook(), conf);
        assertEquals(17.0, r.value("limit.band.tps.warn"));
        assertEquals(LimitSource.CONF, r.source("limit.band.tps.warn"));
        assertEquals(19.5, new LimitResolver(tpsBook(), WatchtowerConf.empty()).value("limit.band.tps.warn"));
    }

    @Test
    void crossedBandsNamesInvertedTpsPair() {
        Rulebook b = book(Map.of(
                "limit.band.tps.warn", new LimitDef(19.5, "TPS_WARN", true, 1.0, 20.0),
                "limit.band.tps.danger", LimitDef.plain(18),
                "limit.band.mspt.warn", LimitDef.plain(40),
                "limit.band.mspt.danger", new LimitDef(50, "MSPT_WARN", true, 1.0, 500.0)), Map.of(), Map.of());
        assertTrue(LimitResolver.bookOnly(b).crossedBands().isEmpty());
        List<String> c = new LimitResolver(b, Map.of("TPS_WARN", "17")).crossedBands();
        assertEquals(List.of("The TPS warning level (17) is not above the danger level (18). TPS_WARN in watchtower.conf sets the warning level. WatchTower keeps your numbers."), c);
        assertEquals(17.0, new LimitResolver(b, Map.of("TPS_WARN", "17")).value("limit.band.tps.warn"));
        List<String> m = new LimitResolver(b, Map.of("MSPT_WARN", "30")).crossedBands();
        assertEquals(1, m.size());
        assertEquals("The MSPT warning level (40) is not below the danger level (30). MSPT_WARN in watchtower.conf sets the danger level. WatchTower keeps your numbers.", m.get(0));
        assertEquals(1, new LimitResolver(b, Map.of("MSPT_WARN", "40")).crossedBands().size());
        assertEquals(1, new LimitResolver(b, Map.of("TPS_WARN", "18")).crossedBands().size());
    }

    @Test
    void crossedBandsSaysDiskWarnPctSetsTheDangerLevel() {
        Rulebook b = book(Map.of(
                "limit.band.disk_pct.warn", LimitDef.plain(75),
                "limit.band.disk_pct.danger", new LimitDef(85, "DISK_WARN_PCT", true, 50.0, 99.0)), Map.of(), Map.of());
        assertEquals(List.of("The disk warning level (75) is not below the danger level (70). "
                + "DISK_WARN_PCT in watchtower.conf sets the danger level. WatchTower keeps your numbers."),
                new LimitResolver(b, Map.of("DISK_WARN_PCT", "70")).crossedBands());
    }

    @Test
    void intKeyRejectsDecimalLikeWatchtowerConf() {
        Rulebook b = book(Map.of("limit.backup.stale_hours", new LimitDef(24, "BACKUP_STALE_HOURS", false, 1.0, 720.0)), Map.of(), Map.of());
        LimitResolver r = new LimitResolver(b, Map.of("BACKUP_STALE_HOURS", "24.5"));
        assertEquals(24.0, r.value("limit.backup.stale_hours"));
        assertEquals(LimitSource.BUILTIN, r.source("limit.backup.stale_hours"));
    }

    @Test
    void otherBandsCrossAndNameTheirBand() {
        Map<String, LimitDef> defs = new LinkedHashMap<>();
        String[][] rows = {{"heap_pct", "heap", "85", "90"}, {"cpu_pct", "CPU", "70", "85"},
                {"disk_pct", "disk", "75", "85"}, {"thermal_c", "thermal", "70", "85"}};
        for (String[] r : rows) {
            defs.put("limit.band." + r[0] + ".warn", new LimitDef(Double.parseDouble(r[2]), "W_" + r[0], false, null, null));
            defs.put("limit.band." + r[0] + ".danger", LimitDef.plain(Double.parseDouble(r[3])));
        }
        Rulebook b = book(defs, Map.of(), Map.of());
        assertTrue(LimitResolver.bookOnly(b).crossedBands().isEmpty());
        for (String[] r : rows) {
            List<String> c = new LimitResolver(b, Map.of("W_" + r[0], r[3])).crossedBands();
            assertEquals(1, c.size(), r[0]);
            assertEquals("The " + r[1] + " warning level (" + r[3] + ") is not below the danger level (" + r[3]
                    + "). W_" + r[0] + " in watchtower.conf sets the warning level. WatchTower keeps your numbers.", c.get(0));
        }
    }

    @Test
    void confMapChangedAfterConstructionDoesNotChangeResolver() {
        Map<String, String> m = new java.util.HashMap<>();
        m.put("TPS_WARN", "18");
        LimitResolver r = new LimitResolver(tpsBook(), m);
        m.put("TPS_WARN", "10");
        m.remove("TPS_WARN");
        assertEquals(18.0, r.value("limit.band.tps.warn"));
        assertEquals(LimitSource.CONF, r.source("limit.band.tps.warn"));
    }
}
