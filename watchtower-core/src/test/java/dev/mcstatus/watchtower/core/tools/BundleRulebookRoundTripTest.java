package dev.mcstatus.watchtower.core.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A rule folder packed into a bundle and read back must give the same rules, in order, and the same facts. */
class BundleRulebookRoundTripTest {

    @TempDir
    Path tmp;

    private static final String HEADER = """
            id: watchtower-official
            version: 2026.10.31
            min_watchtower: 2.0.0
            max_watchtower: 3.0.0
            """;

    private static String rule(String id, int priority, String fact, String summary) {
        return "id: " + id + "\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: " + priority + "\n"
                + "when: { fact: " + fact + ", regex: \"boom\" }\n"
                + "result: { severity: warning }\n"
                + "text: { summary: \"" + summary + "\" }\n";
    }

    private Path folder(String... summaryOfC) throws Exception {
        Path root = tmp.resolve("rb");
        Files.createDirectories(root.resolve("rules/issue/crash"));
        Files.createDirectories(root.resolve("rules/issue/lag"));
        Files.writeString(root.resolve("rulebook.yaml"), HEADER, StandardCharsets.UTF_8);
        Files.writeString(root.resolve("rules/issue/crash/b.yaml"),
                rule("issue.crash.b", 40, "crash.text.combined", "B happened"), StandardCharsets.UTF_8);
        Files.writeString(root.resolve("rules/issue/crash/a.yaml"),
                rule("issue.crash.a", 60, "crash.text.report", "A happened"), StandardCharsets.UTF_8);
        Files.writeString(root.resolve("rules/issue/lag/c.yaml"),
                rule("issue.lag.c", 50, "crash.text.combined", summaryOfC.length > 0
                        ? summaryOfC[0] : "C happened"), StandardCharsets.UTF_8);
        return root;
    }

    private static JsonObject decode(Path gz) throws Exception {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(gz))) {
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    @Test
    void folderToBundleToLoadBundleKeepsRuleIdsOrderAndFactsRead() throws Exception {
        Path root = folder();
        Path out = tmp.resolve("out/builtin.json.gz");
        assertEquals(0, BundleRulebookMain.run(root, out));
        LoadResult fromFolder = RulebookLoader.loadFolder(root, Source.OFFICIAL);
        LoadResult fromBundle;
        try (InputStream in = Files.newInputStream(out)) {
            fromBundle = RulebookLoader.loadBundle(in, Source.OFFICIAL);
        }
        assertEquals(List.of(), fromFolder.diagnostics());
        assertEquals(List.of(), fromBundle.diagnostics());
        List<String> folderIds = new ArrayList<>();
        fromFolder.book().rules().forEach(r -> folderIds.add(r.id()));
        List<String> bundleIds = new ArrayList<>();
        fromBundle.book().rules().forEach(r -> bundleIds.add(r.id()));
        assertEquals(3, folderIds.size());
        assertEquals(folderIds, bundleIds);
        assertEquals(new ArrayList<>(fromFolder.book().factsRead()), new ArrayList<>(fromBundle.book().factsRead()));
        for (int i = 0; i < folderIds.size(); i++) {
            Rule a = fromFolder.book().rules().get(i);
            Rule b = fromBundle.book().rules().get(i);
            assertEquals(new ArrayList<>(a.factsRead()), new ArrayList<>(b.factsRead()), a.id());
        }
    }

    @Test
    void bundleFactsAlsoListsAFactNamedOnlyInRuleText() throws Exception {
        // mc.tps.overworld.mspt is not in any "when", only in the summary words.
        Path root = folder("Slow: {mc.tps.overworld.mspt} ms");
        Path out = tmp.resolve("builtin.json.gz");
        assertEquals(0, BundleRulebookMain.run(root, out));
        List<String> names = new ArrayList<>();
        for (JsonElement e : decode(out).getAsJsonArray("facts")) {
            names.add(e.getAsJsonObject().get("name").getAsString());
        }
        assertTrue(names.contains("mc.tps.overworld.mspt"), names.toString());
        assertTrue(names.contains("crash.text.combined"), names.toString());
    }
}
