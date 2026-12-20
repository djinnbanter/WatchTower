package dev.mcstatus.watchtower.core.collect;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Optional bytecode scan: counts client class references inside mod jars.
 */
public final class ModJarSideScanner {

    public record ScanResult(int clientClasses, int totalClasses, double clientRatio) {
    }

    /** Most jar entries looked at for the content check. Names only; nothing is unpacked. */
    static final int MAX_CONTENT_ENTRIES = 20_000;

    private static final java.util.regex.Pattern CONTENT_ENTRY = java.util.regex.Pattern.compile(
            "^(?:assets/[^/]+/(?:blockstates|models/block|models/item)/.+\\.json"
                    + "|data/[^/]+/loot_tables?/blocks/.+\\.json)$");

    /** True when an entry name is a block or item resource: blockstate, block or item model, block loot table. */
    static boolean isContentEntry(String name) {
        return name != null && CONTENT_ENTRY.matcher(name).matches();
    }

    /**
     * Does the jar ship block or item resources? Such a mod adds content to the world, so it is never safe to
     * call client-only. Read-only: it lists entry names in the zip directory and unpacks nothing, stops after
     * {@link #MAX_CONTENT_ENTRIES} entries, and answers false for a missing, unreadable or broken jar.
     * A mod that adds only entities is not caught by this check.
     */
    public static boolean registersContent(Path jarPath) {
        if (jarPath == null) {
            return false;
        }
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            int seen = 0;
            while (entries.hasMoreElements() && seen < MAX_CONTENT_ENTRIES) {
                ZipEntry entry = entries.nextElement();
                seen++;
                if (!entry.isDirectory() && isContentEntry(entry.getName())) {
                    return true;
                }
            }
        } catch (IOException | RuntimeException ex) {
            return false;
        }
        return false;
    }

    private ModJarSideScanner() {
    }

    public static ScanResult scan(Path jarPath) throws IOException {
        int client = 0;
        int total = 0;
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".class") || entry.isDirectory()) {
                    continue;
                }
                total++;
                if (name.contains("net/minecraft/client/")) {
                    client++;
                }
            }
        }
        double ratio = total > 0 ? (double) client / total : 0.0;
        return new ScanResult(client, total, ratio);
    }

    public static Path modJarPath(String serverDir, String modId) {
        Path modsDir = Path.of(serverDir, "mods");
        if (!modsDir.toFile().isDirectory()) {
            return null;
        }
        Path direct = modsDir.resolve(modId + ".jar");
        if (direct.toFile().isFile()) {
            return direct;
        }
        try (var stream = java.nio.file.Files.newDirectoryStream(modsDir, modId + "-*.jar")) {
            for (Path p : stream) {
                return p;
            }
        } catch (IOException ignored) {
            // fall through
        }
        return null;
    }
}
