package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.GzipLineReader;
import dev.mcstatus.watchtower.core.report.support.SupportComposeOptions;
import dev.mcstatus.watchtower.core.util.LogReader;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Collects log / crash / boot evidence for support packs without loading whole files into memory
 * when only a tail is needed.
 */
public final class SupportEvidenceCollector {

    public record CollectedText(String zipName, String content, long bytes, String skipReason) {
        public static CollectedText ok(String zipName, String content) {
            byte[] raw = content.getBytes(StandardCharsets.UTF_8);
            return new CollectedText(zipName, content, raw.length, null);
        }

        public static CollectedText skipped(String zipName, String reason) {
            return new CollectedText(zipName, null, 0, reason);
        }
    }

    public record CollectedFile(String zipName, Path path, long bytes, String skipReason) {
        public static CollectedFile ok(String zipName, Path path, long bytes) {
            return new CollectedFile(zipName, path, bytes, null);
        }

        public static CollectedFile skipped(String zipName, String reason) {
            return new CollectedFile(zipName, null, 0, reason);
        }
    }

    public record BudgetState(long usedBytes, long softBudget, long hardBudget, List<JsonObject> omissions,
                              boolean uncapped) {
        public BudgetState(long usedBytes, long softBudget, long hardBudget, List<JsonObject> omissions) {
            this(usedBytes, softBudget, hardBudget, omissions, false);
        }

        public BudgetState withUsed(long next) {
            return new BudgetState(next, softBudget, hardBudget, omissions, uncapped);
        }

        public void omit(String file, String reason) {
            JsonObject o = new JsonObject();
            o.addProperty("file", file);
            o.addProperty("reason", reason);
            omissions.add(o);
        }

        public boolean softExceeded() {
            return usedBytes > softBudget;
        }

        public boolean canFit(long size) {
            return usedBytes + size <= hardBudget;
        }
    }

    private SupportEvidenceCollector() {
    }

    public static BudgetState newBudget(SupportComposeOptions options) {
        if (options != null && options.isUncapped()) {
            return new BudgetState(0, Long.MAX_VALUE, Long.MAX_VALUE, new ArrayList<>(), true);
        }
        long hard = options != null ? options.maxZipEvidenceBytes() : SupportComposeOptions.HARD_BUDGET_BYTES;
        return new BudgetState(0, SupportComposeOptions.SOFT_BUDGET_BYTES, hard, new ArrayList<>(), false);
    }

    public static String tailLines(Path file, int maxLines) throws IOException {
        if (file == null || !Files.isRegularFile(file) || maxLines <= 0) {
            return "";
        }
        Deque<String> ring = new ArrayDeque<>(Math.min(maxLines, 10_000));
        GzipLineReader.forEachLine(file, (lineNo, line) -> {
            if (ring.size() >= maxLines) {
                ring.removeFirst();
            }
            ring.addLast(line);
        });
        return String.join("\n", ring) + (ring.isEmpty() ? "" : "\n");
    }

    public static String headAndTail(Path file, int headLines, int tailLines) throws IOException {
        if (file == null || !Files.isRegularFile(file)) {
            return "";
        }
        List<String> head = new ArrayList<>(Math.max(0, headLines));
        Deque<String> tail = new ArrayDeque<>(Math.max(1, tailLines));
        int[] count = {0};
        GzipLineReader.forEachLine(file, (lineNo, line) -> {
            count[0]++;
            String kept = line.length() > EXCERPT_LINE_CHARS ? line.substring(0, EXCERPT_LINE_CHARS) : line;
            if (head.size() < headLines) {
                head.add(kept);
            }
            if (tail.size() >= tailLines) {
                tail.removeFirst();
            }
            tail.addLast(kept);
        });
        StringBuilder sb = new StringBuilder();
        sb.append("=== HEAD (").append(head.size()).append(" lines) ===\n");
        for (String line : head) {
            sb.append(line).append('\n');
        }
        if (count[0] > headLines + tailLines) {
            sb.append("\n=== … truncated … ===\n\n");
        }
        sb.append("=== TAIL (").append(tail.size()).append(" lines) ===\n");
        for (String line : tail) {
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    /**
     * A file that goes into the pack by streaming: the writer reads it from disk and redacts it line by line, so
     * the file never sits in memory. {@code plannedBytes} is what the pack will read from the file (before
     * redaction), used for the budget and the free-space check.
     */
    public record EvidenceStream(String zipName, Path path, long maxBytes, boolean head, boolean gzip,
                                 long plannedBytes, String skipReason, boolean truncated, long tailLines) {
        public EvidenceStream(String zipName, Path path, long maxBytes, boolean head, boolean gzip,
                              long plannedBytes, String skipReason, boolean truncated) {
            this(zipName, path, maxBytes, head, gzip, plannedBytes, skipReason, truncated, 0L);
        }

        public static EvidenceStream skipped(String zipName, String reason) {
            return new EvidenceStream(zipName, null, 0, false, false, 0, reason, false);
        }

        public boolean included() {
            return skipReason == null && path != null;
        }

        /** Hands the file to the writer: the last {@code maxBytes} (or the first, for a crash report). */
        public void addTo(RedactingWriter w) throws IOException {
            if (gzip && tailLines > 0) {
                w.addGzipLogTail(zipName, path, tailLines, maxBytes);
            } else if (gzip) {
                w.addGzipLog(zipName, path, maxBytes);
            } else if (head) {
                w.addStreamHead(zipName, path, maxBytes);
            } else {
                w.addStream(zipName, path, maxBytes);
            }
        }
    }

    /** What a gzip file is guessed to hold once unpacked, for the free-space check only. */
    public static final long GZIP_GUESS_FACTOR = 10L;

    /**
     * How many bytes the last {@code lines} lines of a plain file take. Reads backwards in small blocks, so a
     * huge log costs a few reads. A newline that ends the file does not start a line.
     */
    static long tailBytes(Path file, long lines) throws IOException {
        long size = Files.size(file);
        if (lines <= 0) {
            return 0L;
        }
        if (lines >= Integer.MAX_VALUE) {
            return size;
        }
        try (FileChannel ch = FileChannel.open(file)) {
            ByteBuffer buf = ByteBuffer.allocate(64 * 1024);
            long pos = size;
            long seen = 0;
            while (pos > 0) {
                int n = (int) Math.min(buf.capacity(), pos);
                pos -= n;
                buf.clear();
                buf.limit(n);
                long at = pos;
                while (buf.hasRemaining()) {
                    int r = ch.read(buf, at);
                    if (r < 0) {
                        break;
                    }
                    at += r;
                }
                for (int i = n - 1; i >= 0; i--) {
                    if (buf.get(i) == (byte) 10) {
                        long abs = pos + i;
                        if (abs == size - 1) {
                            continue;
                        }
                        seen++;
                        if (seen == lines) {
                            return size - (abs + 1);
                        }
                    }
                }
            }
        }
        return size;
    }

    /**
     * The unpacked size of a gzip file, read from its last four bytes (the size modulo 2^32 that every gzip file
     * ends with). A value that cannot be right (smaller than half the packed file, which only a file over 4 GB
     * unpacked or a damaged trailer gives) falls back to {@link #GZIP_GUESS_FACTOR} times the packed size.
     */
    public static long gzipUnpackedSize(Path file, long packedSize) {
        long guess = packedSize > Long.MAX_VALUE / GZIP_GUESS_FACTOR ? Long.MAX_VALUE : packedSize * GZIP_GUESS_FACTOR;
        if (packedSize < 18) {
            return guess;
        }
        try (FileChannel ch = FileChannel.open(file)) {
            ByteBuffer buf = ByteBuffer.allocate(4);
            long at = packedSize - 4;
            while (buf.hasRemaining()) {
                int r = ch.read(buf, at);
                if (r < 0) {
                    return guess;
                }
                at += r;
            }
            long isize = (buf.get(0) & 0xFFL) | (buf.get(1) & 0xFFL) << 8
                    | (buf.get(2) & 0xFFL) << 16 | (buf.get(3) & 0xFFL) << 24;
            return isize * 2 < packedSize ? guess : isize;
        } catch (IOException e) {
            return guess;
        }
    }

    private static EvidenceStream plan(String zipName, Path path, long size, long maxBytes, boolean gzip,
                                       BudgetState budget) {
        long planned;
        if (gzip) {
            // What the pack will really read: the unpacked size, cut to the cap. Charging the cap itself would bill
            // every small archive 50 MB and the third one would be left out as "budget".
            planned = Math.min(maxBytes, gzipUnpackedSize(path, size));
        } else {
            planned = Math.min(size, maxBytes);
        }
        if (!budget.canFit(planned)) {
            budget.omit(zipName, "budget");
            return EvidenceStream.skipped(zipName, "budget");
        }
        return new EvidenceStream(zipName, path, maxBytes, false, gzip, planned, null, !gzip && size > maxBytes);
    }

    public static EvidenceStream collectLog(
            Path serverDir,
            SupportComposeOptions.LogSelection sel,
            long maxBytesTotal,
            BudgetState budget
    ) throws IOException {
        if (sel == null || sel.mode() == SupportComposeOptions.LogMode.OFF) {
            return EvidenceStream.skipped("evidence/logs/" + (sel != null ? sel.file() : "unknown"), "off");
        }
        if (!SupportSafePaths.isSafeBasename(sel.file())) {
            return EvidenceStream.skipped("evidence/logs/" + sel.file(), "unsafe_name");
        }
        Path logsDir = serverDir.resolve("logs");
        Path path = SupportSafePaths.resolveBasename(logsDir, sel.file());
        if (path == null || !Files.isRegularFile(path)) {
            return EvidenceStream.skipped("evidence/logs/" + sel.file(), "not_found");
        }
        String zipName = "evidence/logs/" + sel.file();
        if (LogReader.cannotOpen(path)) {
            return EvidenceStream.skipped(zipName, "unreadable");
        }
        long size = Files.size(path);
        boolean gzip = sel.file().endsWith(".gz");
        if (budget.uncapped()) {
            // All evidence: the whole file, however many lines, no size or line cap.
            return plan(zipName, path, size, Long.MAX_VALUE, gzip, budget);
        }
        if (gzip && sel.mode() == SupportComposeOptions.LogMode.FULL) {
            // Picked in full: the whole unpacked file goes in, redacted line by line. Only the hard budget can leave it
            // out, and unpacking stops at the room left in it, so a log far bigger than its trailer says cannot run on.
            // The budget decision uses the size the trailer gives, as before; the read itself is capped at the room left.
            EvidenceStream whole = plan(zipName, path, size, Long.MAX_VALUE, true, budget);
            if (!whole.included()) {
                return whole;
            }
            long room = Math.max(0, budget.hardBudget() - budget.usedBytes());
            return new EvidenceStream(whole.zipName(), whole.path(), room, false, true,
                    whole.plannedBytes(), null, false);
        }
        if (gzip) {
            // A packed log in tail mode is read twice by the writer so the newest lines are kept, like a plain log.
            long lines = sel.tailLines() > 0 ? sel.tailLines() : 2000;
            EvidenceStream planned = plan(zipName, path, size, maxBytesTotal, true, budget);
            if (!planned.included()) {
                return planned;
            }
            return new EvidenceStream(planned.zipName(), planned.path(), planned.maxBytes(), false, true,
                    planned.plannedBytes(), null, true, lines);
        }
        long keep;
        if (sel.mode() == SupportComposeOptions.LogMode.FULL) {
            if (size > maxBytesTotal) {
                keep = tailBytes(path, Math.max(sel.tailLines(), 2000));
                budget.omit(zipName, "too_large_fell_back_to_tail");
            } else if (!budget.canFit(size)) {
                keep = tailBytes(path, Math.max(sel.tailLines(), 2000));
                budget.omit(zipName, "budget_fell_back_to_tail");
            } else {
                keep = Long.MAX_VALUE;
            }
        } else {
            keep = tailBytes(path, sel.tailLines() > 0 ? sel.tailLines() : 2000);
        }
        return plan(zipName, path, size, keep, false, budget);
    }

    /** The longest line kept in the boot excerpt; a longer one is cut, so the excerpt stays small. */
    static final int EXCERPT_LINE_CHARS = 8192;

    public static CollectedText collectBootExcerpt(Path serverDir, BudgetState budget) throws IOException {
        Path latest = serverDir.resolve("logs").resolve("latest.log");
        if (!Files.isRegularFile(latest)) {
            return CollectedText.skipped("evidence/logs-boot-excerpt.txt", "not_found");
        }
        if (LogReader.cannotOpen(latest)) {
            return CollectedText.skipped("evidence/logs-boot-excerpt.txt", "unreadable");
        }
        String content = headAndTail(latest, 500, 500);
        long bytes = content.getBytes(StandardCharsets.UTF_8).length;
        if (!budget.canFit(bytes)) {
            budget.omit("evidence/logs-boot-excerpt.txt", "budget");
            return CollectedText.skipped("evidence/logs-boot-excerpt.txt", "budget");
        }
        return CollectedText.ok("evidence/logs-boot-excerpt.txt", content);
    }

    public static List<EvidenceStream> collectCrashes(
            Path serverDir,
            SupportComposeOptions options,
            BudgetState budget
    ) throws IOException {
        List<EvidenceStream> out = new ArrayList<>();
        Path crashDir = serverDir.resolve("crash-reports");
        if (!Files.isDirectory(crashDir)) {
            return out;
        }
        List<String> names = new ArrayList<>();
        if (options.crashFiles() != null && !options.crashFiles().isEmpty()) {
            names.addAll(options.crashFiles());
        } else if (options.crashLastN() > 0) {
            try (var stream = Files.list(crashDir)) {
                stream.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".txt"))
                        .sorted((a, b) -> Long.compare(mtime(b), mtime(a)))
                        .limit(options.crashLastN())
                        .map(p -> p.getFileName().toString())
                        .forEach(names::add);
            }
        }
        int limit = options.maxCrashFiles() > 0 ? options.maxCrashFiles() : names.size();
        int attached = 0;
        for (String name : names) {
            if (attached >= limit) {
                break;
            }
            String bare = name.startsWith("crash-reports/") ? name.substring("crash-reports/".length()) : name;
            if (!SupportSafePaths.isSafeBasename(bare)) {
                out.add(EvidenceStream.skipped("evidence/crashes/" + bare, "unsafe_name"));
                continue;
            }
            Path path = SupportSafePaths.resolveBasename(crashDir, bare);
            if (path == null || !Files.isRegularFile(path)) {
                out.add(EvidenceStream.skipped("evidence/crashes/" + bare, "not_found"));
                continue;
            }
            long size = Files.size(path);
            String zipName = "evidence/crashes/" + bare;
            long cap = options.maxCrashBytesEach();
            if (size > cap) {
                // The top of a crash report holds the cause, so the first bytes are kept.
                out.add(new EvidenceStream(zipName + ".truncated.txt", path, cap, true, false, cap, null, true));
                attached++;
                continue;
            }
            if (!budget.canFit(size)) {
                budget.omit(zipName, "budget");
                out.add(EvidenceStream.skipped(zipName, "budget"));
                continue;
            }
            out.add(new EvidenceStream(zipName, path, Long.MAX_VALUE, false, false, size, null, false));
            attached++;
        }
        return out;
    }

    public static List<CollectedFile> collectSpark(
            Path serverDir,
            Path sparkDir,
            SupportComposeOptions options,
            BudgetState budget
    ) throws IOException {
        List<CollectedFile> out = new ArrayList<>();
        if (sparkDir == null || !Files.isDirectory(sparkDir)) {
            return out;
        }
        List<Path> profiles = new ArrayList<>();
        if (options.sparkPaths() != null && !options.sparkPaths().isEmpty()) {
            for (String rel : options.sparkPaths()) {
                Path p = SupportSafePaths.resolveUnder(serverDir, rel);
                if (p != null && Files.isRegularFile(p) && p.getFileName().toString().endsWith(".sparkprofile")) {
                    profiles.add(p);
                }
            }
        } else {
            try (var stream = Files.list(sparkDir)) {
                stream.filter(p -> p.getFileName().toString().endsWith(".sparkprofile"))
                        .sorted((a, b) -> Long.compare(mtime(b), mtime(a)))
                        .forEach(profiles::add);
            }
        }
        StringBuilder listing = new StringBuilder();
        for (Path profile : profiles) {
            long size = Files.size(profile);
            listing.append(profile.getFileName()).append(" (")
                    .append(ForensicsZipUtil.formatSize(size)).append(")\n");
            // Never attach raw .sparkprofile bytes — protobuf cannot be scrubbed for secrets.
            budget.omit("evidence/spark/" + profile.getFileName(), "binary_unredactable");
        }
        if (!listing.isEmpty()) {
            out.add(new CollectedFile("spark-profiles.txt", null, listing.length(), "listing:" + listing));
        }
        return out;
    }

    private static long mtime(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    public static JsonArray omissionsArray(BudgetState budget) {
        JsonArray arr = new JsonArray();
        for (JsonObject o : budget.omissions()) {
            arr.add(o);
        }
        return arr;
    }
}
