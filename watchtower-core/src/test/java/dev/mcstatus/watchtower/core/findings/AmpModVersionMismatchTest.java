package dev.mcstatus.watchtower.core.findings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.ModErrorCategory;
import dev.mcstatus.watchtower.core.analyze.ModIssueAdvisor;
import dev.mcstatus.watchtower.core.brief.BriefFormatters;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * AMP pack, 25 Nov 2026 (defect 6): thirstcanteen logged "Access transformer file ... does not exist" and its mixin
 * targets were not found, at every boot. WatchTower called it a corrupt jar and then left it out of the issues and
 * the brief. It is a build made for another version of Thirst Was Taken.
 */
class AmpModVersionMismatchTest {

    private static final String AT_LINE = "[25Nov2026 23:48:16.815] [main/ERROR] "
            + "[net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]: Access transformer file "
            + "META-INF/accesstransformer.cfg provided by mod thirstcanteen does not exist!";

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    @Test
    void missingAccessTransformerIsAVersionMismatchNotACorruptJar() {
        ModErrorCategory.Hit hit = ModErrorCategory.classify(AT_LINE);
        assertEquals(ModErrorCategory.MOD_VERSION_MISMATCH, hit.category());
        assertEquals("thirstcanteen", hit.primaryMod());
        assertEquals("version mismatch", hit.category().briefLabel());
    }

    @Test
    void otherMissingFilesStayCorruptJar() {
        ModErrorCategory.Hit hit = ModErrorCategory.classify("[x] [main/ERROR] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]: "
                + "Mod file META-INF/neoforge.mods.toml provided by mod somemod does not exist!");
        assertEquals(ModErrorCategory.MOD_CORRUPT, hit.category());
    }

    @Test
    void adviceNamesTheParentModWhenItIsInstalled() {
        JsonObject optional = json("{\"mods\":[{\"id\":\"thirst\",\"name\":\"Thirst Was Taken\",\"version\":\"1.21.1-2.1.5\"},"
                + "{\"id\":\"thirstcanteen\",\"name\":\"Thirst Canteen\",\"version\":\"1.21.1-3.7\"}],"
                + "\"mod_log_errors\":[{\"mod_id\":\"thirstcanteen\",\"total\":13,\"top_category\":\"mod_version_mismatch\","
                + "\"by_category\":{\"mod_version_mismatch\":12,\"logger_error\":1},\"boot_only\":true,\"sample_line\":\"" + AT_LINE + "\"}]}");
        JsonArray recs = ModIssueAdvisor.analyze(optional, null).recommendations();
        JsonObject rec = recs.get(0).getAsJsonObject();
        assertEquals("mod_version_mismatch", rec.get("category").getAsString());
        String all = rec.toString();
        assertFalse(all.toLowerCase().contains("corrupt"), "not called corrupt: " + all);
        assertTrue(all.contains("Thirst Was Taken"), "names the parent mod: " + all);
        assertTrue(all.contains("1.21.1-2.1.5"), "names the parent version: " + all);
    }

    @Test
    void adviceStillWorksWhenNoParentIsInstalled() {
        JsonObject optional = json("{\"mods\":[{\"id\":\"create\",\"version\":\"6.0\"}],"
                + "\"mod_log_errors\":[{\"mod_id\":\"thirstcanteen\",\"total\":13,\"top_category\":\"mod_version_mismatch\","
                + "\"by_category\":{\"mod_version_mismatch\":12,\"logger_error\":1},\"sample_line\":\"" + AT_LINE + "\"}]}");
        JsonObject rec = ModIssueAdvisor.analyze(optional, null).recommendations().get(0).getAsJsonObject();
        assertTrue(rec.get("fix").getAsString().length() > 10);
        assertFalse(rec.has("parent_mod"));
    }

    /** The error is written during the boot that reaches Done!, so that boot has not fixed it. */
    @Test
    void errorLoggedDuringTheCleanBootStaysAnIssue() {
        String ops = opsWithError(1795650496L);
        List<Facts> bags = bags(ops);
        assertEquals(1, bags.size(), "thirstcanteen keeps its row");
        assertEquals("thirstcanteen", bags.get(0).get("mod.id").orElseThrow());
        assertEquals("critical", bags.get(0).get("mod.issue.severity").orElseThrow());
    }

    @Test
    void errorFromBeforeTheCleanBootIsStillClosedByIt() {
        List<Facts> bags = bags(opsWithError(1795640000L));
        assertEquals(0, bags.size());
    }

    private static String opsWithError(long epoch) {
        return "{\"startup_profile\":{\"done_at\":\"2026-11-25T23:48:49.637Z\",\"total_sec\":35.6,\"status\":\"ok\","
                + "\"errors\":[{\"mod_id\":\"thirstcanteen\",\"kind\":\"mod_corrupt\",\"blocking\":false}]},"
                + "\"mod_log_errors\":{\"live_scanned_at\":\"2026-11-25T23:57:56.960Z\",\"entries\":["
                + "{\"mod_id\":\"thirstcanteen\",\"total\":13,\"last_seen_epoch\":" + epoch + "}]},"
                + "\"mod_issues\":{\"entries\":[{\"id\":\"MOD-thirstcanteen\",\"mod_id\":\"thirstcanteen\","
                + "\"severity\":\"critical\",\"title\":\"thirstcanteen: 13 log errors (version mismatch)\"}]}}";
    }

    private static List<Facts> bags(String ops) {
        JsonObject root = json(ops);
        FactSet set = FactSupply.build(new FactInputs(new ServerScope("1.21.1", "neoforge"), root, null, null,
                List.of(), EntityFacts.forOpsCache(root)));
        return set.issueBags().subList(1, set.issueBags().size());
    }

    /** A severe mod with few lines is not cut by the "top five" limit of the mod log section. */
    @Test
    void briefListsASevereModBeyondTheTopFive() {
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            if (i > 0) {
                rows.append(',');
            }
            rows.append("{\"mod_id\":\"noisy").append(i).append("\",\"total\":").append(100 - i)
                    .append(",\"by_category\":{\"recipe_format\":").append(100 - i).append("}}");
        }
        rows.append(",{\"mod_id\":\"thirstcanteen\",\"total\":13,\"by_category\":{\"mod_version_mismatch\":12,\"logger_error\":1},"
                + "\"sample_line\":\"sample\"}");
        List<String> lines = BriefFormatters.fmtModLogHealthSection(json("{\"mod_log_errors\":[" + rows + "]}"));
        String text = String.join("\n", lines);
        assertTrue(text.contains("thirstcanteen"), text);
        assertTrue(text.contains("version mismatch"), text);
        assertFalse(text.contains("noisy5"), "ordinary noisy mods beyond five are still cut");
    }
}
