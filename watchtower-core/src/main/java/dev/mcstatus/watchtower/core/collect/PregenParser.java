package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.GzipLineReader;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;

/**
 * The one reader of Chunky and Distant Horizons pregen lines. The report scan, the live tail and
 * the staging builder all go through here, so the two paths cannot disagree on a line.
 */
public final class PregenParser {

    private PregenParser() {
    }

    /** Reads one log file (plain or gzip) into both states. Lines older than {@code cutoff} are skipped. */
    public static void parse(Path logFile, ZonedDateTime cutoff, ChunkyLogSupport.ChunkyState chunky,
            PregenLogSupport.DhState dh) throws IOException {
        parse(logFile, null, cutoff, chunky, dh);
    }

    /** Same, and a file with unreadable bytes adds one warning to {@code staging} (may be null). */
    public static void parse(Path logFile, JsonObject staging, ZonedDateTime cutoff,
            ChunkyLogSupport.ChunkyState chunky, PregenLogSupport.DhState dh) throws IOException {
        String fileName = logFile.getFileName().toString();
        GzipLineReader.forEachLine(logFile, staging, (lineNo, line) ->
                line(line, lineNo, fileName, cutoff, chunky, dh));
    }

    /** One log line. A null {@code cutoff} means the caller already filtered by time. */
    public static void line(String line, int lineNo, String fileName, ZonedDateTime cutoff,
            ChunkyLogSupport.ChunkyState chunky, PregenLogSupport.DhState dh) {
        String stripped = line.stripTrailing();
        ZonedDateTime ts = CollectSupport.parseLogTs(stripped);
        if (ts != null && cutoff != null && ts.isBefore(cutoff)) {
            return;
        }
        if (LogPatterns.CHUNK_GEN_FAILURE.matcher(stripped).find()) {
            chunky.chunkGenFailures++;
        }
        if (ts == null) {
            return;
        }
        if (LogPatterns.CHUNKY_PAUSED.matcher(stripped).find()) {
            ChunkyLogSupport.markPaused(chunky, ts);
            return;
        }
        Matcher cm = LogPatterns.CHUNKY_TASK.matcher(stripped);
        if (cm.find() && stripped.contains("Server thread")) {
            JsonObject entry = ChunkyLogSupport.buildEntryFromMatcher(cm, ts, bareName(fileName), lineNo);
            chunky.lastProcessed = entry.get("chunks").getAsLong();
            ChunkyLogSupport.applyEntry(chunky, entry, ts);
            return;
        }
        Matcher pm = LogPatterns.PREGEN.matcher(stripped);
        if (pm.find()) {
            // Old report scans: Chunky named the file bare; DH lines from a rotated log were named
            // logs/<name> and kept a closing bracket on the ETA. Kept so the numbers and text do not move.
            boolean rotated = bareName(fileName).endsWith(".gz");
            JsonObject entry = PregenLogSupport.buildEntryFromMatcher(
                    pm, ts, rotated ? "logs/" + bareName(fileName) : fileName, lineNo, !rotated);
            PregenLogSupport.applyEntry(dh, entry, ts);
        }
    }

    private static String bareName(String fileName) {
        int cut = Math.max(fileName.lastIndexOf('/'), fileName.lastIndexOf('\\'));
        return cut < 0 ? fileName : fileName.substring(cut + 1);
    }

    /** The {@code dh_pregen} block, or null when no DH line was seen. */
    public static JsonObject dhBlock(PregenLogSupport.DhState dh, ZonedDateTime now, ZonedDateTime serverStarted) {
        if (dh.pregenLast == null) {
            return null;
        }
        JsonObject first = dh.pregenFirst != null ? dh.pregenFirst : dh.pregenLast;
        return PregenLogSupport.buildDhPregen(first, dh.pregenLast, dh.cpsVals, now, serverStarted);
    }

    /** The {@code chunky_pregen} block, or null when no Chunky progress line was seen. */
    public static JsonObject chunkyBlock(ChunkyLogSupport.ChunkyState chunky, ZonedDateTime now,
            ZonedDateTime serverStarted) {
        return ChunkyLogSupport.buildChunkyPregen(chunky.first, chunky.last, chunky.rateVals, now, serverStarted, chunky);
    }

    /** The newest {@code gzCount} rotated logs in a logs folder, newest first. */
    public static List<Path> recentGzLogs(Path logsDir, int gzCount) {
        List<Path> gz = new ArrayList<>();
        try (var stream = Files.list(logsDir)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".log.gz")).forEach(gz::add);
        } catch (IOException e) {
            return List.of();
        }
        gz.sort(Comparator.comparingLong(p -> {
            try {
                return -Files.getLastModifiedTime(p).toMillis();
            } catch (IOException e) {
                return 0;
            }
        }));
        return gz.size() > gzCount ? gz.subList(0, gzCount) : gz;
    }
}
