package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

class RulebookConfLinkTest {

    @TempDir
    Path dir;

    private static Logger recording(List<String> warns) {
        return (Logger) Proxy.newProxyInstance(Logger.class.getClassLoader(), new Class<?>[] {Logger.class},
                (p, m, a) -> {
                    if (m.getName().equals("warn") && a != null && a.length == 1 && a[0] instanceof String s) {
                        warns.add(s);
                    }
                    return null;
                });
    }

    @Test
    void confChangesReachTheServiceAndCrossedBandsLogOnce() throws Exception {
        WatchtowerConfStore store = new WatchtowerConfStore(dir.resolve("watchtower.conf"), Clock.systemUTC());
        RulebookService service = RulebookService.builtin();
        List<String> warns = new ArrayList<>();
        RulebookConfLink.wire(service, store, recording(warns));
        assertEquals(85.0, service.limitResolver().value("limit.band.disk_pct.danger"));

        store.update(t -> "DISK_WARN_PCT=70\n");
        assertEquals(70.0, service.limitResolver().value("limit.band.disk_pct.danger"));
        assertEquals(1, warns.size());

        store.update(t -> "DISK_WARN_PCT=70\nLOG_STALE_MINUTES=20\n");
        assertEquals(1, warns.size());

        store.update(t -> "DISK_WARN_PCT=60\n");
        assertEquals(2, warns.size());

        store.update(t -> "");
        assertEquals(85.0, service.limitResolver().value("limit.band.disk_pct.danger"));
        assertEquals(2, warns.size());
    }

    @Test
    void bookSwapThatCrossesBandsLogsOnce() throws Exception {
        WatchtowerConfStore store = new WatchtowerConfStore(dir.resolve("watchtower.conf"), Clock.systemUTC());
        RulebookService service = RulebookService.builtin();
        List<String> warns = new ArrayList<>();
        RulebookConfLink.wire(service, store, recording(warns));
        var cur = service.current();
        var limits = new java.util.LinkedHashMap<>(cur.limits());
        limits.put("limit.band.disk_pct.warn", 90L);
        var defs = new java.util.LinkedHashMap<>(cur.limitDefs());
        defs.put("limit.band.disk_pct.warn", dev.mcstatus.watchtower.core.rulebook.LimitDef.plain(90));
        var crossed = new dev.mcstatus.watchtower.core.rulebook.Rulebook(cur.id(), cur.version(), cur.rules(), limits,
                cur.lists(), cur.text(), cur.factsRead(), "", "", defs, null, null, null);
        service.swap(crossed);
        assertEquals(1, warns.size());
        service.swap(crossed);
        assertEquals(1, warns.size());
    }

    private static List<String> groupOffIds(dev.mcstatus.watchtower.core.findings.Findings f) {
        var scope = new dev.mcstatus.watchtower.core.rulebook.ServerScope("1.21.1", "neoforge");
        var facts = dev.mcstatus.watchtower.core.rulebook.Facts.builder(
                dev.mcstatus.watchtower.core.rulebook.FactCatalogue.builtin()).scope(scope).build();
        return f.evaluate(dev.mcstatus.watchtower.core.findings.FactSet.issues(scope, facts)).skipped().stream()
                .filter(s -> dev.mcstatus.watchtower.core.findings.SkippedRule.GROUP_OFF.equals(s.reason()))
                .map(s -> s.ruleId())
                .toList();
    }

    @Test
    void handEditAppliesNextScan() throws Exception {
        java.nio.file.Path conf = dir.resolve("watchtower.conf");
        WatchtowerConfStore store = new WatchtowerConfStore(conf, Clock.systemUTC());
        RulebookService service = RulebookService.builtin();
        RulebookConfLink.wire(service, store, recording(new ArrayList<>()));
        var findings = new dev.mcstatus.watchtower.core.findings.Findings(service, System::nanoTime);
        assertEquals(List.of(), groupOffIds(findings));

        java.nio.file.Files.writeString(conf, "WORLD_PRESSURE_ENABLED=false\n");
        store.currentFresh();
        List<String> off = groupOffIds(findings);
        org.junit.jupiter.api.Assertions.assertFalse(off.isEmpty(), "the hand edit reaches the next scan");
        org.junit.jupiter.api.Assertions.assertTrue(off.stream().allMatch(id -> id.startsWith("issue.world.")), off.toString());
        org.junit.jupiter.api.Assertions.assertFalse(off.contains("issue.world.risk-disabled"),
                "risk-disabled has its own group (WORLD_RISK_ENABLED)");

        java.nio.file.Files.writeString(conf, "WORLD_PRESSURE_ENABLED=true\n");
        store.currentFresh();
        assertEquals(List.of(), groupOffIds(findings));
    }
}
