package dev.mcstatus.watchtower.core.report;

import java.util.Locale;

/** Shared zip entry helpers for DR bundles and diagnostics packs. */
public final class ForensicsZipUtil {

    private ForensicsZipUtil() {
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
