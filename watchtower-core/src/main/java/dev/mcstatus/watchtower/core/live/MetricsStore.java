package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Path;

/** Live series and minute rollups. */
public interface MetricsStore extends RollupSource {

    // set-up, as LiveMetricsService does it today
    void configureLive(int sampleIntervalSec, int retentionHours, int flushIntervalSec, Path liveHistoryPath);

    void configureRollups(Path rollupsPath, int retentionDays, boolean enabled);

    void configureRawWindow(int rawHours);

    void loadLive() throws IOException;

    void loadRollups() throws IOException;

    void setLiveFlushListener(Runnable listener);

    // live series
    void appendLive(JsonObject snapshot);

    void appendThermal(long epochSec, Double packageC, Double ambientC);

    void appendSystemBasics(long epochSec, Double memAvailableGb, Double memUsedGb, Double memTotalGb, Double diskUsePct);

    void appendIoMetrics(long epochSec, Double rxMbps, Double txMbps, Double readMbS, Double writeMbS);

    JsonObject latest();

    JsonObject liveSamplesForHours(int hours, int maxPoints);

    JsonObject liveSamplesForMinutes(int minutes, int maxPoints);

    JsonObject liveWindowBefore(long endEpochSec, int minutes);

    LiveHistoryStore.FlushSnapshot snapshotForFlush();

    // rollups
    void appendRollup(JsonObject row);

    int backfillRollups(JsonObject liveHistory, double tpsWarn);

    boolean rollupsEmpty();

    JsonObject rollupApiResponse(int hours);

    // persistence

    /** The periodic write: a tail append, or a full rewrite when one is due. */
    void writeLiveSnapshot() throws IOException;

    /** The stop write: a full rewrite, tail emptied. */
    void flushLive() throws IOException;

    void flushRollups() throws IOException;

    /** 0 for both adapters this sprint. */
    long droppedPoints();

    void close() throws IOException;
}
