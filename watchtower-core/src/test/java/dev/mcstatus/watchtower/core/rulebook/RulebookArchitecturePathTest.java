package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Stricter than {@link RulebookArchitectureTest}: the two disk files are allowed by their exact place in
 * the package (directly in {@code core/rulebook}), not by their bare file name. A copy of the name in a
 * subfolder is still a breach.
 */
class RulebookArchitecturePathTest {


    /** Violations for one file, given its path relative to the rulebook package root (forward slashes). */
    static List<String> violations(String relativePath, String source) {
        String fileName = relativePath.substring(relativePath.lastIndexOf('/') + 1);
        boolean allowedPlace = RulebookArchitectureTest.DISK_ALLOWED.contains(relativePath);
        // Out of place, scan under the full relative path so the bare-name allowance cannot apply.
        return new ArrayList<>(RulebookArchitectureTest.scan(allowedPlace ? fileName : relativePath, source));
    }

    @Test
    void subfolderCopyOfAnAllowedNameIsReported() {
        String src = "import java.nio.file.Files;\nclass X {}\n";
        assertEquals(List.of(), violations("RulebookLoader.java", src));
        assertEquals(List.of(), violations("RulebookSources.java", src));
        assertFalse(violations("x/RulebookLoader.java", src).isEmpty());
        assertFalse(violations("x/RulebookSources.java", "class B { void f(Object p) { java.nio.file.Files.list(p); } }")
                .isEmpty());
        assertFalse(violations("Other.java", src).isEmpty());
    }

    @Test
    void otherRulesStillApplyInSubfolders() {
        assertFalse(violations("x/Y.java", "import java.net.URL;\n").isEmpty());
        assertEquals(List.of(), violations("x/Y.java", "import java.util.List;\n"));
    }

    @Test
    void noRulebookFileUsesDiskOutsideItsPlace() throws IOException {
        Path dir = RulebookArchitectureTest.sourceDir();
        List<String> found = new ArrayList<>();
        int scanned = 0;
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path f : files.filter(x -> x.getFileName().toString().endsWith(".java")).sorted().toList()) {
                scanned++;
                String rel = dir.relativize(f).toString().replace('\\', '/');
                found.addAll(violations(rel, Files.readString(f, StandardCharsets.UTF_8)));
            }
        }
        assertTrue(scanned > 0);
        assertEquals(List.of(), found);
        assertEquals(Set.of("RulebookLoader.java", "RulebookSources.java"), RulebookArchitectureTest.DISK_ALLOWED);
    }
}
