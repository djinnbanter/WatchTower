package dev.mcstatus.watchtower.core.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RebuildInputs;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookSources;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Crash rules read their limits the way every other rule does: a value in watchtower.conf beats the book
 * (tidy-up item :346). The registry's own engine follows the conf the live service was given by
 * {@link RulebookService#useConf}.
 */
class CrashRuleRegistryConfLimitTest {

    private static final String ID = "crash.example.conflimit";
    private static final String LIMIT = "limit.band.tps.warn";

    @TempDir
    Path server;

    @AfterEach
    void unbind() {
        StateStores.unbind(WatchtowerFiles.state(server));
    }

    /** An official crash rule that fires when the watchdog tick reaches the TPS warn limit (18 in the book). */
    private void writeLimitRule() throws Exception {
        String json = """
                {"id":"test","version":"2","limits":{},"lists":{},"text":{},
                 "rules":[{"file":"rules/crash/example/conflimit.yaml","rule":{
                   "id":"%s","shows_on":"crashes","priority":100,
                   "applies_to":{"minecraft":["all versions"],"loader":["all loaders"]},
                   "when":{"fact":"crash.watchdog_tick_ms","at_least":{"limit":"%s"}},
                   "result":{"type":"example_kind","confidence":"high"},
                   "text":{"title":"Conf limit rule","summary":"An official rule on a limit."}}}]}
                """.formatted(ID, LIMIT);
        Path f = server.resolve("watchtower/rulebook/current/rulebook.json.gz");
        Files.createDirectories(f.getParent());
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bo)) {
            gz.write(json.getBytes(StandardCharsets.UTF_8));
        }
        Files.write(f, bo.toByteArray());
    }

    private RulebookService runtimeService() throws Exception {
        try (InputStream in = RulebookService.builtinResourceStream()) {
            Rulebook merged = RulebookSources.rebuild(server, in, StateStores.at(WatchtowerFiles.state(server)),
                    RebuildInputs.defaults());
            return new RulebookService(merged);
        }
    }

    private static boolean fires(CrashRuleRegistry reg, double tickMs) {
        Facts facts = Facts.builder(reg.engine().current().facts()).put("crash.watchdog_tick_ms", tickMs).build();
        return reg.engine().run(facts).findings().stream().anyMatch(f -> f.ruleId().equals(ID));
    }

    @Test
    void confValueBeatsTheBookValue() throws Exception {
        writeLimitRule();
        RulebookService live = runtimeService();
        assertTrue(live.current().rules().stream().anyMatch(r -> r.id().equals(ID)),
                () -> "the official rule loaded: " + RulebookSources.load(server, null).official().diagnostics());
        assertEquals(18.0, live.limitResolver().value(LIMIT), "book value");
        live.useConf(WatchtowerConf.parse("TPS_WARN=12\n"));

        CrashRuleRegistry reg = CrashRuleRegistry.load(server, true, live);

        LimitResolver crash = reg.engine().limitResolver();
        assertEquals(12.0, crash.value(LIMIT), "the crash engine reads the conf value");
        assertEquals(LimitResolver.LimitSource.CONF, crash.source(LIMIT));
        assertTrue(crash.confRead());
        assertTrue(fires(reg, 15), "15 ms reaches the conf limit 12");
        assertFalse(fires(reg, 10), "10 ms stays under the conf limit 12");
    }

    @Test
    void withNoConfTheBookValueHolds() throws Exception {
        writeLimitRule();
        RulebookService live = runtimeService();

        CrashRuleRegistry reg = CrashRuleRegistry.load(server, true, live);

        LimitResolver crash = reg.engine().limitResolver();
        assertEquals(18.0, crash.value(LIMIT));
        assertFalse(crash.confRead(), "no conf given yet, so the crash engine has not read one either");
        assertFalse(fires(reg, 15), "15 ms stays under the book limit 18");
        assertTrue(fires(reg, 20));
    }

    @Test
    void aConfChangeReachesTheNextLoad() throws Exception {
        writeLimitRule();
        RulebookService live = runtimeService();
        live.useConf(WatchtowerConf.parse("TPS_WARN=12\n"));
        assertEquals(12.0, CrashRuleRegistry.load(server, true, live).engine().limitResolver().value(LIMIT));

        live.useConf(WatchtowerConf.parse("TPS_WARN=15\n"));
        CrashRuleRegistry reg = CrashRuleRegistry.load(server, true, live);

        assertEquals(15.0, reg.engine().limitResolver().value(LIMIT), "the next load reads the new conf");
        assertFalse(fires(reg, 13), "13 ms stays under the new conf limit 15");
        assertTrue(fires(reg, 15));
    }

    @Test
    void aConfValuePastTheMaxIsClamped() throws Exception {
        writeLimitRule();
        RulebookService live = runtimeService();
        live.useConf(WatchtowerConf.parse("TPS_WARN=50\n"));

        CrashRuleRegistry reg = CrashRuleRegistry.load(server, true, live);

        LimitResolver crash = reg.engine().limitResolver();
        assertEquals(20.0, crash.value(LIMIT), "max 20 in bands.yaml");
        assertEquals(LimitResolver.LimitSource.CONF, crash.source(LIMIT));
        assertFalse(fires(reg, 19));
        assertTrue(fires(reg, 20));
    }
}
