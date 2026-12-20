package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.ModIssuePeekBuilder;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsLogTailScanner;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.util.Json;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/** Words stored in the ops cache that a newer jar or rulebook says differently (beta.4). */
final class StoredWords {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private StoredWords() {
    }

    static void stamp(JsonObject modBlock) {
        String stamp = dev.mcstatus.watchtower.core.rulebook.RulebookText.versionStamp();
        if (!stamp.isEmpty()) {
            modBlock.addProperty(OpsCacheSchema.MOD_LOG_TEXT_VERSION, stamp);
        }
    }

    /**
     * A pass with no new log data still makes the stored mod-log words again when the jar or the rulebook changed since
     * they were written: the rows are stamped from their counts, the explainer summary and the issue peek follow.
     * Nothing is read from the log, so the counts and times stay as they were.
     */
    static void remake(JsonObject cache, JsonObject modBlock, OpsLogTailScanner.ScanResult scan,
                                          LimitResolver limits, ZonedDateTime now) {
        String stamp = dev.mcstatus.watchtower.core.rulebook.RulebookText.versionStamp();
        if (stamp.isEmpty() || stamp.equals(Json.str(modBlock, OpsCacheSchema.MOD_LOG_TEXT_VERSION, ""))) {
            return;
        }
        JsonArray entries = ModWriters.mergeModLogErrors(cache, new JsonArray());
        modBlock.add(OpsCacheSchema.MOD_LOG_ENTRIES, entries);
        modBlock.add("summary", dev.mcstatus.watchtower.core.analyze.ModLogExplainer.summarize(entries));
        modBlock.addProperty(OpsCacheSchema.MOD_LOG_TEXT_VERSION, stamp);
        cache.add(OpsCacheSchema.MOD_LOG_ERRORS, modBlock);
        JsonArray peek = ModIssuePeekBuilder.buildPeekEntries(entries, 0, limits, scan.installed());
        JsonObject modIssues = new JsonObject();
        modIssues.addProperty(OpsCacheSchema.MOD_ISSUES_UPDATED_AT, now.format(ISO));
        modIssues.addProperty(OpsCacheSchema.MOD_ISSUES_ACTIVE_COUNT, peek.size());
        modIssues.add(OpsCacheSchema.MOD_ISSUES_ENTRIES, peek);
        cache.add(OpsCacheSchema.MOD_ISSUES, modIssues);
    }
}
