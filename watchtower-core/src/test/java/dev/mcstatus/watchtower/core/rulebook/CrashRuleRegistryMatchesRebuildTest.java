package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.rules.CrashRuleRegistry;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The crash registry and {@code RulebookSources.rebuild} must answer the same for the same inputs. */
class CrashRuleRegistryMatchesRebuildTest {

    private static final String OFF = "crash.create.contraption-null-axis";
    private static final String OFFICIAL_ONLY = "crash.test.official-only";

    @TempDir
    Path server;

    /** Test keys the planted official copy is signed with; the registry checks the copy against them (D30). */
    private static final KeyPair PAIR = newPair();
    private static final List<byte[]> KEYS = rawPublicKey(PAIR);

    private static KeyPair newPair() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<byte[]> rawPublicKey(KeyPair pair) {
        byte[] enc = pair.getPublic().getEncoded();
        return List.of(Arrays.copyOfRange(enc, enc.length - 32, enc.length));
    }

    /** Writes the copy's {@code .sig} next to it, as the update step does. */
    private static void sign(Path copy) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(PAIR.getPrivate());
        s.update(Files.readAllBytes(copy));
        Files.write(copy.resolveSibling(copy.getFileName() + ".sig"),
                HexFormat.of().formatHex(s.sign()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @AfterEach
    void unbind() {
        StateStores.unbind(WatchtowerFiles.state(server));
    }

    private static final String OFFICIAL_RULE = """
            id: crash.test.official-only
            shows_on: crashes
            priority: 100
            applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
            when: { fact: crash.text.report, regex: '(?is)official only marker' }
            result: { type: mod_runtime, confidence: high }
            text: { title: Official test rule, summary: A rule that only the official copy carries. }
            """;

    private void writeOfficial() throws Exception {
        byte[] bytes = RulebookBundleWriter.write(
                new RulebookBundleWriter.Header("official", "999", Map.of(), Map.of(), Map.of()),
                List.of(new RulebookBundleWriter.RuleFile("rules/crash/test/official-only.yaml", OFFICIAL_RULE)));
        Path p = server.resolve("watchtower/rulebook/current/rulebook.json.gz");
        Files.createDirectories(p.getParent());
        Files.write(p, bytes);
        sign(p);
        // The registry only counts the official copy when the source is official, so the test says so.
        Path conf = WatchtowerFiles.conf(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "RULEBOOK_SOURCE=official" + System.lineSeparator());
    }

    private static List<String> crashIds(Rulebook book) {
        return book.rules().stream()
                .filter(r -> "crashes".equals(r.showsOn()) && !r.disabled() && !r.legacy())
                .map(Rule::id).toList();
    }

    @Test
    void sameRuleIdsOrderAndSwitchesAsRebuild() throws Exception {
        writeOfficial();
        StateStore store = new InMemoryStateStore();
        JsonObject doc = new JsonObject();
        doc.add("rulebook_switches", new Switches(Map.of(OFF, false)).toJson());
        store.write(doc);
        StateStores.bind(WatchtowerFiles.state(server), store);

        Rulebook rebuilt;
        try (InputStream in = RulebookService.builtinResourceStream()) {
            rebuilt = RulebookSources.rebuild(server, in, store, RebuildInputs.defaults());
        }
        CrashRuleRegistry reg = CrashRuleRegistry.load(server, true, KEYS);
        List<String> registryIds = reg.resolvedRules().stream()
                .filter(r -> r.pack().builtin()).map(r -> r.rule().id()).toList();

        assertEquals(crashIds(rebuilt), registryIds);
        assertTrue(registryIds.contains(OFFICIAL_ONLY), "the official copy is in both books");
        assertFalse(registryIds.contains(OFF), "the switched-off rule is out of both books");
        assertFalse(crashIds(rebuilt).contains(OFF));
    }
}
