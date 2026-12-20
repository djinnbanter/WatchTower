package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Jar logos for the dashboard. Only jars listed in the metadata cache, only directly inside
 * {@code mods/}, only PNG, at most {@link #MAX_BYTES}. Recent icons stay in memory.
 */
public final class ModIconService {

    public static final int MAX_BYTES = 1_048_576;
    private static final int MAX_ENTRIES = 300;
    private static final long MAX_CACHE_BYTES = 16L * 1024 * 1024;

    public record Icon(byte[] bytes, String etag) {
    }

    private final LinkedHashMap<String, Icon> cache = new LinkedHashMap<>(64, 0.75f, true);
    private long cacheBytes;

    public synchronized Optional<Icon> load(Path modsDir, List<ModJarMetadataReader.ModEntry> entries, String modId) {
        if (modsDir == null || entries == null || modId == null) {
            return Optional.empty();
        }
        ModJarMetadataReader.ModEntry entry = null;
        for (ModJarMetadataReader.ModEntry e : entries) {
            if (modId.equals(e.id())) {
                entry = e;
                break;
            }
        }
        if (entry == null || entry.logo() == null || entry.jarFile() == null || entry.jarFile().isBlank()) {
            return Optional.empty();
        }
        Path root = modsDir.toAbsolutePath().normalize();
        Path jar = root.resolve(entry.jarFile()).normalize();
        if (!root.equals(jar.getParent()) || !Files.isRegularFile(jar)) {
            return Optional.empty();
        }
        String logoPath = entry.logo().path();
        String etag;
        try {
            etag = "\"" + Integer.toHexString(Objects.hash(jar.getFileName().toString(), Files.size(jar),
                    Files.getLastModifiedTime(jar).toMillis(), logoPath)) + "\"";
        } catch (IOException e) {
            return Optional.empty();
        }
        Icon cached = cache.get(modId);
        if (cached != null && cached.etag().equals(etag)) {
            return Optional.of(cached);
        }
        Icon icon = read(jar, logoPath, etag);
        if (icon == null) {
            return Optional.empty();
        }
        put(modId, icon);
        return Optional.of(icon);
    }

    private static Icon read(Path jar, String logoPath, String etag) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry e = zip.getEntry(logoPath);
            if (e == null || e.isDirectory() || e.getSize() > MAX_BYTES) {
                return null;
            }
            try (InputStream in = zip.getInputStream(e)) {
                byte[] bytes = in.readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES || ModJarMetadataReader.pngSize(bytes) == null) {
                    return null;
                }
                return new Icon(bytes, etag);
            }
        } catch (IOException ex) {
            return null;
        }
    }

    private void put(String modId, Icon icon) {
        Icon old = cache.put(modId, icon);
        if (old != null) {
            cacheBytes -= old.bytes().length;
        }
        cacheBytes += icon.bytes().length;
        Iterator<Map.Entry<String, Icon>> it = cache.entrySet().iterator();
        while ((cache.size() > MAX_ENTRIES || cacheBytes > MAX_CACHE_BYTES) && it.hasNext()) {
            Map.Entry<String, Icon> eldest = it.next();
            if (eldest.getKey().equals(modId)) {
                continue;
            }
            cacheBytes -= eldest.getValue().bytes().length;
            it.remove();
        }
    }
}
