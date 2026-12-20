package dev.mcstatus.watchtower.core.update;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Keeps the update step free of network code and conf writes, and HTTP free of disk code. */
class RulebookUpdateSeamTest {

    private static final Path MAIN = Path.of("src/main/java/dev/mcstatus/watchtower/core");

    private static String read(Path file) throws IOException {
        assertTrue(Files.isRegularFile(file), "pending: " + file + " does not exist yet (Task 4/5 creates it)");
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    @Test
    void updateHasNoNet() throws IOException {
        assertFalse(read(MAIN.resolve("update/RulebookUpdate.java")).contains("import java.net"));
    }

    @Test
    void updateHasNoConfWriter() throws IOException {
        assertFalse(read(MAIN.resolve("update/RulebookUpdate.java")).contains("WatchtowerConfWriter"));
    }

    @Test
    void bodiesHasNoFiles() throws IOException {
        assertFalse(read(MAIN.resolve("update/RulebookBodies.java")).contains("import java.nio.file"));
    }

    @Test
    void noUpdateInRulebookPackage() {
        assertFalse(Files.exists(MAIN.resolve("rulebook/RulebookUpdate.java")));
    }
}
