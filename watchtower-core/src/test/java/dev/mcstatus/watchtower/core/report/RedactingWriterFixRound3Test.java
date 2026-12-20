package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.support.PlayerTokens;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R52 T3 fix round 3, coordinator rulings: a tail that starts inside a PEM body is redacted up to the END marker;
 * a line longer than LINE_CAP is removed whole (never sliced), counted, and streamed past without buffering.
 * Every test searches the output for distinctive substrings of the secret.
 */
@Timeout(60)
class RedactingWriterFixRound3Test {

    private static final String SECRET = "hunter2xyz";

    @TempDir
    Path tmp;

    @FunctionalInterface
    private interface Fill {
        void accept(RedactingWriter w) throws IOException;
    }

    private Map<String, String> pack(Fill fill) throws IOException {
        return pack(fill, null);
    }

    private Map<String, String> pack(Fill fill, RedactionReport[] reportOut) throws IOException {
        Path zip = tmp.resolve("p" + System.nanoTime() + ".zip");
        try (RedactingWriter w = new RedactingWriter(zip, RedactionRules.standard(), PlayerTokens.keepNames(),
                Set.of())) {
            fill.accept(w);
            if (reportOut != null) {
                reportOut[0] = w.report();
            }
            w.commit();
        }
        Map<String, String> out = new LinkedHashMap<>();
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            for (var en = zf.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                out.put(e.getName(), new String(zf.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    private static void assertNone(String got, String... needles) {
        for (String n : needles) {
            assertFalse(got.contains(n), "leaked " + n);
        }
    }

    // ---- (a) PEM, tail and chunk ----

    @Test
    void tailStartingInsidePemBodyIsRedactedUpToEnd() throws IOException {
        String tail = "BODYLEAKone0123\nBODYLEAKtwo4567\n-----END PRIVATE KEY-----\nafter ok\n";
        String head = "line A\n-----BEGIN PRIVATE KEY-----\nBODYLEAKzero89\n";
        Path src = tmp.resolve("pem.log");
        Files.writeString(src, head + tail);
        long tailBytes = tail.getBytes(StandardCharsets.UTF_8).length;
        // (1) tail starts mid-line inside the body: the cut first line is dropped
        RedactionReport[] rep = new RedactionReport[1];
        Map<String, String> out = pack(w -> w.addStream("pem.log", src, tailBytes + 6), rep);
        assertNone(out.get("pem.log"), "BODYLEAK");
        assertTrue(out.get("pem.log").contains("after ok\n"), out.get("pem.log"));
        assertTrue(rep[0].total(RedactionReport.RULE_SECRET) >= 1);
        // (2) tail starts exactly on a body line
        Map<String, String> out2 = pack(w -> w.addStream("pem.log", src, tailBytes));
        assertNone(out2.get("pem.log"), "BODYLEAK");
        assertTrue(out2.get("pem.log").contains("after ok\n"));
    }

    @Test
    void endWithNoBeginInTextRedactsEverythingBeforeIt() throws IOException {
        Map<String, String> out = pack(w -> w.addText("a.txt",
                "BODYLEAKone0123\nBODYLEAKtwo4567\n-----END PRIVATE KEY-----\nafter ok\n"));
        assertNone(out.get("a.txt"), "BODYLEAK");
        assertTrue(out.get("a.txt").contains("after ok\n"));
    }

    @Test
    void normalBeginEndPairIsNotTreatedAsOrphan() throws IOException {
        Map<String, String> out = pack(w -> w.addText("a.txt",
                "keep me\n-----BEGIN PRIVATE KEY-----\nBODYLEAK\n-----END PRIVATE KEY-----\nafter ok\n"));
        assertTrue(out.get("a.txt").startsWith("keep me\n"), out.get("a.txt"));
        assertNone(out.get("a.txt"), "BODYLEAK");
    }

    @Test
    void tailEndingInsideOpenBeginIsRedactedToTheEnd() throws IOException {
        Path src = tmp.resolve("open.log");
        Files.writeString(src, "ok\n-----BEGIN PRIVATE KEY-----\nBODYLEAKone0123\nBODYLEAKtwo4567\n");
        Map<String, String> out = pack(w -> w.addStream("open.log", src));
        assertNone(out.get("open.log"), "BODYLEAK");
        assertTrue(out.get("open.log").startsWith("ok\n"));
    }

    // ---- (b) oversize lines ----

    @Test
    void passwordRunningAcrossTheCapRemovesTheWholeLine() throws IOException {
        int cap = RedactingWriter.LINE_CAP;
        Path src = tmp.resolve("over.log");
        Files.writeString(src, "first password=plain1 ok\n"
                + "a".repeat(cap - 5) + "password=" + SECRET + "abc tail\n"
                + "next password=plain2 ok\n");
        RedactionReport[] rep = new RedactionReport[1];
        Map<String, String> out = pack(w -> w.addStream("over.log", src), rep);
        String got = out.get("over.log");
        assertNone(got, SECRET, "plain1", "plain2", "aaaaaaaa");
        assertEquals("first password=[REDACTED] ok\n" + RedactingWriter.OVERSIZE_MARKER
                        + "\nnext password=[REDACTED] ok\n",
                got);
        assertEquals(1, rep[0].total(RedactionReport.RULE_OVERSIZE_LINES));
        assertEquals(1, rep[0].count("over.log", RedactionReport.RULE_OVERSIZE_LINES));
        JsonObject rules = rep[0].toJson().getAsJsonObject("rules");
        assertEquals(1, rules.get("oversize_lines_removed").getAsLong());
    }

    @Test
    void quotedPrivateKeyBlobOverTheCapLeaksNothing() throws IOException {
        int cap = RedactingWriter.LINE_CAP;
        Path src = tmp.resolve("blob.json");
        Files.writeString(src, "{\"private_key\": \"" + "MIIEvQ".repeat(cap / 6 + 10) + "\"}\n{\"ok\": 1}\n");
        Map<String, String> out = pack(w -> w.addStream("blob.json", src));
        assertEquals(RedactingWriter.OVERSIZE_MARKER + "\n{\"ok\": 1}\n", out.get("blob.json"));
    }

    @Test
    void lineAtTheCapStaysAndOneCharOverGoes() throws IOException {
        int cap = RedactingWriter.LINE_CAP;
        Path src = tmp.resolve("edge.log");
        Files.writeString(src, "x".repeat(cap) + "\n" + "y".repeat(cap + 1) + "\nlast\n");
        Map<String, String> out = pack(w -> w.addStream("edge.log", src));
        assertEquals("x".repeat(cap) + "\n" + RedactingWriter.OVERSIZE_MARKER + "\nlast\n", out.get("edge.log"));
    }

    @Test
    void oversizeLineThatOpensAPemBlockKeepsTheBlockClosed() throws IOException {
        int cap = RedactingWriter.LINE_CAP;
        Path src = tmp.resolve("pemline.log");
        Files.writeString(src, "-----BEGIN PRIVATE KEY-----" + "A".repeat(cap) + "\nBODYLEAK2\n"
                + "-----END PRIVATE KEY-----\nok\n");
        Map<String, String> out = pack(w -> w.addStream("pemline.log", src));
        assertNone(out.get("pemline.log"), "BODYLEAK2", "AAAAAAAA");
        assertTrue(out.get("pemline.log").endsWith("ok\n"));
    }

    @Test
    void oversizeLineWithoutNewlineAtEndOfFile() throws IOException {
        int cap = RedactingWriter.LINE_CAP;
        Path src = tmp.resolve("eof.log");
        Files.writeString(src, "a\n" + "z".repeat(cap + 50));
        Map<String, String> out = pack(w -> w.addStream("eof.log", src));
        assertEquals("a\n" + RedactingWriter.OVERSIZE_MARKER, out.get("eof.log"));
    }

    /** Serves 'a' forever (no newline) until {@code limit} bytes are served; claims a 5 GB size. */
    private static final class EndlessLine implements SeekableByteChannel {
        final long limit;
        long served;
        final byte[] chunk = new byte[1 << 16];

        EndlessLine(long limit) {
            this.limit = limit;
            Arrays.fill(chunk, (byte) 'a');
        }

        @Override
        public int read(ByteBuffer dst) {
            if (served >= limit) {
                return -1;
            }
            int n = (int) Math.min(Math.min(dst.remaining(), chunk.length), limit - served);
            dst.put(chunk, 0, n);
            served += n;
            return n;
        }

        @Override
        public SeekableByteChannel position(long p) {
            return this;
        }

        @Override
        public long position() {
            return served;
        }

        @Override
        public long size() {
            return 5L * 1024 * 1024 * 1024;
        }

        @Override
        public int write(ByteBuffer src) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SeekableByteChannel truncate(long size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isOpen() {
            return true;
        }

        @Override
        public void close() {
        }
    }

    @Test
    void fiveGigabyteSingleLineStaysFlat() throws IOException {
        long past2Gb = (1L << 31) + 300_000_000L;
        EndlessLine ch = new EndlessLine(past2Gb);
        RedactingWriter.maxLineBufferSeen = 0;
        RedactingWriter.maxDroppedSeen = 0;
        Path zip = tmp.resolve("endless.zip");
        try (RedactingWriter w = new RedactingWriter(zip, RedactionRules.standard(), PlayerTokens.keepNames(),
                Set.of())) {
            w.addStream("endless.log", ch, ch.size(), Long.MAX_VALUE);
            w.commit();
        }
        assertTrue(RedactingWriter.maxLineBufferSeen <= RedactingWriter.LINE_CAP,
                "held " + RedactingWriter.maxLineBufferSeen);
        assertTrue(RedactingWriter.maxDroppedSeen >= past2Gb - RedactingWriter.LINE_CAP,
                "dropped " + RedactingWriter.maxDroppedSeen);
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            assertEquals(RedactingWriter.OVERSIZE_MARKER, new String(
                    zf.getInputStream(zf.getEntry("endless.log")).readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
