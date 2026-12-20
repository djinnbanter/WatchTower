package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RulebookSourcesLimitsTest {

    private static final String DISK = "limit.band.disk_pct.danger";

    private static Rulebook book(Map<String, Object> limits, Map<String, List<String>> lists,
                                 Map<String, String> text) {
        return new Rulebook("b", "1", List.of(), limits, lists, text, Set.of());
    }

    private static Rulebook limitBook(double v) {
        return book(Map.of(DISK, v), Map.of(), Map.of());
    }

    private static Rulebook merge(Rulebook b, Rulebook o) {
        return RulebookSources.merge(b, o, Switches.none());
    }

    @Test
    void officialBeatsBuiltinByName() {
        Rulebook m = merge(limitBook(85), limitBook(80));
        assertEquals(80.0, m.limitDefs().get(DISK).value());
        assertEquals(Source.OFFICIAL, m.limitSources().get(DISK));
    }

    private static Rulebook metaBook(double v) {
        return new Rulebook("b", "1", List.of(), Map.of(DISK, v), Map.of(), Map.of(), Set.of(), "", "",
                Map.of(DISK, new LimitDef(v, "DISK_DANGER_PCT", true, 1.0, 99.0)), null, null, null);
    }

    @Test
    void entryWithMetaReplacesWholeEntry() {
        Rulebook l = new Rulebook("b", "1", List.of(), Map.of(DISK, 90), Map.of(), Map.of(), Set.of(), "", "",
                Map.of(DISK, new LimitDef(90, "OTHER_KEY", false, 5.0, null)), null, null, null);
        Rulebook m = merge(metaBook(85), l);
        assertEquals("OTHER_KEY", m.limitDefs().get(DISK).conf());
        assertEquals(false, m.limitDefs().get(DISK).display());
        assertNull(m.limitDefs().get(DISK).max());
        assertEquals(Source.OFFICIAL, m.limitSources().get(DISK));
    }

    @Test
    void numberOnlyEntryKeepsEarlierMetaAndTakesNewValue() {
        Rulebook m = merge(metaBook(85), limitBook(90));
        LimitDef d = m.limitDefs().get(DISK);
        assertEquals(90.0, d.value());
        assertEquals("DISK_DANGER_PCT", d.conf());
        assertEquals(true, d.display());
        assertEquals(1.0, d.min());
        assertEquals(99.0, d.max());
        assertEquals(90.0, ((Number) m.limits().get(DISK)).doubleValue());
        assertEquals(Source.OFFICIAL, m.limitSources().get(DISK));
    }

    @Test
    void numberOnlyEntryOutOfKeptRangeKeepsEarlierValue() {
        Rulebook m = merge(metaBook(85), limitBook(500));
        assertEquals(85.0, m.limitDefs().get(DISK).value());
        assertEquals(85.0, ((Number) m.limits().get(DISK)).doubleValue());
        assertEquals(Source.BUILTIN, m.limitSources().get(DISK));
    }

    @Test
    void officialNumberOnlyTpsWarnStillLosesToConf() {
        String tps = "limit.band.tps.warn";
        Rulebook b = new Rulebook("b", "1", List.of(), Map.of(tps, 19.5), Map.of(), Map.of(), Set.of(), "", "",
                Map.of(tps, new LimitDef(19.5, "TPS_WARN", true, 1.0, 20.0)), null, null, null);
        Rulebook o = book(Map.of(tps, 19), Map.of(), Map.of());
        Rulebook m = merge(b, o);
        LimitResolver r = new LimitResolver(m, Map.of("TPS_WARN", "18"));
        assertEquals(18.0, r.value(tps));
        assertEquals(LimitResolver.LimitSource.CONF, r.source(tps));
        assertEquals(19.0, LimitResolver.bookOnly(m).value(tps));
        assertEquals(true, m.limitDefs().get(tps).display());
    }

    @Test
    void officialListReplacesWholeList() {
        Rulebook b = book(Map.of(), Map.of("list.mods.library", List.of("a", "b")), Map.of());
        Rulebook l = book(Map.of(), Map.of("list.mods.library", List.of("c")), Map.of());
        Rulebook m = merge(b, l);
        assertEquals(List.of("c"), m.lists().get("list.mods.library"));
        assertEquals(Source.OFFICIAL, m.listSources().get("list.mods.library"));
    }

    @Test
    void officialListAndTextBeatBuiltin() {
        Rulebook b = book(Map.of(), Map.of("list.a", List.of("a")), Map.of("t.a", "x"));
        Rulebook o = book(Map.of(), Map.of("list.a", List.of("z")), Map.of("t.a", "y"));
        Rulebook m = merge(b, o);
        assertEquals(List.of("z"), m.lists().get("list.a"));
        assertEquals(Source.OFFICIAL, m.listSources().get("list.a"));
        assertEquals("y", m.text().get("t.a"));
        assertEquals(Source.OFFICIAL, m.textSources().get("t.a"));
    }

    @Test
    void untouchedEntryStaysBuiltin() {
        Map<String, Object> bl = new LinkedHashMap<>();
        bl.put(DISK, 85);
        bl.put("limit.other", 5);
        Rulebook b = book(bl, Map.of("list.a", List.of("q")), Map.of("t.a", "words"));
        Rulebook m = merge(b, limitBook(80));
        assertEquals(Source.OFFICIAL, m.limitSources().get(DISK));
        assertEquals(Source.BUILTIN, m.limitSources().get("limit.other"));
        assertEquals(5.0, m.limitDefs().get("limit.other").value());
        assertEquals(Source.BUILTIN, m.listSources().get("list.a"));
        assertEquals(Source.BUILTIN, m.textSources().get("t.a"));
    }

    @Test
    void sevenAndNineArgConstructorsFillDefsAndBuiltinSources() {
        Rulebook r7 = limitBook(85);
        assertEquals(85.0, r7.limitDefs().get(DISK).value());
        assertEquals(Source.BUILTIN, r7.limitSources().get(DISK));
        Rulebook r9 = new Rulebook("b", "1", List.of(), Map.of(DISK, 85L), Map.of(), Map.of(), Set.of(), "1", "2");
        assertEquals(85.0, r9.limitDefs().get(DISK).value());
        assertEquals(Source.BUILTIN, r9.limitSources().get(DISK));
    }
}
