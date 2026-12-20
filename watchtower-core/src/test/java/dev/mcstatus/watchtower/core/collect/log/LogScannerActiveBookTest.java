package dev.mcstatus.watchtower.core.collect.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.InstalledModIds;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** MN1 B1 item 1: the full scan reads the fatal-line and mod-list lists of the live book, not the jar's own. */
class LogScannerActiveBookTest {

    @BeforeEach
    void fresh() {
        InstalledModIds.clearForTests();
    }

    @AfterEach
    void reset() {
        RulebookHolder.install(null);
    }

    private static void installBook(Map<String, List<String>> changes) {
        var base = RulebookService.builtinBook();
        Map<String, List<String>> lists = new HashMap<>(base.lists());
        lists.putAll(changes);
        var next = new Rulebook(base.id(), base.version(), base.rules(), base.limits(), lists, base.text(),
                base.factsRead(), base.minWatchtower(), base.maxWatchtower());
        RulebookHolder.install(new RulebookService(next));
    }

    private static void latestLog(Path server, String text) throws IOException {
        Files.createDirectories(server.resolve("logs"));
        Files.writeString(server.resolve("logs").resolve("latest.log"), text, StandardCharsets.UTF_8);
    }

    private static JsonObject scan(Path server) {
        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        staging.add("events", new JsonArray());
        LogScanner.scanLogs(server.toString(), staging, 0, ReportConfig.builder().build(),
                ReportProgress.NOOP, Instant.now());
        return staging;
    }

    private static final String PACK_FATAL = "[28Nov2026 10:00:02.000] [main/ERROR]: zzpackfatalzz in boot";

    @Test
    void packFatalLineMakesTheCrashRow(@TempDir Path server) throws IOException {
        latestLog(server, "[28Nov2026 10:00:00.000] [main/INFO]: Starting\n" + PACK_FATAL + "\n"
                + "[28Nov2026 10:00:30.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server\n");
        JsonObject before = scan(server);
        assertFalse(before.getAsJsonObject("minecraft").has("new_crash_reports"), "built-in list does not know it");
        installBook(Map.of(LogFatalCrash.LIST, List.of("regex zzpackfatalzz")));
        JsonObject after = scan(server);
        assertTrue(after.getAsJsonObject("minecraft").has("new_crash_reports"), "the pack list is what the scan uses");
    }

    @Test
    void packModListPatternFillsTheInstalledSet(@TempDir Path server) throws IOException {
        latestLog(server, "[28Nov2026 10:00:00.000] [main/INFO]: zzpackmod zzexamplemod\n");
        assertEquals(Set.of(), LogScanner.installedIds(server.toString()));
        installBook(Map.of(LogModList.LIST, List.of("zzpackmod (\\w+)")));
        assertEquals(Set.of("zzexamplemod"), LogScanner.installedIds(server.toString()));
    }

    private static void installBookWithout(String list) {
        var base = RulebookService.builtinBook();
        Map<String, List<String>> lists = new HashMap<>(base.lists());
        lists.remove(list);
        var next = new Rulebook(base.id(), base.version(), base.rules(), base.limits(), lists, base.text(),
                base.factsRead(), base.minWatchtower(), base.maxWatchtower());
        RulebookHolder.install(new RulebookService(next));
    }

    @Test
    void fatalListLeftOutFallsBackAndEmptyIsHonoured() {
        installBookWithout(LogFatalCrash.LIST);
        assertSame(LogFatalCrash.builtin(), LogFatalCrash.active(), "a book without the list uses the built-in one");
        installBook(Map.of(LogFatalCrash.LIST, List.of()));
        assertNotSame(LogFatalCrash.builtin(), LogFatalCrash.active(), "an empty list is the pack's own answer");
    }

    @Test
    void modListLeftOutFallsBackAndEmptyIsHonoured() {
        installBookWithout(LogModList.LIST);
        assertSame(LogModList.builtin(), LogModList.active(), "a book without the list uses the built-in one");
        installBook(Map.of(LogModList.LIST, List.of()));
        assertNotSame(LogModList.builtin(), LogModList.active(), "an empty list is the pack's own answer");
    }
}
