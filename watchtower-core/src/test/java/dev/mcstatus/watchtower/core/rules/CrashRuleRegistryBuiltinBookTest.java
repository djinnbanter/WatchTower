package dev.mcstatus.watchtower.core.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.rulebook.Diagnostic;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.RuleRunner;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RunLimits;
import dev.mcstatus.watchtower.core.rulebook.RunResult;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What the crash-rule registry does with the built-in rulebook: report a bad one, reset time-outs on reload. */
class CrashRuleRegistryBuiltinBookTest {

    @TempDir
    Path dir;

    private static final String SLOW_BUNDLE = """
            {"id":"t","version":"1","limits":{},"lists":{},"text":{},
             "facts":[{"name":"crash.text.combined","type":"STRING","unit":"","drComputable":true}],
             "rules":[{"file":"rules/crash/test/slow.yaml","rule":{
               "id":"crash.test.slow","shows_on":"crashes","priority":50,
               "applies_to":{"minecraft":["all versions"],"loader":["all loaders"]},
               "when":{"fact":"crash.text.combined","regex":"(a+)+$"},
               "result":{"type":"TEST","confidence":"high"},
               "text":{"title":"T","summary":"S"}}}]}
            """;

    private static byte[] gzip(String s) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bo)) {
            gz.write(s.getBytes(StandardCharsets.UTF_8));
        }
        return bo.toByteArray();
    }

    private static RulebookService slowService() throws IOException {
        LoadResult r = RulebookLoader.loadBundle(new ByteArrayInputStream(gzip(SLOW_BUNDLE)), Source.BUILTIN);
        assertEquals(List.of(), r.diagnostics());
        assertEquals(1, r.book().rules().size());
        return new RulebookService(r.book());
    }

    @Test
    void missingBuiltinBundleIsAWarningInTheRegistry() {
        RulebookService missing = RulebookService.loadBuiltin(() -> null);
        CrashRuleRegistry reg = CrashRuleRegistry.load(dir, true, missing);
        assertTrue(reg.warnings().stream().anyMatch(w -> w.startsWith("The built-in rulebook could not be read: ")
                && w.endsWith("Built-in crash rules are off.")), reg.warnings().toString());
    }

    @Test
    void aTimedOutRuleStaysPausedAfterAReload() throws Exception {
        RulebookService builtin = slowService();
        Facts facts = Facts.builder(FactCatalogue.builtin())
                .put("crash.text.combined", "a".repeat(5000) + "!")
                .scope(new ServerScope("1.21.1", "neoforge")).build();
        RunLimits tight = new RunLimits(Duration.ofMillis(1), Duration.ofSeconds(5), 262_144);
        AtomicLong now = new AtomicLong();
        LongSupplier stepping = () -> now.getAndAdd(1_000_000L);

        CrashRuleRegistry first = CrashRuleRegistry.load(dir, true, builtin);
        for (int i = 1; i <= 3; i++) {
            RunResult r = RuleRunner.run(first.engine().current(), facts, tight, stepping);
            assertTrue(r.skipped().get(0).message().contains("TIMEOUT"), "run " + i);
        }
        RunResult off = RuleRunner.run(first.engine().current(), facts, tight, stepping);
        assertEquals(List.of(), off.skipped(), "after three strikes the rule is switched off");

        // Ruling Q1(b): a reload of the same rule from the same service keeps the rule object and its pause.
        CrashRuleRegistry second = CrashRuleRegistry.load(dir, true, builtin);
        assertSame(first.engine().current().rules().get(0), second.engine().current().rules().get(0),
                "the reload keeps the rule object");
        RunResult still = RuleRunner.run(second.engine().current(), facts, tight, stepping);
        assertEquals(List.of(), still.skipped(), "after a reload the same rule stays paused");

        // Another service (a new process or a throwaway pipeline) starts clean, even with the same book.
        CrashRuleRegistry fresh = CrashRuleRegistry.load(dir, true, slowService());
        RunResult again = RuleRunner.run(fresh.engine().current(), facts, tight, stepping);
        assertFalse(again.skipped().isEmpty(), "a new book runs the rule again");
        assertEquals(Diagnostic.Level.WARNING, again.skipped().get(0).level());
        assertTrue(again.skipped().get(0).message().contains("TIMEOUT"));
    }
}
