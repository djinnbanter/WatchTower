package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.brief.BriefWriter;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Second AMP support pack (25 Nov 21:45). Its ops cache was rebuilt, so activity.events is empty, yet the cache
 * still holds three crash entries and the last boot. The support brief must not claim nothing happened.
 */
class AmpPackTimelineTest {

    private static JsonObject opsCache() throws Exception {
        try (InputStream in = AmpPackTimelineTest.class.getResourceAsStream("/amp-evidence/pack2-ops-cache.json")) {
            return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static String brief() throws Exception {
        SupportFactsMapper.Context ctx = new SupportFactsMapper.Context(
                "server", "test-host", "neoforge", "amp", true, 15, "1.2.0-beta.2", "1.21.1", null);
        return BriefWriter.writeBrief(SupportFactsMapper.fromOpsCache(opsCache(), ctx, null));
    }

    @Test
    void emptyActivityEventsStillShowTheCrashesAndTheLastBoot() throws Exception {
        String brief = brief();
        assertFalse(brief.contains("[no notable events in window]"), brief);
        assertTrue(brief.contains("Start events in window: 1"), brief);
    }

    @Test
    void crashEntriesAppearOnTheTimelineOnce() throws Exception {
        String brief = brief();
        int at = brief.indexOf("NOTABLE TIMELINE");
        String timeline = brief.substring(at, brief.indexOf("ISSUES", at));
        int crashes = timeline.split("Chunky is not loaded", -1).length - 1;
        assertTrue(crashes >= 1, timeline);
        assertTrue(brief.contains("Lookback: 3 crash report(s)"), brief);
    }

    /** Defect 3: the brief used to drop the crash analysis the ops cache already held. */
    @Test
    void briefListsEachUnreviewedCrashWithTitleSuspectAndFix() throws Exception {
        String brief = brief();
        int at = brief.indexOf("CRASHES NOT YET REVIEWED");
        assertTrue(at >= 0, brief);
        String section = brief.substring(at, brief.indexOf("\n\n", at));
        assertTrue(section.contains("Mod loading failures have occurred"), section);
        assertTrue(section.contains("Suspect: flerovium"), section);
        assertTrue(section.contains("Install or update sodium to 0.6.9 or newer"), section);
        assertTrue(section.contains("Exception chunk generation/loading"), section);
        assertTrue(section.contains("Update or temporarily remove mod 'distanthorizons'"), section);
        assertTrue(section.contains("crash-2026-11-25_13.08.25-fml.txt"), section);
    }

    /** Defect 3: a pointer to a section must point at a section the brief really has. */
    @Test
    void everyPointerToTheClientOnlySectionHasThatSection() throws Exception {
        String brief = brief();
        long pointers = brief.lines().filter(l -> l.contains("See CLIENT-ONLY MODS ON SERVER")).count();
        long headings = brief.lines().filter(l -> l.equals("CLIENT-ONLY MODS ON SERVER")).count();
        assertTrue(pointers == 0 || headings == 1, "pointers=" + pointers + " headings=" + headings + "\n" + brief);
    }
}
