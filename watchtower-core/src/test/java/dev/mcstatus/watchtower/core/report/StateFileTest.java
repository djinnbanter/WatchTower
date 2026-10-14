package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StateFileTest {

    @TempDir
    Path temp;

    @Test
    void roundTripKeepsTheCounter() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        JsonObject state = new JsonObject();
        state.addProperty("ops_cache_seq", 4);
        StateFile.write(statePath, state);
        assertEquals(4, StateFile.load(statePath).get("ops_cache_seq").getAsInt());
    }
}
