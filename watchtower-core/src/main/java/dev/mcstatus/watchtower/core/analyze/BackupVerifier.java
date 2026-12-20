package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Light backup integrity checks (1.1.20). Lists archive/folder entries; does not extract.
 */
public final class BackupVerifier {

    public static final String STATUS_VERIFIED = "verified";
    public static final String STATUS_SUSPICIOUS = "suspicious";
    public static final String STATUS_BROKEN = "broken";
    public static final String STATUS_NOT_CHECKED = "not_checked";
    public static final String STATUS_PENDING = "pending";

    /** How often the stop check runs while listing: the first entry, then every 1024th. */
    private static final int STOP_CHECK_MASK = 1023;
    /** While skipping an entry's data, the stop check runs about every this many bytes. */
    private static final long SKIP_CHECK_BYTES = 1L << 20;

    private BackupVerifier() {
    }

    /** Thrown when a check is stopped (interrupt or a stopped world). Nothing is written for a stopped check. */
    public static final class VerifyStoppedException extends RuntimeException {
        public VerifyStoppedException() {
            super("backup check stopped");
        }
    }

    /** Light verify: open archive/folder; never extracts. Stops on interrupt. */
    public static JsonObject lightVerify(Path backupPath) {
        return lightVerify(backupPath, BackupVerifier::interrupted);
    }

    private static boolean interrupted() {
        return Thread.currentThread().isInterrupted();
    }

    /**
     * Light verify with no file or time limit. Every entry is listed. {@code stop} is asked while listing; when it
     * says true, or the thread is interrupted, this throws {@link VerifyStoppedException} and reports no status.
     */
    public static JsonObject lightVerify(Path backupPath, BooleanSupplier stop) {
        return lightVerify(backupPath, stop, null);
    }

    /** Where a check is, for the page: memory only, never stored with the verdict. */
    public interface Progress {
        /** opening, listing, done (queued is the scheduler's own step). */
        void step(String step);

        /** Files counted so far. It only goes up. */
        void filesSeen(long n);
    }

    /** As above, telling {@code progress} (may be null) the step and how many files are counted. */
    public static JsonObject lightVerify(Path backupPath, BooleanSupplier stop, Progress progress) {
        JsonObject verdict = lightVerifyInner(backupPath, stop, progress);
        if (progress != null) {
            progress.step("done");
        }
        return verdict;
    }

    private static void tick(int index, BooleanSupplier stop, Progress progress, int counted) {
        stopCheck(index, stop);
        if (progress != null && (index & STOP_CHECK_MASK) == 0) {
            progress.filesSeen(counted);
        }
    }

    private static JsonObject lightVerifyInner(Path backupPath, BooleanSupplier stop, Progress progress) {
        if (progress != null) {
            progress.step("opening");
        }
        BooleanSupplier stopNow = () -> interrupted() || (stop != null && stop.getAsBoolean());
        List<String> findings = new ArrayList<>();
        if (backupPath == null) {
            return result(STATUS_BROKEN, findings("missing_path"));
        }
        Path path = backupPath.toAbsolutePath().normalize();
        if (!Files.exists(path)) {
            return result(STATUS_BROKEN, findings("missing_path"));
        }

        try {
            if (Files.isDirectory(path)) {
                long[] bytes = {0L};
                List<String> names = listFolderNames(path, stopNow, bytes, progress);
                return withCount(classifyNames(names, findings, true), names.size(), bytes[0]);
            }
            if (!Files.isRegularFile(path)) {
                findings.add("not_a_file");
                return result(STATUS_BROKEN, findings);
            }

            String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
            if (name.endsWith(".zip")) {
                List<String> names = listZipNames(path, stopNow, progress);
                return withCount(classifyNames(names, findings, true), names.size(), Files.size(path));
            }
            if (name.endsWith(".tar.gz") || name.endsWith(".tgz")) {
                List<String> names = listTarGzNames(path, stopNow, progress);
                return withCount(classifyNames(names, findings, true), names.size(), Files.size(path));
            }
            // .7z, bare .tar, etc.
            findings.add("unsupported_format");
            return result(STATUS_NOT_CHECKED, findings);
        } catch (VerifyStoppedException e) {
            throw e;
        } catch (IOException e) {
            findings.add("truncated_or_unreadable");
            return result(STATUS_BROKEN, findings);
        } catch (RuntimeException e) {
            findings.add("truncated_or_unreadable");
            return result(STATUS_BROKEN, findings);
        }
    }

    /**
     * First-sight count (R29): {@code {fileCount, sizeBytes}}, or null when the backup cannot be counted cheaply
     * (a tar.gz, another format, or a missing path). A zip's count comes from its central directory, so no entry is
     * opened. A folder is walked by name and attributes only: no file is read and no link is followed. A stop
     * (interrupt or {@code stop}) throws {@link VerifyStoppedException}.
     */
    public static long[] countFiles(Path backupPath, BooleanSupplier stop) {
        if (backupPath == null) {
            return null;
        }
        BooleanSupplier stopNow = () -> interrupted() || (stop != null && stop.getAsBoolean());
        Path path = backupPath.toAbsolutePath().normalize();
        try {
            if (Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                return countFolder(path, stopNow);
            }
            if (!Files.isRegularFile(path)) {
                return null;
            }
            if (path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip")) {
                try (ZipFile zf = new ZipFile(path.toFile())) {
                    return new long[]{zf.size(), Files.size(path)};
                }
            }
            return null;
        } catch (VerifyStoppedException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static long[] countFolder(Path root, BooleanSupplier stop) throws IOException {
        long[] total = {0L, 0L};
        int[] seen = {0};
        Files.walkFileTree(root, new java.nio.file.SimpleFileVisitor<>() {
            @Override
            public java.nio.file.FileVisitResult preVisitDirectory(Path dir, java.nio.file.attribute.BasicFileAttributes a) {
                stopCheck(seen[0]++, stop);
                // A link or junction is not followed.
                return a.isSymbolicLink() || a.isOther()
                        ? java.nio.file.FileVisitResult.SKIP_SUBTREE : java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes a) {
                stopCheck(seen[0]++, stop);
                if (a.isRegularFile()) {
                    total[0]++;
                    total[1] += a.size();
                }
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFileFailed(Path file, IOException e) {
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
        return total;
    }

    /**
     * The first-sight count rides on the check's own listing (R29): no second walk or open. The writer moves
     * {@code file_count} and {@code size_bytes} from the result onto the backup row.
     */
    private static JsonObject withCount(JsonObject result, long fileCount, long sizeBytes) {
        result.addProperty("file_count", fileCount);
        result.addProperty("size_bytes", sizeBytes);
        return result;
    }

    /** Classify already-listed entry names (also used after test-restore extract). */
    public static JsonObject classifyNames(List<String> names, List<String> findings, boolean archiveOpened) {
        if (findings == null) {
            findings = new ArrayList<>();
        }
        if (archiveOpened) {
            findings.add("archive_ok");
        }
        boolean hasLevel = false;
        boolean hasRegion = false;
        if (names != null) {
            for (String raw : names) {
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                String n = raw.replace('\\', '/');
                String base = n.substring(n.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
                if ("level.dat".equals(base) || "level.dat_old".equals(base)) {
                    hasLevel = true;
                }
                if (n.toLowerCase(Locale.ROOT).contains("/region/") && base.endsWith(".mca")) {
                    hasRegion = true;
                }
                // also allow region at root of a dim folder without leading slash quirks
                if (n.toLowerCase(Locale.ROOT).contains("region/") && base.endsWith(".mca")) {
                    hasRegion = true;
                }
            }
        }
        if (!hasLevel) {
            findings.add("missing:level.dat");
            return result(STATUS_SUSPICIOUS, findings);
        }
        if (!hasRegion) {
            findings.add("missing:region_mca");
            return result(STATUS_SUSPICIOUS, findings);
        }
        findings.add("has_level.dat");
        findings.add("has_region_mca");
        return result(STATUS_VERIFIED, findings);
    }

    static List<String> listZipNames(Path zip, BooleanSupplier stop) throws IOException {
        return listZipNames(zip, stop, null);
    }

    static List<String> listZipNames(Path zip, BooleanSupplier stop, Progress progress) throws IOException {
        List<String> names = new ArrayList<>();
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            if (progress != null) {
                progress.step("listing");
            }
            Enumeration<? extends ZipEntry> en = zf.entries();
            int seen = 0;
            while (en.hasMoreElements()) {
                tick(seen++, stop, progress, names.size());
                ZipEntry e = en.nextElement();
                if (e != null && e.getName() != null) {
                    names.add(e.getName());
                }
            }
        }
        if (progress != null) {
            progress.filesSeen(names.size());
        }
        return names;
    }

    static List<String> listFolderNames(Path root, BooleanSupplier stop) throws IOException {
        return listFolderNames(root, stop, new long[1]);
    }

    /** As above; {@code bytesOut[0]} gets the total size of the listed files, read from attributes only. */
    static List<String> listFolderNames(Path root, BooleanSupplier stop, long[] bytesOut) throws IOException {
        return listFolderNames(root, stop, bytesOut, null);
    }

    static List<String> listFolderNames(Path root, BooleanSupplier stop, long[] bytesOut, Progress progress)
            throws IOException {
        List<String> names = new ArrayList<>();
        int[] seen = {0};
        if (progress != null) {
            progress.step("listing");
        }
        try (var stream = Files.walk(root)) {
            stream.forEach(p -> {
                tick(seen[0]++, stop, progress, names.size());
                if (Files.isRegularFile(p)) {
                    names.add(root.relativize(p).toString().replace('\\', '/'));
                    try {
                        bytesOut[0] += Files.size(p);
                    } catch (IOException ignored) {
                        // A file that vanished mid-walk adds nothing.
                    }
                }
            });
        }
        if (progress != null) {
            progress.filesSeen(names.size());
        }
        return names;
    }

    /**
     * Minimal ustar name listing from gzip+tar (no external deps).
     */
    static List<String> listTarGzNames(Path tarGz) throws IOException {
        return listTarGzNames(tarGz, BackupVerifier::interrupted);
    }

    static List<String> listTarGzNames(Path tarGz, BooleanSupplier stop) throws IOException {
        return listTarGzNames(tarGz, stop, null);
    }

    static List<String> listTarGzNames(Path tarGz, BooleanSupplier stop, Progress progress) throws IOException {
        List<String> names = new ArrayList<>();
        try (InputStream raw = Files.newInputStream(tarGz);
             BufferedInputStream bis = new BufferedInputStream(raw);
             GZIPInputStream gis = new GZIPInputStream(bis)) {
            if (progress != null) {
                progress.step("listing");
            }
            byte[] header = new byte[512];
            int seen = 0;
            while (true) {
                tick(seen++, stop, progress, names.size());
                int read = readFully(gis, header);
                if (read < 512) {
                    break;
                }
                if (isAllZero(header)) {
                    break;
                }
                String entryName = readTarName(header);
                long size = parseOctal(header, 124, 12);
                if (!entryName.isEmpty()) {
                    names.add(entryName);
                }
                long skip = ((size + 511) / 512) * 512;
                skipFully(gis, skip, stop);
            }
        }
        if (progress != null) {
            progress.filesSeen(names.size());
        }
        return names;
    }

    private static void stopCheck(int index, BooleanSupplier stop) {
        if ((index & STOP_CHECK_MASK) == 0 && stop.getAsBoolean()) {
            throw new VerifyStoppedException();
        }
    }

    private static String readTarName(byte[] header) {
        // ustar prefix at 345 (155) + name at 0 (100)
        String name = nullTerminated(header, 0, 100);
        String prefix = nullTerminated(header, 345, 155);
        if (!prefix.isEmpty()) {
            return prefix + "/" + name;
        }
        return name;
    }

    private static String nullTerminated(byte[] buf, int off, int len) {
        int end = off;
        int max = Math.min(buf.length, off + len);
        while (end < max && buf[end] != 0) {
            end++;
        }
        return new String(buf, off, end - off, StandardCharsets.UTF_8).trim();
    }

    private static long parseOctal(byte[] buf, int off, int len) {
        String s = nullTerminated(buf, off, len).replaceAll("[^0-7]", "");
        if (s.isEmpty()) {
            return 0;
        }
        try {
            return Long.parseLong(s, 8);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) {
                return off;
            }
            off += n;
        }
        return off;
    }

    private static void skipFully(InputStream in, long n, BooleanSupplier stop) throws IOException {
        long left = n;
        long sinceCheck = 0;
        while (left > 0) {
            long skipped = in.skip(left);
            if (skipped <= 0) {
                if (in.read() < 0) {
                    break;
                }
                skipped = 1;
            }
            left -= skipped;
            sinceCheck += skipped;
            if (sinceCheck >= SKIP_CHECK_BYTES) {
                sinceCheck = 0;
                if (stop.getAsBoolean()) {
                    throw new VerifyStoppedException();
                }
            }
        }
    }

    private static boolean isAllZero(byte[] buf) {
        for (byte b : buf) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    private static List<String> findings(String one) {
        List<String> f = new ArrayList<>();
        f.add(one);
        return f;
    }

    private static JsonObject result(String status, List<String> findings) {
        JsonObject out = new JsonObject();
        out.addProperty("status", status);
        out.addProperty("checked_at", Instant.now().toString());
        out.addProperty("mode", "light");
        JsonArray arr = new JsonArray();
        if (findings != null) {
            for (String f : findings) {
                if (f != null && !f.isBlank()) {
                    arr.add(f);
                }
            }
        }
        out.add("findings", arr);
        return out;
    }
}
