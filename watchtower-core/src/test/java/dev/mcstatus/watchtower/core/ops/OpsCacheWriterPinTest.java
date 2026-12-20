package dev.mcstatus.watchtower.core.ops;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Pins what the writers that the golden cases and the other writer tests do not reach put into the cache, so the
 * split of {@link OpsCacheWriter} (R65 task 18) cannot change it. Clock fields are dropped before the compare.
 * Set {@code WT_RECORD=1} to write a missing golden file.
 */
class OpsCacheWriterPinTest {

    private static final Set<String> DROPPED = Set.of("updated_at", "ops_cache_seq", "cache_meta");
    private static final Pattern ISO_TIME = Pattern.compile("^\\d{4}-\\d\\d-\\d\\dT.*");

    @TempDir
    Path tmp;

    private static Path goldenDir() {
        Path dir = Path.of("..", "samples", "fixtures", "ops-cache-writers");
        if (!Files.isDirectory(dir.getParent())) {
            dir = Path.of("samples", "fixtures", "ops-cache-writers");
        }
        return dir;
    }

    private static JsonElement normalise(JsonElement in) {
        if (in.isJsonObject()) {
            JsonObject out = new JsonObject();
            for (Map.Entry<String, JsonElement> e : in.getAsJsonObject().entrySet()) {
                if (DROPPED.contains(e.getKey())) {
                    continue;
                }
                if (e.getKey().endsWith("_epoch") && e.getValue().isJsonPrimitive()) {
                    out.addProperty(e.getKey(), 0);
                    continue;
                }
                out.add(e.getKey(), normalise(e.getValue()));
            }
            return out;
        }
        if (in.isJsonArray()) {
            JsonArray out = new JsonArray();
            in.getAsJsonArray().forEach(x -> out.add(normalise(x)));
            return out;
        }
        if (in.isJsonPrimitive() && in.getAsJsonPrimitive().isString()
                && ISO_TIME.matcher(in.getAsString()).matches()) {
            return JsonParser.parseString("\"<time>\"");
        }
        return in;
    }

    private void pin(String name, JsonObject actual) throws IOException {
        Path dir = goldenDir();
        Assumptions.assumeTrue(Files.isDirectory(dir.getParent()), "samples/ is not in this tree");
        String text = new GsonBuilder().setPrettyPrinting().create().toJson(normalise(actual)) + "\n";
        Path file = dir.resolve(name + ".json");
        if (!Files.exists(file)) {
            if (System.getenv("WT_RECORD") == null) {
                fail("golden file missing: " + file + " (set WT_RECORD=1 to write it)");
            }
            Files.createDirectories(dir);
            Files.writeString(file, text, StandardCharsets.UTF_8);
            return;
        }
        assertEquals(Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n"), text, name);
    }

    private static JsonObject modRow(String mod, int total, long epoch) {
        JsonObject r = new JsonObject();
        r.addProperty("mod_id", mod);
        r.addProperty("top_category", "logger_error");
        r.addProperty("total", total);
        r.addProperty("last_seen_epoch", epoch);
        return r;
    }

    @Test
    void rotatedModErrorsWriteTheSameCache() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        JsonArray rows = new JsonArray();
        long now = java.time.Instant.now().getEpochSecond();
        rows.add(modRow("create", 3, now - 600));
        rows.add(modRow("jei", 1, now - 500));
        LimitResolver limits = LimitResolver.bookOnly(RulebookService.builtin().current());
        OpsCacheWriter.applyRotatedModErrors(store, rows, limits, true);
        JsonArray more = new JsonArray();
        more.add(modRow("create", 2, now - 100));
        OpsCacheWriter.applyRotatedModErrors(store, more, limits, false);
        pin("applyRotatedModErrors", store.readDocument());
    }

    @Test
    void lagStreakWritesTheSameCache() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        OpsCacheWriter.applyLagStreak(store, 15);
        pin("applyLagStreak", store.readDocument());
    }

    private static JsonObject obj(Object... kv) {
        JsonObject o = new JsonObject();
        for (int i = 0; i < kv.length; i += 2) {
            Object v = kv[i + 1];
            if (v instanceof Number n) {
                o.addProperty((String) kv[i], n);
            } else if (v instanceof Boolean b) {
                o.addProperty((String) kv[i], b);
            } else if (v instanceof JsonElement e) {
                o.add((String) kv[i], e);
            } else {
                o.addProperty((String) kv[i], String.valueOf(v));
            }
        }
        return o;
    }

    @Test
    void backupWritersWriteTheSameCache() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        JsonArray inventory = new JsonArray();
        inventory.add(obj("path", "/srv/backups/world-a.zip", "size_gb", 2.46, "age_days", 0.5));
        inventory.add(obj("path", "/srv/backups/world-b.zip", "size_gb", 2.4, "age_days", 1.5));
        OpsCacheWriter.applyBackupsLive(store, obj("status", "ok", "age_days", 0.5), inventory, 72.0);
        OpsCacheWriter.applyBackupVerify(store, "/srv/backups/world-b.zip", obj("ok", true, "entries", 41));
        OpsCacheWriter.applyBackupExternal(store, obj("provider", "s3", "status", "ok", "age_hours", 5));
        pin("backupWriters", store.readDocument());
    }

    @Test
    void diskWritersWriteTheSameCache() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        OpsCacheWriter.applyDiskJump(store, obj("delta_gb", 4.5, "window_hours", 6));
        OpsCacheWriter.applyDiskProjection(store, obj("days_to_full", 21.5, "free_gb", 88.2));
        OpsCacheWriter.applyWorldPressure(store, obj("level", "watch", "world_gb", 12.4));
        OpsCacheWriter.applySoftHang(store, obj("count", 2, "longest_seconds", 31));
        OpsCacheWriter.applyWeeklyDigest(store, obj("week", "2026-W44", "issues", 3), 2);
        OpsCacheWriter.applyWeeklyDigest(store, obj("week", "2026-W45", "issues", 1), 2);
        OpsCacheWriter.applyWeeklyDigest(store, obj("week", "2026-W46", "issues", 0), 2);
        pin("diskWriters", store.readDocument());
    }

    @Test
    void issueWritersWriteTheSameCache() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        OpsCacheWriter.applyIssuesLive(store, java.util.List.of(
                IssuesLiveRecord.builder().id("disk.low").severity("warning").message("Disk is filling").build(),
                IssuesLiveRecord.builder().id("mods.old").severity("info").message("Two mods are old").build()));
        OpsCacheWriter.applyBackupsLive(store, obj("status", "ok", "age_days", 9.0), new JsonArray(), 48.0);
        IssueSuppressionStore none = IssueSuppressionStore.load(tmp.resolve("s.json"), "", "");
        OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, none, null);
        pin("issueWriters", store.readDocument());
    }

    @Test
    void writeAtomicWritesTheSameFile() throws IOException {
        Path ops = tmp.resolve("ops-cache.json");
        JsonObject cache = new JsonObject();
        cache.addProperty("schema_version", 1);
        cache.addProperty("note", "pin");
        JsonObject block = new JsonObject();
        block.addProperty("count", 2);
        cache.add("running_mods", block);
        OpsCacheWriter.writeAtomic(ops, cache);
        pin("writeAtomic", JsonParser.parseString(Files.readString(ops, StandardCharsets.UTF_8)).getAsJsonObject());
    }
}
