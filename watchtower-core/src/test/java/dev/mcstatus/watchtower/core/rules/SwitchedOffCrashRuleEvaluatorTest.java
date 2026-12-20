package dev.mcstatus.watchtower.core.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Switches;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A crash rule the admin switched off in the state store stops matching on the next analysis. */
class SwitchedOffCrashRuleEvaluatorTest {

    private static final String ID = "crash.create.contraption-null-axis";

    private static final String CREATE_CRASH = """
            ---- Minecraft Crash Report ----
            Description: Exception ticking world

            java.lang.NullPointerException: Cannot invoke "Object.toString()" because mf.axis is null
            \tat com.simibubi.create.content.contraptions.ContraptionCollider.collideEntities(ContraptionCollider.java:120)
            \tat net.minecraft.world.level.Level.tick(Level.java:100)
            """;

    @TempDir
    Path server;

    @AfterEach
    void unbind() {
        StateStores.unbind(WatchtowerFiles.state(server));
    }

    private static CrashRuleEvaluator.EvalContext context() {
        JsonObject crash = new JsonObject();
        crash.addProperty("description", "Exception ticking world");
        crash.addProperty("text", CREATE_CRASH);
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "create");
        mod.addProperty("version", "6.0.10");
        JsonArray mods = new JsonArray();
        mods.add(mod);
        return CrashRuleEvaluator.EvalContext.of(crash, null, mods, new JsonArray(), "", "", "");
    }

    private static CrashClassifier.Classification unknown() {
        return new CrashClassifier.Classification("unknown", CrashClassifier.FK_UNKNOWN, null, null, null,
                new JsonArray());
    }

    private CrashRuleEvaluator.EvalResult run() {
        CrashRuleRegistry reg = CrashRuleRegistry.load(server, true);
        return CrashRuleEvaluator.evaluate(reg, context(), unknown(), new ServerScope("1.21.1", "neoforge"));
    }

    @Test
    void switchedOffRuleStopsMatching() throws Exception {
        InMemoryStateStore store = new InMemoryStateStore();
        StateStores.bind(WatchtowerFiles.state(server), store);
        assertEquals(1, run().hits().size());
        assertEquals(ID, run().hits().get(0).ruleId());

        JsonObject doc = new JsonObject();
        doc.add("rulebook_switches", new Switches(Map.of(ID, false)).toJson());
        store.write(doc);
        assertTrue(run().hits().isEmpty(), "the switched-off rule must not match");

        store.write(new JsonObject());
        assertEquals(1, run().hits().size(), "switching it back on restores the match");
    }
}
