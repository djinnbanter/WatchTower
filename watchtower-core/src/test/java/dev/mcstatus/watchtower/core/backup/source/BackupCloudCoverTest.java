package dev.mcstatus.watchtower.core.backup.source;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackupCloudCoverTest {

    private static final Instant T0 = Instant.parse("2026-12-09T12:00:00Z");

    @BeforeEach
    @AfterEach
    void reset() {
        BackupCloudCover.clear();
    }

    private static Map<String, BackupSourceStore.Entry> entries(String state, Instant checkedAt) {
        SourceResult r = new SourceResult("s3", "Cloud storage", state, 1, "2026-12-09T03:00:00Z", 10L,
                checkedAt.toString().replaceAll("\\.\\d+Z$", "Z"), null);
        return Map.of("s3", new BackupSourceStore.Entry(r, List.of(r)));
    }

    @Test
    void anOkResultCountsUntilItIsOlderThanFortyEightHoursWithNoCheckRunning() {
        BackupCloudCover.update(entries(SourceResult.OK, T0));
        assertTrue(BackupCloudCover.isOk(T0.plus(Duration.ofHours(47))));
        assertFalse(BackupCloudCover.isOk(T0.plus(Duration.ofHours(49))),
                "age is judged at read time, so a dead job cannot keep an issue hidden");
    }

    @Test
    void aNotOkLastResultClearsTheCover() {
        BackupCloudCover.update(entries(SourceResult.OK, T0));
        BackupCloudCover.update(entries(SourceResult.STALE, T0));
        assertFalse(BackupCloudCover.isOk(T0));
    }

    @Test
    void clearTurnsItOff() {
        BackupCloudCover.update(entries(SourceResult.OK, T0));
        BackupCloudCover.clear();
        assertFalse(BackupCloudCover.isOk(T0));
    }

    @Test
    void emptyStartsOff() {
        assertFalse(BackupCloudCover.isOk(T0));
    }
}
