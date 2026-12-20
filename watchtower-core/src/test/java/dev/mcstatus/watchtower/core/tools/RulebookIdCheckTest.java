package dev.mcstatus.watchtower.core.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RulebookIdCheckTest {

    @TempDir
    Path tmp;

    private static Path repoRulebook() {
        Path p = Path.of("..", "rulebook");
        return Files.isDirectory(p) ? p : Path.of("rulebook");
    }

    private Path copy() throws IOException {
        Path src = repoRulebook();
        Path dst = tmp.resolve("rulebook");
        try (Stream<Path> walk = Files.walk(src)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                Path to = dst.resolve(src.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(to);
                } else {
                    Files.createDirectories(to.getParent());
                    Files.copy(p, to);
                }
            }
        }
        return dst;
    }

    private static void append(Path file, String text) throws IOException {
        Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
    }

    /** The shipped create rule with a new id and a different replaces line. */
    private static void addRule(Path dir, String id, String replaces) throws IOException {
        String text = Files.readString(dir.resolve("rules/crash/create/contraption-null-axis.yaml"),
                StandardCharsets.UTF_8);
        text = text.replace("id: crash.create.contraption-null-axis", "id: " + id)
                .replace("replaces: [create-contraption-npe, MOD_RUNTIME_CREATE]", replaces == null ? "" : "replaces: " + replaces);
        String[] parts = id.split("\\.");
        Path file = dir.resolve("rules/" + parts[0] + "/" + parts[1] + "/" + parts[2] + ".yaml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    @Test
    void realTreePasses() {
        assertEquals(List.of(), RulebookIdCheck.problems(repoRulebook()));
    }

    @Test
    void removedIdWithoutReplacesFails() throws IOException {
        Path dir = copy();
        append(dir.resolve("shipped-ids.txt"), "crash.gone.away\n");
        List<String> problems = RulebookIdCheck.problems(dir);
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("crash.gone.away"), problems.get(0));
    }

    @Test
    void removedIdWithReplacesPasses() throws IOException {
        Path dir = copy();
        append(dir.resolve("shipped-ids.txt"), "crash.gone.away\n");
        addRule(dir, "crash.new.name", "crash.gone.away");
        assertEquals(List.of(), RulebookIdCheck.problems(dir));
    }

    @Test
    void replacesOnOwnedIdFailsCheck() throws IOException {
        Path dir = copy();
        addRule(dir, "issue.disk.high", "DISK_HIGH");
        List<String> problems = RulebookIdCheck.problems(dir);
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("DISK_HIGH") && problems.get(0).contains("issue.disk.high"),
                problems.get(0));
    }

    @Test
    void replacesOnUnownedIssueIdPasses() throws IOException {
        Path dir = copy();
        addRule(dir, "issue.disk.high", "SOME_OLD_ID");
        assertEquals(List.of(), RulebookIdCheck.problems(dir));
    }

    @Test
    void badBuiltinIdFails() throws IOException {
        Path dir = copy();
        Path bad = dir.resolve("rules/crash/bad/x.yaml");
        Files.createDirectories(bad.getParent());
        String text = Files.readString(dir.resolve("rules/crash/create/contraption-null-axis.yaml"),
                StandardCharsets.UTF_8)
                .replace("id: crash.create.contraption-null-axis", "id: Crash.Bad")
                .replace("replaces: [create-contraption-npe, MOD_RUNTIME_CREATE]", "");
        Files.writeString(bad, text, StandardCharsets.UTF_8);
        List<String> problems = RulebookIdCheck.problems(dir);
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("Crash.Bad"), problems.get(0));
    }

    @Test
    void badIdMapTargetFails() throws IOException {
        Path dir = copy();
        append(dir.resolve("id-map.tsv"), "x\tnot valid\n");
        List<String> problems = RulebookIdCheck.problems(dir);
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("not valid"), problems.get(0));
    }
}
