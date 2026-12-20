package dev.mcstatus.watchtower.core.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.analyze.FactsBuilder;
import dev.mcstatus.watchtower.core.findings.FactSet;
import dev.mcstatus.watchtower.core.findings.Findings;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RuleRunner;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulePauses;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RunLimits;
import dev.mcstatus.watchtower.core.rulebook.RunResult;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Maintainer ruling Q1(b), R57 T9b: a crash rule keeps its strikes and pause when the crash rules are loaded
 * again, keyed by engine id and the SHA-256 of the rule's source (the built-in book version for built-in rules).
 * A changed rule starts clean, and a rule the load no longer has is dropped.
 */
class CrashRuleRegistryPauseCarryTest {

    private static final String A = "crash.test.slow-a";
    private static final String B = "crash.test.slow-b";

    private static final String REGEX_B = "(a+)+x$";

    @TempDir
    Path temp;

    private RulebookService service;

    @BeforeEach
    void setUp() {
        CrashRuleRegistry.forgetCarryForTest();
        service = RulebookService.builtin();
    }

    @AfterEach
    void tearDown() {
        // Nothing this class paused stays held, so the weak strike map lets it go.
        CrashRuleRegistry.forgetCarryForTest();
    }

    /** Puts a book with the slow rules into the service; {@code regexA} is the text of rule A's pattern. */
    private void writePack(String regexA, boolean withB) throws Exception {
        service.swap(slowBook(regexA, withB));
    }

    private static Rulebook slowBook(String regexA, boolean withB) throws Exception {
        String ruleB = withB ? ",\n" + ruleJson(B, 90, REGEX_B) : "";
        String json = """
                {"id":"t","version":"1","limits":{},"lists":{},"text":{},
                 "facts":[{"name":"crash.text.combined","type":"STRING","unit":"","drComputable":true}],
                 "rules":[%s%s]}
                """.formatted(ruleJson(A, 100, regexA), ruleB);
        return bookOf(json);
    }

    private static String ruleJson(String id, int priority, String regex) {
        return """
                {"file":"rules/%s.yaml","rule":{
                   "id":"%s","shows_on":"crashes","priority":%d,
                   "applies_to":{"minecraft":["all versions"],"loader":["all loaders"]},
                   "when":{"fact":"crash.text.combined","regex":"%s"},
                   "result":{"type":"TEST","confidence":"high"},
                   "text":{"title":"T","summary":"S"}}}""".formatted(id.replace('.', '/'), id, priority,
                regex.replace("\\", "\\\\"));
    }

    private static Rulebook bookOf(String json) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bo)) {
            gz.write(json.getBytes(StandardCharsets.UTF_8));
        }
        LoadResult r = RulebookLoader.loadBundle(new ByteArrayInputStream(bo.toByteArray()), Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        return r.book();
    }

    private CrashRuleRegistry load() {
        return CrashRuleRegistry.load(temp, true, service);
    }

    private static Rule ruleOf(CrashRuleRegistry reg, String id) {
        return reg.engine().current().rules().stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow();
    }

    private static Facts facts(String description) {
        JsonObject crash = new JsonObject();
        crash.addProperty("description", description);
        crash.addProperty("log_excerpt", description);
        return FactsBuilder.crashFacts(CrashRuleEvaluator.EvalContext.of(crash, null, null, null, null, null, null,
                CrashClassifier.sense(crash, CrashClassifier.ClassifyContext.empty())));
    }

    /**
     * Three regex time-outs on the very Rule object, on a stepped clock seeded from the live one (D2), started
     * {@code minutesAgo} minutes and 30 seconds back, so about {@code 60 - minutesAgo} minutes are left.
     */
    private static void pause(CrashRuleRegistry reg, Rule rule, long minutesAgo) {
        assertEquals(List.of("timeout", "timeout", "timeout"), scan(reg, rule, minutesAgo),
                "three time-outs pause " + rule.id());
    }

    /** Three tight-limit runs of {@code rule} on a long crash; returns the skip reasons. */
    private static List<String> scan(CrashRuleRegistry reg, Rule rule, long minutesAgo) {
        Rulebook live = reg.engine().current();
        Rulebook one = new Rulebook(live.id(), live.version(), List.of(rule), live.limits(), live.lists(),
                live.text(), live.factsRead());
        RunLimits tight = new RunLimits(Duration.ofMillis(1), Duration.ofSeconds(5), 262_144);
        AtomicLong now = new AtomicLong(System.nanoTime() - TimeUnit.MINUTES.toNanos(minutesAgo)
                - TimeUnit.SECONDS.toNanos(30));
        Findings slow = new Findings(new RulebookService(one, tight), () -> now.addAndGet(1_000_000L));
        Facts longCrash = facts("a".repeat(5000) + "!");
        List<String> reasons = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            slow.evaluate(FactSet.crashes(new ServerScope("", ""), List.of(longCrash))).skipped()
                    .forEach(s -> reasons.add(s.reason()));
        }
        return reasons;
    }

    /** True when the registry's own run skips {@code id} because it is paused. */
    private static boolean pausedOn(CrashRuleRegistry reg, String id) {
        return reg.findings().evaluate(FactSet.crashes(new ServerScope("", ""), List.of(facts("Mod loading aaa!"))))
                .skipped().stream().anyMatch(s -> s.ruleId().equals(id) && s.reason().equals("switched_off"));
    }

    private static void gc(WeakReference<?> ref) {
        for (int i = 0; i < 50 && (ref == null || ref.get() != null); i++) {
            System.gc();
        }
    }

    @Test
    void theSameRuleReloadedIsStillPausedWithTheSameMinutesLeft() throws Exception {
        writePack("(a+)+$", true);
        CrashRuleRegistry first = load();
        Rule a = ruleOf(first, A);
        pause(first, a, 23);
        assertEquals(37L, RulePauses.now().get(A), "about 37 minutes left before the reload");

        CrashRuleRegistry second = load();
        assertSame(a, ruleOf(second, A), "the reload keeps the rule object, so its state");
        assertTrue(pausedOn(second, A), "the reloaded registry skips the paused rule");
        assertEquals(37L, RulePauses.now().get(A), "the same minutes left after the reload");
    }

    @Test
    void theCarriedStateSurvivesGc() throws Exception {
        writePack("(a+)+$", true);
        CrashRuleRegistry first = load();
        pause(first, ruleOf(first, A), 23);
        first = null;
        gc(null);

        CrashRuleRegistry second = load();
        assertTrue(pausedOn(second, A), "the pause outlives the dropped registry and a GC");
        assertEquals(37L, RulePauses.now().get(A), "the same minutes left");
    }

    @Test
    void aReloadWhileAScanRunsIsSafe() throws Exception {
        writePack("(a+)+$", true);
        CrashRuleRegistry first = load();
        Rule a = ruleOf(first, A);
        Set<Rule> seen = Collections.newSetFromMap(Collections.synchronizedMap(new IdentityHashMap<>()));
        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> jobs = new ArrayList<>();
        try {
            for (int t = 0; t < 4; t++) {
                jobs.add(pool.submit(() -> {
                    go.await();
                    for (int i = 0; i < 25; i++) {
                        seen.add(ruleOf(load(), A));
                    }
                    return null;
                }));
            }
            for (int t = 0; t < 2; t++) {
                jobs.add(pool.submit(() -> {
                    go.await();
                    // Two scans strike at once, so a run may land inside the pause: no exact reasons here.
                    scan(first, a, 0);
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> f : jobs) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, seen.size(), "every reload gave the one carried rule object");
        assertTrue(seen.contains(a));
        assertTrue(pausedOn(load(), A), "the rule the scans paused is paused on the newest registry");
    }

    private static final String LOCAL_ID = "crash.test.local-slow";

    /** A one-rule local book, version "1", whose crash rule matches {@code regex} on the combined crash text. */
    private static Rulebook localBook(String regex) throws Exception {
        String json = """
                {"id":"t","version":"1","limits":{},"lists":{},"text":{},
                 "facts":[{"name":"crash.text.combined","type":"STRING","unit":"","drComputable":true}],
                 "rules":[{"file":"rules/crash/test/local-slow.yaml","rule":{
                   "id":"%s","shows_on":"crashes","priority":50,
                   "applies_to":{"minecraft":["all versions"],"loader":["all loaders"]},
                   "when":{"fact":"crash.text.combined","regex":"%s"},
                   "result":{"type":"TEST","confidence":"high"},
                   "text":{"title":"T","summary":"S"}}}]}
                """.formatted(LOCAL_ID, regex);
        return bookOf(json);
    }

    private static Facts combined(String text) {
        return Facts.builder(FactCatalogue.builtin()).put("crash.text.combined", text)
                .scope(new ServerScope("1.21.1", "neoforge")).build();
    }

    /** True when the registry's book gives a finding for the local rule on {@code text} (so it ran and matched). */
    private static boolean matches(CrashRuleRegistry reg, String text) {
        RunLimits normal = new RunLimits(Duration.ofMillis(100), Duration.ofSeconds(5), 262_144);
        RunResult r = RuleRunner.run(reg.engine().current(), combined(text), normal, System::nanoTime);
        return r.findings().stream().anyMatch(f -> f.ruleId().equals(LOCAL_ID));
    }

    @Test
    void anEditedLocalBookRuleAtTheSameVersionStartsCleanWithTheNewRegex() throws Exception {
        RulebookService local = new RulebookService(localBook("(a+)+$"));
        CrashRuleRegistry first = CrashRuleRegistry.load(null, true, local);
        Rule old = ruleOf(first, LOCAL_ID);
        assertEquals(Source.LOCAL, old.source());
        assertTrue(matches(first, "aaa"), "the rule runs before the pause");
        // Three time-outs on a stepped clock seeded from the live one (D2).
        AtomicLong now = new AtomicLong(System.nanoTime() - TimeUnit.SECONDS.toNanos(30));
        LongSupplier stepping = () -> now.addAndGet(1_000_000L);
        RunLimits tight = new RunLimits(Duration.ofMillis(1), Duration.ofSeconds(5), 262_144);
        for (int i = 1; i <= 3; i++) {
            RunResult r = RuleRunner.run(first.engine().current(), combined("a".repeat(5000) + "!"), tight, stepping);
            assertTrue(r.skipped().get(0).message().contains("TIMEOUT"), "run " + i);
        }
        assertFalse(matches(first, "aaa"), "paused");

        CrashRuleRegistry same = CrashRuleRegistry.load(null, true, local);
        assertSame(old, ruleOf(same, LOCAL_ID), "the same service book gives the same object");
        assertFalse(matches(same, "aaa"), "and it stays paused");

        // The local file is edited and the service rebuilt; the book version stays "1".
        local.swap(localBook("zzz"));
        CrashRuleRegistry edited = CrashRuleRegistry.load(null, true, local);
        assertNotSame(old, ruleOf(edited, LOCAL_ID), "an edited rule is a new object");
        assertTrue(matches(edited, "zzz"), "it runs the new regex and is not paused");
    }
}
