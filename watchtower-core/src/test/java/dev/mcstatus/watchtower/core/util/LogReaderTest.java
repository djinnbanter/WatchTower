package dev.mcstatus.watchtower.core.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LogReaderTest {

    static final Path FIXTURE = Path.of("..", "samples", "collect", "bad-bytes");

    @TempDir
    Path tmp;

    @Test
    void badByteReplacedAndCounted() throws Exception {
        byte[] raw = {'a', (byte) 0xFF, 'b', '\n', 'c', '\n'};
        try (LogReader r = LogReader.open(new ByteArrayInputStream(raw))) {
            assertEquals("a�b", r.readLine());
            assertEquals("c", r.readLine());
            assertNull(r.readLine());
            assertEquals(1, r.badBytes());
        }
    }

    @Test
    void badByteMidLineStillMatches() throws Exception {
        LogReader.Lines l = LogReader.readLines(FIXTURE.resolve("server/logs/latest.log"));
        String done = l.lines().stream().filter(s -> s.contains("Done (")).findFirst().orElseThrow();
        assertTrue(Pattern.compile("Done \\(([\\d.]+)s\\)!").matcher(done).find());
        assertTrue(done.contains("�"));
        assertTrue(done.endsWith("For help, type \"help\""));
    }

    @Test
    void threeBadBytesAreCountedAndEveryLineIsRead() throws Exception {
        LogReader.Lines l = LogReader.readLines(FIXTURE.resolve("server/logs/latest.log"));
        assertEquals(3, l.badBytes());
        assertEquals(6, l.lines().size());
    }

    @Test
    void truncatedMultiByteAtEndCountsOnce() throws Exception {
        byte[] raw = {'x', (byte) 0xE2, (byte) 0x82};
        try (LogReader r = LogReader.open(new ByteArrayInputStream(raw))) {
            assertEquals("x�", r.readLine());
            assertNull(r.readLine());
            assertEquals(1, r.badBytes());
        }
    }

    @Test
    void validUtf8PassesThroughUncounted() throws Exception {
        Path p = tmp.resolve("ok.log");
        Files.writeString(p, "café über\nsecond\n", StandardCharsets.UTF_8);
        LogReader.Lines l = LogReader.readLines(p);
        assertEquals(List.of("café über", "second"), l.lines());
        assertEquals(0, l.badBytes());
    }

    @Test
    void longLineAcrossBufferBoundaryIsExact() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 30000; i++) {
            sb.append('é');
        }
        Path p = tmp.resolve("long.log");
        Files.writeString(p, sb + "\n", StandardCharsets.UTF_8);
        LogReader.Lines l = LogReader.readLines(p);
        assertEquals(sb.toString(), l.lines().get(0));
        assertEquals(0, l.badBytes());
    }

    @Test
    void gzipIsUnzippedByName() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bos)) {
            gz.write(new byte[] {'o', 'k', (byte) 0x80, '\n'});
        }
        Path p = tmp.resolve("old.log.gz");
        Files.write(p, bos.toByteArray());
        LogReader.Lines l = LogReader.readLines(p);
        assertEquals(List.of("ok�"), l.lines());
        assertEquals(1, l.badBytes());
    }

    @Test
    void countGoesToCollectionWarnings() throws Exception {
        JsonObject staging = new JsonObject();
        List<String> lines = LogReader.readAllLines(FIXTURE.resolve("server/logs/latest.log"), staging);
        assertEquals(6, lines.size());
        String w = staging.getAsJsonArray("collection_warnings").get(0).getAsString();
        assertTrue(w.contains("latest.log") && w.contains("3 unreadable byte(s)"), w);
    }

    @Test
    void cleanFileAddsNoWarning() throws Exception {
        Path p = tmp.resolve("clean.log");
        Files.writeString(p, "fine\n");
        JsonObject staging = new JsonObject();
        LogReader.readAllLines(p, staging);
        assertFalse(staging.has("collection_warnings"));
    }

    @Test
    void boundedReadCutsAHugeLineAndKeepsTheNextOne() throws Exception {
        String text = "x".repeat(1000) + "\nnext\n";
        try (LogReader r = LogReader.open(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)))) {
            assertEquals(100, r.readLine(100, 1_000_000L).length());
            assertTrue(r.cutShort());
            assertEquals("next", r.readLine(100, 1_000_000L));
            assertNull(r.readLine(100, 1_000_000L));
            assertEquals(text.length(), r.charsRead());
        }
    }

    @Test
    void boundedReadStopsAtTheHardLimitInsideALine() throws Exception {
        String text = "x".repeat(500) + "\nnext\n";
        try (LogReader r = LogReader.open(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)))) {
            assertEquals(50, r.readLine(1000, 50L).length());
            assertTrue(r.cutShort());
            assertNull(r.readLine(1000, 50L), "the limit is spent: nothing more is read");
            assertEquals(50, r.charsRead());
        }
    }

    @Test
    void boundedReadHandlesCrLfAndLoneCr() throws Exception {
        try (LogReader r = LogReader.open(new ByteArrayInputStream("a\r\nb\rc\n".getBytes(StandardCharsets.UTF_8)))) {
            assertEquals("a", r.readLine(10, 100L));
            assertEquals("b", r.readLine(10, 100L));
            assertEquals("c", r.readLine(10, 100L));
            assertNull(r.readLine(10, 100L));
            assertFalse(r.cutShort());
            assertEquals(7, r.charsRead());
        }
    }

    @Test
    void onlyRefusedOpensCountAsRefused() {
        assertTrue(LogReader.isOpenRefused(new java.nio.file.AccessDeniedException("x")));
        assertTrue(LogReader.isOpenRefused(new java.io.FileNotFoundException("x (Access is denied)")));
        assertTrue(LogReader.isOpenRefused(new java.nio.file.FileSystemException("x", null,
                "The process cannot access the file because it is being used by another process")));
        assertTrue(LogReader.isOpenRefused(new java.nio.file.FileSystemException("x", null, "Permission denied")));
        assertFalse(LogReader.isOpenRefused(new java.util.zip.ZipException("Not in GZIP format")));
        assertFalse(LogReader.isOpenRefused(new java.io.IOException("Stream closed")));
        assertFalse(LogReader.isOpenRefused(new java.nio.file.FileSystemException("x", null, "Too many open files")));
    }

    @Test
    void cannotOpenIsFalseForReadableAndForMissingFiles() throws Exception {
        Path f = tmp.resolve("a.log");
        Files.writeString(f, "x\n");
        assertFalse(LogReader.cannotOpen(f));
        assertFalse(LogReader.cannotOpen(tmp.resolve("missing.log")));
    }

    @Test
    void fileNotFoundIsRefusedOnlyForDeniedOrLockedReasons() {
        assertFalse(LogReader.isOpenRefused(new java.io.FileNotFoundException("x (No such file or directory)")));
        assertFalse(LogReader.isOpenRefused(new java.io.FileNotFoundException("x (Is a directory)")));
        assertTrue(LogReader.isOpenRefused(new java.io.FileNotFoundException("x (Access is denied)")));
        assertTrue(LogReader.isOpenRefused(new java.io.FileNotFoundException(
                "x (The process cannot access the file because it is being used by another process)")));
        assertTrue(LogReader.isOpenRefused(new java.io.FileNotFoundException("x (Permission DENIED)")));
    }
}
