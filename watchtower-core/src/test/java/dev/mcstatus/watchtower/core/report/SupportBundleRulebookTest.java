package dev.mcstatus.watchtower.core.report;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.dr.DrBundlePackager;
import dev.mcstatus.watchtower.core.report.dr.DrLogCorrelation;
import dev.mcstatus.watchtower.core.report.support.SupportComposeOptions;
import dev.mcstatus.watchtower.core.report.support.SupportComposer;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.Switches;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.List;
import java.util.HexFormat;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The support pack and the DR bundle say which rulebook the server ran, without copying the admin's rule files. */
class SupportBundleRulebookTest {

    private static final String SWITCHED = "crash.create.contraption-null-axis";
    private static final String LOCAL_RULE = """
            id: crash.test.local-marker
            shows_on: crashes
            priority: 100
            applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
            when: { fact: crash.text.report, regex: '(?is)local marker' }
            result: { type: mod_runtime, confidence: high }
            text: { title: Local test rule, summary: A rule only this server has. }
            """;

    @TempDir
    Path temp;

    /** The official copy is signed with this test key and the pack checks it with the same key (R15 T13, D29). */
    private final KeyPair pair = newPair();

    private static KeyPair newPair() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<byte[]> publicKeys() {
        byte[] enc = pair.getPublic().getEncoded();
        return List.of(Arrays.copyOfRange(enc, enc.length - 32, enc.length));
    }

    private byte[] sign(byte[] gz) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(pair.getPrivate());
        s.update(gz);
        return HexFormat.of().formatHex(s.sign()).getBytes(StandardCharsets.UTF_8);
    }

    private Path server() throws Exception {
        Path serverDir = temp.resolve("server");
        Path wt = serverDir.resolve("watchtower");
        Files.createDirectories(wt);
        Files.writeString(wt.resolve("ops-cache.json"), """
                { "schema_version": 3, "activity": { "events": [] }, "issues_live": [],
                  "crashes": { "entries": [], "unreviewed": 0 } }
                """, StandardCharsets.UTF_8);
        Files.writeString(wt.resolve("performance-rollups.json"), "{}", StandardCharsets.UTF_8);
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"), "[01Jan2026 12:00:00] test\n", StandardCharsets.UTF_8);
        return serverDir;
    }

    private static void switchOff(Path serverDir, String id) throws Exception {
        JsonObject state = new JsonObject();
        JsonObject section = new JsonObject();
        section.add(id, Switches.entry(false, "2026-11-01T10:00:00Z", "wtadmin"));
        state.add("rulebook_switches", section);
        Files.writeString(WatchtowerFiles.state(serverDir), state.toString(), StandardCharsets.UTF_8);
    }

    private static Path writeLocal(Path serverDir) throws Exception {
        Path rule = serverDir.resolve("config/watchtower/rules/crash/test/local-marker.yaml");
        Files.createDirectories(rule.getParent());
        Files.writeString(rule, LOCAL_RULE, StandardCharsets.UTF_8);
        return rule;
    }

    private byte[] writeOfficial(Path serverDir) throws Exception {
        Path src = serverDir.resolveSibling("official-src");
        Path rule = src.resolve("rules/crash/test/official-only.yaml");
        Files.createDirectories(rule.getParent());
        Files.writeString(src.resolve("rulebook.yaml"), "id: official\nversion: 2999.01.01\n", StandardCharsets.UTF_8);
        Files.writeString(rule, """
                id: crash.test.official-only
                shows_on: crashes
                priority: 100
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                when: { fact: crash.text.report, regex: '(?is)official only marker' }
                result: { type: mod_runtime, confidence: high }
                text: { title: Official test rule, summary: Official copy only. }
                """, StandardCharsets.UTF_8);
        Path dir = serverDir.resolve("watchtower/rulebook/current");
        Files.createDirectories(dir);
        Path gz = dir.resolve("rulebook.json.gz");
        RulebookLoader.bundleFolder(src, gz);
        Files.write(dir.resolve("rulebook.json.gz.sig"), sign(Files.readAllBytes(gz)));
        return Files.readAllBytes(gz);
    }

    private SupportComposer.ComposeResult compose(Path serverDir) throws Exception {
        return SupportComposer.compose(new SupportComposer.ComposeRequest(
                serverDir.resolve("watchtower"), serverDir, SupportSources.forServer(serverDir, "files"),
                "test-host", "neoforge", "none", true, 15, SupportComposeOptions.quickDefaults(), null, null, null,
                null, null, null, publicKeys()));
    }

    private static JsonObject manifest(Path zipPath) throws Exception {
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            return JsonParser.parseString(new String(zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes(),
                    StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    @Test
    void manifestCarriesRulebook() throws Exception {
        Path serverDir = server();
        switchOff(serverDir, SWITCHED);

        Path first = compose(serverDir).zipPath();
        JsonObject none = manifest(first).getAsJsonObject("rulebook");
        assertNotNull(none);
        assertEquals(SWITCHED, none.getAsJsonArray("switched_off").get(0).getAsString());
        assertEquals(1, none.getAsJsonArray("switched_off").size());
        assertEquals("none", none.get("official_version").getAsString());
        try (ZipFile zip = new ZipFile(first.toFile())) {
            assertTrue(zip.stream().noneMatch(e -> e.getName().startsWith("rulebook/")),
                    "no official copy on disk, so no rulebook/ entries");
        }

        byte[] official = writeOfficial(serverDir);
        Path zipPath = compose(serverDir).zipPath();
        JsonObject withOfficial = manifest(zipPath).getAsJsonObject("rulebook");
        assertEquals("2999.01.01", withOfficial.get("official_version").getAsString());
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            assertArrayEquals(official, zip.getInputStream(zip.getEntry("rulebook/current/rulebook.json.gz")).readAllBytes());
            assertArrayEquals(Files.readAllBytes(serverDir.resolve("watchtower/rulebook/current/rulebook.json.gz.sig")),
                    zip.getInputStream(zip.getEntry("rulebook/current/rulebook.json.gz.sig")).readAllBytes());
        }
    }

    @Test
    void localRulesNotPacked() throws Exception {
        Path serverDir = server();
        Path rule = writeLocal(serverDir);
        Path zipPath = compose(serverDir).zipPath();
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            assertTrue(zip.stream().noneMatch(e -> e.getName().replace('\\', '/').contains("config/watchtower/rules")));
            assertTrue(zip.stream().noneMatch(e -> e.getName().endsWith("local-marker.yaml")));
        }
        JsonObject rb = manifest(zipPath).getAsJsonObject("rulebook");
        // Custom rules were removed in beta.3 (B9): the manifest names no local rules at all.
        assertFalse(rb.has("local_rules"), rb.toString());
        assertFalse(rb.has("local"), rb.toString());
        String text = rb.toString();
        assertFalse(text.contains("local-marker"), text);
        assertFalse(text.contains(serverDir.getFileName().toString()), text);
        assertFalse(text.contains("config"), text);
    }

    @Test
    void drBundleCarriesRulebookToo() throws Exception {
        Path serverDir = server();
        writeLocal(serverDir);
        switchOff(serverDir, SWITCHED);
        byte[] official = writeOfficial(serverDir);
        Path factsPath = temp.resolve("facts.json");
        Files.writeString(factsPath, "{}", StandardCharsets.UTF_8);
        Path out = temp.resolve("out");
        DrLogFileSelector.DrLogSelection selection = DrLogFileSelector.select(serverDir, 30);
        DrBundlePackager.BundleResult r = DrBundlePackager.packageBundle(out, null, serverDir, factsPath, null,
                new JsonObject(), selection, DrLogCorrelation.correlate(selection));
        JsonObject rb = manifest(r.zipPath()).getAsJsonObject("rulebook");
        assertFalse(rb.has("local_rules"), rb.toString());
        assertEquals(SWITCHED, rb.getAsJsonArray("switched_off").get(0).getAsString());
        try (ZipFile zip = new ZipFile(r.zipPath().toFile())) {
            assertArrayEquals(official, zip.getInputStream(zip.getEntry("rulebook/current/rulebook.json.gz")).readAllBytes());
            assertTrue(zip.stream().noneMatch(e -> e.getName().contains("local-marker")));
        }
    }

    @Test
    void catalogListsRulebookWhenPresent() throws Exception {
        Path serverDir = server();
        SupportBundleCatalog.Request req = new SupportBundleCatalog.Request(
                serverDir, SupportSources.forServer(serverDir, "files"), null);
        assertEquals(0, SupportBundleCatalog.build(req).getAsJsonArray("rulebook").size());
        writeOfficial(serverDir);
        JsonArray rows = SupportBundleCatalog.build(req).getAsJsonArray("rulebook");
        assertEquals(2, rows.size());
        assertEquals("rulebook/current/rulebook.json.gz", rows.get(0).getAsJsonObject().get("path").getAsString());
    }
}
