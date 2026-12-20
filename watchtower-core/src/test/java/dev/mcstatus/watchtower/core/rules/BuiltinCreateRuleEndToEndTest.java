package dev.mcstatus.watchtower.core.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The built-in create rule, run through the evaluator the way a real crash is. */
class BuiltinCreateRuleEndToEndTest {

    private static final String NEW_ID = "crash.create.contraption-null-axis";

    private static final String CREATE_CRASH = """
            ---- Minecraft Crash Report ----
            Description: Exception ticking world

            java.lang.NullPointerException: Cannot invoke "Object.toString()" because mf.axis is null
            \tat com.simibubi.create.content.contraptions.ContraptionCollider.collideEntities(ContraptionCollider.java:120)
            \tat net.minecraft.world.level.Level.tick(Level.java:100)
            """;

    private static JsonObject mod(String id) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("version", "6.0.10");
        return o;
    }

    private static CrashRuleEvaluator.EvalContext context(String text, String... modIds) {
        JsonObject crash = new JsonObject();
        crash.addProperty("description", "Exception ticking world");
        crash.addProperty("text", text);
        JsonArray mods = new JsonArray();
        for (String id : modIds) {
            mods.add(mod(id));
        }
        return CrashRuleEvaluator.EvalContext.of(crash, null, mods, new JsonArray(), "", "", "");
    }

    private static CrashClassifier.Classification unknown() {
        return new CrashClassifier.Classification("unknown", CrashClassifier.FK_UNKNOWN, null, null, null,
                new JsonArray());
    }

    @Test
    void createCrashHitsTheMovedRuleWithTheOldAnswer() {
        CrashRuleRegistry reg = CrashRuleRegistry.load(null, true);
        CrashRuleEvaluator.EvalResult r = CrashRuleEvaluator.evaluate(reg, context(CREATE_CRASH, "create"),
                unknown(), new ServerScope("1.21.1", "neoforge"));
        assertEquals(1, r.hits().size(), r.hits().toString());
        CrashRuleEvaluator.Hit hit = r.hits().get(0);
        assertEquals(NEW_ID, hit.ruleId());
        assertEquals("builtin", hit.packId());
        assertEquals(50200, hit.priority());
        assertTrue(r.kindChanged());
        assertEquals("mod_runtime", r.merged().failureKind());
        assertEquals("create", r.merged().primaryModId());
        assertEquals("MOD_RUNTIME_CREATE", hit.emit().issueId());
        String hints = r.merged().fixHints().toString();
        assertTrue(hints.contains("Create 6.0.10 has this bug and there is no fixed Create yet. Add the server-side mod Create OBB Collision Crash Fix, or go back to Create 6.0.9 (world compatibility not checked)."),
                hints);
        assertTrue(hints.contains("Remove the fix mod once a fixed Create is out."), hints);
    }

    @Test
    void unrelatedCrashHasNoHit() {
        CrashRuleRegistry reg = CrashRuleRegistry.load(null, true);
        String text = "---- Minecraft Crash Report ----\nDescription: Ticking entity\n\n"
                + "java.lang.IllegalStateException: boom\n\tat net.minecraft.world.level.Level.tick(Level.java:1)\n";
        CrashRuleEvaluator.EvalResult r = CrashRuleEvaluator.evaluate(reg, context(text, "create"),
                unknown(), new ServerScope("1.21.1", "neoforge"));
        assertTrue(r.hits().isEmpty());
        assertEquals(CrashClassifier.FK_UNKNOWN, r.merged().failureKind());
    }

    @Test
    void sameTextWithoutCreateInstalledHasNoHit() {
        CrashRuleRegistry reg = CrashRuleRegistry.load(null, true);
        CrashRuleEvaluator.EvalResult r = CrashRuleEvaluator.evaluate(reg, context(CREATE_CRASH, "sodium"),
                unknown(), new ServerScope("1.21.1", "neoforge"));
        assertTrue(r.hits().isEmpty());
    }

    @Test
    void builtinRuleKeepsItsOldDescriptionAndPrefixConstant() {
        CrashRuleRegistry reg = CrashRuleRegistry.load(null, true);
        CrashRuleRegistry.ResolvedRule rr = reg.findRule("builtin", NEW_ID);
        assertNotNull(rr);
        assertEquals("Create contraption ContinuousOBBCollider null mf.axis (G-02)", rr.rule().description());
        assertEquals("builtin-rules/", CrashRuleRegistry.BUILTIN_PREFIX);
    }

    @Test
    void anEngineFailureIsLoggedWithTheExceptionClass() {
        List<String> messages = new ArrayList<>();
        Logger log = Logger.getLogger(CrashRuleEvaluator.class.getName());
        Handler h = new Handler() {
            @Override public void publish(LogRecord record) { messages.add(record.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        log.addHandler(h);
        try {
            CrashRuleRegistry reg = CrashRuleRegistry.load(null, true);
            CrashRuleEvaluator.EvalResult r = CrashRuleEvaluator.evaluate(reg, null, unknown(),
                    new ServerScope("1.21.1", "neoforge"));
            assertTrue(r.hits().isEmpty());
        } finally {
            log.removeHandler(h);
        }
        assertTrue(messages.stream().anyMatch(m -> m.contains("NullPointerException")), messages.toString());
    }

    @Test
    void droppedResultKeysAreNamed() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("type", "mod_runtime");
        result.put("confidence", "high");
        result.put("override", false);
        assertEquals(List.of(), CrashRuleRegistry.droppedResultKeys(result));
        result.put("mod", "create");
        result.put("issue_id", "X");
        assertEquals(List.of("mod", "issue_id"), CrashRuleRegistry.droppedResultKeys(result));
    }
}
