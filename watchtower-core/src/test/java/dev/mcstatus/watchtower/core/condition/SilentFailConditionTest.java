package dev.mcstatus.watchtower.core.condition;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SilentFailConditionTest {

    @Test
    void detectEmitsSilentFailAndOffIsEmpty() throws Exception {
        JsonObject cache = loadFixture("samples/fixtures/issues-live/silent-fail.json");
        List<IssuesLiveRecord> on = rows(cache, true);
        assertTrue(on.stream().anyMatch(r -> r.normalizedKey().startsWith("ISSUE.SCRIPT.KUBEJS")));
        assertTrue(rows(cache, false).isEmpty());
    }

    @Test
    void packNoLongerReplacesSilentFailWords() throws Exception {
        IntelligencePackCatalog.install(new IntelligencePackSchema.LoadResult(
                "published", "2",
                java.util.List.of(new IntelligencePackSchema.Rule(
                        "pack-rule", "issue", "SILENT_FAIL_DETECT_ENABLED", "kubejs",
                        "Pack summary.", java.util.List.of("Pack step."))),
                java.util.List.of()));
        try {
            JsonObject cache = loadFixture("samples/fixtures/issues-live/silent-fail.json");
            List<IssuesLiveRecord> on = rows(cache, true);
            IssuesLiveRecord kubejs = on.stream()
                    .filter(r -> r.normalizedKey().startsWith("ISSUE.SCRIPT.KUBEJS"))
                    .findFirst()
                    .orElseThrow();
            assertEquals("KubeJS script error — `kubejs/server_scripts/machines.js:42`", kubejs.message());
            assertTrue(rows(cache, false).isEmpty());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    /** The script rows the built-in rules raise (the old Java raiser is gone); off switches the check off. */
    private static List<IssuesLiveRecord> rows(JsonObject cache, boolean silentFail) {
        return dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise(cache, List.of(),
                new dev.mcstatus.watchtower.core.ops.DetectorSettings(true, true, silentFail, true, true, true))
                .stream().filter(r -> r.ruleId().startsWith("issue.script.")).toList();
    }

    private static JsonObject loadFixture(String relative) throws Exception {
        Path path = Path.of(relative);
        if (!Files.isRegularFile(path)) {
            path = Path.of("..").resolve(relative);
        }
        if (!Files.isRegularFile(path)) {
            path = Path.of("../..").resolve(relative);
        }
        return JsonParser.parseString(Files.readString(path)).getAsJsonObject();
    }
}
