package dev.mcstatus.watchtower.core.tools;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BundleRulebookTest {

    @TempDir
    Path tmp;

    private static final String HEADER = """
            id: watchtower-official
            version: 2026.10.31
            min_watchtower: 2.0.0
            max_watchtower: 3.0.0
            limits: { crash_text_cap: 5000, ratio: 1.5 }
            lists: { noisy_mods: [alpha, beta] }
            text: { hint: "Check {mc.tps.overworld.mspt} first" }
            """;

    private static final String RULE = """
            id: issue.crash.contraption
            shows_on: issues
            applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
            priority: 50
            when: { fact: crash.text.combined, regex: "NullPointerException" }
            result: { severity: warning }
            text: { summary: A contraption crashed }
            """;

    private Path folder(String header, String rule) throws IOException {
        Path root = tmp.resolve("rb");
        Files.createDirectories(root.resolve("rules/issue/crash"));
        Files.writeString(root.resolve("rulebook.yaml"), header, StandardCharsets.UTF_8);
        Files.writeString(root.resolve("rules/issue/crash/contraption.yaml"), rule, StandardCharsets.UTF_8);
        return root;
    }

    private static JsonObject decode(Path gz) throws IOException {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(gz))) {
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    @Test
    void goodFolderGivesZeroAndBundleEqualsFolder() throws Exception {
        Path root = folder(HEADER, RULE);
        Path out = tmp.resolve("out/builtin.json.gz");
        assertEquals(0, BundleRulebookMain.run(root, out));
        assertTrue(Files.isRegularFile(out));
        LoadResult folder = RulebookLoader.loadFolder(root, Source.OFFICIAL);
        LoadResult bundle;
        try (InputStream in = Files.newInputStream(out)) {
            bundle = RulebookLoader.loadBundle(in, Source.OFFICIAL);
        }
        assertEquals(List.of(), folder.diagnostics());
        assertEquals(List.of(), bundle.diagnostics());
        assertEquals("watchtower-official", folder.book().id());
        assertEquals("2026.10.31", folder.book().version());
        assertEquals("2.0.0", folder.book().minWatchtower());
        assertEquals("3.0.0", folder.book().maxWatchtower());
        assertEquals(folder.book().id(), bundle.book().id());
        assertEquals(folder.book().version(), bundle.book().version());
        assertEquals(folder.book().minWatchtower(), bundle.book().minWatchtower());
        assertEquals(folder.book().maxWatchtower(), bundle.book().maxWatchtower());
        assertEquals(folder.book().limits(), bundle.book().limits());
        assertEquals(folder.book().lists(), bundle.book().lists());
        assertEquals(folder.book().text(), bundle.book().text());
        assertEquals(folder.book().factsRead(), bundle.book().factsRead());
        assertEquals(folder.book().rules().size(), bundle.book().rules().size());
        for (int i = 0; i < folder.book().rules().size(); i++) {
            Rule a = folder.book().rules().get(i);
            Rule b = bundle.book().rules().get(i);
            assertEquals(a.id(), b.id());
            assertEquals(a.priority(), b.priority());
        }
    }

    @Test
    void bundleCarriesDrComputable() throws Exception {
        Path root = folder(HEADER, RULE);
        Path out = tmp.resolve("builtin.json.gz");
        assertEquals(0, BundleRulebookMain.run(root, out));
        JsonArray facts = decode(out).getAsJsonArray("facts");
        JsonObject entry = null;
        for (JsonElement e : facts) {
            if ("crash.text.combined".equals(e.getAsJsonObject().get("name").getAsString())) {
                entry = e.getAsJsonObject();
            }
        }
        assertNotNull(entry, "crash.text.combined missing from facts[]");
        FactCatalogue.FactDef def = FactCatalogue.builtin().get("crash.text.combined").orElseThrow();
        assertEquals(def.drComputable(), entry.get("drComputable").getAsBoolean());
        assertEquals(def.type().name(), entry.get("type").getAsString());
        assertEquals(def.unit(), entry.get("unit").getAsString());
    }

    @Test
    void folderWithAnErrorGivesOneAndNoFile() throws Exception {
        Path root = folder(HEADER, RULE.replace("priority: 50", "priority: banana"));
        Path out = tmp.resolve("builtin.json.gz");
        assertEquals(1, BundleRulebookMain.run(root, out));
        assertFalse(Files.exists(out));
    }

    @Test
    void failingRuleTestGivesOneAndNoFile() throws Exception {
        Path root = folder(HEADER, RULE + "tests:\n  - must_match: [nothing]\n");
        Files.createDirectories(root.resolve("samples"));
        Files.writeString(root.resolve("samples/nothing.json"),
                "{ \"facts\": { \"crash.text.combined\": \"all fine here\" } }", StandardCharsets.UTF_8);
        Path out = tmp.resolve("builtin.json.gz");
        assertEquals(1, BundleRulebookMain.run(root, out));
        assertFalse(Files.exists(out));
    }

    @Test
    void passingRuleTestStillGivesZero() throws Exception {
        Path root = folder(HEADER, RULE + "tests:\n  - must_match: [boom]\n");
        Files.createDirectories(root.resolve("samples"));
        Files.writeString(root.resolve("samples/boom.json"),
                "{ \"facts\": { \"crash.text.combined\": \"java.lang.NullPointerException at x\" } }",
                StandardCharsets.UTF_8);
        assertEquals(0, BundleRulebookMain.run(root, tmp.resolve("builtin.json.gz")));
    }

    @Test
    void unknownFactIsFatalAndWritesNoFile() throws Exception {
        Path root = folder(HEADER, RULE.replace("crash.text.combined", "no.such.fact"));
        Path out = tmp.resolve("builtin.json.gz");
        assertEquals(1, BundleRulebookMain.run(root, out));
        assertFalse(Files.exists(out));
    }

    @Test
    void missingFolderGivesOne() {
        assertEquals(1, BundleRulebookMain.run(tmp.resolve("nope"), tmp.resolve("builtin.json.gz")));
        assertFalse(Files.exists(tmp.resolve("builtin.json.gz")));
    }

    @Test
    void badHeaderGivesOne() throws Exception {
        Path root = folder("id: x\nversion: 1\nsurprise: true\n", RULE);
        assertEquals(1, BundleRulebookMain.run(root, tmp.resolve("builtin.json.gz")));
    }

    @Test
    void realRulebookFolderBundles() {
        Path p = Path.of("").toAbsolutePath();
        Path real = null;
        for (int i = 0; i < 4 && p != null; i++, p = p.getParent()) {
            if (real == null && Files.isRegularFile(p.resolve("rulebook/rulebook.yaml"))) {
                real = p.resolve("rulebook");
            }
        }
        assertNotNull(real, "repo rulebook/ folder not found");
        assertEquals(0, BundleRulebookMain.run(real, tmp.resolve("real.json.gz")));
    }

    @Test
    void processResourcesPutsBundleInBuildResources() {
        Path p = Path.of("").toAbsolutePath();
        Path found = null;
        for (int i = 0; i < 3 && p != null; i++, p = p.getParent()) {
            for (String c : List.of("build/resources/main/rulebook/builtin.json.gz",
                    "watchtower-core/build/resources/main/rulebook/builtin.json.gz")) {
                if (found == null && Files.isRegularFile(p.resolve(c))) {
                    found = p.resolve(c);
                }
            }
        }
        assertNotNull(found, "builtin.json.gz not in build/resources/main/rulebook");
        byte[] head;
        try {
            head = Files.readAllBytes(found);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        assertTrue(head.length > 0, "the bundle is empty");
        assertEquals((byte) 0x1f, head[0], "the bundle is not gzip");
        assertEquals((byte) 0x8b, head[1], "the bundle is not gzip");
    }
}
