package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.write.OpsCacheSave;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The seams of the OpsCacheWriter split (R65 task 18). */
class OpsCacheWriterSplitTest {

    private static Path mainOps() {
        Path dir = Path.of("src", "main", "java", "dev", "mcstatus", "watchtower", "core", "ops");
        if (!Files.isDirectory(dir)) {
            dir = Path.of("watchtower-core").resolve(dir);
        }
        return dir;
    }

    @Test
    void evaluateThenSwapFallsBackUnderTheLock() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        AtomicInteger runs = new AtomicInteger();
        JsonObject saved = OpsCacheSave.evaluateThenSwap(store, doc -> {
            int n = runs.incrementAndGet();
            doc.addProperty("evaluated_run", n);
            if (n <= OpsCacheSave.EVAL_ATTEMPTS) {
                // another writer saves between this read and this save, so the swap must miss
                try {
                    OpsCacheWriter.mutate(store, c -> c.addProperty("other_writer", runs.get()));
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }
        });
        assertEquals(OpsCacheSave.EVAL_ATTEMPTS + 1, runs.get(),
                "three passes outside the lock, then one inside it");
        assertEquals(OpsCacheSave.EVAL_ATTEMPTS + 1, saved.get("evaluated_run").getAsInt());
        assertEquals(OpsCacheSave.EVAL_ATTEMPTS + 1, store.readDocument().get("evaluated_run").getAsInt());
    }

    @Test
    void evaluateThenSwapSwapsAtOnceWhenNothingElseSaved() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        AtomicInteger runs = new AtomicInteger();
        OpsCacheSave.evaluateThenSwap(store, doc -> doc.addProperty("evaluated_run", runs.incrementAndGet()));
        assertEquals(1, runs.get());
        assertEquals(1, store.readDocument().get("evaluated_run").getAsInt());
    }

    private static final Map<String, Integer> CAPS = Map.ofEntries(
            Map.entry("BackupWriters.java", 206),
            Map.entry("CacheBlocks.java", 348),
            Map.entry("DigestWriters.java", 90),
            Map.entry("DiskWriters.java", 292),
            Map.entry("IssueWriters.java", 301),
            Map.entry("KnownIssueWriters.java", 40),
            Map.entry("LagWriters.java", 245),
            Map.entry("ModErrorRestart.java", 45),
            Map.entry("ModWriters.java", 429),
            Map.entry("OpsCacheSave.java", 122),
            Map.entry("CrashAckStamp.java", 80),
            Map.entry("CrashAckSync.java", 60),
            Map.entry("ReconcileWriters.java", 217),
            Map.entry("ReviewWriters.java", 199),
            Map.entry("RulePassWriters.java", 175),
            Map.entry("ScanWriters.java", 317),
            Map.entry("SilentFailMerge.java", 156),
            Map.entry("StoredWords.java", 60));

    private static final Pattern STATIC_SAVE_IMPORT =
            Pattern.compile("import\\s+static\\s+[\\w.]*StatusStamp\\s*\\.\\s*(save|\\*)\\s*;");

    @Test
    void onlyOpsCacheSaveSaves() throws IOException {
        Path ops = mainOps();
        Assumptions.assumeTrue(Files.isDirectory(ops.resolve("write")), "main sources are not in this tree");
        List<String> bad = new ArrayList<>();
        try (Stream<Path> files = Stream.concat(Files.list(ops.resolve("write")), Stream.of(ops.resolve("OpsCacheWriter.java")))) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String name = p.getFileName().toString();
                String text = Files.readString(p);
                boolean save = name.equals("OpsCacheSave.java");
                boolean writer = name.equals("OpsCacheWriter.java");
                if (!save && text.contains("StatusStamp.save(")) {
                    bad.add(name + ": calls StatusStamp.save");
                }
                if (!save && STATIC_SAVE_IMPORT.matcher(text).find()) {
                    bad.add(name + ": static import of StatusStamp.save");
                }
                if (!save && !writer && text.contains("writeUnlocked")) {
                    bad.add(name + ": calls writeUnlocked");
                }
            }
        }
        assertTrue(bad.isEmpty(), "only OpsCacheSave may save, and only OpsCacheWriter may write the file: " + bad);
    }

    @Test
    void opsCacheWriterUnderLimit() throws IOException {
        Path file = mainOps().resolve("OpsCacheWriter.java");
        Assumptions.assumeTrue(Files.isRegularFile(file), "main sources are not in this tree");
        long lines = Files.readAllLines(file).size();
        assertTrue(lines < 200, "OpsCacheWriter.java has " + lines + " lines; it holds delegates only");
    }

    @Test
    void everyWriteFileStaysUnderItsCap() throws IOException {
        Path write = mainOps().resolve("write");
        Assumptions.assumeTrue(Files.isDirectory(write), "main sources are not in this tree");
        List<String> bad = new ArrayList<>();
        try (Stream<Path> files = Files.list(write)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String name = p.getFileName().toString();
                Integer cap = CAPS.get(name);
                if (cap == null) {
                    bad.add(name + ": no cap listed");
                    continue;
                }
                long lines = Files.readAllLines(p).size();
                if (lines > cap) {
                    bad.add(name + ": " + lines + " lines, cap " + cap);
                }
            }
        }
        assertTrue(bad.isEmpty(), "write/ files grew past their caps (add a new class instead): " + bad);
    }
}
