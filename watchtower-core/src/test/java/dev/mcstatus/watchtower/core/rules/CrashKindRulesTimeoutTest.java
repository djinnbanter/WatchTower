package dev.mcstatus.watchtower.core.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.analyze.FactsBuilder;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.findings.FactSet;
import dev.mcstatus.watchtower.core.findings.Findings;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RunLimits;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The static kind path (ops-cache scan, narrator, DR command line) keeps one built-in registry for the life of the
 * JVM. A kind rule that hits the regex time limit three times is paused and comes back on its own. The path keeps
 * the same registry (a reload would reset the count) and says the pause once in the log.
 */
class CrashKindRulesTimeoutTest {

    private static final String MIXIN = "org.spongepowered.asm.mixin.transformer.throwables.MixinInitialisationError: "
            + "Error initialising mixin config foo.mixins.json";

    @AfterEach
    void reset() {
        CrashKindRules.useBuiltinForTest(null);
    }

    @Test
    void aPausedKindRuleIsNotReloadedAndIsSaidOnce() {
        CrashRuleRegistry reg = CrashRuleRegistry.load(null, true);
        CrashKindRules.useBuiltinForTest(reg);
        JsonObject crash = new JsonObject();
        crash.addProperty("description", "Mod loading failed");
        crash.addProperty("exception", MIXIN);
        CrashClassifier.Sensed sensed = CrashClassifier.sense(crash, CrashClassifier.ClassifyContext.empty());
        assertEquals("crash.mod.load-mixin", CrashKindRules.classifyRuled(crash, null, sensed).ruleId());

        // Three regex time-outs on the very rule object the kept registry runs switch it off.
        Rulebook live = reg.engine().current();
        Rule mixin = live.rules().stream().filter(r -> r.id().equals("crash.mod.load-mixin")).findFirst().orElseThrow();
        Rulebook one = new Rulebook(live.id(), live.version(), List.of(mixin), live.limits(), live.lists(), live.text(),
                live.factsRead());
        CrashRuleEvaluator.EvalContext ctx = CrashRuleEvaluator.EvalContext.of(crash, null, null, null, null, null,
                null, sensed);
        // A long crash the rule does not match, so its regex runs to the end of the text and the clock runs out.
        JsonObject longCrash = new JsonObject();
        longCrash.addProperty("description", "a".repeat(5000) + "!");
        longCrash.addProperty("log_excerpt", "a".repeat(5000) + "!");
        Facts facts = FactsBuilder.crashFacts(CrashRuleEvaluator.EvalContext.of(longCrash, null, null, null, null, null,
                null, CrashClassifier.sense(longCrash, CrashClassifier.ClassifyContext.empty())));
        RunLimits tight = new RunLimits(Duration.ofMillis(1), Duration.ofSeconds(5), 262_144);
        // One clock base (D2): the pause end is in these nanos and the registry reads the live clock.
        long[] now = {System.nanoTime()};
        LongSupplier jumping = () -> now[0] += 1_000_000L;
        Findings slow = new Findings(new RulebookService(one, tight), jumping);
        List<String> reasons = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            slow.evaluate(FactSet.crashes(new ServerScope("", ""), List.of(facts))).skipped()
                    .forEach(s -> reasons.add(s.reason()));
        }
        assertEquals(List.of("timeout", "timeout", "timeout"), reasons);
        assertTrue(CrashRuleEvaluator.runEngine(reg, ctx, null).ruleSwitchedOff(), "the rule is paused now");

        List<LogRecord> warnings = new ArrayList<>();
        Logger log = Logger.getLogger(CrashRuleEvaluator.class.getName());
        Handler h = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getLevel().intValue() >= Level.WARNING.intValue()
                        && r.getMessage().contains("is paused")) {
                    warnings.add(r);
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        log.addHandler(h);
        try {
            for (int i = 0; i < 2; i++) {
                CrashKindRules.Ruled ruled = CrashKindRules.classifyRuled(crash, null, sensed);
                assertNotEquals("crash.mod.load-mixin", ruled == null ? null : ruled.ruleId(),
                        "the paused rule does not decide the kind");
            }
        } finally {
            log.removeHandler(h);
        }
        assertEquals(1, warnings.size(), "one warning for the pause");
        assertSame(reg, CrashKindRules.builtinNowForTest(), "the registry is not loaded again");
    }
}
