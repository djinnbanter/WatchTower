package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RuleRunnerLimitTest {

    /** A swap installs its book as the live text; give the next test the built-in text again. */
    @AfterEach
    void resetLiveText() {
        RulebookText.install(null);
    }

    @TempDir
    Path root;

    private static final LongSupplier ZERO = () -> 0L;

    private Rulebook book(String operand) throws Exception {
        String yaml = "id: issue.lim.disk\nshows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\nwhen: { fact: system.disk_use_pct, at_least: " + operand + " }\n"
                + "result: { severity: warning }\ntext: { title: T, summary: S }\n";
        Path p = root.resolve("rules/issue/lim/disk.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, yaml, StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(root, Source.OFFICIAL, RulebookLoader.TestHook.NONE);
        assertEquals(List.of(), r.diagnostics());
        LimitDef def = new LimitDef(85, "DISK_WARN_PCT", true, 50.0, 99.0);
        return new Rulebook("b", "1", r.book().rules(), Map.of("limit.band.disk_pct.danger", 85L), Map.of(),
                Map.of(), r.book().factsRead(), "", "", Map.of("limit.band.disk_pct.danger", def), null, null, null);
    }

    private static Facts disk(double pct) {
        return Facts.builder(FactCatalogue.builtin()).put("system.disk_use_pct", pct)
                .scope(new ServerScope("1.21.1", "neoforge")).build();
    }

    private static final RunLimits LIMITS = RulebookService.DEFAULT_LIMITS;

    @Test
    void confReachesRuleLeaf() throws Exception {
        Rulebook b = book("{ limit: limit.band.disk_pct.danger }");
        assertEquals(1, RuleRunner.run(b, disk(90), LIMITS, LimitResolver.bookOnly(b), ZERO).findings().size());
        LimitResolver withConf = new LimitResolver(b, Map.of("DISK_WARN_PCT", "95"));
        assertEquals(0, RuleRunner.run(b, disk(90), LIMITS, withConf, ZERO).findings().size());
    }

    @Test
    void timesUsesResolvedValue() throws Exception {
        Rulebook b = book("{ limit: limit.band.disk_pct.danger, times: 0.5 }");
        LimitResolver withConf = new LimitResolver(b, Map.of("DISK_WARN_PCT", "80"));
        assertEquals(0, RuleRunner.run(b, disk(39), LIMITS, withConf, ZERO).findings().size());
        assertEquals(1, RuleRunner.run(b, disk(41), LIMITS, withConf, ZERO).findings().size());
        // book alone would compare against 42.5
        assertEquals(0, RuleRunner.run(b, disk(41), LIMITS, LimitResolver.bookOnly(b), ZERO).findings().size());
    }

    @Test
    void oldRunUsesBook() throws Exception {
        Rulebook b = book("{ limit: limit.band.disk_pct.danger }");
        assertEquals(RuleRunner.run(b, disk(90), LIMITS, LimitResolver.bookOnly(b), ZERO).findings().size(),
                RuleRunner.run(b, disk(90), LIMITS, ZERO).findings().size());
        assertEquals(0, RuleRunner.run(b, disk(80), LIMITS, ZERO).findings().size());
    }

    @Test
    void serviceUsesConf() throws Exception {
        Rulebook b = book("{ limit: limit.band.disk_pct.danger }");
        RulebookService s = new RulebookService(b);
        assertEquals(1, s.run(disk(90)).findings().size());
        s.useConf(WatchtowerConf.parse("DISK_WARN_PCT=95\n"));
        assertEquals(0, s.run(disk(90)).findings().size());
        s.swap(b);
        assertEquals(0, s.run(disk(90)).findings().size());
        s.useConf(null);
        assertEquals(1, s.run(disk(90)).findings().size());
    }
}
