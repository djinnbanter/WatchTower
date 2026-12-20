package dev.mcstatus.watchtower.core.collect.log;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.LogReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Iterate Minecraft log files including gzip archives.
 */
public final class GzipLineReader {

    private static volatile Consumer<Path> openProbe;

    private GzipLineReader() {
    }

    /** Tests only: sees every file this reader opens. Pass null to stop. */
    public static void probeOpens(Consumer<Path> probe) {
        openProbe = probe;
    }

    public static List<Path> iterLogFiles(String serverDir, int gzipCount, double windowStart) {
        Path base = Path.of(serverDir, "logs");
        if (!Files.isDirectory(base)) {
            return List.of();
        }
        List<Path> files = new ArrayList<>();
        // debug.log and debug-N.log.gz repeat every latest.log line. Read them only when nothing else is there.
        boolean hasLatest = Files.isRegularFile(base.resolve("latest.log"));
        if (hasLatest) {
            files.add(base.resolve("latest.log"));
        }
        Path debug = base.resolve("debug.log");
        if (!hasLatest && Files.isRegularFile(debug)) {
            files.add(debug);
        }
        List<Path> gzFiles = new ArrayList<>();
        try (var stream = Files.list(base)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".log.gz"))
                    .forEach(gzFiles::add);
        } catch (IOException e) {
            return files;
        }
        boolean hasDatedGz = gzFiles.stream().anyMatch(p -> !isDebugName(p));
        if (hasDatedGz) {
            gzFiles.removeIf(GzipLineReader::isDebugName);
        }
        gzFiles.sort(Comparator.comparingLong(GzipLineReader::mtime).reversed());
        final int maxGzInWindow = Math.max(gzipCount * 8, 50);
        int added = 0;
        for (Path p : gzFiles) {
            if (mtime(p) < windowStart - 3600) {
                continue;
            }
            files.add(p);
            added++;
            if (added >= maxGzInWindow) {
                break;
            }
        }
        return files;
    }

    private static boolean isDebugName(Path p) {
        return p.getFileName().toString().startsWith("debug");
    }

    private static long mtime(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis() / 1000L;
        } catch (IOException e) {
            return 0;
        }
    }

    public static void forEachLine(Path logPath, BiConsumer<Integer, String> consumer) throws IOException {
        forEachLine(logPath, null, consumer);
    }

    /** Same, and a bad byte count goes to the staging warnings once the file is read (staging may be null). */
    public static void forEachLine(Path logPath, JsonObject staging, BiConsumer<Integer, String> consumer)
            throws IOException {
        Consumer<Path> probe = openProbe;
        if (probe != null) {
            probe.accept(logPath);
        }
        try (LogReader reader = LogReader.open(logPath)) {
            int lineNo = 0;
            String line;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                consumer.accept(lineNo, line);
            }
            LogReader.warn(staging, logPath, reader.badBytes());
        }
    }
}
