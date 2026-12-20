package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * The JSON-file adapter: passes every call to {@link LiveHistoryStore} and
 * {@link PerformanceRollupWriter}, which own the file formats.
 */
public final class JsonMetricsStore implements MetricsStore {

    private final LiveHistoryStore live = new LiveHistoryStore();
    private final PerformanceRollupWriter rollups = new PerformanceRollupWriter();
    /** PerformanceRollupWriter has no getter for its path. */
    private volatile Path rollupsPath;
    private int rawWindowHours = 24;

    public JsonMetricsStore() {
    }

    @Override
    public void configureLive(int sampleIntervalSec, int retentionHours, int flushIntervalSec, Path liveHistoryPath) {
        live.configure(sampleIntervalSec, retentionHours, flushIntervalSec, liveHistoryPath);
    }

    @Override
    public void configureRollups(Path rollupsPath, int retentionDays, boolean enabled) {
        this.rollupsPath = rollupsPath;
        rollups.configure(rollupsPath, retentionDays, enabled);
    }

    @Override
    public void configureRawWindow(int rawHours) {
        rawWindowHours = LiveRawWindow.clampJson(rawHours);
    }

    int rawWindowHours() {
        return rawWindowHours;
    }

    @Override
    public void loadLive() throws IOException {
        live.loadFromDisk();
    }

    @Override
    public void loadRollups() throws IOException {
        rollups.loadFromDisk();
    }

    @Override
    public void setLiveFlushListener(Runnable listener) {
        live.setFlushListener(listener);
    }

    @Override
    public void appendLive(JsonObject snapshot) {
        live.append(snapshot);
    }

    @Override
    public void appendThermal(long epochSec, Double packageC, Double ambientC) {
        live.appendThermal(epochSec, packageC, ambientC);
    }

    @Override
    public void appendSystemBasics(long epochSec, Double memAvailableGb, Double memUsedGb, Double memTotalGb, Double diskUsePct) {
        live.appendSystemBasics(epochSec, memAvailableGb, memUsedGb, memTotalGb, diskUsePct);
    }

    @Override
    public void appendIoMetrics(long epochSec, Double rxMbps, Double txMbps, Double readMbS, Double writeMbS) {
        live.appendIoMetrics(epochSec, rxMbps, txMbps, readMbS, writeMbS);
    }

    @Override
    public JsonObject latest() {
        return live.getLatestWithMeta();
    }

    @Override
    public JsonObject liveSamplesForHours(int hours, int maxPoints) {
        return live.getSamples(hours, maxPoints);
    }

    @Override
    public JsonObject liveSamplesForMinutes(int minutes, int maxPoints) {
        return live.getSamplesForMinutes(minutes, maxPoints);
    }

    @Override
    public JsonObject liveWindowBefore(long endEpochSec, int minutes) {
        return live.getWindowBefore(endEpochSec, minutes);
    }

    @Override
    public LiveHistoryStore.FlushSnapshot snapshotForFlush() {
        return live.snapshotForFlush();
    }

    @Override
    public void appendRollup(JsonObject row) {
        rollups.appendRow(row);
    }

    @Override
    public int backfillRollups(JsonObject liveHistory, double tpsWarn) {
        return rollups.backfillFromLiveHistory(liveHistory, tpsWarn);
    }

    @Override
    public boolean rollupsEmpty() {
        return rollups.isEmpty();
    }

    @Override
    public JsonObject rollupApiResponse(int hours) {
        return rollups.buildApiResponse(hours);
    }

    @Override
    public List<JsonObject> rollupsForHours(int hours) {
        List<JsonObject> window = rollups.loadRowsForHours(hours);
        if (window.isEmpty()) {
            return PerformanceRollupWriter.loadRowsFromFile(rollupsPath, hours);
        }
        return window;
    }

    @Override
    public JsonObject rollupSummary(int hours) {
        if (rollups.loadRowsForHours(hours).isEmpty()) {
            return PerformanceRollupWriter.summarizeFromFile(rollupsPath, hours);
        }
        return rollups.summarizeForHours(hours);
    }

    @Override
    public void writeLiveSnapshot() throws IOException {
        live.persist();
    }

    @Override
    public void flushLive() throws IOException {
        live.persistFull();
    }

    @Override
    public void flushRollups() throws IOException {
        rollups.flushToDisk();
    }

    @Override
    public long droppedPoints() {
        return 0L;
    }

    @Override
    public void close() {
    }
}
