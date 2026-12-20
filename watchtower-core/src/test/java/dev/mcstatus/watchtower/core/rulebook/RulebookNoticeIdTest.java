package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RulebookNoticeIdTest {

    private static final String MESSAGE = "Rule ids that start with issue.rulebook. are kept for WatchTower's own notices. "
            + "Pick another group name.";

    @TempDir
    Path root;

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

    private LoadResult load(String id) throws Exception {
        Path p = root.resolve("rules/" + id.replace('.', '/') + ".yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, rule(id), StandardCharsets.UTF_8);
        return RulebookLoader.loadFolder(root, Source.LOCAL);
    }

    private static List<Diagnostic> errors(LoadResult r) {
        return r.diagnostics().stream().filter(d -> d.level() == Level.ERROR).toList();
    }

    @Test
    void noticePrefixRejected() throws Exception {
        LoadResult r = load("issue.rulebook.update-failed");
        assertTrue(errors(r).stream().anyMatch(d -> d.message().contains(MESSAGE)), errors(r).toString());
        assertEquals(0, r.book().rules().size());
    }

    @Test
    void otherIssueIdsLoad() throws Exception {
        LoadResult r = load("issue.disk.high");
        assertEquals(List.of(), errors(r));
        assertEquals(1, r.book().rules().size());
    }
}
