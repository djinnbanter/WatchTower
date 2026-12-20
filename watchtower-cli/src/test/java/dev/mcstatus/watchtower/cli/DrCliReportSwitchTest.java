package dev.mcstatus.watchtower.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.rulebook.Switches;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R15b D5 and D42(3): {@code dr analyze} hands its own book to the DR bundle analyzers, so a rule the admin switched
 * off in the state file removes its DR row. The fixture is one the CLI raises a crash loop on.
 */
class DrCliReportSwitchTest {

    private static final String CRASH_LOOP = "issue.server.crash-loop";
    private static final String FIXTURE = "ci-create-npe.txt.json";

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

    private Path server(String name, boolean crashLoopOff) throws Exception {
        Path server = Files.createDirectories(work.resolve(name));
        DrCliIssueParityTest.seed(server, FIXTURE);
        if (crashLoopOff) {
            JsonObject state = new JsonObject();
            JsonObject section = new JsonObject();
            section.add(CRASH_LOOP, Switches.entry(false, "2026-11-13T10:00:00Z", "wtadmin"));
            state.add("rulebook_switches", section);
            Path statePath = WatchtowerFiles.state(server);
            Files.createDirectories(statePath.getParent());
            Files.writeString(statePath, state.toString(), StandardCharsets.UTF_8);
        }
        return server;
    }

    private List<String> drIssueIds(Path server) throws Exception {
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
        JsonObject facts;
        try (ZipFile z = new ZipFile(zip.toFile())) {
            ZipEntry e = z.stream().filter(x -> x.getName().startsWith("watchtower-facts-")).findFirst().orElseThrow();
            facts = JsonParser.parseString(new String(z.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
        }
        List<String> ids = new ArrayList<>();
        if (facts.has("issues")) {
            facts.getAsJsonArray("issues").forEach(i -> ids.add(i.getAsJsonObject().get("id").getAsString()));
        }
        return ids;
    }

    @Test
    void switchedOffCrashLoopRuleRemovesItsDrRow() throws Exception {
        List<String> on = drIssueIds(server("on", false));
        assertTrue(on.contains(CRASH_LOOP), "the fixture must raise a crash loop, or the test proves nothing: " + on);
        List<String> off = drIssueIds(server("off", true));
        assertFalse(off.contains(CRASH_LOOP), "switched off in the state file: no crash-loop row: " + off);
        List<String> rest = new ArrayList<>(on);
        rest.remove(CRASH_LOOP);
        assertEquals(rest, off, "only the switched-off row goes");
    }
}
