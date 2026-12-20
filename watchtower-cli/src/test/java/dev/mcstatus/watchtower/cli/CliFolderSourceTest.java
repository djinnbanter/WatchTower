package dev.mcstatus.watchtower.cli;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** The mod never reads what the CLI writes under {@code watchtower/cli/}. */
class CliFolderSourceTest {

    /** A string literal that is exactly "cli", or a path literal passing through cli/ under the watchtower root. */
    private static final Pattern CLI_FOLDER = Pattern.compile("\"cli\"|\"cli/|/cli/|watchtower[\\\\/]+cli");

    @Test
    void modNeverReadsCliFolder() throws IOException {
        Path repo = Path.of("").toAbsolutePath().getParent();
        List<Path> roots = new ArrayList<>();
        roots.add(repo.resolve("watchtower-neoforge-common").resolve("src").resolve("main"));
        try (Stream<Path> mods = Files.list(repo.resolve("mods"))) {
            mods.map(m -> m.resolve("src").resolve("main")).filter(Files::isDirectory).forEach(roots::add);
        }
        assertTrue(roots.stream().anyMatch(Files::isDirectory), "no mod sources found from " + repo);
        List<String> hits = new ArrayList<>();
        for (Path root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                    String text = Files.readString(file);
                    if (CLI_FOLDER.matcher(text).find()) {
                        hits.add(repo.relativize(file).toString());
                    }
                }
            }
        }
        assertTrue(hits.isEmpty(), "the mod must not resolve watchtower/cli/: " + hits);
    }
}
