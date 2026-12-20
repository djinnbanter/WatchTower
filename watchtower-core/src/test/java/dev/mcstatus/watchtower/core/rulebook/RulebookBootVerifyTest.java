package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import dev.mcstatus.watchtower.core.update.RulebookUpdate;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R15 T13 (RC L406, ruling D19): the official copy in {@code current/} is checked against its {@code .sig} with the
 * download's keys and verify code on every load, boot included. A tampered, unsigned or unkeyed copy is refused: the
 * built-in book runs and the official source carries the same error a bad download gets. A good copy loads as before.
 * Keys are made here, the way {@code RulebookUpdateTest} makes them.
 */
class RulebookBootVerifyTest {

    @TempDir
    Path server;

    private static final String BUILTIN_ID = "issue.lag.mspt-high";
    private static final String OFFICIAL_ID = "issue.lag.other";
    private static final String JAR = "1.2.0-beta.2";

    private KeyPair pair;
    private List<byte[]> keys;

    @BeforeEach
    void keys() throws Exception {
        pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] enc = pair.getPublic().getEncoded();
        keys = List.of(Arrays.copyOfRange(enc, enc.length - 32, enc.length));
    }

    private static String rule(String id) {
        return """
                id: %s
                shows_on: issues
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                priority: 50
                when: { fact: mc.tps.overworld.mspt, above: 50 }
                result: { severity: warning }
                text: { summary: Tick lag detected }
                """.formatted(id);
    }

    private static byte[] bundle(String version, String id) {
        return RulebookBundleWriter.write(new RulebookBundleWriter.Header("test", version, Map.of(), Map.of(),
                Map.of(), "", ""), List.of(new RulebookBundleWriter.RuleFile(
                        "rules/" + id.replace('.', '/') + ".yaml", rule(id))));
    }

    private static InputStream builtin() {
        return new ByteArrayInputStream(bundle("1", BUILTIN_ID));
    }

    private byte[] sign(byte[] gz) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(pair.getPrivate());
        s.update(gz);
        return HexFormat.of().formatHex(s.sign()).getBytes(StandardCharsets.UTF_8);
    }

    private Path official() {
        return server.resolve(RulebookSources.OFFICIAL_FILE);
    }

    /** Writes a correctly signed official copy and returns its bytes. */
    private byte[] writeSigned() throws Exception {
        byte[] gz = bundle("2", OFFICIAL_ID);
        Files.createDirectories(official().getParent());
        Files.write(official(), gz);
        Files.write(official().resolveSibling("rulebook.json.gz.sig"), sign(gz));
        return gz;
    }

    private static List<String> ids(Rulebook book) {
        return book.rules().stream().map(Rule::id).toList();
    }

    private static Rulebook merged(LoadedSources s) {
        return RulebookSources.mergeWith(s, null, new InMemoryStateStore(), RebuildInputs.defaults());
    }

    /** The words the download uses for the same refusal (text.outbound.rulebook_signature). */
    private static String downloadWording() throws Exception {
        return RulebookText.say("text.outbound.rulebook_signature", RulebookText.values());
    }

    private static void assertRefused(LoadedSources s, String why) throws Exception {
        assertTrue(s.official().book().rules().isEmpty(), why + ": official book loaded");
        List<Diagnostic> errors = s.official().diagnostics().stream().filter(d -> d.level() == Level.ERROR).toList();
        assertEquals(1, errors.size(), why + ": diagnostics " + s.official().diagnostics());
        assertEquals(RulebookSources.OFFICIAL_FILE, errors.get(0).file(), why);
        assertEquals(downloadWording(), errors.get(0).message(), why);
        assertEquals(List.of(BUILTIN_ID), ids(merged(s)), why + ": built-in book should carry on");
    }

    @Test
    void tamperedCurrentFallsBack() throws Exception {
        writeSigned();
        // A different, still valid bundle under the old signature: what a hand edit leaves behind.
        Files.write(official(), bundle("2", OFFICIAL_ID.replace("other", "othxr")));
        assertRefused(RulebookSources.load(server, builtin(), JAR, keys), "tampered copy");
    }

    @Test
    void goodSignedCopyLoads() throws Exception {
        writeSigned();
        LoadedSources s = RulebookSources.load(server, builtin(), JAR, keys);
        assertEquals(List.of(OFFICIAL_ID), ids(s.official().book()), "a good signed copy loads as before");
        assertTrue(s.official().diagnostics().stream().noneMatch(d -> d.level() == Level.ERROR),
                "no error on a good copy: " + s.official().diagnostics());
        assertEquals(List.of(BUILTIN_ID, OFFICIAL_ID), ids(merged(s)).stream().sorted().toList());
    }

    @Test
    void unsignedCopyRefused() throws Exception {
        writeSigned();
        Files.delete(official().resolveSibling("rulebook.json.gz.sig"));
        assertRefused(RulebookSources.load(server, builtin(), JAR, keys), "no .sig file");
        Files.writeString(official().resolveSibling("rulebook.json.gz.sig"), "not hex\n");
        assertRefused(RulebookSources.load(server, builtin(), JAR, keys), "unreadable .sig file");
    }

    @Test
    void nullOrEmptyKeysRefuse() throws Exception {
        writeSigned();
        assertRefused(RulebookSources.load(server, builtin(), JAR, null), "null keys");
        assertRefused(RulebookSources.load(server, builtin(), JAR, List.of()), "empty keys");
    }

    @Test
    void wrongKeyRefuses() throws Exception {
        writeSigned();
        byte[] enc = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic().getEncoded();
        assertRefused(RulebookSources.load(server, builtin(), JAR,
                List.of(Arrays.copyOfRange(enc, enc.length - 32, enc.length))), "another key");
    }

    /** The rebuild path (Settings switches, the update step's reload) carries the keys in RebuildInputs. */
    @Test
    void rebuildWithKeysChecksTheSignature() throws Exception {
        writeSigned();
        Rulebook good = RulebookSources.rebuild(server, builtin(), new InMemoryStateStore(),
                new RebuildInputs(true, Map.of(), JAR, keys));
        assertEquals(List.of(BUILTIN_ID, OFFICIAL_ID), ids(good).stream().sorted().toList());
        Rulebook unkeyed = RulebookSources.rebuild(server, builtin(), new InMemoryStateStore(),
                new RebuildInputs(true, Map.of(), JAR, List.of()));
        assertEquals(List.of(BUILTIN_ID), ids(unkeyed));
    }

    /** RulebookUpdate.reload (after an install or a rollback) passes its own keys: a tampered current/ falls back. */
    @Test
    void reloadChecksTheSignature() throws Exception {
        writeSigned();
        Path conf = WatchtowerFiles.conf(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "RULEBOOK_SOURCE=official\n");
        byte[] builtinBytes = bundle("1", BUILTIN_ID);
        RulebookUpdate.Handles h = new RulebookUpdate.Handles(server, new RulebookService(new Rulebook("", "",
                List.of(), Map.of(), Map.of(), Map.of(), Set.of()), false), new InMemoryStateStore(),
                new InMemoryOpsStore(), () -> new ByteArrayInputStream(builtinBytes), keys, JAR);
        assertEquals(List.of(BUILTIN_ID, OFFICIAL_ID), ids(RulebookUpdate.reload(h)).stream().sorted().toList(),
                "a good copy loads on reload");
        Files.write(official(), bundle("2", OFFICIAL_ID.replace("other", "othxr")));
        assertEquals(List.of(BUILTIN_ID), ids(RulebookUpdate.reload(h)), "a tampered copy must not load on reload");
    }
}
