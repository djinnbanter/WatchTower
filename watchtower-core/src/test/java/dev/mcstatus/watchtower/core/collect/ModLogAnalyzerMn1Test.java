package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.ModResolver;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** MN1 task 6: mod-log rows name an installed mod only, and a client-class line gets its mod from the next frame. */
class ModLogAnalyzerMn1Test {

    private static final String CLIENT_LINE =
            "[12:00:00] [main/ERROR]: Attempted to load class net/minecraft/client/gui/screens/Screen"
                    + " for invalid dist DEDICATED_SERVER";
    private static final String FRAMEWORK_FRAME = "\tat net.neoforged.fml.loading.Something.load(Something.java:1)";

    private static JsonObject row(JsonArray rows, String modId) {
        for (var e : rows) {
            if (modId.equals(e.getAsJsonObject().get("mod_id").getAsString())) {
                return e.getAsJsonObject();
            }
        }
        return null;
    }

    @Test
    void loggerSegmentNotAModGoesUnderNoMod() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("examplemod"));
        analyzer.processLine("[12:00:01] [Server thread/ERROR] [com.github.someone.Thing/]: boom");
        analyzer.processLine("[12:00:02] [Server thread/ERROR] [github/]: boom");
        JsonArray rows = analyzer.toJsonArray();
        assertNull(row(rows, "thing"));
        assertNull(row(rows, "github"));
        assertEquals(0, rows.size());
    }

    @Test
    void installedLoggerStillNamed() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("examplemod"));
        analyzer.processLine("[12:00:01] [Server thread/ERROR] [examplemod/]: boom");
        analyzer.processLine("[12:00:02] [Server thread/ERROR] [com.examplemod.Thing/]: boom");
        assertEquals(2, row(analyzer.toJsonArray(), "examplemod").get("total").getAsInt());
    }

    @Test
    void noInstalledSetKeepsTheLoggerWord() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of());
        analyzer.processLine("[12:00:01] [Server thread/ERROR] [someweirdmod/]: boom");
        assertNotNull(row(analyzer.toJsonArray(), "someweirdmod"));
    }

    @Test
    void loggerNamespaceHintMapsToMod() {
        ModResolver hints = ModResolver.of(List.of("examplevendor examplemod"), Set.of());
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("examplemod"), hints);
        analyzer.processLine("[12:00:01] [Server thread/ERROR] [examplevendor/]: boom");
        JsonArray rows = analyzer.toJsonArray();
        assertEquals(1, row(rows, "examplemod").get("total").getAsInt());
        assertNull(row(rows, "examplevendor"));
    }

    @Test
    void clientLineNamesModFromNextFrameWhenInstalled() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("examplemod"));
        analyzer.processLine(CLIENT_LINE);
        analyzer.processLine(FRAMEWORK_FRAME);
        analyzer.processLine("\tat com.examplemod.client.Hud.<clinit>(Hud.java:3)");
        JsonArray rows = analyzer.toJsonArray();
        JsonObject named = row(rows, "examplemod");
        assertNotNull(named);
        assertEquals(1, named.get("total").getAsInt());
        assertEquals(1, named.getAsJsonObject("by_category").get("client_on_server").getAsInt());
        assertNull(row(rows, "client_noise"));
    }

    @Test
    void clientLineWhoseFrameModIsNotInstalledStaysUnknown() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("examplemod"));
        analyzer.processLine(CLIENT_LINE);
        analyzer.processLine("\tat com.othermod.client.Hud.<clinit>(Hud.java:3)");
        analyzer.finish();
        JsonArray rows = analyzer.toJsonArray();
        assertEquals(1, rows.size());
        assertEquals(1, row(rows, "client_noise").get("total").getAsInt());
        assertNull(row(rows, "othermod"));
    }

    @Test
    void clientLineWithNoFrameIsStillCounted() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("examplemod"));
        analyzer.processLine(CLIENT_LINE);
        analyzer.finish();
        assertEquals(1, row(analyzer.toJsonArray(), "client_noise").get("total").getAsInt());
        // Reading the rows twice does not count the line twice.
        assertEquals(1, row(analyzer.toJsonArray(), "client_noise").get("total").getAsInt());
    }

    @Test
    void clientLineWithNoInstalledSetStaysUnknownAsBefore() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer();
        analyzer.processLine(CLIENT_LINE);
        analyzer.processLine("\tat com.examplemod.client.Hud.<clinit>(Hud.java:3)");
        JsonArray rows = analyzer.toJsonArray();
        assertEquals(1, rows.size());
        assertEquals(1, row(rows, "client_noise").get("total").getAsInt());
    }

    private static final String DATED_CLIENT_LINE =
            "[29Nov2026 12:00:00.000] [main/ERROR]: Attempted to load class net/minecraft/client/gui/screens/Screen"
                    + " for invalid dist DEDICATED_SERVER";
    private static final String MOD_FRAME = "	at com.examplemod.client.Hud.<clinit>(Hud.java:3)";

    // Fix round 1 item 1: reading the rows mid-scan must not close the waits.
    @Test
    void readingTheRowsMidScanKeepsTheWaitsOpen() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("examplemod"));
        analyzer.processLine(CLIENT_LINE);
        analyzer.toJsonArray();
        analyzer.toJsonArray();
        analyzer.processLine(FRAMEWORK_FRAME);
        analyzer.processLine(MOD_FRAME);
        analyzer.finish();
        JsonArray rows = analyzer.toJsonArray();
        assertEquals(1, row(rows, "examplemod").get("total").getAsInt());
        assertNull(row(rows, "client_noise"));
    }

    // Fix round 1 item 1: continuation lines (no timestamp) reach the waits through their own entry point.
    @Test
    void continuationLinesSettleTheWaits() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("examplemod"));
        analyzer.processLine(DATED_CLIENT_LINE, false, 1L);
        analyzer.continuationLine(FRAMEWORK_FRAME);
        analyzer.continuationLine(MOD_FRAME);
        analyzer.finish();
        assertEquals(1, row(analyzer.toJsonArray(), "examplemod").get("total").getAsInt());
    }

    // Fix round 1 item 2: a new record ends the wait for a frame.
    @Test
    void frameOfALaterRecordNamesNoMod() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("othermod"));
        analyzer.processLine(DATED_CLIENT_LINE);
        analyzer.processLine("[29Nov2026 12:00:01.000] [Server thread/ERROR]: something else broke");
        analyzer.processLine("	at com.othermod.client.Hud.<clinit>(Hud.java:3)");
        analyzer.finish();
        JsonArray rows = analyzer.toJsonArray();
        assertNull(row(rows, "othermod"));
        assertEquals(1, row(rows, "client_noise").get("total").getAsInt());
    }

    @Test
    void frameInTheSameRecordNamesTheMod() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("examplemod"));
        analyzer.processLine(DATED_CLIENT_LINE);
        analyzer.processLine(MOD_FRAME);
        analyzer.finish();
        assertEquals(1, row(analyzer.toJsonArray(), "examplemod").get("total").getAsInt());
    }

    // Fix round 1 item 4: a frame that names nothing keeps the wait open for a transformer id of the same record.
    @Test
    void unresolvedFrameDoesNotBeatALaterTransformerId() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("examplemod"));
        analyzer.processLine(DATED_CLIENT_LINE);
        analyzer.processLine("	at com.unknownvendor.client.Hud.<clinit>(Hud.java:3)");
        analyzer.processLine("	at TRANSFORMER/examplemod@1.0/com.examplemod.client.Hud.<clinit>(Hud.java:3)");
        analyzer.finish();
        JsonArray rows = analyzer.toJsonArray();
        assertEquals(1, row(rows, "examplemod").get("total").getAsInt());
        assertNull(row(rows, "client_noise"));
    }

    // Fix round 1 item 6: a frame that comes after the 40-line window is too late.
    @Test
    void waitTimesOutAfterFortyLines() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("examplemod"));
        analyzer.processLine(CLIENT_LINE);
        for (int i = 0; i < 40; i++) {
            analyzer.processLine("	at java.base/java.lang.Thread.run(Thread.java:" + i + ")");
        }
        analyzer.processLine(MOD_FRAME);
        analyzer.finish();
        JsonArray rows = analyzer.toJsonArray();
        assertNull(row(rows, "examplemod"));
        assertEquals(1, row(rows, "client_noise").get("total").getAsInt());
    }

    // Fix round 1 item 6: one waiting line over the cap pushes the oldest out as unnamed. The lines carry no timestamp, so
    // they all belong to one record and the frame still reaches the rest. The cap is small here on purpose: with a
    // 40-line wait the live cap of 50 cannot be reached (the oldest wait times out first), so it is a guard only.
    @Test
    void oneWaiterOverTheCapEvictsTheOldestAsUnnamed() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("examplemod"), null, 3);
        String bare = "Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER";
        for (int i = 0; i < 4; i++) {
            analyzer.processLine(bare);
        }
        analyzer.processLine(MOD_FRAME);
        analyzer.finish();
        JsonArray rows = analyzer.toJsonArray();
        assertEquals(1, row(rows, "client_noise").get("total").getAsInt());
        assertEquals(3, row(rows, "examplemod").get("total").getAsInt());
    }

    @Test
    void liveCapIsFiftyAndTheWindowIsForty() {
        assertEquals(50, ModLogAnalyzer.MAX_WAITING);
        assertEquals(40, LogKnownIssues.NEAR_LINES);
    }

    // Fix round 2: "Currently, X is ..." is the second line of the requires message, not an error of its own.
    private static final String REQ_LINE =
            "[17Jun2026 09:15:08.500] [modloading-worker-0/ERROR] [create/]: Mod create requires flywheel 1.0.0 or above";
    private static final String NOW_LINE =
            "[17Jun2026 09:15:08.501] [modloading-worker-0/ERROR] [create/]: Currently, flywheel is 0.11.3";

    @Test
    void requiresAndCurrentlyPairCountsOnce() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("create", "flywheel"));
        analyzer.processLine(REQ_LINE);
        analyzer.processLine(NOW_LINE);
        analyzer.finish();
        JsonArray rows = analyzer.toJsonArray();
        assertEquals(1, rows.size());
        assertEquals(1, row(rows, "create").get("total").getAsInt());
    }

    // A Currently line with no requires line above it counts as nothing: it is a continuation by its words alone.
    @Test
    void currentlyLineOnItsOwnIsNotCounted() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("create"));
        analyzer.processLine(NOW_LINE);
        analyzer.finish();
        assertEquals(0, analyzer.toJsonArray().size());
    }

    // A single line that carries the whole message is still one error.
    @Test
    void wholeMessageOnOneLineStillCounts() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("create"));
        analyzer.processLine("[17Jun2026 09:15:08.500] [main/ERROR] [create/]: Mod create requires flywheel 1.0.0 or above."
                + " Currently, flywheel is not installed");
        analyzer.finish();
        assertEquals(1, row(analyzer.toJsonArray(), "create").get("total").getAsInt());
    }

    // Fix round 3 N1: a [HH:MM:SS] [thread/LEVEL] line starts a record too.
    private static final String TIME_CLIENT_LINE =
            "[12:00:00] [main/ERROR]: Attempted to load class net/minecraft/client/gui/screens/Screen"
                    + " for invalid dist DEDICATED_SERVER";

    @Test
    void timeOnlyRecordEndsTheWait() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("othermod"));
        analyzer.processLine(TIME_CLIENT_LINE);
        analyzer.processLine("[12:00:05] [main/ERROR]: other");
        analyzer.processLine("	at com.othermod.X.y(X.java:1)");
        analyzer.finish();
        JsonArray rows = analyzer.toJsonArray();
        assertNull(row(rows, "othermod"));
        assertEquals(1, row(rows, "client_noise").get("total").getAsInt());
    }

    @Test
    void timeOnlyRecordWithMillisEndsTheWait() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("othermod"));
        analyzer.processLine(TIME_CLIENT_LINE);
        analyzer.processLine("[12:00:05.123] [Server thread/INFO]: other");
        analyzer.processLine("	at com.othermod.X.y(X.java:1)");
        analyzer.finish();
        assertNull(row(analyzer.toJsonArray(), "othermod"));
    }

    @Test
    void timeOnlyFrameDirectlyAfterTheClientLineStillNamesTheMod() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("examplemod"));
        analyzer.processLine(TIME_CLIENT_LINE);
        analyzer.processLine(MOD_FRAME);
        analyzer.finish();
        assertEquals(1, row(analyzer.toJsonArray(), "examplemod").get("total").getAsInt());
    }

    // Fix round 3 N5: the same line as the JS twin; both count it.
    @Test
    void wholeMessageTheRequiresItemCannotReadStillCounts() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("create", "flywheel"));
        analyzer.processLine("[17Jun2026 09:15:08.500] [modloading-worker-0/ERROR] [create/]: Mod my-mod requires flywheel"
                + " 1.0.0 or above. Currently, flywheel is 0.11.3");
        analyzer.finish();
        assertEquals(1, row(analyzer.toJsonArray(), "create").get("total").getAsInt());
    }

    // Final fix I1: a library logging under its own name still gets a row.
    @Test
    void installedLibraryLoggerGivesARow() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("examplelib", "examplemod"),
                ModResolver.of(List.of(), Set.of("examplelib")));
        analyzer.processLine("[12:00:01] [Server thread/ERROR] [examplelib/]: boom");
        assertEquals(1, row(analyzer.toJsonArray(), "examplelib").get("total").getAsInt());
    }

    // Final fix I2.
    @Test
    void displayNameAndHyphenLoggersNameTheUnderscoreId() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("example_mod"));
        analyzer.processLine("[12:00:01] [Server thread/ERROR] [Example Mod/]: boom");
        analyzer.processLine("[12:00:02] [Server thread/ERROR] [example-mod/]: boom");
        assertEquals(2, row(analyzer.toJsonArray(), "example_mod").get("total").getAsInt());
    }

    @Test
    void twoIdsThatFoldTheSameNameNoRow() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("example_mod", "examplemod"));
        analyzer.processLine("[12:00:01] [Server thread/ERROR] [Example Mod/]: boom");
        assertEquals(0, analyzer.toJsonArray().size());
    }

    // Final fix M2.
    @Test
    void dottedLoggerWhoseFirstSegmentIsTheModIdIsNamed() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of("examplemod"));
        analyzer.processLine("[12:00:01] [Server thread/ERROR] [examplemod.core.Thing/]: boom");
        assertEquals(1, row(analyzer.toJsonArray(), "examplemod").get("total").getAsInt());
    }
}
