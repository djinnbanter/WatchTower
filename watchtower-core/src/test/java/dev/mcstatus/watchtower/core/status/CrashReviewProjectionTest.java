package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrashReviewProjectionTest {

    @Test
    void fileCountAndGroupCountStaySeparate() {
        JsonObject acks = new JsonObject();
        acks.add("crash-a.txt", new JsonObject());
        List<String> files = List.of("crash-a.txt", "crash-reports/crash-b.txt");
        assertTrue(CrashReviewProjection.reviewed(acks, "crash-a.txt"));
        assertFalse(CrashReviewProjection.reviewed(acks, "crash-b.txt"));
        assertEquals(1, CrashReviewProjection.unreviewedFiles(files, acks));
        assertEquals(2, CrashReviewProjection.unreviewedGroups(
                List.of(List.of("crash-a.txt", "crash-b.txt"), List.of("crash-c.txt")), acks));
        assertEquals("Healthy", StatusProjection.project(new com.google.gson.JsonArray(), 0, false).gradeWord());
        assertEquals("Critical", StatusProjection.project(new com.google.gson.JsonArray(), 1, false).gradeWord());
    }

}
