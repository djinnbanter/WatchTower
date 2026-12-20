package dev.mcstatus.watchtower.live;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.HostEnvironmentDetector;
import dev.mcstatus.watchtower.core.collect.HostMetricsCollector;
import dev.mcstatus.watchtower.core.collect.ThermalCollector;
import dev.mcstatus.watchtower.core.collect.snapshot.ExtrasCollector;
import dev.mcstatus.watchtower.core.collect.world.DimensionStorageScanner;
import dev.mcstatus.watchtower.core.panel.PanelInfo;
import dev.mcstatus.watchtower.core.panel.PanelResolver;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The slow host readings the live charts carry: the storage walk, the thermal read and the memory and disk basics.
 * Each runs as its own world job, never on the tick thread, and never twice at once. The tick only decides when
 * one is due and reads the cached result.
 */
public final class LiveEnvironmentScans {
    /** Starts {@code work} as the world job {@code job}. False when the job was refused. */
    public interface Launcher {
        boolean launch(String job, Runnable work);
    }

    /** Host thermal poll interval (seconds). Faster than the old 60s so Live temp charts move. */
    private static final int THERMAL_SCAN_INTERVAL_SEC = 15;

    /** Host basics poll interval (seconds). Keeps the df fork and /proc reads off the tick. */
    private static final int SYSTEM_BASICS_SCAN_INTERVAL_SEC = 15;

    private final LiveSink sink;
    private final Launcher launcher;
    private final AtomicReference<JsonObject> cachedStorage = new AtomicReference<>(new JsonObject());
    private final AtomicReference<JsonObject> cachedThermal = new AtomicReference<>(new JsonObject());
    private final AtomicReference<JsonObject> cachedSystemBasics = new AtomicReference<>(new JsonObject());
    private volatile String cachedPanelId = "unknown";
    private volatile JsonObject cachedHostEnvironment;
    private volatile boolean storageScanRunning;
    private volatile boolean thermalScanRunning;
    private volatile boolean systemBasicsScanRunning;
    private volatile long lastStorageScanEpoch;
    private volatile long lastThermalScanEpoch;
    private volatile long lastSystemBasicsScanEpoch;

    public LiveEnvironmentScans(LiveSink sink, Launcher launcher) {
        this.sink = sink;
        this.launcher = launcher;
    }

    public JsonObject storageCache() {
        return cachedStorage.get();
    }

    public JsonObject thermal() {
        return cachedThermal.get();
    }

    public JsonObject systemBasics() {
        return cachedSystemBasics.get();
    }

    public JsonObject hostEnvironment() {
        return cachedHostEnvironment;
    }

    /** Epoch seconds the last storage scan started, or 0 before the first. */
    public long storageScannedAt() {
        return lastStorageScanEpoch;
    }

    /** Test only. Stands in for a finished storage scan. */
    public void publishStorage(JsonObject storage) {
        cachedStorage.set(storage);
    }

    /** A server is binding: the next basics scan runs at once. */
    public void resetBasicsScan() {
        lastSystemBasicsScanEpoch = 0;
    }

    /** The panel this server runs under, and the host environment read for it. */
    public void resolvePanel(Map<String, String> conf, java.nio.file.Path serverDir) {
        PanelInfo panel = PanelResolver.resolve(conf, serverDir);
        cachedPanelId = panel.panelId();
        cachedHostEnvironment = HostEnvironmentDetector.detect(cachedPanelId);
    }

    /** The panel could not be worked out. */
    public void panelUnknown() {
        cachedPanelId = "unknown";
        cachedHostEnvironment = HostEnvironmentDetector.detect("unknown");
    }

    /** World caches go when the world stops. */
    public void clear() {
        cachedStorage.set(new JsonObject());
        lastStorageScanEpoch = 0;
        // A scan cancelled before it began never ran its finally.
        storageScanRunning = false;
        thermalScanRunning = false;
        systemBasicsScanRunning = false;
    }

    /** One reading at bind time, so the first live row already has memory, disk and the host environment. */
    public void refreshHostEnvironment(ServerContext server) {
        try {
            String serverDir = server.serverDirectory().toAbsolutePath().toString();
            JsonObject sys = HostMetricsCollector.collectSystemBasics(serverDir);
            cachedSystemBasics.set(sys);
            recordSystemBasics(sys, Instant.now().getEpochSecond());
            cachedHostEnvironment = HostEnvironmentDetector.detect(cachedPanelId, sys);
        } catch (Exception e) {
            cachedHostEnvironment = HostEnvironmentDetector.detect(cachedPanelId);
        }
    }

    /**
     * One chart-history point per finished host reading (memory and disk), not one per second. Disk use comes
     * from a once-a-minute cached reading, so several points in a row can carry the same disk value.
     */
    public void recordSystemBasics(JsonObject sys, long epochSec) {
        Double memAvailable = readNumber(sys, "mem_available_gb");
        Double memUsed = readNumber(sys, "mem_used_gb");
        Double memTotal = readNumber(sys, "mem_total_gb");
        Double diskUse = readNumber(sys, "disk_use_pct");
        if (memAvailable == null && memUsed == null && memTotal == null && diskUse == null) {
            return;
        }
        sink.appendSystemBasics(epochSec, memAvailable, memUsed, memTotal, diskUse);
    }

    private static Double readNumber(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return null;
        }
        return o.get(key).getAsDouble();
    }

    /** Starts whichever of the three readings is due, in the order storage, thermal, system. */
    public void refresh(ServerContext server, long now, boolean dimensionStorageScan) {
        int storageInterval = LiveConfig.configInt(300, () -> ModRuntime.config().liveStorageIntervalSeconds());
        if (now - lastStorageScanEpoch >= storageInterval && !storageScanRunning) {
            lastStorageScanEpoch = now;
            storageScanRunning = true;
            String serverDir = server.serverDirectory().toAbsolutePath().toString();
            boolean dimScan = dimensionStorageScan;
            boolean started = launcher.launch("live-storage", () -> {
                try {
                    JsonObject storage = dimScan
                            ? DimensionStorageScanner.scan(serverDir, true)
                            : ExtrasCollector.collectStorage(serverDir);
                    cachedStorage.set(storage);
                } catch (Exception e) {
                    ModRuntime.logger().debug("Live storage scan failed: {}", e.toString());
                } finally {
                    storageScanRunning = false;
                }
            });
            if (!started) {
                storageScanRunning = false;
            }
        }

        if (now - lastThermalScanEpoch >= THERMAL_SCAN_INTERVAL_SEC && !thermalScanRunning) {
            lastThermalScanEpoch = now;
            thermalScanRunning = true;
            // lm-sensors can block briefly: keep it off the live tick thread.
            boolean started = launcher.launch("live-thermal", () -> {
                try {
                    JsonObject thermal = ThermalCollector.collect(dev.mcstatus.watchtower.RulebookRuntime.limits());
                    cachedThermal.set(thermal);
                    Double packageC = readNumber(thermal, "package_c");
                    Double ambientC = readNumber(thermal, "ambient_c");
                    if (packageC != null || ambientC != null) {
                        sink.appendThermal(now, packageC, ambientC);
                    }
                } catch (Exception e) {
                    ModRuntime.logger().debug("Live thermal scan failed: {}", e.toString());
                } finally {
                    thermalScanRunning = false;
                }
            });
            if (!started) {
                thermalScanRunning = false;
            }
        }

        if (now - lastSystemBasicsScanEpoch >= SYSTEM_BASICS_SCAN_INTERVAL_SEC && !systemBasicsScanRunning) {
            lastSystemBasicsScanEpoch = now;
            systemBasicsScanRunning = true;
            String basicsDir = server.serverDirectory().toAbsolutePath().toString();
            // collectSystemBasics forks df and reads /proc: never on the server tick thread.
            boolean started = launcher.launch("live-system", () -> {
                try {
                    JsonObject basics = HostMetricsCollector.collectSystemBasics(basicsDir);
                    cachedSystemBasics.set(basics);
                    // The epoch is when the reading finished, not when this thread was started.
                    recordSystemBasics(basics, Instant.now().getEpochSecond());
                } catch (Exception e) {
                    ModRuntime.logger().debug("Live system basics scan failed: {}", e.toString());
                } finally {
                    systemBasicsScanRunning = false;
                }
            });
            if (!started) {
                systemBasicsScanRunning = false;
            }
        }
    }
}
