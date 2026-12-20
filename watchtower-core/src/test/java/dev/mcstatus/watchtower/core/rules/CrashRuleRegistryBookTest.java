package dev.mcstatus.watchtower.core.rules;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.rulebook.RebuildInputs;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookSources;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The crash registry takes its rules from the rulebook service it is given, not from its own disk merge. */
class CrashRuleRegistryBookTest {

    private static final String ID = "crash.example.book";

    @TempDir
    Path server;

    @AfterEach
    void unbind() {
        StateStores.unbind(WatchtowerFiles.state(server));
    }

    private void writeOfficialRule() throws Exception {
        String json = """
                {"id":"test","version":"2","limits":{},"lists":{},"text":{},
                 "rules":[{"file":"rules/crash/example/book.yaml","rule":{
                   "id":"%s","shows_on":"crashes","priority":100,
                   "applies_to":{"minecraft":["all versions"],"loader":["all loaders"]},
                   "when":{"fact":"crash.text.report","regex":"(?is)book marker"},
                   "result":{"type":"example_kind","confidence":"high"},
                   "text":{"title":"Book rule","summary":"An official rule."}}}]}
                """.formatted(ID);
        Path f = server.resolve("watchtower/rulebook/current/rulebook.json.gz");
        Files.createDirectories(f.getParent());
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bo)) {
            gz.write(json.getBytes(StandardCharsets.UTF_8));
        }
        Files.write(f, bo.toByteArray());
    }

    /** What the running server holds: built-in, official copy and switches, merged. */
    private RulebookService runtimeService() throws Exception {
        try (InputStream in = RulebookService.builtinResourceStream()) {
            Rulebook merged = RulebookSources.rebuild(server, in, StateStores.at(WatchtowerFiles.state(server)),
                    RebuildInputs.defaults());
            return new RulebookService(merged);
        }
    }

    private static boolean hits(CrashRuleRegistry reg) {
        JsonObject crash = new JsonObject();
        crash.addProperty("summary", "book marker here");
        crash.addProperty("description", "book marker here");
        CrashClassifier.Classification c = new CrashClassifier.Classification(
                "unknown", CrashClassifier.FK_UNKNOWN, null, null, null, new JsonArray());
        CrashRuleEvaluator.EvalResult r = CrashRuleEvaluator.evaluate(reg,
                CrashRuleEvaluator.EvalContext.of(crash, null, new JsonArray(), new JsonArray(), "", "", ""), c);
        return r.findings().stream().anyMatch(f -> f.ruleId().equals(ID) && f.source() == Source.OFFICIAL);
    }

    @Test
    void officialRuleSeenByRegistry() throws Exception {
        writeOfficialRule();
        CrashRuleRegistry reg = CrashRuleRegistry.load(server, true, runtimeService());
        assertTrue(hits(reg));
    }

    @Test
    void registryFollowsTheServiceNotTheDisk() throws Exception {
        writeOfficialRule();
        // The service was built before the official copy existed in its book: the registry must not add it on its own.
        RulebookService withoutOfficial = RulebookService.builtin();
        CrashRuleRegistry reg = CrashRuleRegistry.load(server, true, withoutOfficial);
        assertFalse(hits(reg));
    }
}
