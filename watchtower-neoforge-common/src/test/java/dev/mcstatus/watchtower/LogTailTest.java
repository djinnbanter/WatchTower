package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class LogTailTest {

    @TempDir
    Path dir;

    private static String numbered(int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= count; i++) {
            sb.append("line ").append(i).append('\n');
        }
        return sb.toString();
    }

    private Path lines(String name, int count) throws Exception {
        Path p = dir.resolve(name);
        Files.writeString(p, numbered(count));
        return p;
    }

    @Test
    void keepsNewestLines() throws Exception {
        Path log = lines("latest.log", 50_000);
        LogTail.Result r = LogTail.read(log, 2000, 1024 * 1024);
        assertEquals(2000, r.lines().size());
        assertEquals("line 48001", r.lines().get(0));
        assertEquals("line 50000", r.lines().get(1999));
        assertTrue(r.truncated());
    }

    @Test
    void windowInsideCapReturnsWindow() throws Exception {
        Path log = lines("latest.log", 100);
        LogTail.Result r = LogTail.read(log, 2000, 1024 * 1024);
        assertEquals(100, r.lines().size());
        assertEquals("line 1", r.lines().get(0));
        assertEquals("line 100", r.lines().get(99));
        assertFalse(r.truncated());
    }

    @Test
    void byteCapDropsOldestNotNewest() throws Exception {
        Path log = lines("latest.log", 1000);
        LogTail.Result r = LogTail.read(log, 1000, 100);
        assertTrue(r.truncated());
        assertEquals("line 1000", r.lines().get(r.lines().size() - 1));
        assertNotEquals("line 1", r.lines().get(0));
    }

    @Test
    void gzipKeepsNewestLines() throws Exception {
        Path gz = dir.resolve("old.log.gz");
        try (var out = new GZIPOutputStream(Files.newOutputStream(gz))) {
            out.write(numbered(5000).getBytes(StandardCharsets.UTF_8));
        }
        LogTail.Result r = LogTail.read(gz, 2000, 1024 * 1024);
        assertEquals("line 3001", r.lines().get(0));
        assertEquals("line 5000", r.lines().get(1999));
    }

    @Test
    void emptyFileHasNoLines() throws Exception {
        Path log = dir.resolve("empty.log");
        Files.writeString(log, "");
        LogTail.Result r = LogTail.read(log, 2000, 1024 * 1024);
        assertTrue(r.lines().isEmpty());
        assertFalse(r.truncated());
    }

    @Test
    void crlfEndingsAreStripped() throws Exception {
        Path log = dir.resolve("crlf.log");
        Files.writeString(log, "one\r\ntwo\r\nthree\r\n");
        LogTail.Result r = LogTail.read(log, 2, 1024 * 1024);
        assertEquals(List.of("two", "three"), r.lines());
        assertTrue(r.truncated());
    }

    @Test
    void multiByteCharacterSplitAcrossBlockEdgeSurvives() throws Exception {
        // a 3-byte character placed so a 64 KiB block edge falls inside it, once per offset
        String euro = "€";
        for (int pad = 0; pad < 3; pad++) {
            String middle = "x".repeat(64 * 1024 - 8 - pad) + euro;
            Path log = dir.resolve("utf8-" + pad + ".log");
            Files.writeString(log, "first\n" + middle + "\nlast\n");
            LogTail.Result r = LogTail.read(log, 3, 1024 * 1024);
            assertEquals(3, r.lines().size(), "pad " + pad);
            assertEquals(middle, r.lines().get(1), "pad " + pad);
        }
    }

    @Test
    void lineLongerThanABlockComesBackWhole() throws Exception {
        String longLine = "y".repeat(200_000);
        Path log = dir.resolve("long.log");
        Files.writeString(log, "before\n" + longLine + "\nafter\n");
        LogTail.Result r = LogTail.read(log, 2, 1024 * 1024);
        assertEquals(List.of(longLine, "after"), r.lines());
    }

    @Test
    void hugeFileWithoutNewlineReadIsBoundedByTheCap() throws Exception {
        Path log = dir.resolve("blob.log");
        try (var out = Files.newOutputStream(log)) {
            byte[] chunk = new byte[1024 * 1024];
            Arrays.fill(chunk, (byte) 'z');
            for (int i = 0; i < 8; i++) {
                out.write(chunk);
            }
        }
        LogTail.lastReadBytes = 0;
        LogTail.Result r = LogTail.read(log, 2000, 1024);
        assertTrue(r.lines().isEmpty());
        assertTrue(r.truncated());
        assertTrue(LogTail.lastReadBytes > 0 && LogTail.lastReadBytes <= 1024 + 2 * 64 * 1024,
                "read " + LogTail.lastReadBytes);
    }

    @Test
    void handlerUsesLogTail() throws Exception {
        Path src = Path.of("src/main/java/dev/mcstatus/watchtower/http/routes/LogsRoutes.java");
        if (!Files.isRegularFile(src)) {
            src = Path.of("watchtower-neoforge-common").resolve(src);
        }
        String text = Files.readString(src).replace("\r\n", "\n");
        int start = text.indexOf("void handleLogsContent(");
        assertTrue(start >= 0, "handleLogsContent");
        int end = text.indexOf("\n    }\n", start);
        assertTrue(end > start, "handleLogsContent");
        assertTrue(text.substring(start, end).contains("LogTail.read("));
    }
}
