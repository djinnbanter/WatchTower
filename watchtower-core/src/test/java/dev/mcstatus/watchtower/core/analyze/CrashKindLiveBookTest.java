package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rules.CrashRuleModels;
import dev.mcstatus.watchtower.core.rules.CrashRuleRegistry;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * A crash row's kind and its rule_id come from one run of the live rulebook, so they always agree, whatever the
 * live book holds. CRASH_RULE_BUILTIN=false turns off the built-in hint rules but keeps the kind rules, as the old
 * Java classifier ignored the flag.
 */
class CrashKindLiveBookTest {

    private static final String MIXIN = "org.spongepowered.asm.mixin.transformer.throwables.MixinInitialisationError: "
            + "Error initialising mixin config foo.mixins.json";

    private static JsonObject staging(boolean builtin) {
        JsonObject staging = new JsonObject();
        JsonObject meta = new JsonObject();
        meta.addProperty("crash_rule_builtin", builtin);
        staging.add("meta", meta);
        JsonObject mc = new JsonObject();
        JsonArray crashes = new JsonArray();
        JsonObject c = new JsonObject();
        c.addProperty("file", "crash-mixin.txt");
        c.addProperty("time", "2026-11-07T11:00:00Z");
        c.addProperty("description", "Mod loading failed");
        c.addProperty("exception", MIXIN);
        crashes.add(c);
        mc.add("new_crash_reports", crashes);
        staging.add("minecraft", mc);
        staging.add("optional", new JsonObject());
        return staging;
    }

    private static JsonObject row(JsonObject staging, RulebookService live) {
        GatheredInputs in = FactsGather.gather(staging, FactsAssemblyCases.NOW, FactsAssemblyCases.limits(), live);
        return FactsBuilder.build(in).getAsJsonObject("optional").getAsJsonArray("crash_summaries")
                .get(0).getAsJsonObject();
    }

    /** The live book without one kind rule, as after a local switch-off or an official copy that drops it. */
    private static RulebookService bookWithout(String ruleId) {
        Rulebook b = RulebookService.builtinBook();
        List<Rule> kept = b.rules().stream().filter(r -> !r.id().equals(ruleId)).toList();
        return new RulebookService(new Rulebook(b.id(), b.version(), kept, b.limits(), b.lists(), b.text(), b.factsRead()));
    }

    @Test
    void kindAndRuleIdComeFromTheSameLiveBook() {
        JsonObject full = row(staging(true), RulebookService.builtin());
        assertEquals("mod_load_mixin", full.get("failure_kind").getAsString());
        assertEquals("crash.mod.load-mixin", full.get("rule_id").getAsString());

        JsonObject without = row(staging(true), bookWithout("crash.mod.load-mixin"));
        assertNotEquals("mod_load_mixin", without.get("failure_kind").getAsString(),
                "the live book has no mixin kind rule, so the row cannot carry its kind");
        assertNotEquals("crash.mod.load-mixin", without.has("rule_id") ? without.get("rule_id").getAsString() : null);
    }

    @Test
    void builtinFlagOffKeepsTheKindRules() {
        JsonObject off = row(staging(false), RulebookService.builtin());
        assertEquals("mod_load_mixin", off.get("failure_kind").getAsString());
        assertEquals("crash.mod.load-mixin", off.get("rule_id").getAsString());

        CrashRuleRegistry reg = CrashRuleRegistry.load(null, false, RulebookService.builtin());
        Set<String> listed = reg.packs().stream().flatMap(p -> p.rules().stream())
                .map(CrashRuleModels.CrashRule::id).collect(Collectors.toSet());
        assertTrue(listed.contains("crash.mod.load-mixin"), "the rules list shows the kind rules: " + listed);
        assertTrue(listed.contains("crash.watchdog.fired"), listed.toString());
        assertFalse(listed.contains("crash.fml.conflicts"), "hint rules are off with the flag: " + listed);
        assertFalse(listed.contains("crash.create.contraption-null-axis"), listed.toString());
    }
}
