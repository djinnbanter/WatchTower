package dev.mcstatus.watchtower.cli;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.FindingsState;
import dev.mcstatus.watchtower.core.analyze.ReportInputs;
import dev.mcstatus.watchtower.core.analyze.ReportPipeline;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The CLI half of the mod-and-CLI comparison. The comparison itself, with the mod side driven through the real mod
 * code, is {@code ModAndCliFindingsTest} in the neoforge-common tests: the CLI module cannot reach the mod code.
 */
class ReportPipelineTest {

    @TempDir
    Path server;

    @AfterEach
    void clearInstalledText() {
        RulebookText.install(null);
    }

    private static List<String> ids(List<Finding> list) {
        return list.stream().map(Finding::ruleId).sorted().toList();
    }

    @Test
    void cliPipelineRaisesTheOpsCacheIssueAndTheAdviceOfTheInstalledBook() throws Exception {
        KeyPair pair = InstalledRulebook.newKeys();
        InstalledRulebook.install(server, pair, false);
        InstalledRulebook.useOfficial(server);
        JsonObject ops = InstalledRulebook.opsCacheWithFullDisk();
        PrintStream quiet = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        CliRuntime runtime = CliRuntime.forServer(server, InstalledRulebook.publicKeys(pair), quiet);

        ReportPipeline.ReportResult result = runtime.pipeline().run(new ReportInputs(
                InstalledRulebook.reportStaging(server), Instant.parse("2026-11-07T12:00:00Z"),
                runtime.findings().limitResolver(), List.of(), ops));

        assertEquals(FindingsState.CHECKED, result.findingsState());
        assertTrue(ids(result.findings().issues()).contains(InstalledRulebook.ISSUE_ID),
                ids(result.findings().issues()).toString());
        assertTrue(ids(result.findings().advice()).contains(InstalledRulebook.RULE_ID));
    }
}
