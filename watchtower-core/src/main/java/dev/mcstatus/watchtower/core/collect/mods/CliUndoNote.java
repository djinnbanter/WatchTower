package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Small note the command-line undo leaves in {@code watchtower/cli-undo-pending.json}. At the next server start
 * WatchTower reads it and records one Mod history entry for the undo, instead of logging the jar swap as a change
 * made by hand.
 */
public final class CliUndoNote {

    public static final String FILENAME = "cli-undo-pending.json";
    /** A note older than this is treated as stale and ignored. */
    public static final Duration MAX_AGE = Duration.ofDays(30);

    private static final System.Logger LOG = System.getLogger(CliUndoNote.class.getName());

    public record Item(
            String modId,
            String backupId,
            String removedJar,
            String restoredJar,
            String restoredVersion,
            String removedVersion) {
    }

    public record Note(String batchId, Instant at, List<Item> items) {
    }

    /** {@code undoEntry} is null when no note item matched; {@code remainingDiff} is the diff left for the by-hand entry. */
    public record Applied(JsonObject undoEntry, JsonObject remainingDiff) {
    }

    private CliUndoNote() {
    }

    public static Path path(Path serverDir) {
        return WatchtowerFiles.root(serverDir).resolve(FILENAME).normalize();
    }

    /** Writes the note with the project's safe-write helper. Returns false (and logs) when it cannot be written. */
    public static boolean write(Path serverDir, String batchId, Instant at, List<ModUpdateUndoService.RestoredEntry> restored) {
        try {
            JsonObject root = new JsonObject();
            root.addProperty("v", 1);
            root.addProperty("batch_id", batchId);
            root.addProperty("at", (at != null ? at : Instant.now()).toString());
            JsonArray items = new JsonArray();
            for (ModUpdateUndoService.RestoredEntry e : restored) {
                JsonObject o = new JsonObject();
                put(o, "mod_id", e.modId());
                put(o, "backup_id", e.backupId());
                put(o, "removed_jar", e.removedJar());
                put(o, "restored_jar", e.restoredJar());
                put(o, "restored_version", e.fromVersion());
                put(o, "removed_version", e.toVersion());
                items.add(o);
            }
            root.add("items", items);
            Path target = path(serverDir);
            Files.createDirectories(target.getParent());
            SafeFiles.writeJson(target, root);
            return true;
        } catch (IOException | RuntimeException ex) {
            LOG.log(System.Logger.Level.WARNING, "Could not write " + FILENAME + ": " + ex);
            return false;
        }
    }

    /** Reads the note; empty when absent, unreadable or older than {@link #MAX_AGE}. Never throws. */
    public static java.util.Optional<Note> read(Path serverDir, Instant now) {
        Path p = path(serverDir);
        if (!Files.isRegularFile(p)) {
            return java.util.Optional.empty();
        }
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                LOG.log(System.Logger.Level.WARNING, FILENAME + " is not a JSON object; ignoring it.");
                return java.util.Optional.empty();
            }
            JsonObject root = parsed.getAsJsonObject();
            Instant at = Instant.parse(Json.str(root, "at", ""));
            if (now != null && at.isBefore(now.minus(MAX_AGE))) {
                LOG.log(System.Logger.Level.WARNING, FILENAME + " is stale; ignoring it.");
                return java.util.Optional.empty();
            }
            List<Item> items = new ArrayList<>();
            if (root.has("items") && root.get("items").isJsonArray()) {
                for (JsonElement el : root.getAsJsonArray("items")) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject o = el.getAsJsonObject();
                    items.add(new Item(
                            Json.str(o, "mod_id", ""),
                            Json.str(o, "backup_id", ""),
                            Json.str(o, "removed_jar", ""),
                            Json.str(o, "restored_jar", ""),
                            Json.str(o, "restored_version", ""),
                            Json.str(o, "removed_version", "")));
                }
            }
            return java.util.Optional.of(new Note(Json.str(root, "batch_id", ""), at, items));
        } catch (IOException | RuntimeException ex) {
            LOG.log(System.Logger.Level.WARNING, FILENAME + " could not be read; ignoring it: " + ex);
            return java.util.Optional.empty();
        }
    }

    public static void delete(Path serverDir) {
        try {
            Files.deleteIfExists(path(serverDir));
        } catch (IOException ex) {
            LOG.log(System.Logger.Level.WARNING, "Could not delete " + FILENAME + ": " + ex);
        }
    }

    /**
     * Matches note items against the folder now ({@code current} inventory rows). An item matches when its restored
     * jar is present and its removed jar is gone. Matched jars are dropped from {@code vsOps}; the rest fall back to
     * the by-hand entry.
     */
    public static Applied apply(Note note, JsonArray current, JsonObject vsOps, Instant now) {
        if (note == null || vsOps == null) {
            return new Applied(null, vsOps);
        }
        Set<String> present = new HashSet<>();
        if (current != null) {
            for (JsonElement el : current) {
                if (el.isJsonObject()) {
                    present.add(Json.str(el.getAsJsonObject(), "jar", "").toLowerCase(Locale.ROOT));
                }
            }
        }
        List<Item> matched = new ArrayList<>();
        Set<String> jars = new HashSet<>();
        for (Item it : note.items()) {
            String restored = it.restoredJar().toLowerCase(Locale.ROOT);
            String removed = it.removedJar().toLowerCase(Locale.ROOT);
            if (restored.isBlank() || !present.contains(restored)) {
                continue;
            }
            if (!removed.isBlank() && !removed.equals(restored) && present.contains(removed)) {
                continue;
            }
            matched.add(it);
            jars.add(restored);
            if (!removed.isBlank()) {
                jars.add(removed);
            }
        }
        if (matched.isEmpty()) {
            return new Applied(null, vsOps);
        }

        JsonArray items = new JsonArray();
        for (Item it : matched) {
            JsonObject o = new JsonObject();
            o.addProperty("kind", "restored");
            put(o, "mod_id", it.modId());
            put(o, "jar", it.restoredJar());
            if (!it.removedJar().isBlank() && !it.removedJar().equals(it.restoredJar())) {
                o.addProperty("prev_jar", it.removedJar());
            }
            put(o, "version", it.restoredVersion());
            put(o, "prev_version", it.removedVersion());
            put(o, "backup_id", it.backupId());
            if (current != null) {
                for (JsonElement el : current) {
                    if (el.isJsonObject()
                            && it.restoredJar().equalsIgnoreCase(Json.str(el.getAsJsonObject(), "jar", ""))) {
                        put(o, "display_name", Json.str(el.getAsJsonObject(), "display_name", ""));
                        break;
                    }
                }
            }
            items.add(o);
        }
        JsonObject entry = new JsonObject();
        entry.addProperty("at", (note.at() != null ? note.at() : now).toString());
        entry.addProperty("source", "watchtower");
        entry.addProperty("action", "undo");
        if (!note.batchId().isBlank()) {
            entry.addProperty("undone_batch_id", note.batchId());
        }
        int n = matched.size();
        entry.addProperty("summary", "Put back " + n + (n == 1 ? " mod" : " mods") + " (undo from the command line)");
        entry.add("items", items);

        return new Applied(entry, filterDiff(vsOps, jars));
    }

    private static JsonObject filterDiff(JsonObject vsOps, Set<String> jars) {
        JsonObject out = vsOps.deepCopy();
        boolean any = false;
        for (String key : new String[] {"changed", "added", "removed", "drift"}) {
            if (!out.has(key) || !out.get(key).isJsonArray()) {
                continue;
            }
            JsonArray kept = new JsonArray();
            for (JsonElement el : out.getAsJsonArray(key)) {
                if (el.isJsonObject()) {
                    JsonObject row = el.getAsJsonObject();
                    String jar = Json.str(row, "jar", "").toLowerCase(Locale.ROOT);
                    String prev = Json.str(row, "prev_jar", "").toLowerCase(Locale.ROOT);
                    if (jars.contains(jar) || (!prev.isBlank() && jars.contains(prev))) {
                        continue;
                    }
                }
                kept.add(el);
            }
            out.add(key, kept);
            any |= !kept.isEmpty();
        }
        out.addProperty("has_changes", any);
        return out;
    }

    private static void put(JsonObject o, String key, String value) {
        if (value != null && !value.isBlank()) {
            o.addProperty(key, value);
        }
    }
}
