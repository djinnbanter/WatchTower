package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Session-scoped in-memory cache of {@link ModJarMetadataReader} results.
 * Tick paths must only read snapshots — never call {@code readFromModsDir} directly.
 */
public final class ModJarMetadataCache {

    // EMPTY must be initialized before INSTANCE: the constructor's field initializer reads it.
    private static final Snapshot EMPTY = new Snapshot("", List.of(), Map.of(), false, -1);

    private static final ModJarMetadataCache INSTANCE = new ModJarMetadataCache();

    private final AtomicReference<Snapshot> snapshot = new AtomicReference<>(EMPTY);
    private final AtomicBoolean dirty = new AtomicBoolean(false);
    private final AtomicBoolean rebuilding = new AtomicBoolean(false);

    private ModJarMetadataCache() {
    }

    public static ModJarMetadataCache get() {
        return INSTANCE;
    }

    public record Snapshot(
            String fingerprint,
            List<ModJarMetadataReader.ModEntry> entries,
            Map<String, String> nestedIdToParentJar,
            boolean ready,
            int topLevelJarCount) {
    }

    /**
     * Cheap fingerprint of {@code mods/}: sorted {@code name|size|mtime} lines for mod jars
     * (including {@code *.jar.disabled}). Missing dir → empty string.
     */
    public static String fingerprintModsDir(Path modsDir) {
        if (modsDir == null || !Files.isDirectory(modsDir)) {
            return "";
        }
        List<Path> jars = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(modsDir, ModJarMetadataReader::isModJarFile)) {
            for (Path jar : stream) {
                jars.add(jar);
            }
        } catch (IOException e) {
            return "";
        }
        jars.sort(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)));
        StringBuilder sb = new StringBuilder();
        for (Path jar : jars) {
            try {
                String name = jar.getFileName().toString();
                long size = Files.size(jar);
                long mtime = Files.getLastModifiedTime(jar).toMillis();
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                sb.append(name).append('|').append(size).append('|').append(mtime);
            } catch (IOException ignored) {
                // skip unreadable entry
            }
        }
        return sb.toString();
    }

    public Snapshot snapshot() {
        return snapshot.get();
    }

    public Map<String, String> nestedIdToParentJar() {
        return snapshot.get().nestedIdToParentJar();
    }

    public List<ModJarMetadataReader.ModEntry> entries() {
        return snapshot.get().entries();
    }

    /**
     * Top-level {@code *.jar} files in {@code mods/} at the last publish. {@code *.jar.disabled}
     * is not counted. 0 before the first publish; {@link #jarCountKnown()} tells that 0 from an empty folder.
     */
    public int topLevelJarCount() {
        return Math.max(0, snapshot.get().topLevelJarCount());
    }

    /** True when the last published read of {@code mods/} found a top-level jar with this file name. */
    public boolean hasTopLevelJar(String jarFileName) {
        if (jarFileName == null) {
            return false;
        }
        for (ModJarMetadataReader.ModEntry entry : snapshot.get().entries()) {
            if (jarFileName.equals(entry.jarFile())) {
                return true;
            }
        }
        return false;
    }

    /** False until {@code mods/} has been counted once this session. */
    public boolean jarCountKnown() {
        return snapshot.get().topLevelJarCount() >= 0;
    }

    /**
     * Stores the jar count from a fingerprint without waiting for the jar metadata. Leaves the
     * published fingerprint and entries alone, so the rebuild that follows still runs.
     */
    public void publishJarCount(String fingerprint) {
        int count = countEnabledJars(fingerprint);
        snapshot.updateAndGet(s -> new Snapshot(
                s.fingerprint(), s.entries(), s.nestedIdToParentJar(), s.ready(), count));
    }

    public void invalidate(String reason) {
        dirty.set(true);
    }

    public void publish(String fingerprint, List<ModJarMetadataReader.ModEntry> entries) {
        List<ModJarMetadataReader.ModEntry> copy =
                entries == null ? List.of() : List.copyOf(entries);
        Map<String, String> nested = buildNestedMap(copy);
        String fp = fingerprint != null ? fingerprint : "";
        snapshot.set(new Snapshot(fp, copy, Map.copyOf(nested), true, countEnabledJars(fp)));
        dirty.set(false);
    }

    public boolean isDirty() {
        return dirty.get();
    }

    public boolean isRebuilding() {
        return rebuilding.get();
    }

    public void setRebuilding(boolean value) {
        rebuilding.set(value);
    }

    public void resetForTests() {
        snapshot.set(EMPTY);
        dirty.set(false);
        rebuilding.set(false);
    }

    /** Counts the {@code name|size|mtime} lines of a fingerprint whose name ends in {@code .jar}. */
    public static int countEnabledJars(String fingerprint) {
        if (fingerprint == null || fingerprint.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (String line : fingerprint.split("\n")) {
            int mtimeSep = line.lastIndexOf('|');
            int sizeSep = mtimeSep > 0 ? line.lastIndexOf('|', mtimeSep - 1) : -1;
            if (sizeSep > 0 && line.substring(0, sizeSep).toLowerCase(Locale.ROOT).endsWith(".jar")) {
                count++;
            }
        }
        return count;
    }

    static Map<String, String> buildNestedMap(List<ModJarMetadataReader.ModEntry> entries) {
        Map<String, String> out = new HashMap<>();
        for (ModJarMetadataReader.ModEntry e : entries) {
            if (e.jarFile() == null || e.jarInJar() == null) {
                continue;
            }
            for (ModJarMetadataReader.JarInJarEntry nested : e.jarInJar()) {
                if (nested.id() != null && !nested.id().isBlank()) {
                    out.putIfAbsent(nested.id().toLowerCase(Locale.ROOT), e.jarFile());
                }
            }
        }
        return out;
    }
}
