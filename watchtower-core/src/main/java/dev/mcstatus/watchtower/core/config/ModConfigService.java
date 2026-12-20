package dev.mcstatus.watchtower.core.config;

import dev.mcstatus.watchtower.core.util.Times;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.IoConsumer;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Sandboxed list/read/save/undo for files under {@code config/}. Pure filesystem — no NeoForge.
 */
public final class ModConfigService {

    public static final int MAX_CONTENT_BYTES = 512 * 1024;
    public static final int MAX_BACKUPS_PER_FILE = 10;
    public static final String CONFIG_ROOT = "config";

    private static final DateTimeFormatter BAK_TS = Times.pattern("yyyyMMdd-HHmmss");
    private static final Pattern SECRET_KEY = Pattern.compile(
            "(?i)(password|token|secret|api[_-]?key|access[_-]?key)\\s*[=:]",
            Pattern.MULTILINE);

    private ModConfigService() {
    }

    public static final class ConflictException extends IOException {
        public ConflictException(String message) {
            super(message);
        }
    }

    public static final class OversizeException extends IOException {
        public OversizeException(String message) {
            super(message);
        }
    }

    /** Normalize and resolve under {@code serverDir/config}. Throws if escape attempted. */
    public static Path resolveConfigFile(Path serverDir, String relativePath) {
        if (serverDir == null) {
            throw new IllegalArgumentException("serverDir required");
        }
        String rel = normalizeRel(relativePath);
        if (!rel.startsWith(CONFIG_ROOT + "/")) {
            throw new IllegalArgumentException("path must be under config/");
        }
        Path configRoot = serverDir.resolve(CONFIG_ROOT).toAbsolutePath().normalize();
        Path target = serverDir.resolve(rel).toAbsolutePath().normalize();
        if (!target.startsWith(configRoot)) {
            throw new IllegalArgumentException("path escapes config/");
        }
        // A link inside config/ can still lead out of it. Compare real paths.
        if (!realPathOrAncestor(target).startsWith(realPathOrAncestor(configRoot))) {
            throw new IllegalArgumentException("path escapes config/");
        }
        return target;
    }

    /** Real path of the file, or of its nearest existing parent with the missing tail added back. */
    private static Path realPathOrAncestor(Path path) {
        Path existing = path;
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            existing = existing.getParent();
        }
        if (existing == null) {
            return path;
        }
        try {
            return existing.toRealPath().resolve(existing.relativize(path)).normalize();
        } catch (IOException e) {
            throw new IllegalArgumentException("path cannot be resolved");
        }
    }

    public static List<JsonObject> list(Path serverDir) throws IOException {
        return list(serverDir, null);
    }

    public static List<JsonObject> list(Path serverDir, Path watchtowerDir) throws IOException {
        List<JsonObject> out = new ArrayList<>();
        Path configRoot = serverDir.resolve(CONFIG_ROOT);
        if (!Files.isDirectory(configRoot)) {
            return out;
        }
        try (Stream<Path> walk = Files.walk(configRoot)) {
            walk.filter(Files::isRegularFile).forEach(p -> {
                String name = p.getFileName().toString();
                if (!isAllowedName(name)) {
                    return;
                }
                try {
                    Path rel = serverDir.toAbsolutePath().normalize().relativize(p.toAbsolutePath().normalize());
                    String pathKey = rel.toString().replace('\\', '/');
                    if (!pathKey.startsWith(CONFIG_ROOT + "/")) {
                        return;
                    }
                    JsonObject row = new JsonObject();
                    row.addProperty("path", pathKey);
                    row.addProperty("size", Files.size(p));
                    row.addProperty("mtime", Files.getLastModifiedTime(p).toInstant().getEpochSecond());
                    row.addProperty("has_backup", watchtowerDir != null && hasBackup(watchtowerDir, pathKey));
                    String peek = peekForSecret(p);
                    row.addProperty("secret_hint", secretHint(peek));
                    out.add(row);
                } catch (IOException ignored) {
                }
            });
        }
        out.sort(Comparator.comparing(o -> o.get("path").getAsString()));
        return out;
    }

    public static JsonObject read(Path serverDir, String relativePath) throws IOException {
        Path file = resolveConfigFile(serverDir, relativePath);
        if (!Files.isRegularFile(file)) {
            throw new IOException("not found: " + normalizeRel(relativePath));
        }
        long size = Files.size(file);
        if (size > MAX_CONTENT_BYTES) {
            throw new OversizeException("file exceeds " + MAX_CONTENT_BYTES + " bytes");
        }
        String content = Files.readString(file, StandardCharsets.UTF_8);
        String pathKey = normalizeRel(relativePath);
        JsonObject out = new JsonObject();
        out.addProperty("path", pathKey);
        out.addProperty("content", content);
        out.addProperty("mtime", Files.getLastModifiedTime(file).toInstant().getEpochSecond());
        out.addProperty("size", size);
        out.addProperty("secret_hint", secretHint(content));
        JsonArray warnings = parseWarnings(pathKey, content);
        String lower = pathKey.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".toml")) {
            TomlFormModel.ParseResult pr = TomlFormModel.parse(content);
            for (String w : pr.warnings()) {
                warnings.add(w);
            }
            if (pr.formOk()) {
                out.addProperty("editor", "form");
                out.add("fields", pr.fields());
            } else {
                out.addProperty("editor", "raw");
            }
        } else {
            out.addProperty("editor", "raw");
        }
        out.add("parse_warnings", warnings);
        return out;
    }

    /**
     * Patch form field values into the existing TOML (layout/comments preserved), then {@link #save}.
     *
     * @throws IllegalArgumentException if the field tree is invalid
     */
    public static JsonObject saveFields(
            Path serverDir,
            Path watchtowerDir,
            String relativePath,
            JsonArray fields,
            long expectedMtimeEpochSec
    ) throws IOException {
        Path file = resolveConfigFile(serverDir, relativePath);
        String original = "";
        if (Files.isRegularFile(file)) {
            original = Files.readString(file, StandardCharsets.UTF_8);
        }
        String content = TomlFormModel.applyValues(original, fields);
        return save(serverDir, watchtowerDir, relativePath, content, expectedMtimeEpochSec);
    }

    public static JsonObject save(
            Path serverDir,
            Path watchtowerDir,
            String relativePath,
            String content,
            long expectedMtimeEpochSec
    ) throws IOException {
        if (content == null) {
            content = "";
        }
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_CONTENT_BYTES) {
            throw new OversizeException("content exceeds " + MAX_CONTENT_BYTES + " bytes");
        }
        Path file = resolveConfigFile(serverDir, relativePath);
        String pathKey = normalizeRel(relativePath);
        final byte[] toWrite = bytes;
        synchronized (lockFor(file)) {
            return saveLocked(watchtowerDir, file, pathKey, toWrite, expectedMtimeEpochSec);
        }
    }

    /** One lock per config file: two Undos, or an Undo and a save, never interleave (R62 final review M10). */
    static Object lockFor(Path file) {
        return dev.mcstatus.watchtower.core.util.WatchtowerPathLocks.lockFor(file);
    }

    private static JsonObject saveLocked(
            Path watchtowerDir, Path file, String pathKey, byte[] bytes, long expectedMtimeEpochSec
    ) throws IOException {
        Files.createDirectories(file.getParent());
        if (Files.isRegularFile(file)) {
            long actual = Files.getLastModifiedTime(file).toInstant().getEpochSecond();
            if (actual != expectedMtimeEpochSec) {
                throw new ConflictException("mtime mismatch: expected " + expectedMtimeEpochSec + " got " + actual);
            }
            String backupPath = writeBackup(watchtowerDir, pathKey, file);
            writeConfig(file, out -> out.write(bytes));
            pruneBackups(watchtowerDir, pathKey);
            return saveResult(pathKey, file, backupPath);
        }
        // new file — no prior mtime; allow create when expected is 0
        if (expectedMtimeEpochSec != 0L) {
            throw new ConflictException("file missing but expected_mtime was " + expectedMtimeEpochSec);
        }
        writeConfig(file, out -> out.write(bytes));
        return saveResult(pathKey, file, null);
    }

    public static JsonObject undo(Path serverDir, Path watchtowerDir, String relativePath) throws IOException {
        String pathKey = normalizeRel(relativePath);
        Path file = resolveConfigFile(serverDir, pathKey);
        synchronized (lockFor(file)) {
            return undoLocked(watchtowerDir, file, pathKey);
        }
    }

    private static JsonObject undoLocked(Path watchtowerDir, Path file, String pathKey) throws IOException {
        Path newest = newestBackup(watchtowerDir, pathKey);
        if (newest == null) {
            throw new IOException("no backup for " + pathKey);
        }
        Files.createDirectories(file.getParent());
        String madeBackup = null;
        if (Files.isRegularFile(file)) {
            // Back up what is there now, so an Undo can itself be undone.
            madeBackup = writeBackup(watchtowerDir, pathKey, file);
        }
        try {
            writeConfig(file, out -> {
                try (var in = Files.newInputStream(newest)) {
                    in.transferTo(out);
                }
            });
        } catch (IOException | RuntimeException failed) {
            // The copy made above would be the newest one, and the next Undo would restore nothing.
            if (madeBackup != null) {
                try {
                    Files.deleteIfExists(Path.of(madeBackup));
                } catch (IOException | RuntimeException ignored) {
                    // The original failure is the one to report.
                }
            }
            throw failed;
        }
        pruneBackups(watchtowerDir, pathKey);
        JsonObject out = new JsonObject();
        out.addProperty("path", pathKey);
        out.addProperty("mtime", Files.getLastModifiedTime(file).toInstant().getEpochSecond());
        out.addProperty("size", Files.size(file));
        out.addProperty("restored_from", newest.toString().replace('\\', '/'));
        return out;
    }

    public static boolean secretHint(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return SECRET_KEY.matcher(text).find();
    }

    /**
     * Writes a config the way an editor would: through a link to the real file, refusing a file the admin made
     * read-only, keeping the file's mode (POSIX), and crash-safe (temp in the real file's folder, then a move).
     */
    private static void writeConfig(Path file, IoConsumer<OutputStream> body) throws IOException {
        Path real = file;
        Set<PosixFilePermission> mode = null;
        if (Files.exists(file)) {
            real = file.toRealPath();
            if (!Files.isWritable(real)) {
                throw new AccessDeniedException(real.toString(), null, "the config file is read-only");
            }
            if (real.getFileSystem().supportedFileAttributeViews().contains("posix") && Files.isRegularFile(real)) {
                mode = Files.getPosixFilePermissions(real);
            }
        }
        SafeFiles.writeStreamKeepingMode(real, body, Durability.SYNC, mode);
    }

    private static JsonObject saveResult(String pathKey, Path file, String backupPath) throws IOException {
        JsonObject out = new JsonObject();
        out.addProperty("path", pathKey);
        out.addProperty("mtime", Files.getLastModifiedTime(file).toInstant().getEpochSecond());
        out.addProperty("size", Files.size(file));
        if (backupPath != null) {
            out.addProperty("backup_path", backupPath);
        }
        return out;
    }

    private static String writeBackup(Path watchtowerDir, String pathKey, Path file) throws IOException {
        if (watchtowerDir == null) {
            throw new IOException("watchtowerDir required for backup");
        }
        return writeBackup(watchtowerDir, pathKey, file, LocalDateTime.now(Times.displayZone()).format(BAK_TS));
    }

    /** The stamp is a parameter so a test can put many backups in one second. */
    static String writeBackup(Path watchtowerDir, String pathKey, Path file, String stamp) throws IOException {
        Path dir = backupDirFor(watchtowerDir, pathKey);
        Files.createDirectories(dir);
        Path bak = dir.resolve(stamp + ".bak");
        int n = 0;
        while (Files.exists(bak)) {
            n++;
            bak = dir.resolve(stamp + "-" + n + ".bak");
        }
        SafeFiles.copy(file, bak);
        return bak.toString().replace('\\', '/');
    }

    private static void pruneBackups(Path watchtowerDir, String pathKey) throws IOException {
        Path dir = backupDirFor(watchtowerDir, pathKey);
        if (!Files.isDirectory(dir)) {
            return;
        }
        List<Path> baks = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".bak")).forEach(baks::add);
        }
        baks.sort(BACKUP_ORDER.reversed());
        for (int i = MAX_BACKUPS_PER_FILE; i < baks.size(); i++) {
            Files.deleteIfExists(baks.get(i));
        }
    }

    private static boolean hasBackup(Path watchtowerDir, String pathKey) {
        try {
            return newestBackup(watchtowerDir, pathKey) != null;
        } catch (IOException e) {
            return false;
        }
    }

    private static Path newestBackup(Path watchtowerDir, String pathKey) throws IOException {
        if (watchtowerDir == null) {
            return null;
        }
        Path dir = backupDirFor(watchtowerDir, pathKey);
        if (!Files.isDirectory(dir)) {
            return null;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(p -> p.getFileName().toString().endsWith(".bak"))
                    .max(BACKUP_ORDER)
                    .orElse(null);
        }
    }

    /** Oldest first: the time stamp, then the same-second counter as a number ("-10" after "-2"). */
    private static final Comparator<Path> BACKUP_ORDER = Comparator
            .comparing((Path p) -> backupStamp(p))
            .thenComparingInt(p -> backupCounter(p))
            .thenComparingLong(p -> backupMtime(p))
            .thenComparing(p -> p.getFileName().toString());

    private static long backupMtime(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    private static String backupName(Path p) {
        String n = p.getFileName().toString();
        return n.endsWith(".bak") ? n.substring(0, n.length() - 4) : n;
    }

    private static String backupStamp(Path p) {
        String n = backupName(p);
        return n.length() > 15 ? n.substring(0, 15) : n;
    }

    private static int backupCounter(Path p) {
        String n = backupName(p);
        if (n.length() > 16 && n.charAt(15) == '-') {
            try {
                return Integer.parseInt(n.substring(16));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    static Path backupDirFor(Path watchtowerDir, String pathKey) {
        String safe = pathKey.replace("/", "__").replace("\\", "__");
        return watchtowerDir.resolve("config-backups").resolve(safe);
    }

    private static String normalizeRel(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("path required");
        }
        String rel = relativePath.trim().replace('\\', '/');
        while (rel.startsWith("./")) {
            rel = rel.substring(2);
        }
        if (rel.startsWith("/") || rel.contains("..")) {
            throw new IllegalArgumentException("invalid path");
        }
        return rel;
    }

    private static boolean isAllowedName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".tmp") || lower.endsWith(".bak") || name.endsWith("~")) {
            return false;
        }
        return lower.endsWith(".toml")
                || lower.endsWith(".json")
                || lower.endsWith(".properties")
                || lower.endsWith(".cfg")
                || lower.endsWith(".txt");
    }

    private static String peekForSecret(Path file) {
        try {
            if (Files.size(file) > 64_000) {
                byte[] buf = Files.readAllBytes(file);
                int n = Math.min(buf.length, 8_192);
                return new String(buf, 0, n, StandardCharsets.UTF_8);
            }
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static JsonArray parseWarnings(String pathKey, String content) {
        JsonArray warnings = new JsonArray();
        String lower = pathKey.toLowerCase(Locale.ROOT);
        try {
            if (lower.endsWith(".json")) {
                JsonParser.parseString(content);
            } else if (lower.endsWith(".properties")) {
                Properties props = new Properties();
                props.load(new java.io.StringReader(content));
            } else if (lower.endsWith(".toml")) {
                if (content.indexOf('\0') >= 0) {
                    warnings.add("TOML contains NUL bytes");
                }
                long quotes = content.chars().filter(c -> c == '"').count();
                if (quotes % 2 != 0) {
                    warnings.add("Unbalanced double quotes (possible TOML parse issue)");
                }
            }
        } catch (Exception e) {
            warnings.add("Parse warning: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
        return warnings;
    }
}
