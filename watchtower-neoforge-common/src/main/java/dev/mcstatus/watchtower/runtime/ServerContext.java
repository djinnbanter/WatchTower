package dev.mcstatus.watchtower.runtime;

import org.slf4j.Logger;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Loader-agnostic handle for server directory, tick thread, and live sampling.
 * Glue provides a NeoForge (or future) implementation; common code must not import Minecraft.
 */
public interface ServerContext {
    Path serverDirectory();

    /** The storage handle for this server's directory (D27): engine kind, health and the live metrics view. */
    default dev.mcstatus.watchtower.core.storage.StorageHandle storage() {
        return dev.mcstatus.watchtower.WatchtowerStorage.handle(serverDirectory());
    }

    void execute(Runnable task);

    /**
     * Run one of the Spark console commands WatchTower needs. Returns false if unsupported or dispatch failed.
     */
    boolean runSparkCommand(SparkCommand cmd);

    /** What Spark did with a command WatchTower sent (D15). */
    enum SparkOutcome { STARTED, ALREADY_RUNNING, FAILED }

    /**
     * Runs a Spark command and answers what Spark did. For {@link SparkCommand#PROFILER_START} a loader that can read
     * Spark's reply completes {@link SparkOutcome#ALREADY_RUNNING} when a profiler was already running; the answer may
     * come later than the call. The default reads {@link #runSparkCommand}: dispatched is {@code STARTED}.
     */
    default CompletableFuture<SparkOutcome> sparkCommand(SparkCommand cmd) {
        return CompletableFuture.completedFuture(runSparkCommand(cmd) ? SparkOutcome.STARTED : SparkOutcome.FAILED);
    }

    /** Whether a mod id is loaded on this server (e.g. {@code spark}). */
    boolean isModLoaded(String modId);

    int playerCount();

    /** The server's player cap, or -1 when unknown (the snapshot then omits it). */
    default int maxPlayers() {
        return -1;
    }

    String modId();

    String modVersion();

    /** Version of the mod loader the server runs on (e.g. the NeoForge build), or empty if unknown. */
    default String loaderVersion() {
        return "";
    }

    /** Version of another loaded mod (for example Spark), or null when it is not loaded or the loader cannot say. */
    default String modVersionOf(String modId) {
        return null;
    }

    /** Minecraft version string (e.g. 1.21.1), or empty if unknown. */
    String minecraftVersion();

    Logger logger();

    WatchtowerSample.Sample collectSample();

    /**
     * Tick-safe sample for lag capture / live entity fallback: metrics, players, heap,
     * optional entity counts — never walks mod jars.
     */
    WatchtowerSample.Sample collectSampleLight();

    /**
     * Per-dimension entity/chunk census for world-pressure analysis.
     * Must be called on the server tick thread. Default is empty (no census).
     */
    default WatchtowerSample.WorldCensus collectWorldCensus() {
        return WatchtowerSample.WorldCensus.empty();
    }

    List<OnlinePlayerView> onlinePlayers();

    /** Smoothed tick time in ms, or NaN when the server has not measured one yet. NaN means no data, never a default. */
    double smoothedMspt();

    WatchtowerSample.SessionMspt sessionMspt();
}
