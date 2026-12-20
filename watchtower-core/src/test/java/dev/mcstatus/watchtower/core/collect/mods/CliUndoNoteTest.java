package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ModHistoryStore;
import dev.mcstatus.watchtower.core.collect.ModsInventoryDiff;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CliUndoNoteTest {

    @TempDir
    Path temp;

    private static JsonObject row(String jar, String modId, String version) {
        JsonObject o = new JsonObject();
        o.addProperty("jar", jar);
        o.addProperty("mod_id", modId);
        o.addProperty("display_name", modId);
        o.addProperty("version", version);
        o.addProperty("size", 100L);
        o.addProperty("mtime", 1000L);
        return o;
    }

    private static CliUndoNote.Note note(Instant at) {
        return new CliUndoNote.Note("mut_1", at, List.of(
                new CliUndoNote.Item("a", "bk_a", "a-2.0.jar", "a-1.0.jar", "1.0", "2.0"),
                new CliUndoNote.Item("b", "bk_b", "b-2.0.jar", "b-1.0.jar", "1.0", "2.0")));
    }

    @Test
    void matchingNoteGivesOneWatchtowerEntryAndNoByHandEntry() {
        JsonArray before = new JsonArray();
        before.add(row("a-2.0.jar", "a", "2.0"));
        before.add(row("b-2.0.jar", "b", "2.0"));
        JsonArray now = new JsonArray();
        now.add(row("a-1.0.jar", "a", "1.0"));
        now.add(row("b-1.0.jar", "b", "1.0"));
        JsonObject diff = ModsInventoryDiff.diff(now, before);
        assertTrue(diff.get("has_changes").getAsBoolean());

        Instant at = Instant.parse("2026-12-19T10:00:00Z");
        CliUndoNote.Applied applied = CliUndoNote.apply(note(at), now, diff, at.plusSeconds(60));

        JsonObject entry = applied.undoEntry();
        assertNotNull(entry);
        assertEquals("watchtower", entry.get("source").getAsString());
        assertEquals("Put back 2 mods (undo from the command line)", entry.get("summary").getAsString());
        assertFalse(entry.has("job_id"));
        assertEquals("mut_1", entry.get("undone_batch_id").getAsString());
        JsonArray items = entry.getAsJsonArray("items");
        assertEquals(2, items.size());
        JsonObject first = items.get(0).getAsJsonObject();
        assertEquals("restored", first.get("kind").getAsString());
        assertEquals("bk_a", first.get("backup_id").getAsString());
        assertEquals("a-2.0.jar", first.get("prev_jar").getAsString());
        assertNull(ModHistoryStore.fromInventoryDiff(applied.remainingDiff(), at));
    }

    @Test
    void mismatchedNoteIsIgnoredAndDiffStaysByHand() {
        JsonArray before = new JsonArray();
        before.add(row("a-2.0.jar", "a", "2.0"));
        JsonArray now = new JsonArray();
        now.add(row("a-3.0.jar", "a", "3.0"));
        JsonObject diff = ModsInventoryDiff.diff(now, before);

        Instant at = Instant.parse("2026-12-19T10:00:00Z");
        CliUndoNote.Applied applied = CliUndoNote.apply(note(at), now, diff, at);
        assertNull(applied.undoEntry());
        assertNotNull(ModHistoryStore.fromInventoryDiff(applied.remainingDiff(), at));
    }

    @Test
    void unrelatedChangeStillShowsByHand() {
        JsonArray before = new JsonArray();
        before.add(row("a-2.0.jar", "a", "2.0"));
        before.add(row("z-1.0.jar", "z", "1.0"));
        JsonArray now = new JsonArray();
        now.add(row("a-1.0.jar", "a", "1.0"));
        now.add(row("z-1.1.jar", "z", "1.1"));
        JsonObject diff = ModsInventoryDiff.diff(now, before);

        Instant at = Instant.parse("2026-12-19T10:00:00Z");
        CliUndoNote.Note n = new CliUndoNote.Note("mut_1", at, List.of(
                new CliUndoNote.Item("a", "bk_a", "a-2.0.jar", "a-1.0.jar", "1.0", "2.0")));
        CliUndoNote.Applied applied = CliUndoNote.apply(n, now, diff, at);
        assertEquals(1, applied.undoEntry().getAsJsonArray("items").size());
        JsonObject manual = ModHistoryStore.fromInventoryDiff(applied.remainingDiff(), at);
        assertNotNull(manual);
        assertEquals(1, manual.getAsJsonArray("items").size());
        assertEquals("z", manual.getAsJsonArray("items").get(0).getAsJsonObject().get("mod_id").getAsString());
    }

    @Test
    void writeThenReadRoundTripsAndStaleOrBrokenNotesAreIgnored() throws Exception {
        Path server = temp.resolve("srv");
        Instant at = Instant.parse("2026-12-19T10:00:00Z");
        assertTrue(CliUndoNote.write(server, "mut_1", at, List.of(
                new ModUpdateUndoService.RestoredEntry("a", "a-2.0.jar", "a-1.0.jar", "1.0", "2.0", "bk_a"))));
        var read = CliUndoNote.read(server, at.plusSeconds(5));
        assertTrue(read.isPresent());
        assertEquals("bk_a", read.get().items().get(0).backupId());

        assertFalse(CliUndoNote.read(server, at.plus(java.time.Duration.ofDays(40))).isPresent());

        Files.writeString(CliUndoNote.path(server), "{not json");
        assertFalse(CliUndoNote.read(server, at).isPresent());
        CliUndoNote.delete(server);
        assertFalse(Files.exists(CliUndoNote.path(server)));
    }
}
