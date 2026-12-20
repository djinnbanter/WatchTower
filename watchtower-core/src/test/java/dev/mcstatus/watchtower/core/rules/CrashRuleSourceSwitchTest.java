package dev.mcstatus.watchtower.core.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The crash path honours RULEBOOK_SOURCE: an installed official book only counts when the source is official. */
class CrashRuleSourceSwitchTest {

    private static final String ID = "crash.test.official-only";

    @TempDir
    Path server;

    @TempDir
    Path folder;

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

    /** Packs a one-rule crash book and puts it where the update step puts a good download. */
    private void installOfficialCrashBook() throws Exception {
        Files.writeString(folder.resolve("rulebook.yaml"), "id: official" + System.lineSeparator()
                + "version: \"7\"" + System.lineSeparator(), StandardCharsets.UTF_8);
        Path rule = folder.resolve("rules/crash/test/official-only.yaml");
        Files.createDirectories(rule.getParent());
        Files.writeString(rule, """
                id: %s
                shows_on: crashes
                priority: 50
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                when: { fact: crash.text.report, regex: '(?is)official only marker' }
                result: { type: mod_runtime, confidence: high }
                text: { title: Official only, summary: A rule that only an official book carries. }
                """.formatted(ID), StandardCharsets.UTF_8);
        Path out = folder.resolve("out.json.gz");
        LoadResult r = RulebookLoader.bundleFolder(folder, out);
        assertEquals(List.of(), r.diagnostics().stream().filter(d -> d.level() == Diagnostic.Level.ERROR).toList());
        Path dest = WatchtowerFiles.rulebookCurrent(server).resolve("rulebook.json.gz");
        Files.createDirectories(dest.getParent());
        Files.copy(out, dest);
        sign(dest);
    }

    private void conf(String... lines) throws IOException {
        Path conf = WatchtowerFiles.conf(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    private boolean engineHas() {
        return CrashRuleRegistry.load(server, true, KEYS).engine().current().rules().stream()
                .anyMatch(r -> r.id().equals(ID));
    }

    @Test
    void builtinSourceSkipsOfficialCrashRule() throws Exception {
        installOfficialCrashBook();
        assertTrue(engineHas(), "no RULEBOOK_SOURCE key means official, the default since 12 Dec 2026");
        conf("RULEBOOK_SOURCE=builtin");
        assertFalse(engineHas());
        conf("RULEBOOK_SOURCE=official");
        assertTrue(engineHas());
    }
}
