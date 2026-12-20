package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.runtime.ModRuntime;

import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.CpuUsageSampler;
import dev.mcstatus.watchtower.core.report.state.StateFile;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * Appends lightweight trend samples to watchtower/.watchtower-state.json between full reports.
 */
public final class StateSampler {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_SAMPLES = 288;
    private static final java.time.Duration STATE_LOCK_WAIT = java.time.Duration.ofSeconds(5);

    private StateSampler() {
    }

    public static void recordSample(ServerContext server, WatchtowerSample.Sample sample) {
        try {
            Path statePath = WatchtowerPaths.statePath(server);
            StateStore store = StorageHandles.stateStore(statePath);
            boolean jsonFile = StateManager.usesFileLock(store, statePath);
            if (jsonFile) {
                Files.createDirectories(statePath.getParent());
            }
            // Read before taking the lock: the reading can be slow and other writers wait up to 5 s for this lock.
            CpuUsageSampler.Reading cpu = LiveHostSampler.cpu();
            synchronized (WatchtowerPathLocks.lockFor(statePath)) {
                // The CLI and the server both write this file: hold the cross-process lock for the whole cycle (D20).
                try (SafeFiles.Lock stateLock = jsonFile ? SafeFiles.lock(statePath, STATE_LOCK_WAIT) : null) {
                    // For the file engine this reads through JsonStateStore, which quarantines a damaged file.
                    JsonObject state = store.read();

                    int lookbackHours = 24;
                    try {
                        lookbackHours = ModRuntime.config().lookbackHours();
                    } catch (IllegalStateException ignored) {
                    }
                    long cutoff = Instant.now().getEpochSecond() - (long) lookbackHours * 3600L;
                    String nowIso = Instant.now().toString();

                    JsonArray tpsSamples = StateFile.samples(state, "tps_samples");
                    JsonObject tpsEntry = StateFile.tpsSample(ZonedDateTime.now(ZoneId.systemDefault()),
                            sample.mspt(), "watchtower");
                    if (tpsEntry != null) {
                        tpsSamples.add(tpsEntry);
                    }
                    state.add("tps_samples", pruneSamples(tpsSamples, cutoff));

                    if (cpu.hostCpuPct() != null || cpu.coresUsed() != null) {
                        JsonArray cpuSamples = StateFile.samples(state, "cpu_samples");
                        JsonObject cpuEntry = new JsonObject();
                        cpuEntry.addProperty("time", nowIso);
                        if (cpu.hostCpuPct() != null) {
                            cpuEntry.addProperty("host_pct", round1(cpu.hostCpuPct()));
                        }
                        if (cpu.coresUsed() != null) {
                            cpuEntry.addProperty("cores_used", round2(cpu.coresUsed()));
                        }
                        if (cpu.limitCores() != null) {
                            cpuEntry.addProperty("limit_cores", round2(cpu.limitCores()));
                        }
                        cpuSamples.add(cpuEntry);
                        state.add("cpu_samples", pruneSamples(cpuSamples, cutoff));
                    }

                    if (jsonFile) {
                        // The file keeps its pretty-printed form; StateFile.write would compact it.
                        StateFile.checkWritable(statePath);
                        SafeFiles.writeString(statePath, GSON.toJson(state) + System.lineSeparator(), Durability.SYNC);
                    } else {
                        store.write(state);
                    }
                }
            }
        } catch (Exception e) {
            logWriteFailure(ModRuntime.logger(), e);
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean NOT_MOVED_WARNED =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * A state file that is damaged and cannot be moved aside stops every save for the rest of the run, so the first
     * time it is a warning. Every later cycle and any other failure stays at debug.
     */
    static void logWriteFailure(org.slf4j.Logger log, Exception e) {
        if (e instanceof StateFile.NotMovedException && NOT_MOVED_WARNED.compareAndSet(false, true)) {
            log.warn("WatchTower is not saving state samples: {} Fix or remove the file, then they save again.", e.getMessage());
            return;
        }
        log.debug("State sample write failed: {}", e.toString());
    }

    /** Tests only. */
    static void resetWarnedForTest() {
        NOT_MOVED_WARNED.set(false);
    }

    private static JsonArray pruneSamples(JsonArray samples, long cutoffEpoch) {
        return StateFile.pruneSamples(samples, cutoffEpoch, MAX_SAMPLES);
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
