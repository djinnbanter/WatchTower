package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class StateFile {

    private StateFile() {
    }

    public static JsonObject load(Path statePath) throws IOException {
        if (!Files.isRegularFile(statePath)) {
            return new JsonObject();
        }
        String text = Files.readString(statePath, StandardCharsets.UTF_8);
        try {
            return JsonParser.parseString(text).getAsJsonObject();
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    public static void write(Path statePath, JsonObject state) throws IOException {
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            writeUnlocked(statePath, state);
        }
    }

    static void writeUnlocked(Path statePath, JsonObject state) throws IOException {
        Files.createDirectories(statePath.getParent());
        Path tmp = statePath.resolveSibling(statePath.getFileName() + ".tmp");
        Files.writeString(tmp, state.toString() + System.lineSeparator(), StandardCharsets.UTF_8);
        Files.move(tmp, statePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
