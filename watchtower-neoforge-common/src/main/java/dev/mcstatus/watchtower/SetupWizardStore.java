package dev.mcstatus.watchtower;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.Times;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;

/**
 * Where the first-run setup wizard left off. One small JSON file in the server's {@code watchtower/} folder, the same
 * in every storage mode. The store does not look inside the object: step ids it does not know are kept as sent, so a
 * newer Desk can write steps an older server still hands back.
 *
 * <p>A file that is there but cannot be read as an object is "damaged". {@link #damaged()} says so and {@link #read()}
 * still returns null, but nothing is changed or removed until the owner saves again. Then {@link #write} (and
 * {@link #clear}) first copy the damaged file to {@code setup-wizard.json.damaged-<UTC stamp>}, with a numeric suffix if
 * that name is taken, so the owner is never stuck and nothing is lost silently.
 */
public final class SetupWizardStore {

    public static final String FILE = "setup-wizard.json";
    /** The most the saved object may take as compact JSON. */
    public static final int MAX_BYTES = 16 * 1024;

    private final Path file;

    /** {@code watchtowerDir} is the server's {@code watchtower/} folder. */
    public SetupWizardStore(Path watchtowerDir) {
        this.file = watchtowerDir.resolve(FILE);
    }

    /** The saved object, or null when nothing is saved or the file cannot be read as an object. */
    public synchronized JsonObject read() {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * True when the saved object holds a {@code completedAt} that is a number above zero, which the dashboard
     * writes when the owner finishes setup. Nothing saved, a damaged file, or any other value is not finished.
     */
    public synchronized boolean finished() {
        JsonObject saved = read();
        if (saved == null || !saved.has("completedAt")) {
            return false;
        }
        JsonElement at = saved.get("completedAt");
        if (!at.isJsonPrimitive() || !at.getAsJsonPrimitive().isNumber()) {
            return false;
        }
        return at.getAsDouble() > 0;
    }

    /** True when a file is there but cannot be read as an object. {@link #read()} says null for it too. */
    public synchronized boolean damaged() {
        return Files.isRegularFile(file) && read() == null;
    }

    /** Replaces the saved object. Too big: throws and the old file stays. A damaged file is kept aside first. */
    public synchronized void write(JsonObject state) throws IOException {
        if (state.toString().getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new IllegalArgumentException(RulebookText.say("text.common.setup_state_too_big",
                    RulebookText.values()));
        }
        Files.createDirectories(file.getParent());
        keepDamaged();
        SafeFiles.writeJson(file, state);
    }

    /** Forgets the saved progress, so the wizard starts again. */
    public synchronized void clear() throws IOException {
        keepDamaged();
        Files.deleteIfExists(file);
    }

    /**
     * Copies a damaged file to {@code setup-wizard.json.damaged-<UTC stamp>} so nothing is lost silently. A name that
     * is taken (two copies in one second) gets {@code -2}, {@code -3} and so on.
     */
    private void keepDamaged() throws IOException {
        if (!damaged()) {
            return;
        }
        String stamp = Times.pattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC).format(Instant.now());
        Path copy = file.resolveSibling(FILE + ".damaged-" + stamp);
        for (int n = 2; Files.exists(copy); n++) {
            copy = file.resolveSibling(FILE + ".damaged-" + stamp + "-" + n);
        }
        SafeFiles.write(copy, Files.readAllBytes(file));
    }
}
