package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

/**
 * Lost-update probe for state writers. Another process writes the state file while the writer is between its
 * read and its write; a writer that reads inside the cross-process lock keeps that write.
 */
public final class StateWriteRace {

    public interface ThrowingConsumer<T> {
        void accept(T value) throws Exception;
    }

    private StateWriteRace() {
    }

    public static JsonObject keepsOtherProcessWrite(Path statePath, ThrowingConsumer<Path> writer) throws Exception {
        return keepsOtherProcessWrite(statePath, new JsonObject(), writer);
    }

    /**
     * Seeds {@code seed}, holds the file lock in this thread, starts {@code writer} on another thread, waits
     * 300 ms, writes {@code seed} plus {@code other_process: 1} straight into the file, releases the lock and
     * joins the writer. Returns the final document.
     */
    public static JsonObject keepsOtherProcessWrite(Path statePath, JsonObject seed, ThrowingConsumer<Path> writer)
            throws Exception {
        Files.createDirectories(statePath.getParent());
        Files.writeString(statePath, seed.toString(), StandardCharsets.UTF_8);
        CompletableFuture<Void> other;
        try (SafeFiles.Lock held = SafeFiles.lock(statePath, Duration.ofSeconds(2))) {
            other = CompletableFuture.runAsync(() -> {
                try {
                    writer.accept(statePath);
                } catch (Exception e) {
                    throw new CompletionException(e);
                }
            });
            Thread.sleep(300);
            JsonObject foreign = seed.deepCopy();
            foreign.addProperty("other_process", 1);
            Files.writeString(statePath, foreign.toString(), StandardCharsets.UTF_8);
        }
        other.get(15, TimeUnit.SECONDS);
        return readDocument(statePath);
    }

    public static JsonObject readDocument(Path statePath) throws IOException {
        return JsonParser.parseString(Files.readString(statePath, StandardCharsets.UTF_8)).getAsJsonObject();
    }
}
