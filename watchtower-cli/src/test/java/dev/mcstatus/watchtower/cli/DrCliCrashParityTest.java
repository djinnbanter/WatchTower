package dev.mcstatus.watchtower.cli;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code dr analyze} on the recorded crash fixtures must name the same rules the web DR path recorded in
 * {@code samples/fixtures/dr-analyze-snapshot/}. The snapshot is the DR record, so a gap here means the Java crash path
 * and the DR crash path disagree about which rule decided a crash.
 */
class DrCliCrashParityTest {

    @TempDir
    Path work;

    @Test
    void sameRuleIdsAsMod() throws Exception {
        Path snapshots = repoPath("samples/fixtures/dr-analyze-snapshot");
        int compared = 0;
        List<String> problems = new ArrayList<>();
        try (Stream<Path> files = Files.list(snapshots)) {
            for (Path snap : files.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList()) {
                JsonArray expected = crashSummaries(JsonParser.parseString(
                        Files.readString(snap, StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonObject("facts"));
                if (expected.isEmpty()) {
                    continue;
                }
                Path server = Files.createDirectories(work.resolve(snap.getFileName().toString().replace('.', '_')));
                seed(server, snap.getFileName().toString());
                JsonArray actual = crashSummaries(runDr(server));
                assertEquals(expected.size(), actual.size(), snap.getFileName() + " crash rows ");
                for (int i = 0; i < expected.size(); i++) {
                    JsonElement wantEl = expected.get(i).getAsJsonObject().get("rule_id");
                    if (wantEl == null || wantEl.isJsonNull()) {
                        problems.add(snap.getFileName() + " row " + i + ": the snapshot row has no rule_id");
                        continue;
                    }
                    String want = wantEl.getAsString();
                    JsonElement got = actual.get(i).getAsJsonObject().get("rule_id");
                    String gotText = got == null || got.isJsonNull() ? null : got.getAsString();
                    if (!want.equals(gotText)) {
                        problems.add(snap.getFileName() + " row " + i + ": DR " + want + " but dr analyze " + gotText);
                    }
                    compared++;
                }
            }
        }
        assertTrue(compared >= 8, "expected the recorded crash rows to be compared, got " + compared);
        assertEquals(List.of(), problems);
    }

    /** Puts the crash text the snapshot was recorded from into a server folder, with a fresh mtime. */
    /**
     * Same layout as the issue parity test: a .log fixture is the server log (latest.log), not a crash report,
     * which is where the DR path read it when the snapshot was recorded.
     */
    private static void seed(Path server, String snapName) throws Exception {
        DrCliIssueParityTest.seed(server, snapName);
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
                    "--minutes", "1440"});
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

    private static JsonArray crashSummaries(JsonObject facts) {
        JsonObject optional = facts.has("optional") ? facts.getAsJsonObject("optional") : new JsonObject();
        JsonArray rows = optional.has("crash_summaries") && optional.get("crash_summaries").isJsonArray()
                ? optional.getAsJsonArray("crash_summaries") : new JsonArray();
        return rows;
    }

    private static Path repoPath(String rel) {
        Path fromModule = Path.of("..").resolve(rel);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        return Path.of(rel);
    }
}
