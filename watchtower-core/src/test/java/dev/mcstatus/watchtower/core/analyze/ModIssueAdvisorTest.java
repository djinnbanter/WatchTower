package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins the two engine-packaging recommendations word for word (R8 task 14 moved their sentences to rulebook/text/common.yaml). */
class ModIssueAdvisorTest {

    @Test
    void engineClassesMissingFromCrashSummary() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.NoClassDefFoundError: dev.mcstatus.watchtower.core.report.ReportEngine");
        JsonArray crashes = new JsonArray();
        crashes.add(crash);
        JsonObject optional = new JsonObject();
        optional.add("crash_summaries", crashes);

        JsonObject rec = ModIssueAdvisor.analyze(optional, limits()).recommendations().get(0).getAsJsonObject();
        assertEquals("WatchTower report engine classes were missing from the mod JAR.", rec.get("why").getAsString());
        assertEquals("Replace the WatchTower JAR in mods/ with the latest build.", rec.get("install_hint").getAsString());
    }

    @Test
    void engineClassesMissingFromModLog() {
        JsonObject cats = new JsonObject();
        cats.addProperty("engine_packaging", 1);
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "watchtower");
        row.addProperty("total", 1);
        row.add("by_category", cats);
        JsonArray errors = new JsonArray();
        errors.add(row);
        JsonObject optional = new JsonObject();
        optional.add("mod_log_errors", errors);

        JsonObject rec = ModIssueAdvisor.analyze(optional, limits()).recommendations().get(0).getAsJsonObject();
        assertEquals("WatchTower engine classes missing from mod packaging.", rec.get("why").getAsString());
        assertEquals("Replace WatchTower JAR in mods/.", rec.get("install_hint").getAsString());
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    @Test
    void alphaBeforeRelease() {
        // guard: the released pair is sufficient
        assertTrue(ModIssueAdvisor.watchtowerInstallSufficient(engine("4.0.5"), mods("2.0.5")));
        // an alpha of the minimum is older than the minimum, for the engine and for the mod
        assertFalse(ModIssueAdvisor.watchtowerInstallSufficient(engine("4.0.5-alpha.1"), mods("2.0.5")),
                "engine 4.0.5-alpha.1 is older than 4.0.5");
        assertFalse(ModIssueAdvisor.watchtowerInstallSufficient(engine("4.0.5"), mods("2.0.5-alpha.1")),
                "mod 2.0.5-alpha.1 is older than 2.0.5");
    }

    private static JsonObject engine(String version) {
        JsonObject meta = new JsonObject();
        meta.addProperty("engine_version", version);
        return meta;
    }

    private static JsonObject mods(String watchtowerVersion) {
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "watchtower");
        mod.addProperty("version", watchtowerVersion);
        JsonArray mods = new JsonArray();
        mods.add(mod);
        JsonObject optional = new JsonObject();
        optional.add("mods", mods);
        return optional;
    }
}
