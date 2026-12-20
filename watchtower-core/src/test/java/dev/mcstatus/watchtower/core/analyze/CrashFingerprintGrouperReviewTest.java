package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrashFingerprintGrouperReviewTest {

    @Test
    void oneOpenMemberKeepsTheGroupOpen() {
        JsonObject grouped = CrashFingerprintGrouper.group(rows(), acks(false));
        assertEquals(1, grouped.get("unreviewed").getAsInt());
        assertEquals(1, grouped.get("unreviewed_groups").getAsInt());
    }

    @Test
    void bothAcknowledgedClosesTheGroup() {
        JsonObject grouped = CrashFingerprintGrouper.group(rows(), acks(true));
        assertEquals(0, grouped.get("unreviewed").getAsInt());
        assertEquals(0, grouped.get("unreviewed_groups").getAsInt());
    }

    @Test
    void opsCacheWriterAsksTheProjection() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/ops/write/CrashAckStamp.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        String src = Files.readString(path);
        int start = src.indexOf("public static void stamp");
        int end = src.length();
        assertTrue(src.substring(start, end).contains("CrashReviewProjection.unreviewedFiles"));
        for (String writer : List.of("ScanWriters", "ReviewWriters", "ReconcileWriters")) {
            Path w = Path.of("src/main/java/dev/mcstatus/watchtower/core/ops/write/" + writer + ".java");
            if (!Files.isRegularFile(w)) {
                w = Path.of("watchtower-core").resolve(w);
            }
            assertTrue(Files.readString(w).contains("CrashAckStamp.stamp"), writer + " must call CrashAckStamp.stamp");
        }
    }

    private static JsonArray rows() {
        JsonArray rows = new JsonArray();
        rows.add(row("crash-a.txt"));
        rows.add(row("crash-b.txt"));
        return rows;
    }

    private static JsonObject row(String file) {
        JsonObject row = new JsonObject();
        row.addProperty("file", file);
        row.addProperty("failure_kind", "watchdog");
        row.addProperty("time", "2026-10-11T12:00:00Z");
        return row;
    }

    private static JsonObject acks(boolean both) {
        JsonObject acks = new JsonObject();
        acks.add("crash-a.txt", new JsonObject());
        if (both) {
            acks.add("crash-b.txt", new JsonObject());
        }
        return acks;
    }
}
