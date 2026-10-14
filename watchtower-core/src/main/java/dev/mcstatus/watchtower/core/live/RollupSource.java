package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;

import java.util.List;

/** Minute rollup rows, for readers. */
public interface RollupSource {

    /** Rows whose time is inside the last {@code hours}. Private copies. */
    List<JsonObject> rollupsForHours(int hours);

    /** The summary {@link PerformanceRollupWriter#summarizeFromFile} builds for the same window. */
    JsonObject rollupSummary(int hours);
}
