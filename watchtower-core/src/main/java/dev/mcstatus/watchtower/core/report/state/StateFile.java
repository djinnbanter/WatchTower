package dev.mcstatus.watchtower.core.report.state;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectionWarnings;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.TimeParse;
import dev.mcstatus.watchtower.core.util.Times;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

public final class StateFile {

    private static final Duration LOCK_WAIT = Duration.ofSeconds(10);

    /** Moves the damaged file aside; the seam a test replaces to make the move fail. */
    @FunctionalInterface
    interface Mover {
        void move(Path from, Path to) throws IOException;
    }

    static volatile Mover mover = SafeFiles::moveNoReplace;

    /** State files that were unreadable and could not be moved aside. A save must not overwrite them. */
    private static final java.util.Set<Path> UNMOVED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private StateFile() {
    }

    /**
     * Reads the state document. A file that is not a JSON object is moved to {@code state.broken-<time>.json} beside
     * it, a warning is held for the next collection, and a new empty document is returned. A missing or blank file is
     * an empty document and nothing is moved.
     */
    public static JsonObject load(Path statePath) throws IOException {
        // Same in-JVM lock the writers hold, so a reader cannot move aside a good file written a moment later.
        // The lock is reentrant, so callers that already hold it (the sampler, a batch) are fine. The CLI is a
        // second process: it is covered by re-reading under this lock, not by the file lock, which is not reentrant.
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            if (!Files.isRegularFile(statePath)) {
                return new JsonObject();
            }
            String text = Files.readString(statePath, StandardCharsets.UTF_8);
            if (text.isBlank()) {
                return new JsonObject();
            }
            try {
                JsonObject doc = JsonParser.parseString(text).getAsJsonObject();
                UNMOVED.remove(key(statePath));
                return doc;
            } catch (Exception e) {
                quarantine(statePath);
                return new JsonObject();
            }
        }
    }

    /** Same read, but a broken file is left where it is. For checks that must not touch the file (import, export). */
    public static JsonObject loadReadOnly(Path statePath) throws IOException {
        if (!Files.isRegularFile(statePath)) {
            return new JsonObject();
        }
        try {
            return JsonParser.parseString(Files.readString(statePath, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    /** Moves a damaged state file aside and holds a warning. Never throws: the caller carries on with a new list. */
    public static void quarantine(Path statePath) {
        String name = statePath.getFileName().toString();
        boolean moved = false;
        try {
            String stamp = Times.pattern("yyyyMMdd-HHmmssSSS", Locale.ROOT)
                    .format(ZonedDateTime.now(Times.displayZone()));
            String base = "state";
            Path parent = statePath.toAbsolutePath().getParent();
            Path target = parent.resolve(base + ".broken-" + stamp + ".json");
            for (int i = 2; Files.exists(target) && i < 100; i++) {
                target = parent.resolve(base + ".broken-" + stamp + "-" + i + ".json");
            }
            mover.move(statePath, target);
            moved = true;
            UNMOVED.remove(key(statePath));
        } catch (IOException | RuntimeException ignored) {
            // Handled below: the file stays where it is, so it must not be overwritten.
        }
        if (moved) {
            CollectionWarnings.raise(RulebookText.say("text.common.state_file_damaged", RulebookText.values("file", name)));
        } else {
            UNMOVED.add(key(statePath));
            CollectionWarnings.raise(RulebookText.say("text.common.state_file_not_moved", RulebookText.values("file", name)));
        }
    }

    /**
     * Throws while a damaged file that could not be moved aside is still in place and still unreadable, so a save
     * never overwrites it. Once the file is fixed or removed, saving works again.
     */
    public static void checkWritable(Path statePath) throws IOException {
        Path k = key(statePath);
        if (!UNMOVED.contains(k)) {
            return;
        }
        if (Files.isRegularFile(statePath)) {
            String text = Files.readString(statePath, StandardCharsets.UTF_8);
            if (!text.isBlank()) {
                try {
                    JsonParser.parseString(text).getAsJsonObject();
                } catch (Exception e) {
                    throw new NotMovedException(statePath.getFileName() + " is damaged and could not be moved aside, "
                            + "so it was not overwritten.");
                }
            }
        }
        UNMOVED.remove(k);
    }

    /** A save was refused because a damaged state file could not be moved aside. Callers log it once. */
    public static final class NotMovedException extends IOException {
        public NotMovedException(String message) {
            super(message);
        }
    }

    private static Path key(Path p) {
        return p.toAbsolutePath().normalize();
    }

    /** The sample list at {@code key}, or a new empty one when it is missing or not a list. */
    public static JsonArray samples(JsonObject state, String key) {
        return state.has(key) && state.get(key).isJsonArray() ? state.getAsJsonArray(key) : new JsonArray();
    }

    /**
     * Keeps entries that are objects with a readable {@code time} at or after {@code cutoffEpoch}, newest
     * {@code max} of them. Anything else in the list is dropped, so one bad entry cannot stop the good ones.
     */
    public static JsonArray pruneSamples(JsonArray samples, double cutoffEpoch, int max) {
        JsonArray out = new JsonArray();
        for (JsonElement el : samples) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject s = el.getAsJsonObject();
            JsonElement t = s.get("time");
            if (t == null || !t.isJsonPrimitive()) {
                continue;
            }
            Instant inst = TimeParse.parseTime(t.getAsString());
            if (inst != null && inst.getEpochSecond() >= cutoffEpoch) {
                out.add(s);
            }
        }
        if (out.size() <= max) {
            return out;
        }
        JsonArray tail = new JsonArray();
        for (int i = out.size() - max; i < out.size(); i++) {
            tail.add(out.get(i));
        }
        return tail;
    }

    /**
     * One {@code tps_samples} entry: {@code time}, {@code mspt}, {@code source}. Null when there is no MSPT value, so
     * a missing reading never becomes a point on the chart.
     */
    public static JsonObject tpsSample(ZonedDateTime time, Double mspt, String source) {
        if (mspt == null || mspt.isNaN() || mspt.isInfinite()) {
            return null;
        }
        JsonObject entry = new JsonObject();
        entry.addProperty("time", time.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        entry.addProperty("mspt", mspt);
        entry.addProperty("source", source == null || source.isBlank() ? "unknown" : source);
        return entry;
    }

    public static void write(Path statePath, JsonObject state) throws IOException {
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            // The CLI and the server both write this file (D15).
            try (SafeFiles.Lock ignored = SafeFiles.lock(statePath, LOCK_WAIT)) {
                writeUnlocked(statePath, state);
            }
        }
    }

    /** Writes the whole state document with no lock, to stage an export (a lock file would land in the staging folder). */
    public static void writeDocument(Path statePath, JsonObject state) throws IOException {
        writeUnlocked(statePath, state);
    }

    public static void writeUnlocked(Path statePath, JsonObject state) throws IOException {
        checkWritable(statePath);
        SafeFiles.writeString(statePath, state.toString() + System.lineSeparator(), Durability.SYNC);
    }
}
