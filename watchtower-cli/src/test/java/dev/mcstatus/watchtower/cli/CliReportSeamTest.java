package dev.mcstatus.watchtower.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.analyze.FactsBuilder;
import dev.mcstatus.watchtower.core.analyze.FactsGather;
import dev.mcstatus.watchtower.core.analyze.GatheredInputs;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.Switches;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The CLI report's issue seam reads the CLI's own merged book, the one {@link FactsGather#gather} is given, not the
 * holder (R15b D5). A built-in report rule the admin switched off in the state file gives no row there.
 */
class CliReportSeamTest {

    /** A built-in issue id with a report branch. */
    private static final String ID = "issue.log.stale";

    @TempDir
    Path serverDir;

    @AfterEach
    void clear() {
        AdviceRules.install(null);
        RulebookText.install(null);
    }

    /** A stale log while Java runs: the built-in report branch of {@code issue.log.stale} fires. */
    private static JsonObject staleLogStaging() {
        JsonObject staging = new JsonObject();
        JsonObject flags = new JsonObject();
        flags.addProperty("java_running", true);
        staging.add("flags", flags);
        JsonObject thresholds = new JsonObject();
        thresholds.addProperty("log_stale_minutes", 15);
        staging.add("thresholds", thresholds);
        staging.addProperty("health_log_gap_minutes", 45);
        return staging;
    }

    private void switchOffBuiltin() throws Exception {
        JsonObject state = new JsonObject();
        JsonObject section = new JsonObject();
        section.add(ID, Switches.entry(false, "2026-11-12T10:00:00Z", "wtadmin"));
        state.add("rulebook_switches", section);
        Path statePath = WatchtowerFiles.state(serverDir);
        Files.createDirectories(statePath.getParent());
        Files.writeString(statePath, state.toString(), StandardCharsets.UTF_8);
    }

    private List<String> cliReportIds() throws Exception {
        PrintStream err = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        CliRuntime runtime = CliRuntime.forServer(serverDir, InstalledRulebook.publicKeys(InstalledRulebook.newKeys()),
                err);
        RulebookService cliBook = runtime.findings().service();
        AdviceRules.install(null);
        GatheredInputs in = FactsGather.gather(staleLogStaging(), Instant.parse("2026-11-12T10:00:00Z"),
                cliBook.limitResolver(), cliBook);
        List<String> ids = new ArrayList<>();
        FactsBuilder.build(in).getAsJsonArray("issues").forEach(i -> ids.add(i.getAsJsonObject().get("id")
                .getAsString()));
        return ids;
    }

    @Test
    void realReportRowFollowsTheCliSwitch() throws Exception {
        assertTrue(cliReportIds().contains(ID), "the CLI report raises the stale-log row");
        switchOffBuiltin();
        assertFalse(cliReportIds().contains(ID), "switched off in the state file, the CLI report has no row");
    }
}
