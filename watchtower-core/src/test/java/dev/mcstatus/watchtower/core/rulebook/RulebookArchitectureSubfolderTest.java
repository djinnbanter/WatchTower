package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * RulebookArchitectureTest walks the rulebook source folder with Files.walk. This pins that the same walk
 * and scan catch a banned import in a file inside a sub-folder, not only in the top folder.
 */
class RulebookArchitectureSubfolderTest {

    @TempDir
    Path root;

    private List<String> walkAndScan() throws IOException {
        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path f : files.filter(x -> x.getFileName().toString().endsWith(".java")).sorted().toList()) {
                violations.addAll(RulebookArchitectureTest.scan(f.getFileName().toString(),
                        Files.readString(f, StandardCharsets.UTF_8)));
            }
        }
        return violations;
    }

    @Test
    void aViolationInASubFolderFileIsCaught() throws IOException {
        Files.writeString(root.resolve("Fine.java"), "import java.util.List;\nclass Fine {}\n");
        Path sub = Files.createDirectories(root.resolve("deeper/still"));
        Files.writeString(sub.resolve("Sneaky.java"), "import java.net.URL;\nclass Sneaky {}\n");
        List<String> found = walkAndScan();
        assertEquals(1, found.size(), found.toString());
        assertTrue(found.get(0).startsWith("Sneaky.java"), found.get(0));
    }

    @Test
    void aCleanSubFolderGivesNoViolations() throws IOException {
        Path sub = Files.createDirectories(root.resolve("deeper"));
        Files.writeString(sub.resolve("Clean.java"), "import java.util.List;\nclass Clean {}\n");
        assertEquals(List.of(), walkAndScan());
    }
}
