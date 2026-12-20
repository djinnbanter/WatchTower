package dev.mcstatus.watchtower.core.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrashRuleRegistryAndEvaluatorTest {

    @TempDir
    Path temp;

    @Test
    void builtinClasspathPackLoads() {
        CrashRuleRegistry reg = CrashRuleRegistry.load(null, true);
        assertTrue(reg.packs().stream().anyMatch(p -> "builtin".equals(p.id())),
                () -> "expected builtin pack, got " + reg.packs() + " warnings=" + reg.warnings());
        assertTrue(reg.findRule("builtin", "create-contraption-npe") != null);
    }

    @Test
    void packsDisabledLeavesClassificationUnchanged() {
        CrashRuleRegistry empty = CrashRuleRegistry.load(null, false);
        // Packs and built-in hint rules off: only the kind rules are left (R10 final fix M3).
        assertTrue(empty.packs().stream().allMatch(p -> p.builtin()
                && p.rules().stream().allMatch(CrashKindRules::isKindRule)), empty.packs().toString());
        JsonObject crash = new JsonObject();
        crash.addProperty("summary", "mf.axis is null");
        CrashClassifier.Classification watchdog =
                new CrashClassifier.Classification("mod", CrashClassifier.FK_WATCHDOG_PREGEN, null, "chunky",
                        "chunky", new JsonArray());
        CrashRuleEvaluator.EvalResult r = CrashRuleEvaluator.evaluate(
                empty,
                CrashRuleEvaluator.EvalContext.of(crash, null, new JsonArray(), new JsonArray(), "", "", ""),
                watchdog);
        assertTrue(r.hits().isEmpty());
        assertEquals(CrashClassifier.FK_WATCHDOG_PREGEN, r.merged().failureKind());
        assertFalse(r.kindChanged());
    }

    @Test
    void suppressionHidesAndRestores() throws Exception {
        Path state = temp.resolve(".watchtower-state.json");
        Files.writeString(state, "{}", StandardCharsets.UTF_8);
        IssueSuppressionStore store = IssueSuppressionStore.load(state, "CLIENT_ON_SERVER", "");
        assertTrue(store.isSuppressed("CLIENT_ON_SERVER"));

        JsonArray issues = new JsonArray();
        JsonObject a = new JsonObject();
        a.addProperty("id", "CLIENT_ON_SERVER");
        a.addProperty("title", "Client mod");
        issues.add(a);
        JsonObject b = new JsonObject();
        b.addProperty("id", "DISK_HIGH");
        issues.add(b);

        assertEquals(1, store.filterActive(issues).size());
        assertEquals(1, store.filterSuppressedOnly(issues).size());

        IssueSuppressionStore emptyConf = IssueSuppressionStore.load(state, "", "");
        assertFalse(emptyConf.isSuppressed("LOOT_PARSE_SPAM"));
        assertTrue(emptyConf.suppress("LOOT_PARSE_SPAM", "test"));
        IssueSuppressionStore reloaded = IssueSuppressionStore.load(state, "", "");
        assertTrue(reloaded.isSuppressed("LOOT_PARSE_SPAM"));
        assertTrue(reloaded.unsuppress("LOOT_PARSE_SPAM"));
        assertFalse(IssueSuppressionStore.load(state, "", "").isSuppressed("LOOT_PARSE_SPAM"));
    }
}
