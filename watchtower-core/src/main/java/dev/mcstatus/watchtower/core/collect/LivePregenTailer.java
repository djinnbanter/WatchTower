package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;

import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Tails {@code logs/latest.log} for DH and Chunky pregen progress lines.
 */
public final class LivePregenTailer {

    private static final int BOOTSTRAP_BYTES = 512 * 1024;

    private final PregenLogSupport.DhState dhState = new PregenLogSupport.DhState();
    private final ChunkyLogSupport.ChunkyState chunkyState = new ChunkyLogSupport.ChunkyState();
    private final AtomicReference<PregenSnapshot> published = new AtomicReference<>(PregenSnapshot.EMPTY);
    private Path serverDir;
    private Path logPath;
    private long filePos;
    private long lastSize;
    private ZonedDateTime serverStarted;

    public synchronized void reset(Path serverDir, ZonedDateTime serverStartedAt) {
        this.serverDir = serverDir;
        this.logPath = serverDir.resolve("logs").resolve("latest.log");
        this.filePos = 0;
        this.lastSize = 0;
        this.serverStarted = serverStartedAt;
        dhState.pregenFirst = null;
        dhState.pregenLast = null;
        dhState.cpsVals.clear();
        chunkyState.first = null;
        chunkyState.last = null;
        chunkyState.rateVals.clear();
        chunkyState.paused = false;
        chunkyState.newest = null;
        chunkyState.lastProcessed = -1;
        chunkyState.chunkGenFailures = 0;
        bootstrapTail();
        publish();
    }

    public synchronized void tail() {
        try {
            if (logPath == null || !Files.isRegularFile(logPath)) {
                return;
            }
            try {
                long size = Files.size(logPath);
                if (size < filePos) {
                    filePos = 0;
                }
                if (size == filePos) {
                    lastSize = size;
                    return;
                }
                try (RandomAccessFile raf = new RandomAccessFile(logPath.toFile(), "r")) {
                    raf.seek(filePos);
                    String chunk = readUtf8(raf, size - filePos);
                    filePos = size;
                    lastSize = size;
                    parseChunk(chunk, (int) Math.max(1, filePos - chunk.length()));
                }
            } catch (IOException ignored) {
                // log may rotate mid-read
            }
        } finally {
            publish();
        }
    }

    public JsonObject getDhPregen() {
        return published.get().dh;
    }

    public JsonObject getChunkyPregen() {
        return published.get().chunky;
    }

    /** One swap after the mutable tail state is done, so a reader keeps the previous object. */
    private void publish() {
        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        published.set(new PregenSnapshot(
                PregenParser.dhBlock(dhState, now, serverStarted),
                PregenParser.chunkyBlock(chunkyState, now, serverStarted)));
    }

    private void bootstrapTail() {
        if (logPath == null || !Files.isRegularFile(logPath)) {
            return;
        }
        try {
            long size = Files.size(logPath);
            long start = Math.max(0, size - BOOTSTRAP_BYTES);
            try (RandomAccessFile raf = new RandomAccessFile(logPath.toFile(), "r")) {
                raf.seek(start);
                if (start > 0) {
                    raf.readLine();
                }
                String chunk = readUtf8(raf, size - raf.getFilePointer());
                parseChunk(chunk, (int) start);
                filePos = size;
                lastSize = size;
            }
        } catch (IOException ignored) {
            filePos = 0;
        }
    }

    private static String readUtf8(RandomAccessFile raf, long maxBytes) throws IOException {
        byte[] buf = new byte[(int) Math.min(maxBytes, 1024 * 1024)];
        int read = raf.read(buf);
        if (read <= 0) {
            return "";
        }
        return new String(buf, 0, read, StandardCharsets.UTF_8);
    }

    private void parseChunk(String chunk, int lineOffsetBase) {
        if (chunk == null || chunk.isEmpty()) {
            return;
        }
        String[] lines = chunk.split("\\R");
        String fileName = CollectSupport.relLogPath(serverDir.toString(), logPath);
        int lineNo = lineOffsetBase;
        for (String line : lines) {
            lineNo++;
            PregenParser.line(line, lineNo, fileName, null, chunkyState, dhState);
        }
    }

    private static final class PregenSnapshot {
        static final PregenSnapshot EMPTY = new PregenSnapshot(null, null);

        final JsonObject dh;
        final JsonObject chunky;

        PregenSnapshot(JsonObject dh, JsonObject chunky) {
            this.dh = dh;
            this.chunky = chunky;
        }
    }
}
