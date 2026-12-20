package dev.mcstatus.watchtower.core.report.support;

import dev.mcstatus.watchtower.core.report.SupportSourcesTestAccess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R66: a crash that was ticking a player names that player. The pack is built the real way (compose), the
 * player is in neither the directory nor the online list, and the name must appear in no zip entry.
 */
class TickingPlayerRealPackTest {

    private static final String NAME = "Hana_Sky";

    private static final String CRASH = "---- Minecraft Crash Report ----\n"
            + "Time: 2026-11-20 10:00:00\n"
            + "Description: Ticking entity\n\n"
            + "java.lang.NullPointerException: Exception ticking world\n"
            + "\tat net.minecraft.server.level.ServerLevel.tickNonPassenger(ServerLevel.java:1)\n\n"
            + "-- Entity being ticked --\nDetails:\n"
            + "\tEntity Type: minecraft:player (net.minecraft.server.level.ServerPlayer)\n"
            + "\tEntity ID: 12\n"
            + "\tEntity Name: " + NAME + "\n"
            + "\tEntity's Exact location: 1.50, 64.00, -3.70\n";

    @TempDir
    Path temp;

    private String allEntries(String opsCrashEntries) throws Exception {
        return allEntries(opsCrashEntries, true, null);
    }

    private String allEntries(String opsCrashEntries, boolean crashFile, String factsDoc) throws Exception {
        Path serverDir = temp.resolve("server");
        Path watchtower = serverDir.resolve("watchtower");
        Files.createDirectories(watchtower);
        Files.createDirectories(serverDir.resolve("logs"));
        Files.createDirectories(serverDir.resolve("crash-reports"));
        Files.writeString(serverDir.resolve("logs/latest.log"), crashFile ? "x\n"
                : "[10:00:00] [main/INFO]: " + NAME + " joined the game\n", StandardCharsets.UTF_8);
        if (factsDoc != null) {
            Files.writeString(watchtower.resolve("watchtower-facts-2026-11-20_10-00-05.json"), factsDoc,
                    StandardCharsets.UTF_8);
        }
        if (crashFile) {
            Files.writeString(serverDir.resolve("crash-reports/crash-2026-11-20_10.00.00-server.txt"), CRASH,
                    StandardCharsets.UTF_8);
        }
        Files.writeString(watchtower.resolve("ops-cache.json"), "{\"schema_version\":3,\"activity\":{\"events\":[]},"
                + "\"issues_live\":[],\"crashes\":{\"entries\":" + opsCrashEntries + ",\"unreviewed\":0}}",
                StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("performance-rollups.json"), "{}", StandardCharsets.UTF_8);

        SupportComposeOptions opts = SupportComposeOptions.quickDefaults().toBuilder()
                .includeCrashes(true)
                .crashLastN(3)
                .hidePlayerNames(true)
                .build();
        SupportComposer.ComposeResult result = SupportComposer.compose(new SupportComposer.ComposeRequest(
                watchtower, serverDir,
                SupportSourcesTestAccess.forServer(serverDir, "files"),
                "test-host", "neoforge", "none", true, 15, opts, null, null, "1.2.0", "1.21.1", null));

        StringBuilder all = new StringBuilder();
        boolean sawCrashFile = false;
        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.getName().startsWith("evidence/crashes/")) {
                    sawCrashFile = true;
                }
                all.append("== ").append(e.getName()).append('\n')
                        .append(new String(zip.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8)).append('\n');
            }
        }
        assertTrue(sawCrashFile || !crashFile, "the crash report must be in the pack for this test to mean anything");
        return all.toString();
    }

    @Test
    void crashedPlayerNotInTheDirectoryIsHiddenInEveryEntry() throws Exception {
        String all = allEntries("[]");
        assertFalse(all.toLowerCase().contains(NAME.toLowerCase()), "player name leaked into the pack");
    }

    /**
     * The saved health report facts carry optional.crash_summaries[].ticking (the ops-cache crash rows never do).
     * The player is in no directory, no online list and no crash file here, only in the log line and the facts.
     */
    @Test
    void tickingNameInTheSavedFactsIsHiddenToo() throws Exception {
        String facts = "{\"optional\":{\"crash_summaries\":[{\"file\":\"crash-2026-11-20_10.00.00-server.txt\","
                + "\"ticking\":{\"kind\":\"entity\",\"type\":\"minecraft:player\",\"pos\":\"1, 64, -4\","
                + "\"player\":true,\"player_name\":\"" + NAME + "\"},"
                + "\"rule_summary\":\"The server crashed while ticking the player " + NAME + " at 1, 64, -4.\"}]}}";
        String all = allEntries("[]", false, facts);
        assertFalse(all.toLowerCase().contains(NAME.toLowerCase()), "player name leaked into the pack");
    }
}
