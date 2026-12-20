package dev.mcstatus.watchtower.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rules.CrashRuleRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R15 D33: the support pack's rulebook entry and the crash registry's disk merge check the official copy's
 * WatchTower range, as the main load does (T6, D9, D18). Out of range, the built-in book is used; a null version
 * skips the check, as before. The copy is signed with a test key, so only the range decides.
 */
class OfficialRangeCallersTest {

    private static final String JAR = "1.2.0-beta.2";
    private static final String OFFICIAL_ID = "crash.test.range-official";

    @TempDir
    Path server;

    @TempDir
    Path work;

    private KeyPair pair;
    private List<byte[]> keys;

    @BeforeEach
    void setUp() throws Exception {
        pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] enc = pair.getPublic().getEncoded();
        keys = List.of(Arrays.copyOfRange(enc, enc.length - 32, enc.length));
        Path conf = WatchtowerFiles.conf(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "RULEBOOK_SOURCE=official\n", StandardCharsets.UTF_8);
    }

    private void writeOfficial(String min) throws Exception {
        String rule = """
                id: %s
                shows_on: crashes
                priority: 100
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                when: { fact: crash.text.report, regex: '(?is)range official marker' }
                result: { type: mod_runtime, confidence: high }
                text: { title: Range test rule, summary: Official copy only. }
                """.formatted(OFFICIAL_ID);
        Path src = work.resolve("src-" + min);
        Path ruleFile = src.resolve("rules/crash/test/range-official.yaml");
        Files.createDirectories(ruleFile.getParent());
        Files.writeString(src.resolve("rulebook.yaml"),
                "id: official\nversion: 2999.01.01\nmin_watchtower: \"" + min + "\"\n", StandardCharsets.UTF_8);
        Files.writeString(ruleFile, rule, StandardCharsets.UTF_8);
        Path out = work.resolve("official-" + min + ".json.gz");
        RulebookLoader.bundleFolder(src, out);
        byte[] gz = Files.readAllBytes(out);
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(pair.getPrivate());
        s.update(gz);
        Path dir = server.resolve("watchtower/rulebook/current");
        Files.createDirectories(dir);
        Files.write(dir.resolve("rulebook.json.gz"), gz);
        Files.writeString(dir.resolve("rulebook.json.gz.sig"), HexFormat.of().formatHex(s.sign()),
                StandardCharsets.UTF_8);
    }

    private String officialVersion(String jarVersion) {
        RulebookPackEntries.Pack pack = RulebookPackEntries.read(server, null, keys, jarVersion);
        assertNotNull(pack);
        return pack.manifest().get("official_version").getAsString();
    }

    private boolean crashRuleLoaded(String jarVersion) {
        CrashRuleRegistry reg = CrashRuleRegistry.load(server, true, keys, jarVersion);
        return reg.packs().stream().flatMap(p -> p.rules().stream()).anyMatch(r -> r.id().equals(OFFICIAL_ID));
    }

    @Test
    void supportPackChecksTheRange() throws Exception {
        writeOfficial("1.0.0");
        assertEquals("2999.01.01", officialVersion(JAR), "in range: the official copy is described");
        writeOfficial("9.0.0");
        assertEquals("none", officialVersion(JAR), "out of range: the support pack must describe the built-in book");
        assertEquals("2999.01.01", officialVersion(null), "no version known: the range is not checked");
    }

    @Test
    void crashRegistryChecksTheRange() throws Exception {
        writeOfficial("1.0.0");
        assertTrue(crashRuleLoaded(JAR), "in range: the official crash rule loads");
        writeOfficial("9.0.0");
        assertFalse(crashRuleLoaded(JAR), "out of range: the crash registry must use the built-in book");
        assertTrue(crashRuleLoaded(null), "no version known: the range is not checked");
    }
}
