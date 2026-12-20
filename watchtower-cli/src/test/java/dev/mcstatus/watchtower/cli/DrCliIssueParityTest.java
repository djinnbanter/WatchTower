package dev.mcstatus.watchtower.cli;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code dr analyze} runs the same {@code ReportEngine} the mod runs, so the issues it raises are the mod's issues.
 * This pins them to the web DR record: for every recorded fixture in {@code samples/fixtures/dr-analyze-snapshot/}
 * the CLI must raise the same issue ids as the DR viewer did, each id read through {@link IssueIdMoves#reportId}
 * so the old and the new spelling of one issue compare equal. A gap means the Java issue path and the DR issue
 * path disagree about what is wrong with the same server.
 */
class DrCliIssueParityTest {

    /**
     * Issues that read the host, not the files in a bundle: backup and disk checks, and the crash timeline. A DR bundle
     * carries no backup folder, no disk figure and no clock, so the viewer cannot raise them and they are left out of both sides.
     */
    static final Pattern HOST_ONLY = Pattern.compile(
            "issue\\.backup\\..*|issue\\.disk\\..*|issue\\.server\\.crash-loop|issue\\.crash\\.report-missing");

    @BeforeEach
    void noHostReads() {
        HostLeakFixture.install();
        HostLeakFixture.isolate();
    }

    @AfterEach
    void hostReadsBack() {
        HostLeakFixture.restore();
    }

    @TempDir
    Path work;

    @Test
    void sameIssueIdsAsMod() throws Exception {
        Path snapshots = repoPath("samples/fixtures/dr-analyze-snapshot");
        int compared = 0;
        TreeSet<String> found = new TreeSet<>();
        try (Stream<Path> files = Files.list(snapshots)) {
            for (Path snap : files.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList()) {
                TreeSet<String> want = ids(JsonParser.parseString(
                        Files.readString(snap, StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonObject("facts"));
                Path server = Files.createDirectories(work.resolve(snap.getFileName().toString().replace('.', '_')));
                seed(server, snap.getFileName().toString());
                TreeSet<String> got = ids(runDr(server));
                found.addAll(differences(snap.getFileName().toString(), want, got));
                compared += want.size();
            }
        }
        assertTrue(compared >= 15, "expected the recorded issue rows to be compared, got " + compared);
        assertEquals(List.of(), gapProblems(KNOWN_GAPS.keySet(), found));
    }

    /**
     * Every known difference between the DR viewer and {@code dr analyze}, one row per snapshot and id. Key is
     * {@code snapshot|dr-only|id} (the viewer raises it, the CLI does not) or {@code snapshot|cli-only|id}; the
     * value is why. All of them predate R11 (ruling T18-1): R11 moved ids and words, not detection. The test fails
     * on a difference not listed here, and fails when a listed one is gone, so a fix shows up and the row is removed.
     * Reasons: PROCESS STATE = Java raises it from {@code javaDown}, a live process fact a snapshot cannot hold;
     * LOG AGE = the viewer's own no-activity check, Java has no raiser for it; DETECTION GAP = the two sides
     * detect the mod problem differently (to be settled after R11, see tidy-up-later).
     */
    private static final Map<String, String> KNOWN_GAPS = new TreeMap<>();
    static {
        String[] noLog = {"ci-create-npe-paired-watchdog.txt.json", "ci-create-npe.txt.json",
                "ci-fml-alloyed-load.txt.json", "ci-nbt-corrupt.txt.json", "ci-watchdog-pregen.txt.json",
                "ci-watchdog-seconds.txt.json", "ci-watchdog-squaremap-head.txt.json"};
        for (String snap : noLog) {
            gap(snap, "dr-only", "NO_LOG_ACTIVITY", "LOG AGE: the viewer raises it when the log has no activity; Java has no such raiser");
        }
        gap("ci-boot-loot.log.json", "dr-only", "issue.mod.load-failed", "DETECTION GAP: the viewer's mod scan finds a load failure the Java report does not");
        gap("example-type2-missing-dep.json", "dr-only", "issue.mod.load-failed", "DETECTION GAP: the viewer's mod scan finds a load failure the Java report does not");
    }

    private static void gap(String snapshot, String side, String id, String why) {
        KNOWN_GAPS.put(snapshot + "|" + side + "|" + id, why);
    }

    /** The rows where the two id sets differ, spelled like the {@link #KNOWN_GAPS} keys. */
    static TreeSet<String> differences(String snapshot, Set<String> dr, Set<String> cli) {
        TreeSet<String> out = new TreeSet<>();
        for (String id : dr) {
            if (!cli.contains(id)) {
                out.add(snapshot + "|dr-only|" + id);
            }
        }
        for (String id : cli) {
            if (!dr.contains(id)) {
                out.add(snapshot + "|cli-only|" + id);
            }
        }
        return out;
    }

    /** Differences nobody listed, and listed differences that no longer happen. Empty when the table is exact. */
    static List<String> gapProblems(Set<String> pinned, Set<String> found) {
        List<String> out = new ArrayList<>();
        for (String f : found) {
            if (!pinned.contains(f)) {
                out.add("new difference, not in KNOWN_GAPS: " + f);
            }
        }
        for (String p : pinned) {
            if (!found.contains(p)) {
                out.add("pinned gap is gone, remove it from KNOWN_GAPS: " + p);
            }
        }
        return out;
    }

    /** The issue ids of a facts file, each one spelled the way a report writes it. */
    private static TreeSet<String> ids(JsonObject facts) {
        TreeSet<String> out = new TreeSet<>();
        JsonArray rows = facts.has("issues") && facts.get("issues").isJsonArray() ? facts.getAsJsonArray("issues") : new JsonArray();
        for (JsonElement row : rows) {
            JsonElement id = row.getAsJsonObject().get("id");
            if (id != null && !id.isJsonNull()) {
                String reported = IssueIdMoves.reportId(id.getAsString());
                if (!HOST_ONLY.matcher(reported).matches()) {
                    out.add(reported);
                }
            }
        }
        return out;
    }

    /** Puts the input a snapshot was recorded from into a server folder, with fresh mtimes. */
    static void seed(Path server, String snapName) throws Exception {
        Path crashDir = Files.createDirectories(server.resolve("crash-reports"));
        Path logs = Files.createDirectories(server.resolve("logs"));
        if (snapName.startsWith("ci-")) {
            String src = snapName.substring("ci-".length(), snapName.length() - ".json".length());
            Path text = repoPath("samples/fixtures/crash-intelligence/" + src);
            if (src.endsWith(".log")) {
                writeLog(text, logs.resolve("latest.log"));
            } else {
                Files.copy(text, crashDir.resolve(src));
                Files.setLastModifiedTime(crashDir.resolve(src), FileTime.from(Instant.now()));
                Files.writeString(logs.resolve("latest.log"), "", StandardCharsets.UTF_8);
            }
        } else {
            String id = snapName.substring("example-".length(), snapName.length() - ".json".length());
            Path base = repoPath("web/dr-viewer/examples/" + id);
            try (Stream<Path> crashes = Files.list(base.resolve("crash-reports"))) {
                for (Path c : crashes.toList()) {
                    Files.copy(c, crashDir.resolve(c.getFileName().toString()));
                    Files.setLastModifiedTime(crashDir.resolve(c.getFileName().toString()), FileTime.from(Instant.now()));
                }
            }
            writeLog(base.resolve("logs/latest.log"), logs.resolve("latest.log"));
        }
    }

    private static final Pattern STAMP = Pattern.compile("^\\[(\\d{2}\\w{3}\\d{4} \\d{2}:\\d{2}:\\d{2})");
    private static final DateTimeFormatter STAMP_FORMAT = DateTimeFormatter.ofPattern("ddMMMyyyy HH:mm:ss", Locale.ENGLISH);

    /**
     * Copies a recorded log with every time stamp moved so the last line is five minutes old. The recorded logs are
     * months old and {@code dr analyze} only reads the last day, so unmoved they would all read as no activity.
     */
    private static void writeLog(Path from, Path to) throws Exception {
        List<String> lines = Files.readAllLines(from, StandardCharsets.UTF_8);
        LocalDateTime last = null;
        for (String line : lines) {
            Matcher m = STAMP.matcher(line);
            if (m.find()) {
                last = LocalDateTime.parse(m.group(1), STAMP_FORMAT);
            }
        }
        long shiftSeconds = last == null ? 0
                : java.time.Duration.between(last, LocalDateTime.now(ZoneId.systemDefault()).minusMinutes(5)).getSeconds();
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            Matcher m = STAMP.matcher(line);
            if (m.find()) {
                String moved = LocalDateTime.parse(m.group(1), STAMP_FORMAT).plusSeconds(shiftSeconds).format(STAMP_FORMAT);
                line = "[" + moved + line.substring(m.end());
            }
            out.add(line);
        }
        Files.write(to, out, StandardCharsets.UTF_8);
    }

    private JsonObject runDr(Path server) throws Exception {
        Path zip = work.resolve(server.getFileName() + ".zip");
        PrintStream oldOut = System.out;
        PrintStream oldErr = System.err;
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        int exit;
        try {
            exit = DrCliMain.run(new String[] {"dr", "--server", server.toString(), "--out", zip.toString(),
                    "--minutes", "1440"}, p -> ServerLiveness.Liveness.STOPPED);
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
        assertEquals(0, exit, err.toString(StandardCharsets.UTF_8));
        try (ZipFile z = new ZipFile(zip.toFile())) {
            ZipEntry facts = z.stream().filter(e -> e.getName().startsWith("watchtower-facts-")).findFirst().orElseThrow();
            return JsonParser.parseString(new String(z.getInputStream(facts).readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
        }
    }

    private static Path repoPath(String rel) {
        Path fromModule = Path.of("..").resolve(rel);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        return Path.of(rel);
    }
}
