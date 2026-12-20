package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InboxDismissalTest {

    @TempDir
    Path temp;

    @Test
    void inboxDismissalExpires() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        Instant when = Instant.parse("2026-01-01T00:00:00Z");
        StateManager.dismissInboxItem(
                statePath, "update", when, "dashboard",
                "WatchTower update available", "Version 2 is newer than 1.", "2.0.0");
        JsonObject record = StateManager.getInboxDismissals(statePath).getAsJsonObject("update");

        assertTrue(CrashReviewState.dismissalHolds(
                record, when.plus(Duration.ofDays(30)),
                "WatchTower update available", "Version 2 is newer than 1.", "2.0.0"));
        assertFalse(CrashReviewState.dismissalHolds(
                record, when.plus(Duration.ofDays(31)),
                "WatchTower update available", "Version 2 is newer than 1.", "2.0.0"));
    }

    @Test
    void inboxDismissalClearsWhenItemChanges() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        Instant when = Instant.parse("2026-01-01T00:00:00Z");
        StateManager.dismissInboxItem(
                statePath, "update", when, "dashboard",
                "WatchTower update available", "Version 2 is newer than 1.", "2.0.0");
        JsonObject record = StateManager.getInboxDismissals(statePath).getAsJsonObject("update");
        Instant nextDay = when.plus(Duration.ofDays(1));

        assertFalse(CrashReviewState.dismissalHolds(
                record, nextDay, "WatchTower update available", "Version 3 is newer than 1.", "2.0.0"));
        assertFalse(CrashReviewState.dismissalHolds(
                record, nextDay, "WatchTower update available", "Version 2 is newer than 1.", "3.0.0"));
        assertFalse(CrashReviewState.dismissalHolds(
                record, nextDay, "Different title", "Version 2 is newer than 1.", "2.0.0"));
        assertTrue(CrashReviewState.dismissalHolds(
                record, nextDay, "WatchTower update available", "Version 2 is newer than 1.", "2.0.0"));
    }
}
