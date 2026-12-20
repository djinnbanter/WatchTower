package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;

import java.util.List;

/** Minute rollup rows, for readers. */
public interface RollupSource {

    /** One shared writer. Does not escape characters like {@code =} and {@code <}, so redaction patterns still match. */
    final class Json {
        static final com.google.gson.Gson GSON = new com.google.gson.GsonBuilder().disableHtmlEscaping().create();

        private Json() {
        }
    }

    /** Rows whose time is inside the last {@code hours}. Private copies. */
    List<JsonObject> rollupsForHours(int hours);

    /** The summary {@link PerformanceRollupWriter#summarizeFromFile} builds for the same window. */
    JsonObject rollupSummary(int hours);

    /**
     * The rollup file's content as JSON text, built from the rows this source serves.
     * Reads only: no flush, no write.
     */
    default String rollupsDocumentText(int retentionDays) {
        return Json.GSON
                .toJson(PerformanceRollupWriter.document(retentionDays, rollupsForHours(retentionDays * 24)));
    }

    /** Rollup rows dropped because the write queue was full. Shown on the health line. */
    default long droppedRollups() {
        return 0L;
    }

    /**
     * False when the summary for {@code hours} cannot be trusted yet: on the Server thread, before the stored rows
     * have been read. A caller that writes the summary somewhere lasting keeps its old values instead. Asking
     * starts the read.
     */
    default boolean rollupsReady(int hours) {
        return true;
    }
}
