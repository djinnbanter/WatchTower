package dev.mcstatus.watchtower.core.ops.issues;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * R44 task 8: whether an issue row is open is decided in one place, {@link IssueLifecycle#isOpen} and
 * {@link IssueLifecycle#isActive}. No other main class compares a status against {@code STATUS_OPEN} or
 * {@code "open"}. Setting a status ({@code .status(STATUS_OPEN)}) is not a comparison and is not flagged.
 */
class IsOpenCallersSourceTest {

    private static final List<String> MAIN_TREES = List.of(
            "watchtower-core/src/main/java",
            "watchtower-neoforge-common/src/main/java",
            "watchtower-cli/src/main/java",
            "mods/neoforge-1.21/src/main/java",
            "mods/neoforge-1.20/src/main/java");

    private static final String OPEN = "(?:IssuesLiveSchema\\.)?STATUS_OPEN|\"open\"";
    private static final Pattern COMPARISON = Pattern.compile(
            "(?:" + OPEN + ")\\s*\\.\\s*equals(?:IgnoreCase)?\\s*\\("
                    + "|\\.\\s*equals(?:IgnoreCase)?\\s*\\(\\s*(?:" + OPEN + ")\\s*\\)"
                    + "|(?:==|!=)\\s*(?:" + OPEN + ")\\b"
                    + "|(?:" + OPEN + ")\\s*(?:==|!=)"
                    // Objects.equals(x, "open") and Objects.equals(STATUS_OPEN, x)
                    + "|Objects\\s*\\.\\s*equals\\s*\\(\\s*(?:" + OPEN + ")\\s*,"
                    + "|Objects\\s*\\.\\s*equals\\s*\\([^;]*?,\\s*(?:" + OPEN + ")\\s*\\)"
                    // a switch case on the open status
                    + "|case\\s+(?:" + OPEN + ")\\s*(?::|->)");

    static List<String> violations(String name, String source) {
        String src = source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
        List<String> out = new ArrayList<>();
        var m = COMPARISON.matcher(src);
        while (m.find()) {
            int line = 1 + (int) src.substring(0, m.start()).chars().filter(c -> c == '\n').count();
            out.add(name + ":" + line + " " + m.group().trim());
        }
        return out;
    }

    @Test
    void flagsComparisonsNotSetters() {
        assertEquals(1, violations("X", "boolean a = IssuesLiveSchema.STATUS_OPEN.equalsIgnoreCase(r.status());").size());
        assertEquals(1, violations("X", "boolean a = \"open\".equals(status);").size());
        assertEquals(1, violations("X", "boolean a = status.equals(IssuesLiveSchema.STATUS_OPEN);").size());
        assertEquals(List.of(), violations("X", "b.status(IssuesLiveSchema.STATUS_OPEN).build(); status = STATUS_OPEN;"));
        assertEquals(List.of(), violations("X", "// STATUS_OPEN.equals(x)\n/* \"open\".equals(y) */"));
        assertEquals(1, violations("X", "boolean a = Objects.equals(r.status(), \"open\");").size());
        assertEquals(1, violations("X", "boolean a = java.util.Objects.equals(IssuesLiveSchema.STATUS_OPEN, s);").size());
        assertEquals(1, violations("X", "switch (s) { case \"open\" -> x(); default -> y(); }").size());
        assertEquals(1, violations("X", "switch (s) { case STATUS_OPEN: x(); }").size());
        assertEquals(1, violations("X", "switch (s) { case IssuesLiveSchema.STATUS_OPEN -> x(); }").size());
    }

    @Test
    void noRawOpenChecks() throws IOException {
        Path root = Files.isDirectory(Path.of("").toAbsolutePath().resolve("watchtower-core"))
                ? Path.of("").toAbsolutePath() : Path.of("").toAbsolutePath().getParent();
        List<String> problems = new ArrayList<>();
        for (String tree : MAIN_TREES) {
            Path dir = root.resolve(tree);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(dir)) {
                for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                    if (f.getFileName().toString().equals("IssueLifecycle.java")) {
                        continue;
                    }
                    problems.addAll(violations(root.relativize(f).toString().replace('\\', '/'), Files.readString(f)));
                }
            }
        }
        assertEquals(List.of(), problems, "use IssueLifecycle.isOpen or isActive instead");
    }
}
