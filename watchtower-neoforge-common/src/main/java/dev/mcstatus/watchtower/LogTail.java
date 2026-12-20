package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.collect.log.GzipLineReader;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Last lines of a log file, oldest first. A plain file is read backwards from the end in blocks, so a large log
 * costs only the lines asked for. A gzip file is read forward and keeps a ring of the newest lines.
 * When the byte cap bites, the oldest lines are dropped and the newest stay.
 */
public final class LogTail {

    private static final int BLOCK = 64 * 1024;

    /** Bytes the last backwards read pulled from disk. Tests use it to prove the byte cap bounds the read. */
    static volatile long lastReadBytes;

    /** @param truncated true when older lines were left out, by the line count or by the byte cap */
    public record Result(List<String> lines, boolean truncated) {
    }

    private LogTail() {
    }

    public static Result read(Path file, int tailLines, long maxBytes) throws IOException {
        int want = Math.max(1, tailLines);
        List<String> window;
        boolean truncated;
        if (file.getFileName().toString().endsWith(".gz")) {
            String[] ring = new String[want];
            int[] written = {0};
            GzipLineReader.forEachLine(file, (lineNo, line) -> {
                ring[written[0] % want] = line;
                written[0]++;
            });
            int keep = Math.min(written[0], want);
            int start = written[0] > want ? written[0] % want : 0;
            window = new ArrayList<>(keep);
            for (int i = 0; i < keep; i++) {
                String line = written[0] <= want ? ring[i] : ring[(start + i) % want];
                if (line != null) {
                    window.add(line);
                }
            }
            truncated = written[0] > keep;
        } else {
            window = new ArrayList<>();
            truncated = readBackwards(file, want, maxBytes, window);
        }
        int from = window.size();
        long used = 0;
        while (from > 0) {
            long add = window.get(from - 1).length() + (used > 0 ? 1L : 0L);
            if (used + add > maxBytes) {
                truncated = true;
                break;
            }
            used += add;
            from--;
        }
        return new Result(new ArrayList<>(window.subList(from, window.size())), truncated);
    }

    /** Fills {@code out} with up to {@code want} newest lines, oldest first. Returns true when older lines exist. */
    private static boolean readBackwards(Path file, int want, long maxBytes, List<String> out) throws IOException {
        Deque<byte[]> blocks = new ArrayDeque<>();
        long pos;
        long newlines = 0;
        long readBytes = 0;
        // a whole line longer than the cap is dropped anyway, so a file with no newline never loads in full
        long readLimit = Math.max(0L, maxBytes) + BLOCK;
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            pos = raf.length();
            while (pos > 0 && newlines < (long) want + 2 && readBytes < readLimit) {
                int len = (int) Math.min(BLOCK, pos);
                pos -= len;
                byte[] block = new byte[len];
                raf.seek(pos);
                raf.readFully(block);
                readBytes += len;
                for (byte b : block) {
                    if (b == '\n') {
                        newlines++;
                    }
                }
                blocks.addFirst(block);
            }
        }
        lastReadBytes = readBytes;
        int total = 0;
        for (byte[] b : blocks) {
            total += b.length;
        }
        byte[] all = new byte[total];
        int at = 0;
        for (byte[] b : blocks) {
            System.arraycopy(b, 0, all, at, b.length);
            at += b.length;
        }
        if (all.length == 0) {
            return false;
        }
        String text = new String(all, StandardCharsets.UTF_8);
        List<String> lines = new ArrayList<>(List.of(text.split("\r\n|\n|\r", -1)));
        boolean olderExists = pos > 0;
        if (olderExists && !lines.isEmpty()) {
            lines.remove(0);
        }
        if (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()
                && (text.endsWith("\n") || text.endsWith("\r"))) {
            lines.remove(lines.size() - 1);
        }
        if (lines.size() > want) {
            olderExists = true;
            lines = lines.subList(lines.size() - want, lines.size());
        }
        out.addAll(lines);
        return olderExists;
    }
}
