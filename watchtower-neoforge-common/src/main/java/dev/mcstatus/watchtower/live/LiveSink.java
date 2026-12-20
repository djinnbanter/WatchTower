package dev.mcstatus.watchtower.live;

import com.google.gson.JsonObject;

/**
 * Where the live classes hand finished points. The only implementation is in {@code LiveMetricsService}, so
 * it is the one place that appends to the metrics store.
 */
public interface LiveSink {
    void appendRollup(JsonObject row);

    void appendThermal(long epochSec, Double packageC, Double ambientC);

    void appendSystemBasics(long epochSec, Double memAvailableGb, Double memUsedGb, Double memTotalGb,
                            Double diskUsePct);
}
