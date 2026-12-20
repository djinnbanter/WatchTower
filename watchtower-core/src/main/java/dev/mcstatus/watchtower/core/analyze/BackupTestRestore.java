package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.IntConsumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Sandboxed test-restore extract under {@code watchtower/restore-verify/<id>/} (1.1.20).
 */
public final class BackupTestRestore {

    public static final double DISK_SAFETY_FACTOR = 1.5;
    public static final String STATE_KEY = "backup_test_restore";

    private BackupTestRestore() {
    }

    public static Path restoreRoot(Path serverDir) {
        return WatchtowerFiles.restoreVerifyDir(serverDir.toAbsolutePath().normalize());
    }

    public static Path sandboxForId(Path serverDir, String id) {
        String safe = sanitizeId(id);
        return restoreRoot(serverDir).resolve(safe).normalize();
    }

    public static String sanitizeId(String id) {
        if (id == null || id.isBlank()) {
            return UUID.randomUUID().toString().replace("-", "");
        }
        String s = id.trim().replaceAll("[^a-zA-Z0-9._-]", "_");
        return s.isEmpty() ? UUID.randomUUID().toString().replace("-", "") : s;
    }

    public static boolean isInsideRestoreRoot(Path serverDir, Path candidate) {
        if (serverDir == null || candidate == null) {
            return false;
        }
        Path root = restoreRoot(serverDir);
        Path abs = candidate.toAbsolutePath().normalize();
        return abs.startsWith(root);
    }

    public static void assertEnoughDisk(Path destParent, long archiveBytes) throws IOException {
        assertEnoughDisk(destParent, archiveBytes, null);
    }

    /** {@code freeBytes} supplies usable disk space; null reads the real disk. */
    public static void assertEnoughDisk(Path destParent, long archiveBytes,
                                        java.util.function.LongSupplier freeBytes) throws IOException {
        long need = (long) Math.ceil(archiveBytes * DISK_SAFETY_FACTOR);
        long free = freeBytes != null ? freeBytes.getAsLong() : usableSpace(destParent);
        if (free < need) {
            throw new IOException("insufficient_disk");
        }
    }

    /** Spare room that must stay free after unpacking. */
    static final long RESERVE_BYTES = 1024L * 1024 * 1024;
    /** A run still "running" after this long is treated as dead. */
    static final long STALE_SECONDS = 6L * 3600;
    static final String INTERRUPTED_MESSAGE = "The server stopped during the test restore.";

    /**
     * Extract archive into sandbox. Returns light-verify result of extracted tree.
     */
    public static JsonObject extract(Path archive, Path destDir, IntConsumer progressPct) throws IOException {
        return extract(archive, destDir, progressPct, null);
    }

    /**
     * {@code freeBytes} supplies usable disk space; null reads the real disk. Entry names and
     * declared sizes are checked before any byte is written.
     */
    public static JsonObject extract(Path archive, Path destDir, IntConsumer progressPct,
                                     java.util.function.LongSupplier freeBytes) throws IOException {
        return extract(archive, destDir, progressPct, freeBytes, null);
    }

    /** Where a test restore is: the steps the owner sees, and the space it needs. Read-only reporting. */
    public interface StepListener {
        /** checking_space, unpacking, reading_world, done. */
        void step(String step);

        /** The size the unpacked files add up to (the prescan total) and the free space at that moment. */
        void space(long neededBytes, long freeBytes);
    }

    /** The sandbox folder as the owner sees it: relative to the watchtower/ folder, never an absolute path. */
    public static String sandboxRelative(Path serverDir, String id) {
        Path base = WatchtowerFiles.root(serverDir.toAbsolutePath().normalize());
        return base.relativize(sandboxForId(serverDir, id)).toString().replace('\\', '/');
    }

    /** As above, telling {@code listener} (may be null) which step the check is on. */
    public static JsonObject extract(Path archive, Path destDir, IntConsumer progressPct,
                                     java.util.function.LongSupplier freeBytes,
                                     StepListener listener) throws IOException {
        if (listener != null) {
            listener.step("checking_space");
        }
        if (archive == null || !Files.isRegularFile(archive)) {
            throw new IOException("archive_missing");
        }
        if (destDir == null) {
            throw new IOException("dest_missing");
        }
        Path dest = destDir.toAbsolutePath().normalize();
        assertEnoughDisk(dest, Files.size(archive), freeBytes);

        String name = archive.getFileName().toString().toLowerCase(Locale.ROOT);
        boolean zip = name.endsWith(".zip");
        boolean tar = name.endsWith(".tar.gz") || name.endsWith(".tgz");
        if (!zip && !tar) {
            throw new IOException("unsupported_format");
        }
        long declared;
        try {
            declared = zip ? prescanZip(archive, dest) : prescanTarGz(archive, dest);
        } catch (ArithmeticException e) {
            throw new IOException("tar_header_invalid");
        }
        long free = freeBytes != null ? freeBytes.getAsLong() : usableSpace(dest);
        if (listener != null) {
            listener.space(declared, free);
        }
        if (declared > free - RESERVE_BYTES) {
            throw new IOException("insufficient_disk");
        }

        boolean created = !Files.exists(dest);
        if (listener != null) {
            listener.step("unpacking");
        }
        try {
            Files.createDirectories(dest);
            if (zip) {
                extractZip(archive, dest, progressPct);
            } else {
                extractTarGz(archive, dest, progressPct);
            }
        } catch (IOException | RuntimeException e) {
            if (created) {
                int left = removeTree(dest);
                if (left > 0) {
                    // No result object exists on this path; the count rides on the error.
                    e.addSuppressed(new IOException("cleanup_failed: " + left));
                }
            }
            throw e;
        }
        if (progressPct != null) {
            progressPct.accept(100);
        }
        if (listener != null) {
            listener.step("reading_world");
        }
        List<String> names = new ArrayList<>();
        try (var walk = Files.walk(dest)) {
            walk.filter(Files::isRegularFile).forEach(p ->
                    names.add(dest.relativize(p).toString().replace('\\', '/')));
        }
        JsonObject verdict = BackupVerifier.classifyNames(names, new ArrayList<>(), true);
        if (listener != null) {
            listener.step("done");
        }
        return verdict;
    }

    /**
     * A job still "running" with no worker, or running for more than 6 hours, becomes
     * "interrupted". Other jobs come back unchanged.
     */
    public static JsonObject interruptIfStale(JsonObject job, boolean workerActive, java.time.Instant now) {
        if (job == null || !job.has("status") || !"running".equalsIgnoreCase(job.get("status").getAsString())) {
            return job;
        }
        boolean stale = !workerActive;
        if (!stale && job.has("started_at")) {
            try {
                java.time.Instant started = java.time.Instant.parse(job.get("started_at").getAsString());
                stale = started.plusSeconds(STALE_SECONDS).isBefore(now);
            } catch (RuntimeException ignored) {
                stale = true;
            }
        }
        if (!stale) {
            return job;
        }
        JsonObject out = job.deepCopy();
        out.addProperty("status", "interrupted");
        out.addProperty("error", INTERRUPTED_MESSAGE);
        out.addProperty("finished_at", now.toString());
        return out;
    }

    private static long usableSpace(Path dest) throws IOException {
        Path probe = dest;
        while (probe != null && !Files.exists(probe)) {
            probe = probe.getParent();
        }
        if (probe == null) {
            throw new IOException("disk_check_failed");
        }
        return Files.getFileStore(probe).getUsableSpace();
    }

    /** Deletes the tree and returns how many paths could not be deleted. */
    private static int removeTree(Path dir) {
        if (!Files.exists(dir)) {
            return 0;
        }
        int[] failed = {0};
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    failed[0]++;
                }
            });
        } catch (IOException | java.io.UncheckedIOException e) {
            failed[0]++;
        }
        return failed[0];
    }

    private static long prescanZip(Path archive, Path dest) throws IOException {
        long sum = 0;
        try (ZipFile zf = new ZipFile(archive.toFile())) {
            var entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                resolveZipSlip(dest, e.getName());
                if (!e.isDirectory() && e.getSize() > 0) {
                    sum = Math.addExact(sum, e.getSize());
                }
            }
        }
        return sum;
    }

    private static long prescanTarGz(Path archive, Path dest) throws IOException {
        long sum = 0;
        try (InputStream raw = Files.newInputStream(archive);
             GZIPInputStream gis = new GZIPInputStream(new BufferedInputStream(raw))) {
            byte[] header = new byte[512];
            LongNameState names = new LongNameState();
            while (true) {
                int n = readFully(gis, header);
                if (n < 512 || isAllZero(header)) {
                    break;
                }
                char type = (char) header[156];
                long headerSize = parseOctal(header, 124, 12);
                if (LongNameState.isHeaderType(type)) {
                    names.accept(type, readHeaderBody(gis, headerSize));
                    continue;
                }
                LongNameState.Next next = names.next(readTarName(header), headerSize);
                String entryName = next.name();
                long entrySize = next.size();
                if (!entryName.isEmpty()) {
                    resolveZipSlip(dest, entryName);
                    if (type != '5') {
                        sum = Math.addExact(sum, entrySize);
                    }
                }
                skipFully(gis, entrySize + (512 - (entrySize % 512)) % 512);
            }
        }
        return sum;
    }

    /** Deletes the sandbox and returns how many paths could not be deleted. */
    public static int deleteSandbox(Path serverDir, String id) throws IOException {
        Path dir = sandboxForId(serverDir, id);
        if (!isInsideRestoreRoot(serverDir, dir)) {
            throw new IOException("path_escape");
        }
        return removeTree(dir);
    }

    public static JsonObject newJob(String id, String path, String dest) {
        return newJob(id, path, dest, null, null);
    }

    /**
     * A new job at the first step. {@code by} is the account that started it (null for none). {@code sandbox} is
     * the scratch folder relative to the watchtower/ folder, never an absolute path.
     */
    public static JsonObject newJob(String id, String path, String dest, String by, String sandbox) {
        JsonObject job = new JsonObject();
        if (by != null && !by.isBlank()) {
            job.addProperty("by", by);
        }
        if (sandbox != null && !sandbox.isBlank()) {
            job.addProperty("sandbox", sandbox);
        }
        job.addProperty("step", "checking_space");
        job.addProperty("id", id);
        job.addProperty("path", path);
        job.addProperty("dest", dest);
        job.addProperty("status", "running");
        job.addProperty("progress_pct", 0);
        job.addProperty("started_at", java.time.Instant.now().toString());
        return job;
    }

    private static void extractZip(Path archive, Path dest, IntConsumer progressPct) throws IOException {
        long size = Math.max(1, Files.size(archive));
        long copied = 0;
        try (ZipFile zf = new ZipFile(archive.toFile())) {
            var entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                Path out = resolveZipSlip(dest, entry.getName());
                if (entry.isDirectory()) {
                    Files.createDirectories(out);
                    continue;
                }
                Files.createDirectories(out.getParent());
                long declared = entry.getSize();
                try (InputStream in = zf.getInputStream(entry);
                     OutputStream os = Files.newOutputStream(out)) {
                    byte[] buf = new byte[8192];
                    long written = 0;
                    int r;
                    while ((r = in.read(buf)) > 0) {
                        written += r;
                        if (declared >= 0 && written > declared) {
                            throw new IOException("size_mismatch");
                        }
                        os.write(buf, 0, r);
                    }
                }
                copied += entry.getCompressedSize() > 0 ? entry.getCompressedSize() : 1024;
                if (progressPct != null) {
                    progressPct.accept((int) Math.min(99, (copied * 100) / size));
                }
            }
        }
    }

    private static void extractTarGz(Path archive, Path dest, IntConsumer progressPct) throws IOException {
        long size = Math.max(1, Files.size(archive));
        try (CountingInputStream raw = new CountingInputStream(Files.newInputStream(archive));
             BufferedInputStream bis = new BufferedInputStream(raw);
             GZIPInputStream gis = new GZIPInputStream(bis)) {
            byte[] header = new byte[512];
            LongNameState names = new LongNameState();
            while (true) {
                int n = readFully(gis, header);
                if (n < 512) {
                    break;
                }
                if (isAllZero(header)) {
                    break;
                }
                char type = (char) header[156];
                long headerSize = parseOctal(header, 124, 12);
                if (LongNameState.isHeaderType(type)) {
                    names.accept(type, readHeaderBody(gis, headerSize));
                    continue;
                }
                LongNameState.Next next = names.next(readTarName(header), headerSize);
                String entryName = next.name();
                long entrySize = next.size();
                if (!entryName.isEmpty() && type != '5') {
                    Path out = resolveZipSlip(dest, entryName);
                    Files.createDirectories(out.getParent());
                    try (OutputStream os = Files.newOutputStream(out)) {
                        copyLimited(gis, os, entrySize);
                    }
                } else {
                    skipFully(gis, entrySize);
                }
                long pad = (512 - (entrySize % 512)) % 512;
                skipFully(gis, pad);
                if (progressPct != null) {
                    // Place in the compressed file, so a long unpack moves the bar the whole way.
                    progressPct.accept((int) Math.min(99, (raw.count() * 100) / size));
                }
            }
        }
    }

    /** Counts the bytes taken from the archive file itself (the compressed size), under the gzip stream. */
    private static final class CountingInputStream extends java.io.FilterInputStream {
        private long count;

        CountingInputStream(InputStream in) {
            super(in);
        }

        long count() {
            return count;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                count++;
            }
            return b;
        }

        @Override
        public int read(byte[] buf, int off, int len) throws IOException {
            int n = super.read(buf, off, len);
            if (n > 0) {
                count += n;
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long k = super.skip(n);
            if (k > 0) {
                count += k;
            }
            return k;
        }
    }

    static Path resolveZipSlip(Path destRoot, String entryName) throws IOException {
        if (entryName == null || entryName.isBlank()) {
            throw new IOException("zip_slip");
        }
        String cleaned = entryName.replace('\\', '/');
        if (cleaned.startsWith("/")) {
            throw new IOException("zip_slip");
        }
        Path out = destRoot.resolve(cleaned).normalize();
        if (!out.startsWith(destRoot)) {
            throw new IOException("zip_slip");
        }
        return out;
    }

    /** Largest entry size a PAX header may claim (1 PiB). Anything above is a crafted archive. */
    private static final long MAX_ENTRY_SIZE = 1L << 50;

    /** Biggest long-name or PAX header body read into memory. A real one is a few hundred bytes. */
    private static final int MAX_HEADER_BODY = 1024 * 1024;

    /** Reads the body of an L, K, x or g header entry and its padding. */
    private static byte[] readHeaderBody(InputStream in, long size) throws IOException {
        if (size < 0 || size > MAX_HEADER_BODY) {
            throw new IOException("tar_header_too_big");
        }
        byte[] body = new byte[(int) size];
        if (readFully(in, body) < size) {
            throw new IOException("tar_truncated");
        }
        skipFully(in, (512 - (size % 512)) % 512);
        return body;
    }

    /**
     * The names a GNU or PAX header gives the entry after it. L is a long name, K a long link
     * target, x a PAX record set for the next entry, g a PAX record set for the rest of the archive.
     * The prescan and the extract both run every header through this, so they see the same names.
     */
    static final class LongNameState {
        record Next(String name, long size) { }

        private String longName;
        private String paxPath;
        private Long paxSize;

        static boolean isHeaderType(char type) {
            return type == 'L' || type == 'K' || type == 'x' || type == 'g';
        }

        void accept(char type, byte[] body) throws IOException {
            switch (type) {
                case 'L' -> longName = cString(body);
                case 'x' -> readPax(body);
                // K (long link target) names no file we extract. g (global PAX) would put every later
                // entry on one path, so it is read past and ignored.
                default -> { }
            }
        }

        /** The real name and size of the entry whose own header says headerName and headerSize. Clears what was pending. */
        Next next(String headerName, long headerSize) {
            String name = longName != null ? longName : paxPath != null ? paxPath : headerName;
            long size = paxSize != null ? paxSize : headerSize;
            longName = null;
            paxPath = null;
            paxSize = null;
            return new Next(name, size);
        }

        private static String cString(byte[] body) {
            int end = 0;
            while (end < body.length && body[end] != 0) {
                end++;
            }
            return new String(body, 0, end, StandardCharsets.UTF_8);
        }

        /** PAX records are "length key=value" plus a newline, the length counting the whole record. */
        private void readPax(byte[] body) throws IOException {
            int pos = 0;
            while (pos < body.length) {
                int space = pos;
                while (space < body.length && body[space] != ' ') {
                    space++;
                }
                int len;
                try {
                    len = Integer.parseInt(new String(body, pos, space - pos, StandardCharsets.US_ASCII));
                } catch (NumberFormatException e) {
                    return;
                }
                if (len <= space - pos + 1 || pos + len > body.length) {
                    return;
                }
                String record = new String(body, space + 1, pos + len - space - 1, StandardCharsets.UTF_8);
                if (record.endsWith("\n")) {
                    record = record.substring(0, record.length() - 1);
                }
                int eq = record.indexOf('=');
                if (eq > 0) {
                    String key = record.substring(0, eq);
                    String value = record.substring(eq + 1);
                    if (key.equals("path")) {
                        if (value.indexOf(0) >= 0) {
                            throw new IOException("tar_header_invalid");
                        }
                        paxPath = value;
                    } else if (key.equals("size")) {
                        long parsed;
                        try {
                            parsed = Long.parseLong(value);
                        } catch (NumberFormatException ignored) {
                            // keep the header size
                            parsed = -2;
                        }
                        if (parsed == -2) {
                            // not a number: keep the header size
                        } else if (parsed < 0 || parsed > MAX_ENTRY_SIZE) {
                            throw new IOException("tar_header_invalid");
                        } else {
                            paxSize = parsed;
                        }
                    }
                }
                pos += len;
            }
        }
    }

    private static String readTarName(byte[] header) {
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

    private static void copyLimited(InputStream in, OutputStream out, long n) throws IOException {
        byte[] buf = new byte[8192];
        long left = n;
        while (left > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (r < 0) {
                break;
            }
            out.write(buf, 0, r);
            left -= r;
        }
    }

    private static void skipFully(InputStream in, long n) throws IOException {
        long left = n;
        while (left > 0) {
            long skipped = in.skip(left);
            if (skipped <= 0) {
                if (in.read() < 0) {
                    break;
                }
                left--;
            } else {
                left -= skipped;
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
}
