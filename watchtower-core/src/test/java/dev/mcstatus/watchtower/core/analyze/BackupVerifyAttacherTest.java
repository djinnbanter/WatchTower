package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BackupVerifyAttacherTest {

    @Test
    void mergePreservingKeepsPriorVerifyOnSamePath() {
        JsonObject priorLive = new JsonObject();
        JsonArray priorInv = new JsonArray();
        JsonObject oldRow = new JsonObject();
        oldRow.addProperty("path", "D:/backups/world.zip");
        oldRow.addProperty("filename", "world.zip");
        JsonObject verify = new JsonObject();
        verify.addProperty("status", "verified");
        verify.addProperty("mode", "light");
        oldRow.add("verify", verify);
        priorInv.add(oldRow);
        priorLive.add("inventory", priorInv);

        JsonArray fresh = new JsonArray();
        JsonObject newRow = new JsonObject();
        newRow.addProperty("path", "D:/backups/world.zip");
        newRow.addProperty("filename", "world.zip");
        newRow.addProperty("size_gb", 1.2);
        fresh.add(newRow);

        JsonArray merged = BackupVerifyAttacher.mergePreserving(fresh, priorLive);
        assertEquals(1, merged.size());
        assertTrue(merged.get(0).getAsJsonObject().has("verify"));
        assertEquals("verified",
                merged.get(0).getAsJsonObject().getAsJsonObject("verify").get("status").getAsString());
        assertEquals(1.2, merged.get(0).getAsJsonObject().get("size_gb").getAsDouble());
    }

    @Test
    void attachWritesVerifyByPath() {
        JsonArray inv = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("path", "/srv/backups/a.zip");
        inv.add(row);
        JsonObject v = new JsonObject();
        v.addProperty("status", "suspicious");
        BackupVerifyAttacher.attach(inv, Map.of("/srv/backups/a.zip", v));
        assertEquals("suspicious",
                inv.get(0).getAsJsonObject().getAsJsonObject("verify").get("status").getAsString());
    }

    @Test
    void freshVerifyNotOverwrittenByPrior() {
        JsonObject priorLive = new JsonObject();
        JsonArray priorInv = new JsonArray();
        JsonObject oldRow = new JsonObject();
        oldRow.addProperty("path", "/b/world.zip");
        JsonObject oldV = new JsonObject();
        oldV.addProperty("status", "broken");
        oldRow.add("verify", oldV);
        priorInv.add(oldRow);
        priorLive.add("inventory", priorInv);

        JsonArray fresh = new JsonArray();
        JsonObject newRow = new JsonObject();
        newRow.addProperty("path", "/b/world.zip");
        JsonObject newV = new JsonObject();
        newV.addProperty("status", "verified");
        newRow.add("verify", newV);
        fresh.add(newRow);

        JsonArray merged = BackupVerifyAttacher.mergePreserving(fresh, priorLive);
        assertEquals("verified",
                merged.get(0).getAsJsonObject().getAsJsonObject("verify").get("status").getAsString());
    }

    private static JsonObject priorWith(JsonObject row) {
        JsonObject v = new JsonObject();
        v.addProperty("status", "verified");
        row.add("verify", v);
        JsonArray inv = new JsonArray();
        inv.add(row);
        JsonObject live = new JsonObject();
        live.add("inventory", inv);
        return live;
    }

    private static JsonArray freshOf(JsonObject row) {
        JsonArray fresh = new JsonArray();
        fresh.add(row);
        return fresh;
    }

    @Test
    void missingSizeOnOneSideStillCountsAsSameBackup() {
        JsonObject old = new JsonObject();
        old.addProperty("path", "/b/world.zip");
        old.addProperty("mtime", 100L);
        old.addProperty("size_gb", 1.5);
        JsonObject now = new JsonObject();
        now.addProperty("path", "/b/world.zip");
        now.addProperty("mtime", 100L);
        JsonArray merged = BackupVerifyAttacher.mergePreserving(freshOf(now), priorWith(old));
        assertTrue(merged.get(0).getAsJsonObject().has("verify"));

        JsonObject old2 = new JsonObject();
        old2.addProperty("path", "/b/world.zip");
        old2.addProperty("mtime", 100L);
        JsonObject now2 = new JsonObject();
        now2.addProperty("path", "/b/world.zip");
        now2.addProperty("mtime", 100L);
        now2.addProperty("size_gb", 1.5);
        merged = BackupVerifyAttacher.mergePreserving(freshOf(now2), priorWith(old2));
        assertTrue(merged.get(0).getAsJsonObject().has("verify"));
    }

    @Test
    void differentSizeOrTimeDropsPriorVerify() {
        JsonObject old = new JsonObject();
        old.addProperty("path", "/b/world.zip");
        old.addProperty("mtime", 100L);
        old.addProperty("size_gb", 1.5);
        JsonObject resized = new JsonObject();
        resized.addProperty("path", "/b/world.zip");
        resized.addProperty("mtime", 100L);
        resized.addProperty("size_gb", 2.5);
        assertFalse(BackupVerifyAttacher.mergePreserving(freshOf(resized), priorWith(old))
                .get(0).getAsJsonObject().has("verify"));

        JsonObject old2 = old.deepCopy();
        JsonObject newer = new JsonObject();
        newer.addProperty("path", "/b/world.zip");
        newer.addProperty("mtime", 200L);
        newer.addProperty("size_gb", 1.5);
        assertFalse(BackupVerifyAttacher.mergePreserving(freshOf(newer), priorWith(old2))
                .get(0).getAsJsonObject().has("verify"));
    }
}
