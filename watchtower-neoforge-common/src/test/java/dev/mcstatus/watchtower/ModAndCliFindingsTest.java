package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.cli.CliRuntime;
import dev.mcstatus.watchtower.cli.InstalledRulebook;
import dev.mcstatus.watchtower.core.analyze.ReportInputs;
import dev.mcstatus.watchtower.core.analyze.ReportPipeline;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/**
 * The mod and the command line reach the report pipeline by different roads and must land on the same findings.
 * The mod side here is the real mod code: {@code WatchtowerStorage.startRulebook} installs the book in
 * {@link RulebookRuntime}, and {@code InitialDiscoveryRunner.reportPipeline()} builds the pipeline over it with
 * {@link RulebookRuntime#limits()}. The test sits in this module because it can reach both the mod code and the CLI
 * classes; the CLI module cannot reach the mod code.
 */
class ModAndCliFindingsTest {

    @TempDir
    Path server;

    @AfterEach
    void forget() {
        RulebookRuntime.clearForTest();
        RulebookText.install(null);
    }

    private static List<String> ids(List<Finding> list) {
        return list.stream().map(Finding::ruleId).sorted().toList();
    }

    @Test
    void modAndCliSameFindings() throws Exception {
        KeyPair pair = InstalledRulebook.newKeys();
        InstalledRulebook.install(server, pair, false);
        InstalledRulebook.useOfficial(server);
        JsonObject ops = InstalledRulebook.opsCacheWithFullDisk();
        Instant now = Instant.parse("2026-11-07T12:00:00Z");

        // The copy is signed with this test's key, so the mod boot checks it with that key (R15 T13, D19).
        WatchtowerStorage.startRulebook(server, LoggerFactory.getLogger("test"),
                dev.mcstatus.watchtower.core.rulebook.RulebookService::builtinResourceStream, null,
                InstalledRulebook.publicKeys(pair));
        ReportPipeline mod = InitialDiscoveryRunner.reportPipeline();
        ReportPipeline.ReportResult fromMod = mod.run(new ReportInputs(InstalledRulebook.reportStaging(server), now,
                RulebookRuntime.limits(), List.of(), ops));
        RulebookRuntime.clearForTest();

        PrintStream quiet = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        CliRuntime cliRuntime = CliRuntime.forServer(server, InstalledRulebook.publicKeys(pair), quiet);
        ReportPipeline.ReportResult fromCli = cliRuntime.pipeline().run(new ReportInputs(
                InstalledRulebook.reportStaging(server), now, cliRuntime.findings().limitResolver(), List.of(), ops));

        assertTrue(ids(fromMod.findings().issues()).contains(InstalledRulebook.ISSUE_ID),
                "the ops-cache issue did not fire on the mod side: " + ids(fromMod.findings().issues()));
        assertTrue(ids(fromCli.findings().issues()).contains(InstalledRulebook.ISSUE_ID),
                "the ops-cache issue did not fire on the CLI side: " + ids(fromCli.findings().issues()));
        assertEquals(ids(fromMod.findings().issues()), ids(fromCli.findings().issues()));
        assertTrue(ids(fromMod.findings().advice()).contains(InstalledRulebook.RULE_ID));
        assertEquals(ids(fromMod.findings().advice()), ids(fromCli.findings().advice()));
    }
}
