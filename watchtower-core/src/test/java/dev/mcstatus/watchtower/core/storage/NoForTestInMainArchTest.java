package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * R51 T4c: test-only controls do not ship in the storage package. Tests reach internals through
 * {@code StorageTestHooks}, which lives in a test-only source set.
 */
class NoForTestInMainArchTest {

    private static final Pattern FOR_TEST = Pattern.compile("[A-Za-z0-9_]*ForTests?[A-Za-z0-9_]*");

    @Test
    void noForTestNameInStorageMain() throws IOException {
        Path root = Path.of("").toAbsolutePath();
        Path storage = root.resolve("src/main/java/dev/mcstatus/watchtower/core/storage");
        assertTrue(Files.isDirectory(storage), "wrong working folder: " + root);
        List<String> hits = new ArrayList<>();
        int files = 0;
        try (Stream<Path> walk = Files.walk(storage)) {
            for (Path f : (Iterable<Path>) walk.filter(p -> p.toString().endsWith(".java"))::iterator) {
                files++;
                List<String> lines = Files.readAllLines(f);
                for (int i = 0; i < lines.size(); i++) {
                    if (FOR_TEST.matcher(lines.get(i)).find()) {
                        hits.add(f.getFileName() + ":" + (i + 1) + " " + lines.get(i).trim());
                    }
                }
            }
        }
        assertTrue(files > 10, "scanned " + files + " files; is the path right?");
        assertTrue(hits.isEmpty(), "move these to StorageTestHooks:\n" + String.join("\n", hits));
    }
}
