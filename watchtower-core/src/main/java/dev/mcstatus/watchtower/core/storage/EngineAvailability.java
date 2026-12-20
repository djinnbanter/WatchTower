package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.report.engine.ReportEngine;

/**
 * Whether the report engine inside the mod jar loads. It replaces the mod layer's {@code EngineProbe} (R51 D28).
 * The answer is found once and kept. This class logs nothing; the mod layer logs the outcome at boot.
 */
public final class EngineAvailability {

    private static final Object LOCK = new Object();
    private static volatile boolean verified;
    private static volatile boolean available;
    private static volatile String failureReason = "Report engine not verified yet";
    private static volatile Throwable failure;
    private static volatile String engineVersion;

    private EngineAvailability() {
    }

    public static boolean isAvailable() {
        if (!verified) {
            verify();
        }
        return available;
    }

    public static String getFailureReason() {
        if (!verified) {
            verify();
        }
        return failureReason;
    }

    /** The error that made the engine unavailable, or null. */
    public static Throwable failure() {
        if (!verified) {
            verify();
        }
        return failure;
    }

    /** The engine version when it loaded, else null. */
    public static String engineVersion() {
        if (!verified) {
            verify();
        }
        return engineVersion;
    }

    public static void verify() {
        if (verified) {
            return;
        }
        synchronized (LOCK) {
            if (verified) {
                return;
            }
            try {
                Class<?> engine = ReportEngine.class;
                Class<?> result = ReportEngine.ReportResult.class;
                if (engine == null || result == null) {
                    markUnavailable("Report engine classes could not be resolved", null);
                } else {
                    engineVersion = ReportEngine.ENGINE_VERSION;
                    available = true;
                    failureReason = "OK";
                }
            } catch (LinkageError e) {
                markUnavailable(linkageMessage(e), e);
            } catch (Exception e) {
                markUnavailable(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(), e);
            }
            verified = true;
        }
    }

    private static void markUnavailable(String reason, Throwable cause) {
        available = false;
        failureReason = reason;
        failure = cause;
    }

    static String linkageMessage(LinkageError e) {
        String msg = e.getMessage();
        if (msg != null && !msg.isBlank()) {
            return "Report engine missing from mod jar (" + msg + "). Reinstall the WatchTower mod jar.";
        }
        return "Report engine missing from mod jar. Reinstall the WatchTower mod jar.";
    }
}
