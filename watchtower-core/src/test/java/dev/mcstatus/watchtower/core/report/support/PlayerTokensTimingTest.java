package dev.mcstatus.watchtower.core.report.support;

import dev.mcstatus.watchtower.core.report.RedactingWriter;
import dev.mcstatus.watchtower.core.report.RedactionRules;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A measure, not a gate. It runs only when WT_TIMING is set, because it writes a 50 MB log and takes a while.
 * It answers one question: does hiding 500 player names cost more than twice a plain redaction pass?
 */
class PlayerTokensTimingTest {

    private static final int NAMES = 500;
    private static final long LOG_BYTES = 50L * 1024 * 1024;

    @TempDir
    Path tmp;

    @Test
    void hideNamesWithinTwiceOfPlain() throws IOException {
        Assumptions.assumeTrue(System.getenv("WT_TIMING") != null, "set WT_TIMING to run this measure");
        Path log = tmp.resolve("latest.log");
        writeLog(log);

        long off = redact(log, PlayerTokens.keepNames(), "off.zip");
        PlayerTokens hiding = PlayerTokens.hiding();
        for (int i = 0; i < NAMES; i++) {
            hiding.addPlayer(name(i), null);
        }
        long on = redact(log, hiding, "on.zip");
        System.out.println("PlayerTokensTimingTest hide-names off ms=" + off + " on ms=" + on);
        assertTrue(on <= 2 * off, "hide-names on took " + on + " ms, plain took " + off + " ms");
    }

    private long redact(Path log, PlayerTokens players, String zipName) throws IOException {
        long start = System.nanoTime();
        try (RedactingWriter w = new RedactingWriter(tmp.resolve(zipName), RedactionRules.standard(), players, Set.of())) {
            w.addStream("evidence/logs/latest.log", log);
            w.commit();
        }
        return (System.nanoTime() - start) / 1_000_000;
    }

    private static String name(int i) {
        return "Player" + Integer.toString(i, 36) + "x" + i;
    }

    private static void writeLog(Path file) throws IOException {
        Random rnd = new Random(7);
        long written = 0;
        try (BufferedWriter out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            int n = 0;
            while (written < LOG_BYTES) {
                String who = name(rnd.nextInt(NAMES * 2));
                String line = switch (n++ % 4) {
                    case 0 -> "[10:15:" + (n % 60) + "] [Server thread/INFO] [minecraft/MinecraftServer]: " + who
                            + " joined the game";
                    case 1 -> "[10:16:" + (n % 60) + "] [Server thread/INFO] [minecraft/MinecraftServer]: <" + who
                            + "> anyone want to trade diamonds for iron near spawn";
                    case 2 -> "[10:17:" + (n % 60) + "] [Server thread/INFO] [minecraft/MinecraftServer]: " + who
                            + " left the game";
                    default -> "[10:18:" + (n % 60) + "] [Worker-Main-3/INFO] [minecraft/ServerChunkCache]: saved chunk "
                            + rnd.nextInt(5000) + "," + rnd.nextInt(5000);
                };
                out.write(line);
                out.write('\n');
                written += line.length() + 1;
            }
        }
    }
}
