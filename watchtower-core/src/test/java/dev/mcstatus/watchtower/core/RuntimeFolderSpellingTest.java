package dev.mcstatus.watchtower.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeFolderSpellingTest {

    @Test
    void mainSourcesDoNotSpellTheRuntimeFolder() throws IOException {
        Path repo = Path.of("").toAbsolutePath();
        if (!Files.isDirectory(repo.resolve("watchtower-core"))) {
            repo = repo.getParent();
        }
        List<Path> roots = List.of(
                repo.resolve("watchtower-core/src/main"),
                repo.resolve("watchtower-cli/src/main"),
                repo.resolve("watchtower-neoforge-common/src/main"),
                repo.resolve("mods/neoforge-1.21/src/main"));
        List<String> hits = new ArrayList<>();
        for (Path root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path file : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                    String name = file.getFileName().toString();
                    if (name.equals("WatchtowerFiles.java") || name.equals("WatchtowerSetup.java")) {
                        continue;
                    }
                    int lineNo = 0;
                    for (String line : Files.readAllLines(file)) {
                        lineNo++;
                        if (line.contains(".resolve(\"watchtower\")")
                                || (line.contains("Path.of(") && line.contains("\"watchtower\""))) {
                            hits.add(file + ":" + lineNo + ": " + line.trim());
                        }
                    }
                }
            }
        }
        assertTrue(hits.isEmpty(), String.join("\n", hits));
    }
}
