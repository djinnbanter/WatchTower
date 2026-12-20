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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The DR viewer brief and the CLI brief have different layouts, so their lines cannot match, but the order of the
 * issues can. For every recorded DR snapshot, the issue ids in the DR brief's "Issues:" section, in order, must
 * equal the ids of the CLI brief's ISSUES section (active, then historical), read from the CLI brief text itself.
 * The CLI brief prints no ids, so each printed line is matched back to its issue by message. Host-only ids
 * ({@link DrCliIssueParityTest#HOST_ONLY}) and the {@link #KNOWN_GAPS} ids are left out of both sides.
 */
class DrCliBriefParityTest {

    private static final Pattern DR_LINE = Pattern.compile("^ {2}\\[[a-z]+] ([A-Za-z0-9_.\\-]+): ");
    private static final Pattern CLI_LINE = Pattern.compile("^ {4}\\[[A-Z]+] (.*)$");

    /** Ids raised on one side only (the same rows as DrCliIssueParityTest.KNOWN_GAPS), left out of both orders. */
    private static final Map<String, String> KNOWN_GAPS = new TreeMap<>();
    static {
        KNOWN_GAPS.put("NO_LOG_ACTIVITY", "LOG AGE: only the viewer raises it");
        KNOWN_GAPS.put("issue.mod.load-failed", "DETECTION GAP: the viewer finds a mod load failure the Java report does not");
        KNOWN_GAPS.put("issue.mod.update-conflict", "DETECTION GAP: only the Java report finds it");
    }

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
    void sameIssueOrderAsMod() throws Exception {
        Path snapshots = repoPath("samples/fixtures/dr-analyze-snapshot");
        int compared = 0;
        List<String> problems = new ArrayList<>();
        try (Stream<Path> files = Files.list(snapshots)) {
            for (Path snap : files.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList()) {
                String name = snap.getFileName().toString();
                JsonObject recorded = JsonParser.parseString(Files.readString(snap, StandardCharsets.UTF_8)).getAsJsonObject();
                List<String> want = keep(drOrder(recorded.get("brief").getAsString()));
                Path server = Files.createDirectories(work.resolve(name.replace('.', '_')));
                DrCliIssueParityTest.seed(server, name);
                List<String> got = keep(cliOrder(server));
                compared += want.size();
                if (!want.equals(got)) {
                    problems.add(name + ": DR order " + want + " but CLI order " + got);
                }
            }
        }
        assertTrue(compared >= 5, "expected issue rows to be compared, got " + compared);
        assertEquals(List.of(), problems);
    }

    /**
     * With a mod jar installed the Java report sees the Pride load failure the viewer reads from the log, so the
     * snapshot then shares two ids of different severity (crash report: critical, mod load failure: warning) and
     * the order is decided by the severity sort on both sides. Unlike the plain snapshots, this can go red on order.
     */
    @Test
    void sameIssueOrderAsModWithTwoSharedSeverities() throws Exception {
        String name = "example-type2-mod-load.json";
        JsonObject recorded = JsonParser.parseString(Files.readString(
                repoPath("samples/fixtures/dr-analyze-snapshot/" + name), StandardCharsets.UTF_8)).getAsJsonObject();
        Set<String> loadFailedCounts = Set.of("issue.mod.load-failed");
        List<String> want = keep(drOrder(recorded.get("brief").getAsString()), loadFailedCounts);
        Path server = Files.createDirectories(work.resolve("with_mod_jar"));
        DrCliIssueParityTest.seed(server, name);
        Path mods = Files.createDirectories(server.resolve("mods"));
        try (java.util.zip.ZipOutputStream jar = new java.util.zip.ZipOutputStream(Files.newOutputStream(mods.resolve("pride-1.0.jar")))) {
            jar.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            String toml = String.join("\n", "modLoader=\"javafml\"", "loaderVersion=\"[1,)\"", "license=\"MIT\"",
                    "[[mods]]", "modId=\"pride\"", "version=\"1.0\"", "");
            jar.write(toml.getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
        }
        List<String> got = keep(cliOrder(server), loadFailedCounts);
        assertEquals(List.of("issue.server.abnormal-stop", "issue.crash.report-waiting", "issue.mod.load-failed"), want, "DR order");
        assertEquals(want, got, "CLI order");
    }

    private static List<String> keep(List<String> ids) {
        return keep(ids, Set.of());
    }

    private static List<String> keep(List<String> ids, Set<String> notGaps) {
        List<String> out = new ArrayList<>();
        for (String id : ids) {
            String reported = IssueIdMoves.reportId(id);
            if (!DrCliIssueParityTest.HOST_ONLY.matcher(reported).matches()
                    && !(KNOWN_GAPS.containsKey(id) && !notGaps.contains(reported))
                    && !(KNOWN_GAPS.containsKey(reported) && !notGaps.contains(reported))) {
                out.add(reported);
            }
        }
        return out;
    }

    private static List<String> drOrder(String brief) {
        List<String> ids = new ArrayList<>();
        boolean in = false;
        for (String line : brief.split("\n")) {
            if (line.equals("Issues:")) {
                in = true;
            } else if (in) {
                Matcher m = DR_LINE.matcher(line);
                if (m.find()) {
                    ids.add(m.group(1));
                }
            }
        }
        return ids;
    }

    /** Runs {@code dr}, reads the CLI brief's ISSUES section and maps each printed message back to its issue id. */
    private List<String> cliOrder(Path server) throws Exception {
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
            ZipEntry factsEntry = z.stream().filter(e -> e.getName().startsWith("watchtower-facts-")).findFirst().orElseThrow();
            ZipEntry briefEntry = z.stream().filter(e -> e.getName().startsWith("watchtower-brief-")).findFirst().orElseThrow();
            JsonArray issues = JsonParser.parseString(new String(z.getInputStream(factsEntry).readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonArray("issues");
            String brief = new String(z.getInputStream(briefEntry).readAllBytes(), StandardCharsets.UTF_8);
            List<JsonObject> rows = new ArrayList<>();
            if (issues != null) {
                for (JsonElement e : issues) {
                    rows.add(e.getAsJsonObject());
                }
            }
            Set<Integer> used = new HashSet<>();
            List<String> ids = new ArrayList<>();
            boolean in = false;
            for (String line : brief.split("\r?\n")) {
                if (line.equals("ISSUES")) {
                    in = true;
                } else if (in && line.equals("RECOMMENDED ACTIONS")) {
                    break;
                } else if (in) {
                    Matcher m = CLI_LINE.matcher(line);
                    if (!m.matches()) {
                        continue;
                    }
                    for (int i = 0; i < rows.size(); i++) {
                        JsonElement msg = rows.get(i).get("message");
                        if (!used.contains(i) && msg != null && msg.getAsString().equals(m.group(1))) {
                            used.add(i);
                            ids.add(rows.get(i).get("id").getAsString());
                            break;
                        }
                    }
                }
            }
            return ids;
        }
    }

    private static Path repoPath(String rel) {
        Path fromModule = Path.of("..").resolve(rel);
        return Files.exists(fromModule) ? fromModule : Path.of(rel);
    }
}
