package dev.mcstatus.watchtower.core.collect.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** LL2 #5: a boot that stops with no Done line and no crash report gets a crash summary from latest.log. */
class LogFatalCrashTest {

    @TempDir
    java.nio.file.Path serverDir;

    private static final String DEP_1 = "[28Nov2026 10:00:01.100] [main/ERROR] [FMLLoader/]: "
            + "Mod examplemod requires azurelib 2.3.0 or above";
    private static final String DEP_2 = "[28Nov2026 10:00:01.101] [main/ERROR] [FMLLoader/]: "
            + "Currently, azurelib is 2.0.1";
    private static final String MIXIN = "[28Nov2026 10:00:02.200] [main/ERROR] [mixin/]: "
            + "Mixin apply failed examplemod.mixins.json:ExampleMixin from mod othermod -> net.minecraft.Foo";
    private static final String DONE = "[28Nov2026 10:00:20.000] [Server thread/INFO] [minecraft/DedicatedServer]: "
            + "Done (12.3s)! For help, type \"help\"";
    private static final String STOP = "[28Nov2026 10:00:30.000] [Server thread/INFO] [minecraft/MinecraftServer]: "
            + "Stopping server";

    private static final LogFatalCrash BOOK = LogFatalCrash.builtin();

    private static String ruleId(JsonObject crash) {
        return CrashClassifier.classifyFull(crash, CrashClassifier.ClassifyContext.empty()).ruleId();
    }

    @Test
    void dependencyRangeStopIsCrash() {
        Optional<JsonObject> rec = BOOK.fromBootWindow(List.of(DEP_1, DEP_2, STOP), false, false);
        assertTrue(rec.isPresent());
        assertEquals("latest_log", rec.get().get("source").getAsString());
        assertTrue(rec.get().get("log_excerpt").getAsString().contains("azurelib is 2.0.1"));
        assertEquals("crash.mod.load-dependency", ruleId(rec.get()));
        assertEquals(CrashClassifier.FK_MOD_LOAD_DEPENDENCY,
                CrashClassifier.classify(rec.get()).failureKind());
    }

    @Test
    void mixinApplyStopIsCrash() {
        Optional<JsonObject> rec = BOOK.fromBootWindow(List.of(MIXIN, STOP), false, false);
        assertTrue(rec.isPresent());
        assertEquals("crash.mod.load-mixin", ruleId(rec.get()));
        CrashClassifier.Classification c = CrashClassifier.classify(rec.get());
        assertEquals("othermod", c.primaryModId());
    }

    @Test
    void recoveredMixinIsNotCrash() {
        assertTrue(BOOK.fromBootWindow(List.of(MIXIN, DONE), true, false).isEmpty());
    }

    // LL2 final fix C (M1): the crash-report announcement after an ERROR stack is not itself a fatal line.
    private static final String ANNOUNCE = "[28Nov2026 10:00:03.000] [main/FATAL] [net.minecraft.server.Main/]: "
            + "Preparing crash report with UUID 00000000-0000-0000-0000-000000000000";

    @Test
    void crashReportAnnouncementAloneIsNotFatal() {
        String err = "[28Nov2026 10:00:02.900] [main/ERROR] [net.minecraft.server.Main/]: Failed to start the server";
        assertTrue(BOOK.fromBootWindow(List.of(err, "	at java.base/java.lang.Thread.run(Thread.java:1)", ANNOUNCE, STOP),
                false, false).isEmpty());
    }

    @Test
    void otherFatalLineStillCounts() {
        String fatal = "[28Nov2026 10:00:03.000] [main/FATAL] [net.minecraft.server.Main/]: Failed to start the server";
        assertTrue(BOOK.fromBootWindow(List.of(fatal, ANNOUNCE, STOP), false, false).isPresent());
    }

    // RFC E9.1: does a world-lock failure at boot reach crash.text.scan? Window A is the NeoForge format, window B the
    // plain (Paper) format whose Failed-to-start line is only ERROR level.
    @Test
    void lockErrorAtBootProbe() {
        String lock = "net.minecraft.util.DirectoryLock$LockException: /srv/mc/./world/session.lock: already locked "
                + "(possibly by other Minecraft instance?)";
        List<String> a = List.of(
                "[11Dec2026 10:00:01.000] [main/ERROR] [net.minecraft.server.Main/FATAL]: Failed to start the minecraft server",
                "java.lang.RuntimeException: " + lock);
        List<String> b = List.of(
                "[05:05:50 ERROR]: Failed to start the minecraft server",
                "net.minecraft.util.SessionLock$ExceptionWorldConflict: /mnt/ssd/minecraft_server/./world/session.lock: "
                        + "already locked (possibly by other Minecraft instance?)");
        Optional<JsonObject> ra = BOOK.fromBootWindow(a, false, false);
        assertTrue(ra.isPresent());
        assertTrue(LogFatalCrash.loudText(ra.get().get("log_excerpt").getAsString())
                .contains("session.lock: already locked"));
        assertTrue(BOOK.fromBootWindow(b, false, false).isEmpty());
    }

    @Test
    void ownerStopIsNotCrash() {
        assertTrue(BOOK.fromBootWindow(List.of(STOP), false, false).isEmpty());
    }

    @Test
    void reportPresentWins() {
        assertTrue(BOOK.fromBootWindow(List.of(DEP_1, DEP_2), false, true).isEmpty());
        // Control (MN1 B2): the same lines with no report present are a crash.
        assertTrue(BOOK.fromBootWindow(List.of(DEP_1, DEP_2), false, false).isPresent());
    }

    @Test
    void patternsComeFromList() {
        LogFatalCrash custom = LogFatalCrash.of(List.of("regex mycustomfatal"));
        assertTrue(custom.fromBootWindow(List.of("x mycustomfatal y"), false, false).isPresent());
        assertTrue(custom.fromBootWindow(List.of("ModLoadingException: boom"), false, false).isEmpty());
        String tooLong = "regex " + "a".repeat(201);
        LogFatalCrash bad = LogFatalCrash.of(List.of(tooLong, "regex mycustomfatal"));
        assertEquals(1, bad.problems().size());
        assertTrue(bad.fromBootWindow(List.of("mycustomfatal"), false, false).isPresent());
        assertFalse(bad.fromBootWindow(List.of("a".repeat(201)), false, false).isPresent());
    }

    @Test
    void excerptIsRedactedAndCapped() {
        java.util.ArrayList<String> lines = new java.util.ArrayList<>();
        lines.add("[28Nov2026 10:00:01.100] [main/ERROR] [x/]: ModLoadingException from 203.0.113.7");
        for (int i = 0; i < 300; i++) {
            lines.add("more " + i);
        }
        JsonObject rec = BOOK.fromBootWindow(lines, false, false).orElseThrow();
        String ex = rec.get("log_excerpt").getAsString();
        assertFalse(ex.contains("203.0.113.7"));
        assertEquals(LogFatalCrash.MAX_EXCERPT_LINES, ex.split("\n").length);
    }

    @Test
    void builtinListHasNoProblems() {
        assertTrue(LogFatalCrash.problems(
                dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook().lists().get(LogFatalCrash.LIST))
                .isEmpty());
    }

    private JsonObject scanWith(String log, boolean crashReport) throws Exception {
        return scanWith(log, crashReport, false);
    }

    private JsonObject scanWith(String log, boolean crashReport, boolean javaRunning) throws Exception {
        java.nio.file.Path logs = java.nio.file.Files.createDirectories(serverDir.resolve("logs"));
        java.nio.file.Files.writeString(logs.resolve("latest.log"), log, java.nio.charset.StandardCharsets.UTF_8);
        if (crashReport) {
            java.nio.file.Path cr = java.nio.file.Files.createDirectories(serverDir.resolve("crash-reports"));
            java.nio.file.Files.writeString(cr.resolve("crash-2026-11-28_10.00.00-server.txt"), "---- Minecraft Crash Report ----\n");
        }
        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        staging.add("events", new com.google.gson.JsonArray());
        dev.mcstatus.watchtower.core.collect.log.LogScanner.scanLogs(serverDir.toString(), staging, 0,
                dev.mcstatus.watchtower.core.report.engine.ReportConfig.builder().javaRunning(javaRunning).build(),
                dev.mcstatus.watchtower.core.report.ReportProgress.NOOP, java.time.Instant.now());
        return staging;
    }

    @Test
    void logScannerAddsTheCrashRowWhenBootStopped() throws Exception {
        JsonObject staging = scanWith(DEP_1 + "\n" + DEP_2 + "\n" + STOP + "\n", false);
        var reports = staging.getAsJsonObject("minecraft").getAsJsonArray("new_crash_reports");
        assertEquals(1, reports.size());
        assertEquals("latest_log", reports.get(0).getAsJsonObject().get("source").getAsString());
    }

    @Test
    void logScannerAddsNothingWhenBootFinishedOrReportExists() throws Exception {
        JsonObject done = scanWith(MIXIN + "\n" + DONE + "\n", false);
        assertFalse(done.getAsJsonObject("minecraft").has("new_crash_reports")
                && done.getAsJsonObject("minecraft").getAsJsonArray("new_crash_reports").size() > 0);
    }

    @Test
    void logScannerSkipsWhenCrashReportExists() throws Exception {
        JsonObject withReport = scanWith(DEP_1 + "\n" + DEP_2 + "\n", true);
        assertFalse(withReport.getAsJsonObject("minecraft").has("new_crash_reports")
                && withReport.getAsJsonObject("minecraft").getAsJsonArray("new_crash_reports").size() > 0);
    }

    private static final String STOPPED = DONE + "\n[28Nov2026 10:05:00.000] [Server thread/ERROR] [minecraft/MinecraftServer]: Encountered an unexpected exception\n"
            + "java.lang.NullPointerException: x\n\tat TRANSFORMER/examplemod@1.0/com.ex.examplemod.A.run(A.java:1)\n"
            + "[28Nov2026 10:05:00.100] [Server thread/FATAL] [net.neoforged.neoforge.common.NeoForgeMod/]: Preparing crash report with UUID 0\n";

    /** LL4 #8: a server that was running and stopped on an exception, with no report file. */
    @Test
    void logScannerAddsTheStopAfterDoneOnlyWithoutAReportAndWhenTheServerIsDown() throws Exception {
        var reports = scanWith(STOPPED, false, false).getAsJsonObject("minecraft").getAsJsonArray("new_crash_reports");
        assertEquals(1, reports.size());
        assertEquals("examplemod", reports.get(0).getAsJsonObject().get("primary_mod_id").getAsString());
        assertEquals("java.lang.NullPointerException: x", reports.get(0).getAsJsonObject().get("exception").getAsString());
        assertEquals(0, rowCount(scanWith(STOPPED, false, true)));
        assertEquals(0, rowCount(scanWith(STOPPED, true, false)));
    }

    private static final String BOOT_B_START = "[28Nov2026 11:00:00.000] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher starting";
    private static final String BOOT_B_DEP = "[28Nov2026 11:00:01.100] [main/ERROR] [FMLLoader/]: "
            + "Mod examplemod requires azurelib 2.3.0 or above";

    private static com.google.gson.JsonObject firstRecord(JsonObject staging) {
        return staging.getAsJsonObject("minecraft").getAsJsonArray("new_crash_reports").get(0).getAsJsonObject();
    }

    @Test
    void sameBootRescanKeepsKey() throws Exception {
        String a = firstRecord(scanWith(DEP_1 + "\n" + DEP_2 + "\n" + STOP + "\n", false)).get("file").getAsString();
        String b = firstRecord(scanWith(DEP_1 + "\n" + DEP_2 + "\n" + STOP + "\n", false)).get("file").getAsString();
        assertEquals(a, b);
        assertTrue(a.startsWith("latest-") && a.endsWith(".log"), a);
    }

    @Test
    void ackedLogCrashDoesNotHideNextBoot() throws Exception {
        String keyA = firstRecord(scanWith(DEP_1 + "\n" + DEP_2 + "\n" + STOP + "\n", false)).get("file").getAsString();
        String keyB = firstRecord(scanWith(BOOT_B_START + "\n" + BOOT_B_DEP + "\n" + STOP + "\n", false))
                .get("file").getAsString();
        JsonObject acks = new JsonObject();
        acks.add(keyA, new JsonObject());
        assertTrue(dev.mcstatus.watchtower.core.report.CrashReviewState.isCrashAcked(acks, keyA));
        assertFalse(dev.mcstatus.watchtower.core.report.CrashReviewState.isCrashAcked(acks, keyB));
    }

    private JsonObject scanWithReportAt(String log, java.time.LocalDateTime reportTime, boolean unknown) throws Exception {
        java.nio.file.Path logs = java.nio.file.Files.createDirectories(serverDir.resolve("logs"));
        java.nio.file.Files.writeString(logs.resolve("latest.log"), log, java.nio.charset.StandardCharsets.UTF_8);
        if (reportTime != null) {
            java.nio.file.Path cr = java.nio.file.Files.createDirectories(serverDir.resolve("crash-reports"));
            java.nio.file.Path f = cr.resolve("crash-2026-11-28_08.00.00-server.txt");
            java.nio.file.Files.writeString(f, "---- Minecraft Crash Report ----\n");
            f.toFile().setLastModified(reportTime.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli());
        }
        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        staging.add("events", new com.google.gson.JsonArray());
        dev.mcstatus.watchtower.core.collect.log.LogScanner.scanLogs(serverDir.toString(), staging, 0,
                dev.mcstatus.watchtower.core.report.engine.ReportConfig.builder()
                        .javaRunning(false).javaRunningUnknown(unknown).build(),
                dev.mcstatus.watchtower.core.report.ReportProgress.NOOP, java.time.Instant.now());
        return staging;
    }

    private static int rowCount(JsonObject staging) {
        return staging.getAsJsonObject("minecraft").has("new_crash_reports")
                ? staging.getAsJsonObject("minecraft").getAsJsonArray("new_crash_reports").size() : 0;
    }

    /** I7: a report from an earlier run does not hide a later failed boot. */
    @Test
    void olderReportDoesNotHideFailedBoot() throws Exception {
        JsonObject staging = scanWithReportAt(DEP_1 + "\n" + DEP_2 + "\n" + STOP + "\n",
                java.time.LocalDateTime.of(2026, 11, 28, 8, 0, 0), false);
        assertEquals(1, rowCount(staging));
    }

    @Test
    void reportFromThisBootSuppressesRow() throws Exception {
        JsonObject staging = scanWithReportAt(DEP_1 + "\n" + DEP_2 + "\n" + STOP + "\n",
                java.time.LocalDateTime.of(2026, 11, 28, 10, 0, 5), false);
        assertEquals(0, rowCount(staging));
    }

    /**
     * The CLI says liveness is unknown when there is no world/session.lock, which is what a first boot that failed
     * during mod loading leaves behind. That boot still gets its log-only row.
     */
    @Test
    void unknownLivenessStillBuildsRow() throws Exception {
        JsonObject staging = scanWithReportAt(DEP_1 + "\n" + DEP_2 + "\n" + STOP + "\n", null, true);
        assertEquals(1, rowCount(staging));
    }

    /** I5 Java twin: the row holds no raw address or user folder. */
    @Test
    void rowFieldsAreRedactedInJava() throws Exception {
        String line = "[28Nov2026 10:00:01.100] [main/ERROR] [FMLLoader/]: Mod examplemod requires azurelib 2.3.0 or above"
                + " at 203.0.113.7 in C:\\Users\\someone\\mods";
        JsonObject rec = firstRecord(scanWith(line + "\n" + STOP + "\n", false));
        for (String k : new String[] {"quote", "summary", "description", "exception", "log_excerpt"}) {
            String v = rec.get(k).getAsString();
            assertFalse(v.contains("203.0.113.7"), k + ": " + v);
            assertFalse(v.contains("someone"), k + ": " + v);
        }
    }

    @Test
    void bootStillRunningIsNotCrash() throws Exception {
        JsonObject running = scanWith(DEP_1 + "\n" + DEP_2 + "\n", false, true);
        assertFalse(running.getAsJsonObject("minecraft").has("new_crash_reports")
                && running.getAsJsonObject("minecraft").getAsJsonArray("new_crash_reports").size() > 0);
    }

    // LL3 Task 2: log-only crash mod naming. The cases are shared with the DR viewer.
    private static com.google.gson.JsonObject modCases() throws Exception {
        java.nio.file.Path p = java.nio.file.Path.of("").toAbsolutePath();
        while (p != null) {
            java.nio.file.Path f = p.resolve("samples").resolve("rulebook-conformance")
                    .resolve("log-only-crash-mods.json");
            if (java.nio.file.Files.isRegularFile(f)) {
                return com.google.gson.JsonParser.parseString(
                        java.nio.file.Files.readString(f, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            }
            p = p.getParent();
        }
        throw new AssertionError("log-only-crash-mods.json was not found");
    }

    private static List<String> caseLines(String id) throws Exception {
        for (var el : modCases().getAsJsonArray("cases")) {
            JsonObject c = el.getAsJsonObject();
            if (id.equals(c.get("id").getAsString())) {
                List<String> out = new java.util.ArrayList<>();
                c.getAsJsonArray("lines").forEach(l -> out.add(l.getAsString()));
                return out;
            }
        }
        throw new AssertionError("no case " + id);
    }

    private static String modOf(String id) throws Exception {
        List<String> lines = caseLines(id);
        JsonObject rec = BOOK.fromBootWindow(lines, false, false, LogModList.builtin().installed(lines)).orElseThrow();
        return rec.has("primary_mod_id") ? rec.get("primary_mod_id").getAsString() : null;
    }

    @Test
    void frameModNamedWhenInstalled() throws Exception {
        // A frame with no TRANSFORMER id names none. Its class is kept for the jar class index (LL4 task 10 round 4).
        assertEquals(null, modOf("frameModNamedWhenInstalled"));
        List<String> lines = caseLines("frameModNamedWhenInstalled");
        assertEquals("com.beta.core.Thing", BOOK.fromBootWindow(lines, false, false, LogModList.builtin().installed(lines))
                .orElseThrow().get("first_class").getAsString());
        assertEquals("beta", modOf("frameWithTransformerPrefix"));
    }

    @Test
    void namedModNotInstalledNamesNone() throws Exception {
        assertEquals(null, modOf("namedModNotInstalledNamesNone"));
        assertEquals("foo", modOf("namedModInstalledKept"));
    }

    @Test
    void noModListKeepsNamedMod() throws Exception {
        assertEquals("foo", modOf("noModListKeepsNamedMod"));
        // The old three-argument form keeps today's behaviour.
        List<String> lines = caseLines("noModListKeepsNamedMod");
        assertEquals("foo", BOOK.fromBootWindow(lines, false, false).orElseThrow().get("primary_mod_id").getAsString());
    }

    @Test
    void ambiguousFrameNamesNone() throws Exception {
        assertEquals(null, modOf("ambiguousFrameNamesNone"));
        // Guard: with the frame of the second mod gone the same window names a mod, so the null above is the ambiguity.
        List<String> lines = caseLines("ambiguousFrameNamesNone");
        lines.removeIf(s -> s.contains("TRANSFORMER/beta@"));
        JsonObject rec = BOOK.fromBootWindow(lines, false, false, java.util.Set.of("alpha")).orElseThrow();
        assertEquals("alpha", rec.get("primary_mod_id").getAsString());
    }

    @Test
    void aFrameWithNoIdGivesOnlyItsClass() {
        List<String> lines = List.of("\tat dev.examplevendor.core.X.run(X.java:5)");
        assertEquals("dev.examplevendor.core.X", dev.mcstatus.watchtower.core.collect.CrashStack.firstClass(
                dev.mcstatus.watchtower.core.collect.CrashStack.read(lines)));
    }

    @Test
    void upperCaseLibraryEntryStillMatches() {
        assertTrue(LogFatalCrash.libraryOf(List.of("Athena", "XaeroLib")).containsAll(List.of("athena", "xaerolib")));
    }

    // LL3 Task 3: the announcement line takes the exception text from the boot window above it.
    private static final LogFatalCrash WITH_ANNOUNCE = LogFatalCrash.of(List.of(
            "announce regex /FATAL\\].*Preparing crash report", "regex ModLoadingException"));
    private static final String BOOT_START = "[28Nov2026 10:00:00.000] [main/INFO] "
            + "[cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher starting: java version 21";
    private static final String EXC = "[28Nov2026 10:00:02.900] [main/ERROR] [net.minecraft.server.Main/]: "
            + "java.lang.IllegalStateException: Bad thing";
    private static final String AT = "\tat java.base/java.lang.Thread.run(Thread.java:1)";

    @Test
    void announceLineTakesExceptionAbove() {
        JsonObject rec = WITH_ANNOUNCE.fromBootWindow(List.of(BOOT_START, EXC, AT, AT, ANNOUNCE, STOP), false, false)
                .orElseThrow();
        assertEquals("java.lang.IllegalStateException: Bad thing", rec.get("exception").getAsString());
        assertEquals("java.lang.IllegalStateException: Bad thing", rec.get("description").getAsString());
        // The quote stays the fatal line (its UUID is redacted).
        String quote = rec.get("quote").getAsString();
        assertTrue(quote.contains("[main/FATAL]") && quote.contains("Preparing crash report"), quote);
    }

    @Test
    void announceWithNoExceptionKeepsToday() {
        String info = "[28Nov2026 10:00:02.900] [main/INFO] [net.minecraft.server.Main/]: Loading things";
        JsonObject rec = WITH_ANNOUNCE.fromBootWindow(List.of(BOOT_START, info, ANNOUNCE, STOP), false, false)
                .orElseThrow();
        assertTrue(rec.get("exception").getAsString().startsWith("Preparing crash report"));
        // Control (MN1 B2): the same window with an exception in it does use that exception. With the scan
        // off the line above is never taken, so this fails, and the test no longer passes with the scan off.
        JsonObject withExc = WITH_ANNOUNCE.fromBootWindow(List.of(BOOT_START, EXC, info, ANNOUNCE, STOP), false, false)
                .orElseThrow();
        assertEquals("java.lang.IllegalStateException: Bad thing", withExc.get("exception").getAsString());
    }

    @Test
    void exceptionInEarlierBootNotUsed() {
        List<String> lines = List.of(EXC, AT, BOOT_START, ANNOUNCE, STOP);
        JsonObject rec = WITH_ANNOUNCE.fromBootWindow(lines, false, false).orElseThrow();
        assertTrue(rec.get("exception").getAsString().startsWith("Preparing crash report"));
        // Control (MN1 B2): take the boot start out and the same exception is used, so the stop at the boot
        // start is what kept it out above. With the stop removed the first assert fails.
        JsonObject sameBoot = WITH_ANNOUNCE.fromBootWindow(List.of(EXC, AT, ANNOUNCE, STOP), false, false)
                .orElseThrow();
        assertEquals("java.lang.IllegalStateException: Bad thing", sameBoot.get("exception").getAsString());
    }

    @Test
    void aFrameOfAStrangerAboveNamesNone() throws Exception {
        // LL4 final review B1: the frame on top has no id and is no library, so the mod under it is not proven. Was: beta.
        assertEquals(null, modOf("libraryFrameNotNamed"));
    }

    @Test
    void sharedCasesAllCovered() throws Exception {
        for (var el : modCases().getAsJsonArray("cases")) {
            JsonObject c = el.getAsJsonObject();
            String want = c.get("expect").isJsonNull() ? null : c.get("expect").getAsString();
            assertEquals(want, modOf(c.get("id").getAsString()), c.get("id").getAsString());
        }
    }

    @Test
    void logScannerNamesFrameModFromTheLogList() throws Exception {
        String log = String.join("\n", caseLines("frameWithTransformerPrefix")) + "\n" + STOP + "\n";
        JsonObject rec = firstRecord(scanWith(log, false));
        assertEquals("beta", rec.get("primary_mod_id").getAsString());
    }

    // LL3 Task 16a: the built-in list has an announce item that needs an exception above it.
    @Test
    void builtinAnnounceTakesExceptionAbove() {
        String err = "[28Nov2026 10:00:02.900] [main/ERROR] [net.minecraft.server.Main/]: "
                + "java.lang.IllegalStateException: test";
        JsonObject rec = BOOK.fromBootWindow(List.of(BOOT_START, err, AT, ANNOUNCE, STOP), false, false).orElseThrow();
        assertTrue(rec.get("exception").getAsString().startsWith("java.lang.IllegalStateException"),
                rec.get("exception").getAsString());
    }

    @Test
    void builtinAnnounceWithNoExceptionGivesNoRow() {
        String info = "[28Nov2026 10:00:02.900] [main/INFO] [net.minecraft.server.Main/]: Loading things";
        assertTrue(BOOK.fromBootWindow(List.of(BOOT_START, info, ANNOUNCE, STOP), false, false).isEmpty());
        assertTrue(BOOK.fromBootWindow(List.of(BOOT_START, ANNOUNCE, STOP), false, false).isEmpty());
    }

    @Test
    void builtinAnnounceWithReportPresentGivesNoRow() {
        String err = "[28Nov2026 10:00:02.900] [main/ERROR] [net.minecraft.server.Main/]: "
                + "java.lang.IllegalStateException: test";
        assertTrue(BOOK.fromBootWindow(List.of(BOOT_START, err, ANNOUNCE, STOP), false, true).isEmpty());
        // Control (MN1 B2): the same window with no report present is a crash, so the empty result above
        // comes from the report flag and nothing else.
        assertTrue(BOOK.fromBootWindow(List.of(BOOT_START, err, ANNOUNCE, STOP), false, false).isPresent());
    }

    // LL3 Task 16a fix round 1: only an ERROR or FATAL entry counts, and only within the scan size.
    private static final String WARN_EXC = "[28Nov2026 10:00:01.000] [main/WARN] [net.minecraft.server.Main/]: "
            + "java.lang.RuntimeException: old";
    private static final String REAL_EXC = "[28Nov2026 10:00:02.900] [main/ERROR] [net.minecraft.server.Main/]: "
            + "java.lang.IllegalStateException: real";
    private static final String FILLER = "[28Nov2026 10:00:02.000] [main/INFO] [net.minecraft.server.Main/]: Loading";

    @Test
    void builtinAnnounceIgnoresWarnException() {
        assertTrue(BOOK.fromBootWindow(List.of(BOOT_START, WARN_EXC, AT, FILLER, ANNOUNCE, STOP), false, false)
                .isEmpty());
    }

    @Test
    void builtinAnnouncePrefersErrorOverEarlierWarn() {
        JsonObject rec = BOOK.fromBootWindow(List.of(BOOT_START, WARN_EXC, AT, FILLER, REAL_EXC, AT, ANNOUNCE, STOP),
                false, false).orElseThrow();
        assertTrue(rec.get("exception").getAsString().startsWith("java.lang.IllegalStateException"),
                rec.get("exception").getAsString());
    }

    @Test
    void builtinAnnounceIgnoresExceptionBeyondScanSize() {
        List<String> lines = new java.util.ArrayList<>();
        lines.add(BOOT_START);
        lines.add(REAL_EXC);
        for (int i = 0; i < 250; i++) {
            lines.add(FILLER);
        }
        lines.add(ANNOUNCE);
        lines.add(STOP);
        assertTrue(BOOK.fromBootWindow(lines, false, false).isEmpty());
    }

    // LL3 final review I1: an exception line with no leveled line above it must not throw.
    @Test
    void builtinAnnounceWithUnleveledExceptionDoesNotThrow() {
        assertTrue(BOOK.fromBootWindow(List.of(BOOT_START, "java.lang.IllegalStateException: bare", ANNOUNCE, STOP),
                false, false).isEmpty());
    }

    // LL5 Task 6 (Patch 10): separate fatal RegistryDataLoader.load boot blockers from non-fatal parse warnings.
    @Test
    void registryDataLoaderAbortBeforeDoneEmitsWorldgenBootBlocker() {
        List<String> lines = List.of(
                BOOT_START,
                "[28Nov2026 10:00:01.100] [main/ERROR] [net.minecraft.resources.RegistryDataLoader/]: Loading errors encountered:",
                "> Errors in registry minecraft:worldgen/placed_feature:",
                ">> Errors in element mypack:cool_tree:",
                "java.lang.IllegalStateException: Failed to get element ResourceKey[minecraft:worldgen/configured_feature / mypack:missing_tree]"
        );
        Optional<JsonObject> rec = BOOK.fromBootWindow(lines, false, false);
        assertTrue(rec.isPresent());
        assertEquals("crash.mod.load-worldgen", ruleId(rec.get()));
        assertEquals(CrashClassifier.FK_MOD_LOAD_WORLDGEN, CrashClassifier.classify(rec.get()).failureKind());

        List<String> errorsTreeOnly = List.of(
                BOOT_START,
                "> Errors in registry minecraft:worldgen/biome:",
                ">> Errors in element mypack:bad_biome:",
                "java.lang.IllegalStateException: Failed to get element ResourceKey[minecraft:worldgen/configured_feature / mypack:missing]"
        );
        Optional<JsonObject> treeRec = BOOK.fromBootWindow(errorsTreeOnly, false, false);
        assertTrue(treeRec.isPresent());
        assertEquals("crash.mod.load-worldgen", ruleId(treeRec.get()));
    }

    @Test
    void nonFatalParseWarningReachingDoneStaysNonFatal() throws Exception {
        String parseWarn = "[28Nov2026 10:00:01.100] [Worker-Main-1/ERROR] [net.minecraft.world.level.storage.loot.LootDataType/]: "
                + "Couldn't parse element ResourceKey[minecraft:root / minecraft:loot_table]:alphamod:a - "
                + "Failed to parse either. First: Failed to get element ResourceKey[minecraft:item / gamma:x]; Second: Not a json array: {}";
        assertTrue(BOOK.fromBootWindow(List.of(BOOT_START, parseWarn, DONE), true, false).isEmpty());
        assertTrue(BOOK.fromBootWindow(List.of(BOOT_START, parseWarn), false, false).isEmpty());
        JsonObject done = scanWith(BOOT_START + "\n" + parseWarn + "\n" + DONE + "\n", false);
        assertEquals(0, rowCount(done));
    }

    // LL5 Task 8 (Patch 12, 2421042407): host panel "[Error]"/"[Fatal]" lines count as server lines.
    @Test
    void panelErrorPrefixWithFatalExceptionIsServerCrash() {
        List<String> lines = List.of(
                "13:15:19  [Error] [net.neoforged.fml.ModContainer/LOADING]: Caught exception during event "
                        + "net.neoforged.neoforge.registries.RegisterEvent@7b267d24 dispatch for modid examplemod",
                "java.lang.RuntimeException: Attempted to load class net/minecraft/client/particle/Particle for invalid dist DEDICATED_SERVER",
                "at MC-BOOTSTRAP/fml_loader@4.0.18/net.neoforged.fml.common.asm.RuntimeDistCleaner.processClassWithFlags(RuntimeDistCleaner.java:60)",
                "at TRANSFORMER/examplemod@1.0/com.example.examplemod.ExampleParticles.register(ExampleParticles.java:20)",
                "13:15:20  [Fatal] [net.neoforged.neoforge.server.loading.ServerModLoader/]: Preparing crash report with UUID 00000000-0000-0000-0000-000000000000");
        Optional<JsonObject> rec = BOOK.fromBootWindow(lines, false, false);
        assertTrue(rec.isPresent());
        assertEquals("crash.mod.client-on-server", ruleId(rec.get()));
    }

    // LL5 Task 8 (Patch 12, 2600738506): a client class refused by RuntimeDistCleaner, then the server stops with no Done.
    private static final String DIST_CAUGHT = "[28Nov2026 10:00:05.000] [main/ERROR] [net.neoforged.fml.ModContainer/LOADING]: "
            + "Caught exception during event net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent@1a2b3c dispatch for modid examplemod";
    private static final List<String> DIST_STACK = List.of(
            "java.lang.RuntimeException: Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER",
            "\tat MC-BOOTSTRAP/fml_loader@4.0.24/net.neoforged.fml.common.asm.RuntimeDistCleaner.processClassWithFlags(RuntimeDistCleaner.java:60)",
            "\tat TRANSFORMER/examplemod@1.0/com.example.examplemod.ExampleMod.setup(ExampleMod.java:20)");

    @Test
    void runtimeDistCleanerThenStoppingServerIsClientOnServerCrash() {
        List<String> lines = new java.util.ArrayList<>();
        lines.add(BOOT_START);
        lines.add(DIST_CAUGHT);
        lines.addAll(DIST_STACK);
        lines.add(STOP);
        Optional<JsonObject> rec = BOOK.fromBootWindow(lines, false, false);
        assertTrue(rec.isPresent());
        assertEquals("crash.mod.client-on-server", ruleId(rec.get()));
    }

    @Test
    void runtimeDistCleanerProbeThatReachesDoneIsNotCrash() {
        List<String> lines = new java.util.ArrayList<>();
        lines.add(BOOT_START);
        lines.add(DIST_CAUGHT);
        lines.addAll(DIST_STACK);
        lines.add(DONE);
        assertTrue(BOOK.fromBootWindow(lines, true, false).isEmpty());
    }
}
