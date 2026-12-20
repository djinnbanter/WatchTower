package dev.mcstatus.watchtower.cli;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A parity run reads no host. On a Linux box the host journal carries a reboot and ssh session closes, and the
 * report raised issue.host.manual-reboot and issue.session.attach from them. The recorded DR snapshots hold neither.
 */
class DrCliHostIsolationTest {

    @TempDir
    Path work;

    @AfterEach
    void restore() {
        HostLeakFixture.restore();
    }

    @Test
    void hostJournalDoesNotReachTheIssues() throws Exception {
        HostLeakFixture.install();
        HostLeakFixture.isolate();
        Path server = java.nio.file.Files.createDirectories(work.resolve("server"));
        DrCliIssueParityTest.seed(server, "ci-nbt-corrupt.txt.json");
        List<String> ids = issueIds(server);
        assertEquals(List.of(), ids.stream().filter(i -> i.equals("issue.host.manual-reboot")
                || i.equals("issue.session.attach")).toList(), "issues " + ids);
    }

    /** The control: with the host reads on, the same journal does raise them, so the test above proves something. */
    @Test
    void controlJournalRaisesThemWhenHostReadsAreOn() throws Exception {
        HostLeakFixture.install();
        Path server = java.nio.file.Files.createDirectories(work.resolve("server"));
        DrCliIssueParityTest.seed(server, "ci-nbt-corrupt.txt.json");
        List<String> ids = issueIds(server);
        assertEquals(true, ids.contains("issue.host.manual-reboot") || ids.contains("issue.session.attach"), "issues " + ids);
    }

    private List<String> issueIds(Path server) throws Exception {
        Path zip = work.resolve("out.zip");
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
            JsonArray issues = JsonParser.parseString(new String(z.getInputStream(facts).readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonArray("issues");
            List<String> ids = new ArrayList<>();
            for (JsonElement e : issues) {
                ids.add(((JsonObject) e).get("id").getAsString());
            }
            return ids;
        }
    }
}
