package dev.mcstatus.watchtower.core.report;

/** Test-source bridge for the archive-tail cap seam and marker in {@link RedactingWriter}. */
public final class RedactingWriterTestAccess {
    private RedactingWriterTestAccess() {
    }

    public static String archiveOlderLeftOutMarker() {
        return RedactingWriter.ARCHIVE_OLDER_LEFT_OUT_MARKER;
    }

    public static long gzipTailScanCap() {
        return RedactingWriter.gzipTailScanCap;
    }

    public static void gzipTailScanCap(long cap) {
        RedactingWriter.gzipTailScanCap = cap;
    }
}
