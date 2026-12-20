package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.support.PlayerTokens;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R52 T3 fix round 2: stack depth, regex cost, slice seams, one-line PEM, tail cut, entry-name counts. */
class RedactingWriterFixRound2Test {

    private static final String SECRET = "hunter2xyz";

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

    /** The same text through addText, addStream and addFile. */
    private List<String> threeWays(String text) throws IOException {
        Path src = tmp.resolve("src" + System.nanoTime() + ".log");
        Files.writeString(src, text);
        Map<String, String> out = pack(PlayerTokens.keepNames(), w -> {
            w.addText("a.txt", text);
            w.addStream("b.txt", src);
            w.addFile("c.txt", src, Long.MAX_VALUE);
        });
        return List.of(out.get("a.txt"), out.get("b.txt"), out.get("c.txt"));
    }

    @Test
    void longQuotedValuesDoNotOverflowTheStack() throws IOException {
        String jwt = "eyJ".repeat(3_400); // about 10,000 chars
        String pem = "MIIEvQIBADANBgkq\\n".repeat(600);
        String huge = "x".repeat(200_000);
        String text = "{\"session_token\": \"" + jwt + "\"}\n"
                + "{\"private_key\": \"-----BEGIN PRIVATE KEY-----\\n" + pem + "-----END PRIVATE KEY-----\\n\"}\n"
                + "{\"password\": \"" + huge + "\", \"user\": \"bob\"}\n";
        for (String got : threeWays(text)) {
            assertFalse(got.contains("eyJeyJ"), "jwt leaked");
            assertFalse(got.contains("MIIEvQ"), "pem body leaked");
            assertFalse(got.contains("xxxxxxxx"), "huge value leaked");
            assertTrue(got.contains("\"user\": \"bob\""), got.length() > 300 ? got.substring(0, 300) : got);
        }
    }

    @Test
    void adversarialLongLineIsFastAndStillCatchesSecret() throws IOException {
        String bad = "\"" + "token".repeat(200_000); // 1 MB, no closing quote
        String urls = "a.".repeat(200_000);
        String text = bad + "\n{\"password\": \"" + SECRET + "\"}\n";
        Path src = tmp.resolve("adv.log");
        Files.writeString(src, text);
        // warm up so JIT and class loading are not in the budget
        pack(PlayerTokens.keepNames(), w -> w.addText("w.txt", "{\"password\": \"x\"}\n"));
        Map<String, String>[] holder = new Map[1];
        assertTimeoutPreemptively(Duration.ofSeconds(3),
                () -> holder[0] = pack(PlayerTokens.keepNames(), w -> w.addStream("adv.log", src)));
        String got = holder[0].get("adv.log");
        // the URL-scheme shape: 400k chars of a.a.a. in one line, same budget
        Path src2 = tmp.resolve("adv2.log");
        Files.writeString(src2, urls + "\nhttps://bob:" + SECRET + "@h/x\n");
        assertTimeoutPreemptively(Duration.ofSeconds(3),
                () -> holder[0] = pack(PlayerTokens.keepNames(), w -> w.addStream("adv2.log", src2)));
        assertFalse(holder[0].get("adv2.log").contains(SECRET));
        assertFalse(got.contains(SECRET));
        assertTrue(got.contains("[REDACTED]"));
    }

    /**
     * Round 2 pinned slicing of long lines (secretStraddlingTheSliceCutIsRedacted). Round 3 ruled that a line over
     * the cap is removed whole, never sliced, so that test is gone; the over-cap cases live in FixRound3Test. What
     * stays true, and is checked here: a line right at the cap, with a secret at its very end, is still redacted.
     */
    @Test
    void secretAtTheEndOfALineAtTheCapIsRedacted() throws IOException {
        int cap = RedactingWriter.LINE_CAP;
        String tail = "password=" + SECRET;
        String line = "a".repeat(cap - tail.length()) + tail + "\n";
        Path src = tmp.resolve("atcap.log");
        Files.writeString(src, line + "next\n");
        Map<String, String> out = pack(PlayerTokens.keepNames(), w -> w.addStream("atcap.log", src));
        String got = out.get("atcap.log");
        assertFalse(got.contains(SECRET));
        assertTrue(got.contains("password=[REDACTED]"));
        assertTrue(got.endsWith("next\n"));
        assertTrue(RedactingWriter.maxLineBufferSeen <= RedactingWriter.LINE_CAP,
                "buffer held " + RedactingWriter.maxLineBufferSeen);
    }

    @Test
    void onePemLineVariantsAreRedacted() throws IOException {
        String text = "-----BEGIN PRIVATE KEY-----MIIEvQ" + SECRET + "\n"
                + "line2" + SECRET + "\n"
                + "-----END PRIVATE KEY-----\n"
                + "ok one\n"
                + "x -----BEGIN PRIVATE KEY----- MIIE" + SECRET + " -----END PRIVATE KEY----- y\n"
                + "{\"pem\":\"-----BEGIN PRIVATE KEY-----\\nMIIE" + SECRET + "\\n-----END PRIVATE KEY-----\"}\n"
                + "ok two\n";
        for (String got : threeWays(text)) {
            assertFalse(got.contains(SECRET), got);
            assertTrue(got.contains("ok one\n") && got.contains("ok two\n"), got);
            assertTrue(got.contains("x -----BEGIN PRIVATE KEY-----"), got);
            assertTrue(got.contains("-----END PRIVATE KEY----- y"), got);
        }
    }

    @Test
    void tailCutOnLineStartKeepsThatLine() throws IOException {
        Path src = tmp.resolve("t.log");
        Files.writeString(src, "aaa\nbbb\nccc\n");
        Map<String, String> out = pack(PlayerTokens.keepNames(), w -> w.addStream("t.log", src, 8));
        assertEquals("bbb\nccc\n", out.get("t.log"));
        Map<String, String> out2 = pack(PlayerTokens.keepNames(), w -> w.addStream("t.log", src, 7));
        assertEquals("ccc\n", out2.get("t.log"));
    }

    @Test
    void entryNameRedactionsAreCountedAndCommitAfterCloseThrows() throws IOException {
        String uuid = "069a79f4-44e9-4726-a5be-fca90e38aaf5";
        PlayerTokens p = PlayerTokens.hiding().addPlayer("Notch", uuid);
        Path zip = tmp.resolve("n.zip");
        RedactingWriter w = new RedactingWriter(zip, RedactionRules.standard(), p, Set.of());
        w.addText("playerdata/" + uuid + ".json", "{}\n");
        w.addText("stats/Notch.json", "{}\n");
        JsonObject rules = w.report().toJson().getAsJsonObject("rules");
        assertEquals(1, rules.get("player_uuid").getAsLong());
        assertEquals(1, rules.get("player_name").getAsLong());
        w.close();
        assertThrows(IllegalStateException.class, w::commit);
    }
}
