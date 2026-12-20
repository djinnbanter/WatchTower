package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

/**
 * LL2 #1: FML logs a missing access transformer file and keeps loading. On its own that line is not a failed mod
 * (970 lab logs raised "Mod failed to load" for it). It stays severe when the same mod logged other errors too, as
 * in the AMP thirstcanteen case (AmpModVersionMismatchTest).
 */
class ModVersionMismatchAloneTest {

    private static final String AT_LINE = "[12:00:00] [main/ERROR] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]:"
            + " Access transformer file META-INF/accesstransformer.cfg provided by mod pride does not exist!";

    private static JsonObject optional(int total, int mismatch) {
        return optional(total, mismatch, "");
    }

    private static JsonObject optional(int total, int mismatch, String others) {
        return JsonParser.parseString("{\"mod_log_errors\":[{\"mod_id\":\"pride\",\"total\":" + total
                + ",\"top_category\":\"mod_version_mismatch\",\"by_category\":{\"mod_version_mismatch\":" + mismatch + others
                + "},\"sample_line\":\"x\"}]}").getAsJsonObject();
    }

    @Test
    void atLineStillClassifiesAsVersionMismatch() {
        assertEquals(ModErrorCategory.MOD_VERSION_MISMATCH, ModErrorCategory.classify(AT_LINE).category());
    }

    @Test
    void mismatchAloneIsNotSevere() {
        ModIssueAdvisor.AdvisorResult r = ModIssueAdvisor.analyze(optional(1, 1), null);
        assertTrue(r.severeIssues().isEmpty(), "no Mod failed to load for the AT line alone");
        JsonObject rec = r.recommendations().get(0).getAsJsonObject();
        assertEquals("info", rec.get("severity").getAsString());
    }

    @Test
    void mismatchWithOtherErrorsFromTheSameModIsSevere() {
        ModIssueAdvisor.AdvisorResult r = ModIssueAdvisor.analyze(optional(13, 12, ",\"logger_error\":1"), null);
        assertEquals(1, r.severeIssues().size());
        assertEquals("pride", r.severeIssues().get(0).modId());
    }

    /** LL4 task 14 (I1): a total above the count proves no other error, since an old row counts repeats of one line. */
    @Test
    void anUncountedRestIsNoOtherError() {
        ModIssueAdvisor.AdvisorResult r = ModIssueAdvisor.analyze(optional(13, 12), null);
        assertTrue(r.severeIssues().isEmpty());
        assertEquals("info", r.recommendations().get(0).getAsJsonObject().get("severity").getAsString());
        assertTrue(ModIssueAdvisor.analyze(optional(13, 12, ",\"logger_error\":0"), null).severeIssues().isEmpty());
    }

    private static JsonObject bootOnly(String cat, int total, int inCat) {
        return bootOnly(cat, total, inCat, "");
    }

    private static JsonObject bootOnly(String cat, int total, int inCat, String others) {
        return JsonParser.parseString("{\"mod_log_errors\":[{\"mod_id\":\"pride\",\"total\":" + total
                + ",\"boot_only\":true,\"top_category\":\"" + cat + "\",\"by_category\":{\"" + cat + "\":" + inCat
                + others + "},\"sample_line\":\"x\"}]}").getAsJsonObject();
    }

    /** LL2 21f: an info-level AT-only row must not say it blocks startup. */
    @Test
    void bootOnlyMismatchAloneDoesNotBlock() {
        JsonObject rec = ModIssueAdvisor.analyze(bootOnly("mod_version_mismatch", 1, 1), null)
                .recommendations().get(0).getAsJsonObject();
        assertEquals("info", rec.get("severity").getAsString());
        assertTrue(rec.get("boot_only").getAsBoolean());
        assertFalse(rec.get("blocking").getAsBoolean());
    }

    @Test
    void bootOnlyMismatchWithOtherErrorsBlocks() {
        JsonObject rec = ModIssueAdvisor.analyze(bootOnly("mod_version_mismatch", 13, 12, ",\"logger_error\":1"), null)
                .recommendations().get(0).getAsJsonObject();
        assertTrue(rec.get("blocking").getAsBoolean());
    }

    /** Only the mismatch-alone row changed: a boot-only row of another kind still blocks, as before LL2. */
    @Test
    void bootOnlyOtherCategoryStillBlocks() {
        JsonObject rec = ModIssueAdvisor.analyze(bootOnly("loot_parse", 1, 1), null)
                .recommendations().get(0).getAsJsonObject();
        assertTrue(rec.get("blocking").getAsBoolean());
    }

    @Test
    void isSevereRule() {
        JsonObject cats = JsonParser.parseString("{\"mod_version_mismatch\":2}").getAsJsonObject();
        assertFalse(ModIssueAdvisor.isSevere(ModErrorCategory.MOD_VERSION_MISMATCH, cats, 2));
        assertFalse(ModIssueAdvisor.isSevere(ModErrorCategory.MOD_VERSION_MISMATCH, cats, 3));
        cats.addProperty("logger_error", 1);
        assertTrue(ModIssueAdvisor.isSevere(ModErrorCategory.MOD_VERSION_MISMATCH, cats, 3));
        assertTrue(ModIssueAdvisor.isSevere(ModErrorCategory.MOD_CORRUPT, cats, 1));
        assertFalse(ModIssueAdvisor.isSevere(ModErrorCategory.LOGGER_ERROR, cats, 9));
    }
}
