package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SecurityModScannerTest {

    @Test
    void flagsIrlandaCore() throws Exception {
        JsonArray mods = JsonParser.parseString(Files.readString(fixture("irlandacore-present.json")))
                .getAsJsonObject().getAsJsonArray("mods");
        JsonArray flags = SecurityModScanner.scan(mods, listedLimits());
        assertEquals(1, flags.size());
        assertEquals("irlandacore", flags.get(0).getAsJsonObject().get("mod_id").getAsString());
        assertEquals("SECURITY_BACKDOOR_MOD", flags.get(0).getAsJsonObject().get("flag").getAsString());
        assertEquals("critical", flags.get(0).getAsJsonObject().get("severity").getAsString());
    }

    @Test
    void emptyShippedListFlagsNothing() throws Exception {
        JsonArray mods = JsonParser.parseString(Files.readString(fixture("irlandacore-present.json")))
                .getAsJsonObject().getAsJsonArray("mods");
        assertTrue(SecurityModScanner.scan(mods, limits()).isEmpty());
    }

    @Test
    void emptyWhenClean() {
        JsonArray mods = new JsonArray();
        JsonObject m = new JsonObject();
        m.addProperty("id", "create");
        mods.add(m);
        assertTrue(SecurityModScanner.scan(mods, limits()).isEmpty());
    }

    @Test
    void securityDoesNotReplaceWatchdogKind() throws Exception {
        JsonArray mods = JsonParser.parseString(Files.readString(fixture("irlandacore-present.json")))
                .getAsJsonObject().getAsJsonArray("mods");
        JsonObject crash = new JsonObject();
        crash.addProperty("exception",
                "java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds");
        CrashClassifier.Classification c = CrashClassifier.classify(crash,
                new CrashClassifier.ClassifyContext(mods, null, false));
        assertEquals(CrashClassifier.FK_WATCHDOG, c.failureKind());
        assertFalse(SecurityModScanner.scan(mods, listedLimits()).isEmpty());
    }

    private static Path fixture(String name) {
        Path p = Path.of("..", "samples", "fixtures", "ca-parity", name);
        if (!Files.isRegularFile(p)) {
            p = Path.of("samples", "fixtures", "ca-parity", name);
        }
        return p;
    }

    /** The built-in book with the backdoor list set to one explicit id (the shipped list is empty). */
    private static LimitResolver listedLimits() {
        Rulebook b = RulebookService.builtin().current();
        Map<String, List<String>> lists = new LinkedHashMap<>(b.lists());
        lists.put("list.mods.security_denylist", List.of("irlandacore"));
        return LimitResolver.bookOnly(new Rulebook(b.id(), b.version(), b.rules(), b.limits(), lists, b.text(),
                b.factsRead(), b.minWatchtower(), b.maxWatchtower()));
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
