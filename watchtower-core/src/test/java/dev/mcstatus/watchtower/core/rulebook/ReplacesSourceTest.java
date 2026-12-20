package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReplacesSourceTest {

    @TempDir
    Path server;

    private static final String NEW_ID = "issue.lag.new-name";
    private static final String OLD_ID = "issue.lag.old-name";

    private static String rule(String id, String replaces) {
        return """
                id: %s
                shows_on: issues
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                priority: 50
                when: { fact: mc.tps.overworld.mspt, above: 50 }
                result: { severity: warning }
                text: { summary: Tick lag detected }
                """.formatted(id) + (replaces == null ? "" : "replaces: " + replaces + "\n");
    }

    private static String path(String id) {
        return "rules/" + id.replace('.', '/') + ".yaml";
    }

    private static byte[] bundleBytes(Map<String, String> yamlById) {
        return bundleBytes("1", Map.of(), yamlById);
    }

    private static byte[] bundleBytes(String version, Map<String, Object> limits, Map<String, String> yamlById) {
        List<RulebookBundleWriter.RuleFile> files = new ArrayList<>();
        yamlById.forEach((id, yaml) -> files.add(new RulebookBundleWriter.RuleFile(path(id), yaml)));
        return RulebookBundleWriter.write(new RulebookBundleWriter.Header("test", version, limits, Map.of(),
                Map.of()), files);
    }

    private static final String KEEP = "limit.rulebook.alias_keep_days";

    private static InputStream bundle(Map<String, String> yamlById) {
        return new ByteArrayInputStream(bundleBytes(yamlById));
    }

    @Test
    void localCannotReplace() throws Exception {
        Path p = server.resolve("config/watchtower/rules/" + NEW_ID.replace('.', '/') + ".yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, rule(NEW_ID, OLD_ID), StandardCharsets.UTF_8);
        LoadedSources s = RulebookSources.load(server,
                bundle(Map.of("issue.lag.base", rule("issue.lag.base", null))));
        assertEquals(Map.of(), RulebookSources.replacesOf(s));
    }

    @Test
    void officialOffDoesNotReplace() throws Exception {
        Path p = server.resolve("watchtower/rulebook/current/rulebook.json.gz");
        Files.createDirectories(p.getParent());
        Files.write(p, bundleBytes(Map.of(NEW_ID, rule(NEW_ID, OLD_ID))));
        LoadedSources s = RulebookSources.load(server,
                bundle(Map.of("issue.lag.base", rule("issue.lag.base", null))));
        assertEquals(Map.of(OLD_ID, NEW_ID), RulebookSources.replacesOf(s, true), "official on counts");
        assertEquals(Map.of(), RulebookSources.replacesOf(s, false), "official off does not count");
    }

    @Test
    void builtInAlwaysReplaces() throws Exception {
        LoadedSources s = RulebookSources.load(server, bundle(Map.of(NEW_ID, rule(NEW_ID, OLD_ID))));
        assertEquals(Map.of(OLD_ID, NEW_ID), RulebookSources.replacesOf(s, false));
    }

    /** D14: an alias stops working alias_keep_days after the date of the book that holds the replaces line. */
    @Test
    void aliasExpires() throws Exception {
        LoadedSources s = RulebookSources.load(server, new ByteArrayInputStream(
                bundleBytes("2026.01.01", Map.of(KEEP, 180), Map.of(NEW_ID, rule(NEW_ID, OLD_ID)))));
        assertEquals(Map.of(OLD_ID, NEW_ID), RulebookSources.replacesOf(s, false, LocalDate.of(2026, 6, 29)),
                "day 179 still renames");
        assertEquals(Map.of(), RulebookSources.replacesOf(s, false, LocalDate.of(2026, 6, 30)),
                "day 180 the alias has expired");
        assertEquals(Map.of(), RulebookSources.replacesOf(s, false, LocalDate.of(2026, 11, 12)));
    }

    /** D14: a book whose version is not a date keeps its aliases. */
    @Test
    void undatedBookKeepsAliases() throws Exception {
        LoadedSources s = RulebookSources.load(server, new ByteArrayInputStream(
                bundleBytes("test-build-7", Map.of(KEEP, 1), Map.of(NEW_ID, rule(NEW_ID, OLD_ID)))));
        assertEquals(Map.of(OLD_ID, NEW_ID), RulebookSources.replacesOf(s, false, LocalDate.of(2099, 1, 1)));
    }
}
