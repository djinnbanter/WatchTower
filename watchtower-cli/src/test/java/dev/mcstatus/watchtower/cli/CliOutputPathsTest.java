package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.cli.ServerLiveness.Liveness;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.ops.JsonOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CliOutputPathsTest {

    private static final String REFUSAL = "The output folder cannot be inside mods/. Pick another folder.";
    private static final String INTO_LIVE_REFUSAL = "The server is running (or WatchTower could not tell)."
            + " Stop it first, or run without --into-live.";
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-11-02T10:30:05Z"), ZoneId.of("UTC"));

    @TempDir
    Path server;

    @TempDir
    Path elsewhere;

    @Test
    void reportDefaultUnderCliFolder() {
        assertEquals(WatchtowerFiles.root(server).resolve("cli").resolve("report-20261102-103005"),
                CliOutputPaths.reportDefault(server, CLOCK));
        assertEquals(WatchtowerFiles.root(server).resolve("cli").resolve("forensics-20261102-103005"),
                CliOutputPaths.forensicsDefault(server, CLOCK));
    }

    @Test
    void drDefaultUnderDrFolder() {
        assertEquals(WatchtowerFiles.root(server).resolve("dr"), CliOutputPaths.drDefault(server));
    }

    @Test
    void drWithoutOutWritesUnderDrFolderNotWorkingFolder() throws Exception {
        writeLogs();
        Path cwd = Path.of("").toAbsolutePath();
        List<String> before = zipsIn(cwd);
        Captured r = run("dr", "--server", server.toString(), "--minutes", "30");
        assertEquals(0, r.exit(), r.err());
        assertEquals(1, zipsIn(WatchtowerFiles.root(server).resolve("dr")).size());
        assertEquals(before, zipsIn(cwd), "a bundle landed in the working folder");
    }

    @Test
    void outInsideModsRefused() throws Exception {
        Path mods = Files.createDirectories(server.resolve("mods"));
        CliUsageException e = assertThrows(CliUsageException.class,
                () -> CliOutputPaths.refuseInsideMods(server, mods.resolve("bundle.zip")));
        assertEquals(REFUSAL, e.getMessage());
        assertThrows(CliUsageException.class, () -> CliOutputPaths.refuseInsideMods(server, mods));

        writeLogs();
        Captured dr = run("dr", "--server", server.toString(), "--out", mods.resolve("x.zip").toString());
        assertEquals(2, dr.exit());
        assertTrue(dr.err().contains(REFUSAL), dr.err());
        assertFalse(Files.exists(mods.resolve("x.zip")));

        Captured drDir = run("dr", "--server", server.toString(), "--out", mods.resolve("sub").toString());
        assertEquals(2, drDir.exit());
        assertFalse(Files.exists(mods.resolve("sub")), "refused path must not be created");

        Captured report = run("report", "--server", server.toString(), "--out", mods.resolve("r").toString());
        assertEquals(2, report.exit());
        assertTrue(report.err().contains(REFUSAL), report.err());
        assertFalse(Files.exists(mods.resolve("r")));
    }

    @Test
    void outThatLeavesModsAllowed() throws Exception {
        Files.createDirectories(server.resolve("mods"));
        Path out = server.resolve("mods").resolve("..").resolve("out");
        assertDoesNotThrow(() -> CliOutputPaths.refuseInsideMods(server, out));
        assertDoesNotThrow(() -> CliOutputPaths.refuseInsideMods(server, elsewhere.resolve("a.zip")));

        writeLogs();
        Captured r = run("dr", "--server", server.toString(), "--out", out.toString(), "--minutes", "30");
        assertEquals(0, r.exit(), r.err());
        assertEquals(1, zipsIn(server.resolve("out")).size());
    }

    @Test
    void reportDoesNotTouchLiveOpsCache() throws Exception {
        writeLogs();
        Path root = Files.createDirectories(WatchtowerFiles.root(server));
        Path liveOps = WatchtowerFiles.opsCache(server);
        JsonOpsStore.writeDocument(liveOps, OpsCacheReader.empty());
        Path liveState = WatchtowerFiles.state(server);
        Files.writeString(liveState, "{\"last_run\":\"2026-01-01T00:00:00Z\"}\n", StandardCharsets.UTF_8);
        byte[] opsBefore = Files.readAllBytes(liveOps);
        byte[] stateBefore = Files.readAllBytes(liveState);
        List<String> rootBefore = names(root);

        Captured r = run("report", "--server", server.toString(), "--preset", "quick");

        assertEquals(0, r.exit(), r.err());
        assertArrayEquals(opsBefore, Files.readAllBytes(liveOps), "live ops-cache changed");
        assertFalse(dev.mcstatus.watchtower.core.ops.OpsStores.at(liveOps, null)
                instanceof dev.mcstatus.watchtower.core.ops.InMemoryOpsStore, "ops store left bound");
        assertArrayEquals(stateBefore, Files.readAllBytes(liveState), "live state.json changed");
        List<String> added = names(root);
        added.removeAll(rootBefore);
        assertEquals(List.of("cli"), added, "report wrote into the live folder: " + added);
        List<String> runs = names(root.resolve("cli"));
        assertEquals(1, runs.size(), runs.toString());
        assertTrue(runs.get(0).startsWith("report-"), runs.toString());
        Path out = root.resolve("cli").resolve(runs.get(0));
        assertTrue(Files.isRegularFile(out.resolve(WatchtowerFiles.OPS_CACHE_FILENAME)), names(out).toString());
        assertTrue(names(out).stream().anyMatch(n -> n.contains("facts")), names(out).toString());
    }

    @Test
    void reportWithOutKeepsLiveFilesToo() throws Exception {
        writeLogs();
        Files.createDirectories(WatchtowerFiles.root(server));
        Path liveOps = WatchtowerFiles.opsCache(server);
        JsonOpsStore.writeDocument(liveOps, OpsCacheReader.empty());
        byte[] opsBefore = Files.readAllBytes(liveOps);

        Captured r = run("report", "--server", server.toString(), "--preset", "quick",
                "--out", elsewhere.resolve("mine").toString());

        assertEquals(0, r.exit(), r.err());
        assertArrayEquals(opsBefore, Files.readAllBytes(liveOps));
        assertTrue(names(elsewhere.resolve("mine")).stream().anyMatch(n -> n.contains("facts")));
        assertFalse(Files.exists(WatchtowerFiles.root(server).resolve("cli")));
    }

    @Test
    void intoLiveNeedsStopped() throws Exception {
        writeLogs();
        Files.createDirectories(WatchtowerFiles.root(server));
        Path liveOps = WatchtowerFiles.opsCache(server);
        JsonOpsStore.writeDocument(liveOps, OpsCacheReader.empty());
        byte[] opsBefore = Files.readAllBytes(liveOps);

        for (Liveness blocked : List.of(Liveness.RUNNING, Liveness.UNKNOWN)) {
            Captured r = run(p -> blocked, "report", "--server", server.toString(), "--preset", "quick",
                    "--into-live");
            assertEquals(3, r.exit(), blocked + " " + r.err());
            assertTrue(r.err().contains(INTO_LIVE_REFUSAL), r.err());
            assertArrayEquals(opsBefore, Files.readAllBytes(liveOps));
            assertFalse(Files.exists(WatchtowerFiles.root(server).resolve("cli")));
        }

        Captured ok = run(p -> Liveness.STOPPED, "report", "--server", server.toString(), "--preset", "quick",
                "--into-live");
        assertEquals(0, ok.exit(), ok.err());
        assertTrue(names(WatchtowerFiles.root(server)).stream().anyMatch(n -> n.contains("facts")),
                "--into-live writes the live report files");
        assertFalse(Files.exists(WatchtowerFiles.root(server).resolve("cli")));
    }

    @Test
    void reportIgnoresForensicsIndexOnReportForLiveCache() throws Exception {
        writeLogs();
        Path mods = Files.createDirectories(server.resolve("mods"));
        SqliteTestFixture.fakeModJar(mods, false);
        Files.createDirectories(WatchtowerFiles.root(server));
        Files.writeString(WatchtowerFiles.conf(server), "FORENSICS_INDEX_ON_REPORT=true\n");
        Path liveCache = WatchtowerFiles.forensicsCache(server);
        Files.writeString(liveCache, "{\"sentinel\":true}\n", StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(liveCache);

        Captured r = run("report", "--server", server.toString(), "--preset", "quick");

        assertEquals(0, r.exit(), r.err());
        assertArrayEquals(before, Files.readAllBytes(liveCache), "live forensics-cache.json changed");

        Files.delete(liveCache);
        Captured again = run("report", "--server", server.toString(), "--preset", "quick");
        assertEquals(0, again.exit(), again.err());
        assertFalse(Files.exists(liveCache), "live forensics-cache.json was created");
    }

    @Test
    void forensicsWritesOnlyUnderItsOwnFolder() throws Exception {
        Files.createDirectories(server.resolve("mods"));
        Path root = Files.createDirectories(WatchtowerFiles.root(server));
        List<String> rootBefore = names(root);
        List<String> modsBefore = names(server.resolve("mods"));

        Captured r = run("forensics", "find-class", "com.example.Missing", "--server", server.toString());

        assertEquals(0, r.exit(), r.err());
        List<String> added = names(root);
        added.removeAll(rootBefore);
        assertEquals(List.of("cli"), added, added.toString());
        assertEquals(modsBefore, names(server.resolve("mods")));
        List<String> runs = names(root.resolve("cli"));
        assertEquals(1, runs.size(), runs.toString());
        assertTrue(runs.get(0).startsWith("forensics-"), runs.toString());

        Captured inMods = run("forensics", "find-class", "com.example.Missing", "--server", server.toString(),
                "--out", server.resolve("mods").resolve("f").toString());
        assertEquals(2, inMods.exit());
        assertTrue(inMods.err().contains(REFUSAL), inMods.err());
    }

    @Test
    void intoLiveWithOutIsUsage() throws Exception {
        writeLogs();
        Captured r = run(p -> Liveness.STOPPED, "report", "--server", server.toString(), "--into-live",
                "--out", elsewhere.toString());
        assertEquals(2, r.exit());
    }

    private static final String LIVE_REFUSAL = "The output folder cannot be the server's watchtower/ folder or"
            + " inside it (watchtower/cli/ and watchtower/dr/ are fine). Pick another folder.";

    @Test
    void outOnTheLiveWatchtowerFolderRefused() throws Exception {
        Path live = Files.createDirectories(WatchtowerFiles.root(server));
        CliUsageException e = assertThrows(CliUsageException.class,
                () -> CliOutputPaths.refuseLiveFolder(server, live));
        assertEquals(LIVE_REFUSAL, e.getMessage());
        assertThrows(CliUsageException.class,
                () -> CliOutputPaths.refuseLiveFolder(server, live.resolve("reports")));
        assertThrows(CliUsageException.class,
                () -> CliOutputPaths.refuseLiveFolder(server, live.resolve("x.zip")));
        assertThrows(CliUsageException.class,
                () -> CliOutputPaths.refuseLiveFolder(server, live.resolve("cli").resolve("..").resolve("state")));

        writeLogs();
        Captured dr = run("dr", "--server", server.toString(), "--out", live.toString());
        assertEquals(2, dr.exit(), dr.err());
        assertTrue(dr.err().contains(LIVE_REFUSAL), dr.err());
        Captured drZip = run("dr", "--server", server.toString(), "--out", live.resolve("b.zip").toString());
        assertEquals(2, drZip.exit(), drZip.err());
        assertFalse(Files.exists(live.resolve("b.zip")));

        Path liveOps = WatchtowerFiles.opsCache(server);
        JsonOpsStore.writeDocument(liveOps, OpsCacheReader.empty());
        byte[] opsBefore = Files.readAllBytes(liveOps);
        Captured report = run("report", "--server", server.toString(), "--out", live.toString());
        assertEquals(2, report.exit(), report.err());
        assertTrue(report.err().contains(LIVE_REFUSAL), report.err());
        assertArrayEquals(opsBefore, Files.readAllBytes(liveOps), "refused run still touched the live ops cache");
        Captured sub = run("report", "--server", server.toString(), "--out", live.resolve("mine").toString());
        assertEquals(2, sub.exit(), sub.err());
        assertFalse(Files.exists(live.resolve("mine")), "refused path must not be created");

        Captured f = run("forensics", "find-class", "com.example.Missing", "--server", server.toString(),
                "--out", live.toString());
        assertEquals(2, f.exit(), f.err());
        assertTrue(f.err().contains(LIVE_REFUSAL), f.err());
    }

    @Test
    void outInsideCliFolderAllowed() throws Exception {
        Path cli = WatchtowerFiles.root(server).resolve("cli");
        assertDoesNotThrow(() -> CliOutputPaths.refuseLiveFolder(server, cli));
        assertDoesNotThrow(() -> CliOutputPaths.refuseLiveFolder(server, cli.resolve("mine")));
        assertDoesNotThrow(() -> CliOutputPaths.refuseLiveFolder(server, elsewhere.resolve("a.zip")));
        assertDoesNotThrow(() -> CliOutputPaths.refuseLiveFolder(server, server.resolve("out")));
        // a sibling that only shares the name prefix is not inside the folder
        assertDoesNotThrow(() -> CliOutputPaths.refuseLiveFolder(server, server.resolve("watchtower-out")));

        writeLogs();
        Captured r = run("dr", "--server", server.toString(), "--out", cli.resolve("mine").toString(),
                "--minutes", "30");
        assertEquals(0, r.exit(), r.err());
        assertEquals(1, zipsIn(cli.resolve("mine")).size());
    }

    @Test
    void outInsideDrFolderAllowed() throws Exception {
        Path dr = WatchtowerFiles.root(server).resolve("dr");
        assertDoesNotThrow(() -> CliOutputPaths.refuseLiveFolder(server, dr));
        assertDoesNotThrow(() -> CliOutputPaths.refuseLiveFolder(server, dr.resolve("mine")));
        // a sibling that only shares the prefix, and the live folder itself, stay refused
        assertThrows(CliUsageException.class,
                () -> CliOutputPaths.refuseLiveFolder(server, WatchtowerFiles.root(server).resolve("drafts")));
        assertThrows(CliUsageException.class,
                () -> CliOutputPaths.refuseLiveFolder(server, WatchtowerFiles.root(server)));
    }

    private void writeLogs() throws Exception {
        Path logs = Files.createDirectories(server.resolve("logs"));
        String now = java.time.ZonedDateTime.now().format(
                java.time.format.DateTimeFormatter.ofPattern("ddMMMyyyy HH:mm:ss.SSS"));
        Files.writeString(logs.resolve("latest.log"), """
                [%s] [main/INFO]: Starting minecraft server version 1.21.1
                [%s] [main/INFO]: Done (3.2s)! For help, type "help"
                """.formatted(now, now), StandardCharsets.UTF_8);
    }

    private static List<String> names(Path dir) throws Exception {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted()
                    .collect(Collectors.toCollection(ArrayList::new));
        }
    }

    private static List<String> zipsIn(Path dir) throws Exception {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        return names(dir).stream().filter(n -> n.endsWith(".zip")).toList();
    }

    private record Captured(int exit, String out, String err) {
    }

    private static Captured run(String... args) {
        return run(null, args);
    }

    private static Captured run(Function<Path, Liveness> probe, String... args) {
        PrintStream oldOut = System.out;
        PrintStream oldErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        int exit;
        try {
            exit = probe == null ? DrCliMain.run(args) : DrCliMain.run(args, probe);
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
        return new Captured(exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }
}
