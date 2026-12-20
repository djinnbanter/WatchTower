package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

/** What is specific to the file adapter. */
class JsonStateStoreTest {

    @TempDir
    Path temp;

    @Test
    void bytesMatchStateFile() throws Exception {
        Path storePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        Path filePath = temp.resolve("reference-state.json");

        JsonObject state = new JsonObject();
        state.addProperty("name", "alpha");
        state.addProperty("count", 7);
        JsonObject nested = new JsonObject();
        nested.addProperty("x", true);
        state.add("meta", nested);
        JsonArray tags = new JsonArray();
        tags.add("one");
        tags.add(2);
        state.add("tags", tags);

        new JsonStateStore(storePath).write(state);
        StateFile.write(filePath, state);

        assertArrayEquals(
                Files.readAllBytes(filePath),
                Files.readAllBytes(storePath));
    }
}
