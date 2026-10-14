package dev.mcstatus.watchtower.core.intel;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class IntelligencePackStore {

    public record Status(Long lastAttemptMs, Long lastSuccessMs) {}

    private IntelligencePackStore() {}

    public static IntelligencePackSchema.LoadResult readActive(Path serverDir) {
        Path path = WatchtowerFiles.intelActive(serverDir);
        if (!Files.isRegularFile(path)) {
            return null;
        }
        try {
            String json = Files.readString(path, StandardCharsets.UTF_8);
            return IntelligencePackSchema.parse(json);
        } catch (Exception e) {
            return null;
        }
    }

    public static void writeActive(Path serverDir, String rawJson) throws IOException {
        atomicWrite(WatchtowerFiles.intelActive(serverDir), rawJson);
    }

    public static Status readStatus(Path serverDir) {
        Path path = WatchtowerFiles.intelStatus(serverDir);
        if (!Files.isRegularFile(path)) {
            return new Status(null, null);
        }
        try {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            JsonElement rootEl = JsonParser.parseString(text);
            if (rootEl == null || !rootEl.isJsonObject()) {
                return new Status(null, null);
            }
            JsonObject root = rootEl.getAsJsonObject();
            return new Status(readLong(root, "last_attempt_ms"), readLong(root, "last_success_ms"));
        } catch (Exception e) {
            return new Status(null, null);
        }
    }

    public static void writeStatus(Path serverDir, Status status) throws IOException {
        JsonObject root = new JsonObject();
        if (status.lastAttemptMs() != null) {
            root.addProperty("last_attempt_ms", status.lastAttemptMs());
        }
        if (status.lastSuccessMs() != null) {
            root.addProperty("last_success_ms", status.lastSuccessMs());
        }
        atomicWrite(WatchtowerFiles.intelStatus(serverDir), root.toString());
    }

    private static Long readLong(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return null;
        }
        try {
            return el.getAsLong();
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static void atomicWrite(Path target, String content) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
