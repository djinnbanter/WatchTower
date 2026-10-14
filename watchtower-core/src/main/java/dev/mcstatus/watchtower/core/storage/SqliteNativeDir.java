package dev.mcstatus.watchtower.core.storage;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * Prepares the private folder the SQLite driver unpacks its native library into, and removes
 * leftovers from earlier runs. Never throws.
 */
public final class SqliteNativeDir {

    // The driver writes names like sqlite-3.46.1.3-<uuid>-sqlitejdbc.dll, plus a .lck beside each.
    private static final Pattern STALE_NATIVE = Pattern.compile(
            "sqlite-.*-(sqlitejdbc\\.dll|libsqlitejdbc\\.(so|dylib|jnilib))(\\.lck)?");
    private static final Pattern DRIVER_JAR = Pattern.compile("sqlite-jdbc-.*\\.jar");

    private static final Pattern PART_FILE = Pattern.compile("sqlite-jdbc-.*\\.part");

    private SqliteNativeDir() {
    }

    public static void prepare(Path nativeDir, String currentLibJarName) {
        Path lib = nativeDir.resolve("lib");
        try {
            Files.createDirectories(nativeDir);
            Files.createDirectories(lib);
        } catch (IOException ignored) {
            // carry on and clean whatever exists
        }
        System.setProperty("org.sqlite.tmpdir", nativeDir.toAbsolutePath().toString());
        deleteMatching(nativeDir, STALE_NATIVE, null);
        deleteMatching(lib, DRIVER_JAR, currentLibJarName);
        // a process killed mid-unpack leaves its temp file behind
        deleteMatching(lib, PART_FILE, null);
    }

    private static void deleteMatching(Path folder, Pattern pattern, String keepName) {
        if (!Files.isDirectory(folder)) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder)) {
            for (Path p : stream) {
                String name = p.getFileName().toString();
                if (!Files.isRegularFile(p) || !pattern.matcher(name).matches() || name.equals(keepName)) {
                    continue;
                }
                try {
                    Files.delete(p);
                } catch (IOException | RuntimeException ignored) {
                    // in use or locked: skip silently
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // unreadable folder: nothing to clean
        }
    }
}
