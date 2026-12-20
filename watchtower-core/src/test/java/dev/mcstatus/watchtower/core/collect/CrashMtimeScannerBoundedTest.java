package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The report reconcile reads many old unreviewed crashes every pass; it must stay cheap. */
class CrashMtimeScannerBoundedTest {

    @TempDir
    Path tmp;

    @BeforeEach
    void fresh() throws IOException {
        CrashMtimeScanner.clearHeadCache();
        Files.createDirectories(tmp.resolve("crash-reports"));
    }

    private void crash(String name, String body) throws IOException {
        Path f = tmp.resolve("crash-reports").resolve(name);
        Files.writeString(f, body);
        Files.setLastModifiedTime(f, FileTime.from(Instant.now().minusSeconds(90L * 86400)));
    }

    private static double cutoff() {
        return Instant.now().minusSeconds(86400).getEpochSecond();
    }

    @Test
    void secondPassOverUnchangedOldFilesParsesNothing() throws Exception {
        crash("crash-a.txt", "---- Minecraft Crash Report ----\nDescription: A\n");
        crash("crash-b.txt", "---- Minecraft Crash Report ----\nDescription: B\n");
        Path state = tmp.resolve("state.json");

        long before = CrashMtimeScanner.headParseCount();
        assertEquals(2, CrashMtimeScanner.scanForReconcile(tmp.toString(), state, cutoff()).unreviewed());
        assertEquals(2, CrashMtimeScanner.headParseCount() - before, "first pass parses each file once");

        assertEquals(2, CrashMtimeScanner.scanForReconcile(tmp.toString(), state, cutoff()).unreviewed());
        assertEquals(2, CrashMtimeScanner.headParseCount() - before, "second pass parses nothing");
    }

    @Test
    void changedFileIsParsedAgain() throws Exception {
        crash("crash-a.txt", "---- Minecraft Crash Report ----\nDescription: A\n");
        Path state = tmp.resolve("state.json");
        CrashMtimeScanner.scanForReconcile(tmp.toString(), state, cutoff());
        long before = CrashMtimeScanner.headParseCount();
        crash("crash-a.txt", "---- Minecraft Crash Report ----\nDescription: A, longer now\n");
        CrashMtimeScanner.scanForReconcile(tmp.toString(), state, cutoff());
        assertEquals(1, CrashMtimeScanner.headParseCount() - before);
    }

    @Test
    void bigOldFileStillCountsAndOnlyItsHeadIsRead() throws Exception {
        Path f = tmp.resolve("crash-reports/crash-big.txt");
        long total = 0;
        try (var out = Files.newOutputStream(f)) {
            byte[] first = "---- Minecraft Crash Report ----\nDescription: Big\n".getBytes();
            out.write(first);
            total += first.length;
            byte[] chunk = new byte[1 << 20];
            java.util.Arrays.fill(chunk, (byte) 'x');
            for (int i = 0; i < 40; i++) {
                out.write(chunk);
                total += chunk.length;
            }
        }
        Files.setLastModifiedTime(f, FileTime.from(Instant.now().minusSeconds(90L * 86400)));
        var r = CrashMtimeScanner.scanForReconcile(tmp.toString(), tmp.resolve("state.json"), cutoff());
        assertEquals(1, r.unreviewed());
        assertEquals(total, r.entries().get(0).size(), "size comes from the file, not the head");
        assertEquals(CrashMtimeScanner.PARSE_HEAD_BYTES, CrashMtimeScanner.lastHeadBytesRead());
    }

    @Test
    void passOverTheParseBudgetStillCountsEveryCrash() throws Exception {
        int n = CrashMtimeScanner.RECONCILE_PARSE_BUDGET + 5;
        for (int i = 0; i < n; i++) {
            crash("crash-" + i + ".txt", "---- Minecraft Crash Report ----\nDescription: " + i + "\n");
        }
        Path state = tmp.resolve("state.json");
        long before = CrashMtimeScanner.headParseCount();
        assertEquals(n, CrashMtimeScanner.scanForReconcile(tmp.toString(), state, cutoff()).unreviewed());
        assertEquals(CrashMtimeScanner.RECONCILE_PARSE_BUDGET, CrashMtimeScanner.headParseCount() - before);
        // The next pass finishes the rest.
        assertEquals(n, CrashMtimeScanner.scanForReconcile(tmp.toString(), state, cutoff()).unreviewed());
        assertEquals(n, CrashMtimeScanner.headParseCount() - before);
    }
}
