package dev.mcstatus.watchtower.core.report;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StateManagerGroupDelegateTest {

    @Test
    void publicMethodsDelegateAndTheReportWriteStays() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/report/state/StateManager.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        String src = Files.readString(path);
        String[] calls = {
                "return CrashReviewState.getAcknowledgedCrashes(statePath);",
                "CrashReviewState.unacknowledgeCrash(statePath, crashFile);",
                "return CrashReviewState.acknowledgeAllCrashes(statePath, crashFiles, when, by);",
                "CrashReviewState.recordAcknowledgedGroup(statePath, fingerprint, when, by, memberCount);",
                "return CrashReviewState.getInboxDismissals(statePath);",
                "CrashReviewState.dismissInboxItem(statePath, itemId, when, by);",
                "return CrashReviewState.getCrashMtimeIndex(statePath);",
                "return CrashReviewState.getCrashFingerprintIndex(statePath);",
                "CrashReviewState.updateCrashMtimeIndex(statePath, index);",
                "CrashReviewState.updateCrashFingerprintIndex(statePath, index);",
                "return CrashReviewState.isCrashAcked(acks, crashFile);",
                "CrashReviewState.acknowledgeCrash(statePath, crashFile, when, by, category, plainEnglish);",
                "return IssueAckState.getAcknowledgedIssues(statePath);",
                "IssueAckState.acknowledgeIssue(statePath, issueId, when, by);",
                "IssueAckState.unacknowledgeIssue(statePath, issueId);",
                "return IssueAckState.acknowledgeAllIssues(statePath, issueIds, when, by);",
                "ClientModIgnoreState.ignoreClientMod(statePath, modId, when, by, note);",
                "ClientModIgnoreState.unignoreClientMod(statePath, modId);",
                "return ClientModIgnoreState.getIgnoredClientMods(statePath);",
                "PackSnapshotState.saveLastModsOpsSnapshot(statePath, snapshot);",
                "return PackSnapshotState.getPackChangeSnapshot(statePath);",
                "PackSnapshotState.setPackChangeSnapshot(statePath, snapshot);",
                "return SequenceState.incrementOpsCacheSeq(statePath);",
                "return SequenceState.getLastScheduledSlot(statePath);",
                "return SequenceState.getLastScheduledReportAt(statePath);",
                "SequenceState.updateScheduleState(statePath, slotKey, reportAtIso);",
                "return SuppressionState.getSuppressedIssues(statePath);",
                "SuppressionState.setSuppressedIssues(statePath, suppressed);",
                "return OffsetState.getLastLagIncidentAt(statePath);",
                "OffsetState.setLastLagIncidentAt(statePath, epochSec);",
                "return OffsetState.getLastSparkAutoCaptureAt(statePath);",
                "OffsetState.setLastSparkAutoCaptureAt(statePath, epochSec);",
                "return OffsetState.getLagBreachStreak(statePath);",
                "OffsetState.setLagBreachStreak(statePath, streak);",
                "return OffsetState.getLagHealthyStreak(statePath);",
                "OffsetState.setLagHealthyStreak(statePath, streak);",
                "return OffsetState.getOpsLogOffset(statePath);",
                "OffsetState.updateOpsLogOffset(statePath, offset);",
                "return OffsetState.getExternalKillSession(statePath);",
                "OffsetState.updateExternalKillSession(statePath, patch);",
                "return OffsetState.getActivityBackfillState(statePath);",
                "OffsetState.setActivityBackfillState(statePath, backfill);",
                "OffsetState.clearActivityBackfillState(statePath);",
                "return OffsetState.getPlayerStatsIndex(statePath);",
                "OffsetState.updatePlayerStatsIndex(statePath, index);",
                "return OffsetState.getLastTickLagEventAt(statePath);",
                "OffsetState.setLastTickLagEventAt(statePath, epochSec);"
        };
        for (String call : calls) {
            assertTrue(src.contains(call), call);
        }
        int report = src.indexOf("public static void updateAfterReport");
        int next = src.indexOf("public static void acknowledgeCrash", report);
        String reportBody = src.substring(report, next);
        assertFalse(reportBody.contains("CrashReviewState"));
        assertTrue(reportBody.contains("batch(statePath"));
        assertFalse(reportBody.contains("writeState("));
    }
}
