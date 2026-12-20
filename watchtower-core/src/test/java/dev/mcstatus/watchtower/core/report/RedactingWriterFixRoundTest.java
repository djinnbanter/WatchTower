package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.support.PlayerTokens;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R52 T3 fix round: streaming, key gaps, quoted JSON, URL/webhook/PEM rules, log-word player names. */
class RedactingWriterFixRoundTest {

    private static final String SECRET = "V4lue1234xyz";

    @TempDir
    Path tmp;

    @FunctionalInterface
    private interface Fill {
        void accept(RedactingWriter w) throws IOException;
    }

    private Map<String, String> pack(PlayerTokens p, Fill fill) throws IOException {
        Path zip = tmp.resolve("p" + System.nanoTime() + ".zip");
        try (RedactingWriter w = new RedactingWriter(zip, RedactionRules.standard(), p, Set.of())) {
            fill.accept(w);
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

    /** Pushes the same text through addText, addStream and addFile; returns the three results. */
    private List<String> threeWays(String text) throws IOException {
        Path src = tmp.resolve("src" + System.nanoTime() + ".log");
        Files.writeString(src, text);
        Map<String, String> out = pack(PlayerTokens.keepNames(), w -> {
            w.addText("a.txt", text);
            w.addStream("b.txt", src);
            w.addFile("c.txt", src, 1_000_000L);
        });
        return List.of(out.get("a.txt"), out.get("b.txt"), out.get("c.txt"));
    }

    @Test
    void largeFileStreamsWithoutWholeRead() throws IOException {
        Path big = tmp.resolve("big.log");
        long lines = 0;
        try (OutputStream os = new java.io.BufferedOutputStream(Files.newOutputStream(big), 1 << 16)) {
            byte[] line = ("[Server thread/INFO] player login from 10.1.2.3 token=" + SECRET + " ok padding padding\n")
                    .getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i < 480_000; i++) {
                os.write(line);
                lines++;
            }
            // one 3.5 MB line with no newline in it
            byte[] chunk = "abcdefghij".repeat(100).getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i < 3_500; i++) {
                os.write(chunk);
            }
            os.write("\npassword=".getBytes(StandardCharsets.UTF_8));
            os.write(SECRET.getBytes(StandardCharsets.UTF_8));
            os.write('\n');
        }
        assertTrue(Files.size(big) > 40_000_000L);
        RedactingWriter.maxLineBufferSeen = 0;
        Map<String, String> out = pack(PlayerTokens.keepNames(), w -> w.addStream("evidence/logs/big.log", big));
        String got = out.get("evidence/logs/big.log");
        assertFalse(got.contains(SECRET));
        assertFalse(got.contains("10.1.2.3"));
        assertTrue(got.contains("password=[REDACTED]"));
        assertTrue(got.endsWith("\n"));
        // 480k normal lines + the 3.5 MB line (over the cap, so replaced by one marker line) + password line
        assertEquals(lines + 2L, got.chars().filter(c -> c == '\n').count());
        assertTrue(RedactingWriter.maxLineBufferSeen <= RedactingWriter.LINE_CAP,
                "buffer held " + RedactingWriter.maxLineBufferSeen);
    }

    /** A channel that claims 5 GB but serves a small body from the claimed tail offset. */
    private static final class FakeBigChannel implements SeekableByteChannel {
        final byte[] body;
        final long claimedSize;
        long position;
        long firstSeek = -1;
        int served;

        FakeBigChannel(byte[] body, long claimedSize) {
            this.body = body;
            this.claimedSize = claimedSize;
        }

        @Override
        public int read(ByteBuffer dst) {
            if (served >= body.length) {
                return -1;
            }
            int n = Math.min(dst.remaining(), body.length - served);
            dst.put(body, served, n);
            served += n;
            return n;
        }

        @Override
        public SeekableByteChannel position(long p) {
            if (firstSeek < 0) {
                firstSeek = p;
            }
            position = p;
            return this;
        }

        @Override
        public long position() {
            return position;
        }

        @Override
        public long size() {
            return claimedSize;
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
    void offsetsPastTwoGigabytesUseLongMath() throws IOException {
        long five = 5L * 1024 * 1024 * 1024;
        assertEquals(five - 1000, RedactingWriter.tailStart(five, 1000));
        assertEquals(0, RedactingWriter.tailStart(500, 1000));
        assertEquals(0, RedactingWriter.tailStart(five, Long.MAX_VALUE));
        FakeBigChannel ch = new FakeBigChannel(("cut-line\nkeep token=" + SECRET + "\nlast\n")
                .getBytes(StandardCharsets.UTF_8), five);
        Path zip = tmp.resolve("five.zip");
        try (RedactingWriter w = new RedactingWriter(zip, RedactionRules.standard(), PlayerTokens.keepNames(),
                Set.of())) {
            w.addStream("evidence/logs/huge.log", ch, five, 1_000_000L);
            assertTrue(w.report().toJson().toString().contains("huge.log"));
            w.commit();
        }
        assertEquals(five - 1_000_000L - 1, ch.firstSeek);
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            String got = new String(zf.getInputStream(zf.getEntry("evidence/logs/huge.log")).readAllBytes(),
                    StandardCharsets.UTF_8);
            // first line was cut by the seek and is dropped
            assertEquals("keep token=[REDACTED]\nlast\n", got);
        }
    }

    @Test
    void moreSecretKeysInEveryPath() throws IOException {
        String[] keys = {"access_key", "signing_key", "license_key", "cookie", "jwt", "pwd", "session_id",
                "recovery_code_hashes", "totp_seed", "api_key"};
        StringBuilder text = new StringBuilder();
        StringBuilder json = new StringBuilder("{");
        for (String k : keys) {
            text.append(k).append('=').append(SECRET).append('\n');
            json.append('"').append(k).append("\":\"").append(SECRET).append("\",");
        }
        json.append("\"recovery_codes\":[\"").append(SECRET).append("\",\"").append(SECRET).append("\"]}");
        for (String got : threeWays(text.toString())) {
            assertFalse(got.contains(SECRET), got);
        }
        Map<String, String> out = pack(PlayerTokens.keepNames(),
                w -> w.addJson("state.json", JsonParser.parseString(json.toString())));
        assertFalse(out.get("state.json").contains(SECRET), out.get("state.json"));
    }

    @Test
    void quotedJsonSecretsInTextAndFiles() throws IOException {
        String text = "{\"password\": \"" + SECRET + "\", \"user\": \"bob\"}\n"
                + "{\"api_key\":\"" + SECRET + "\"}\n"
                + "{\"recovery_code_hashes\": [\"" + SECRET + "\", \"" + SECRET + "2\"]}\n";
        for (String got : threeWays(text)) {
            assertFalse(got.contains(SECRET), got);
            assertTrue(got.contains("\"user\": \"bob\""), got);
        }
    }

    @Test
    void urlCredentialsWebhooksAndPem() throws IOException {
        String text = "db jdbc:mysql://bob:" + SECRET + "@db.local/x\n"
                + "mongo mongodb://bob:" + SECRET + "@h:27017/x\n"
                + "hook https://discord.com/api/webhooks/123456789/AbCdEf-" + SECRET + "\n"
                + "-----BEGIN RSA PRIVATE KEY-----\nMIIEvQIBADANBgk" + SECRET + "\nabcdef\n"
                + "-----END RSA PRIVATE KEY-----\nafter pem ok\n";
        for (String got : threeWays(text)) {
            assertFalse(got.contains(SECRET), got);
            assertFalse(got.contains("MIIEvQ"), got);
            assertFalse(got.contains("AbCdEf"), got);
            assertTrue(got.contains("after pem ok"), got);
            assertTrue(got.contains("@db.local/x"), got);
        }
    }

    @Test
    void pemBlockSpansBufferBoundaries() throws IOException {
        StringBuilder sb = new StringBuilder("-----BEGIN PRIVATE KEY-----\n");
        for (int i = 0; i < 20_000; i++) {
            sb.append("SECRETBODY").append(i).append('\n');
        }
        sb.append("-----END PRIVATE KEY-----\nok\n");
        Path src = tmp.resolve("pem.txt");
        Files.writeString(src, sb.toString());
        Map<String, String> out = pack(PlayerTokens.keepNames(), w -> w.addStream("k.txt", src));
        assertFalse(out.get("k.txt").contains("SECRETBODY"));
        assertTrue(out.get("k.txt").endsWith("-----END PRIVATE KEY-----\nok\n"));
    }

    @Test
    void logWordNamesDoNotWreckLogs() throws IOException {
        PlayerTokens p = PlayerTokens.hiding().addPlayer("Server", null).addPlayer("The", null)
                .addPlayer("INFO", null).addPlayer("Bob", null).addPlayer("Steve", null);
        String log = "[12:00:00] [Server thread/INFO] [minecraft/MinecraftServer]: The server is done\n"
                + "[12:00:01] [Server thread/INFO]: <Server> hi\n"
                + "[12:00:02] [Server thread/INFO]: <The> yo\n"
                + "[12:00:03] [Server thread/INFO]: INFO joined the game\n"
                + "[12:00:04] [Server thread/INFO]: Bob joined the game\n"
                + "[12:00:05] [Server thread/INFO]: <Steve-2> keeps\n"
                + "[12:00:06] [Server thread/INFO]: Server joined the game\n";
        Map<String, String> out = pack(p, w -> w.addText("evidence/logs/latest.log", log));
        String got = out.get("evidence/logs/latest.log");
        String[] l = got.split("\n");
        assertEquals("[12:00:00] [Server thread/INFO] [minecraft/MinecraftServer]: The server is done", l[0]);
        assertEquals("[12:00:01] [Server thread/INFO]: <player-1> hi", l[1]);
        assertEquals("[12:00:02] [Server thread/INFO]: <player-2> yo", l[2]);
        assertEquals("[12:00:03] [Server thread/INFO]: player-3 joined the game", l[3]);
        assertEquals("[12:00:04] [Server thread/INFO]: player-4 joined the game", l[4]);
        assertEquals("[12:00:05] [Server thread/INFO]: <player-5-2> keeps", l[5]);
        assertEquals("[12:00:06] [Server thread/INFO]: player-1 joined the game", l[6]);
    }

    @Test
    void bearerCountedOnce() throws IOException {
        Path zip = tmp.resolve("b.zip");
        try (RedactingWriter w = new RedactingWriter(zip, RedactionRules.standard(), PlayerTokens.keepNames(),
                Set.of())) {
            w.addText("a.txt", "GET /x Authorization: Bearer " + SECRET + " 200\n");
            assertEquals(1, w.report().toJson().getAsJsonObject("rules").get("secret").getAsLong());
        }
    }

    @Test
    void entryNamesAreRedactedWhenHiding() throws IOException {
        String uuid = "069a79f4-44e9-4726-a5be-fca90e38aaf5";
        PlayerTokens p = PlayerTokens.hiding().addPlayer("Notch", uuid);
        Map<String, String> out = pack(p, w -> {
            w.addText("evidence/playerdata/" + uuid + ".json", "{}\n");
            w.addText("evidence/stats/Notch.json", "{}\n");
        });
        assertTrue(out.containsKey("evidence/playerdata/player-1.json"), out.keySet().toString());
        assertTrue(out.containsKey("evidence/stats/player-1.json"), out.keySet().toString());
        assertThrows(IllegalArgumentException.class, () -> pack(p, w -> {
            w.addText("a/" + uuid + ".json", "x");
            w.addText("a/Notch.json", "x");
        }));
    }

    @Test
    void archivedLogEntryNameIsCountedOnceWhenHiding() throws IOException {
        PlayerTokens p = PlayerTokens.hiding().addPlayer("Notch", "069a79f4-44e9-4726-a5be-fca90e38aaf5");
        Path gz = tmp.resolve("in.log.gz");
        try (java.util.zip.GZIPOutputStream g = new java.util.zip.GZIPOutputStream(Files.newOutputStream(gz))) {
            g.write("nothing to hide here\n".getBytes(StandardCharsets.UTF_8));
        }
        Path zip = tmp.resolve("gz.zip");
        JsonObject rules;
        try (RedactingWriter w = new RedactingWriter(zip, RedactionRules.standard(), p, Set.of())) {
            w.addGzipLog("logs/Notch.log.gz", gz, 10_000);
            w.commit();
            rules = w.report().toJson().getAsJsonObject("rules");
        }
        assertEquals(1, rules.get("player_name").getAsLong(), rules.toString());
    }

    @Test
    void oversizeTextRefusedAndBinarySkipped() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> pack(PlayerTokens.keepNames(),
                w -> w.addText("a.txt", "x".repeat(RedactingWriter.MAX_TEXT_CHARS + 1))));
        Path bin = tmp.resolve("b.bin");
        Files.write(bin, new byte[] {1, 2, 0, 3});
        Path zip = tmp.resolve("s.zip");
        try (RedactingWriter w = new RedactingWriter(zip, RedactionRules.standard(), PlayerTokens.keepNames(),
                Set.of())) {
            w.addStream("b.bin", bin);
            w.commit();
        }
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            assertTrue(zf.getEntry("b.bin") == null);
        }
    }

    @Test
    void staleSpoolSweptAndCommittedFlag() throws IOException {
        Path dir = Files.createDirectory(tmp.resolve("o"));
        Path stale = Files.createDirectory(dir.resolve(".wt-pack-spool-old"));
        Files.writeString(stale.resolve("0.part"), "x");
        Files.setLastModifiedTime(stale, FileTime.fromMillis(System.currentTimeMillis() - 2 * 3600_000L));
        Path fresh = Files.createDirectory(dir.resolve(".wt-pack-spool-new"));
        try (RedactingWriter w = new RedactingWriter(dir.resolve("z.zip"), RedactionRules.standard(),
                PlayerTokens.keepNames(), Set.of())) {
            assertFalse(w.committed());
            w.addText("a.txt", "x\n");
            assertFalse(Files.exists(stale));
            assertTrue(Files.exists(fresh));
            w.commit();
            assertTrue(w.committed());
        }
    }

    @SuppressWarnings("unused")
    private static JsonObject unused() {
        return new JsonObject();
    }

    @SuppressWarnings("unused")
    private static void unusedEx() {
        throw new UncheckedIOException(new IOException());
    }
}
