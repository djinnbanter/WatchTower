package dev.mcstatus.watchtower.core.condition;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.IssuesLiveEvaluators;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.storage.StorageNotices;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageConditionTest {

    private static final String IMPORT_TEXT = "WatchTower could not move its records into the database, so it is "
            + "still using JSON files. Nothing was lost. The disk is too full to copy the records.";
    private static final String NOW = "2026-10-24T12:00:00Z";

    @AfterEach
    void clear() {
        StorageNotices.clear();
    }

    private static List<IssuesLiveRecord> merge(List<IssuesLiveRecord> existing) {
        return merge(existing, NOW);
    }

    private static List<IssuesLiveRecord> merge(List<IssuesLiveRecord> existing, String nowIso) {
        return IssuesLiveEvaluators.evaluateAndMerge(new JsonObject(), existing, true, nowIso, limits());
    }

    private static List<IssuesLiveRecord> rows(List<IssuesLiveRecord> all) {
        return all.stream().filter(r -> StorageCondition.KEY.equals(r.normalizedKey())).toList();
    }

    @Test
    void noNoticeNoRow() {
        assertTrue(StorageCondition.detect(Optional.empty()).isEmpty());
        assertTrue(rows(merge(List.of())).isEmpty());
    }

    @Test
    void noticeBecomesOneRow() {
        StorageNotices.set(IMPORT_TEXT);
        List<IssuesLiveRecord> r = rows(merge(List.of()));
        assertEquals(1, r.size());
        assertEquals(IMPORT_TEXT, r.get(0).message());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, r.get(0).status());
        assertEquals(1, r.get(0).fixSteps().size());
    }

    @Test
    void clearedNoticeResolvesTheRow() {
        StorageNotices.set(IMPORT_TEXT);
        List<IssuesLiveRecord> first = merge(List.of());
        StorageNotices.clear();
        // R44 hold-down: the first clear pass keeps the row open; two clear passes ten minutes apart close it.
        List<IssuesLiveRecord> second = merge(first);
        assertEquals(IssuesLiveSchema.STATUS_OPEN, rows(second).get(0).status());
        List<IssuesLiveRecord> third = rows(merge(second, "2026-10-24T12:10:00Z"));
        assertEquals(1, third.size());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, third.get(0).status());
    }

    @Test
    void sameNoticeTwiceIsStillOneRow() {
        StorageNotices.set(IMPORT_TEXT);
        List<IssuesLiveRecord> first = merge(List.of());
        assertEquals(1, rows(merge(first)).size());
    }

    @Test
    void newNoticeReplacesTheOld() {
        StorageNotices.set("first");
        StorageNotices.set("second");
        assertEquals(Optional.of("second"), StorageNotices.current());
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
