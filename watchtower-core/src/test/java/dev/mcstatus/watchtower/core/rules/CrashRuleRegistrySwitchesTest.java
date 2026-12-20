package dev.mcstatus.watchtower.core.rules;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.rulebook.Switches;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The registry reads the admin's rule switches from the bound state store, whatever the storage engine. */
class CrashRuleRegistrySwitchesTest {

    private static final String ID = "crash.create.contraption-null-axis";

    @TempDir
    Path server;

    @AfterEach
    void unbind() {
        StateStores.unbind(WatchtowerFiles.state(server));
    }

    private static boolean hasBuiltinRule(CrashRuleRegistry reg) {
        return reg.resolvedRules().stream().anyMatch(r -> r.pack().builtin() && r.rule().id().equals(ID));
    }

    @Test
    void ruleSwitchedOffInTheBoundStoreIsNotLoaded() throws Exception {
        assertTrue(hasBuiltinRule(CrashRuleRegistry.load(server, true)));
        InMemoryStateStore store = new InMemoryStateStore();
        JsonObject doc = new JsonObject();
        doc.add("rulebook_switches", new Switches(Map.of(ID, false)).toJson());
        store.write(doc);
        StateStores.bind(WatchtowerFiles.state(server), store);
        CrashRuleRegistry reg = CrashRuleRegistry.load(server, true);
        assertFalse(hasBuiltinRule(reg));
        assertFalse(reg.engine().current().rules().stream().anyMatch(r -> r.id().equals(ID)));
    }

    @Test
    void ruleSwitchedOffInTheJsonFileIsNotLoaded() throws Exception {
        Path state = WatchtowerFiles.state(server);
        Files.createDirectories(state.getParent());
        JsonObject doc = new JsonObject();
        doc.add("rulebook_switches", new Switches(Map.of(ID, false)).toJson());
        dev.mcstatus.watchtower.core.report.state.StateFile.write(state, doc);
        assertFalse(hasBuiltinRule(CrashRuleRegistry.load(server, true)));
    }

}
