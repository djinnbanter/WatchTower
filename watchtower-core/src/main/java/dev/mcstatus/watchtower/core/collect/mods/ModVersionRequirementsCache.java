package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.util.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Plain-file cache of parsed {@code neoforge.mods.toml} requirements for Modrinth versions
 * inspected during pre-swap checks ({@code watchtower/mod-requirements-cache.json}).
 * Valid in all storage modes.
 */
public final class ModVersionRequirementsCache {

    public static final String FILENAME = "mod-requirements-cache.json";
    private static final int SCHEMA = 1;
    private static final int MAX_ENTRIES = 2000;

    public record Entry(
            String checkedAt,
            String modId,
            String version,
            String minecraftRange,
            String neoforgeRange,
            List<ModJarMetadataReader.ModDependency> dependencies,
            Map<String, String> bundledMods) {

        public Entry {
            dependencies = dependencies == null ? List.of() : List.copyOf(dependencies);
            bundledMods = bundledMods == null ? Map.of() : Map.copyOf(bundledMods);
        }

        public Entry(
                String checkedAt,
                String modId,
                String version,
                String minecraftRange,
                String neoforgeRange,
                List<ModJarMetadataReader.ModDependency> dependencies) {
            this(checkedAt, modId, version, minecraftRange, neoforgeRange, dependencies, Map.of());
        }
    }

    private ModVersionRequirementsCache() {
    }

    public static Path cacheFile(Path watchtowerDir) {
        return watchtowerDir == null ? null : watchtowerDir.resolve(FILENAME).normalize();
    }

    /** Load cached version requirements keyed by Modrinth {@code version_id}. Never throws. */
    public static synchronized Map<String, Entry> load(Path watchtowerDir) {
        Map<String, Entry> out = new LinkedHashMap<>();
        Path file = cacheFile(watchtowerDir);
        if (file == null || !Files.isRegularFile(file)) {
            return out;
        }
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            JsonElement parsed = JsonParser.parseString(raw);
            if (!parsed.isJsonObject()) {
                return out;
            }
            JsonObject root = parsed.getAsJsonObject();
            JsonObject entries = root.has("entries") && root.get("entries").isJsonObject()
                    ? root.getAsJsonObject("entries")
                    : root;
            for (String versionId : entries.keySet()) {
                if ("schema".equals(versionId)) {
                    continue;
                }
                JsonElement el = entries.get(versionId);
                if (el == null || !el.isJsonObject()) {
                    continue;
                }
                Entry entry = parseEntry(el.getAsJsonObject());
                if (entry != null) {
                    out.put(versionId, entry);
                }
            }
        } catch (Exception ignored) {
            return new LinkedHashMap<>();
        }
        return out;
    }

    /** Persist cached version requirements atomically. Best effort, never throws. */
    public static synchronized void save(Path watchtowerDir, Map<String, Entry> entries) {
        Path file = cacheFile(watchtowerDir);
        if (file == null || entries == null) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            Map<String, Entry> bounded = new LinkedHashMap<>(entries);
            while (bounded.size() > MAX_ENTRIES) {
                String oldestKey = bounded.keySet().iterator().next();
                bounded.remove(oldestKey);
            }
            JsonObject root = new JsonObject();
            root.addProperty("schema", SCHEMA);
            JsonObject entriesObj = new JsonObject();
            for (Map.Entry<String, Entry> e : bounded.entrySet()) {
                if (e.getKey() == null || e.getKey().isBlank() || e.getValue() == null) {
                    continue;
                }
                entriesObj.add(e.getKey(), toJson(e.getValue()));
            }
            root.add("entries", entriesObj);
            SafeFiles.writeString(file, root.toString(), Durability.NO_SYNC);
        } catch (Exception ignored) {
            // best effort cache write
        }
    }

    /** Record the parsed TOML requirements of a staged jar keyed by its Modrinth {@code version_id}. */
    public static synchronized void record(
            Path watchtowerDir,
            String versionId,
            ModJarMetadataReader.ModEntry parsed) {
        if (watchtowerDir == null || versionId == null || versionId.isBlank() || parsed == null) {
            return;
        }
        String key = versionId.trim();
        Map<String, Entry> current = load(watchtowerDir);
        current.put(key, fromModEntry(parsed));
        save(watchtowerDir, current);
    }

    /** Record many version entries in a single atomic write (used at the end of a Modrinth scan). */
    public static synchronized void recordAll(Path watchtowerDir, Map<String, Entry> updates) {
        if (watchtowerDir == null || updates == null || updates.isEmpty()) {
            return;
        }
        Map<String, Entry> current = load(watchtowerDir);
        current.putAll(updates);
        save(watchtowerDir, current);
    }

    /** Convert a remotely read {@link RemoteJarToml.JarTomlBundle} into a cache {@link Entry}. */
    public static Entry fromTomlBundle(
            RemoteJarToml.JarTomlBundle bundle,
            String jarFileName,
            String fallbackModId,
            String fallbackVersion) {
        if (bundle == null) {
            return null;
        }
        List<ModJarMetadataReader.JarInJarEntry> nested = new ArrayList<>();
        for (RemoteJarToml.NestedJarToml n : bundle.nested()) {
            nested.addAll(ModJarMetadataReader.parseNestedToml(n.path(), n.toml()));
        }
        List<ModJarMetadataReader.ModEntry> entries = ModJarMetadataReader.parseToml(
                bundle.toml(), bundle.manifestVersion(), jarFileName, nested);
        if (entries.isEmpty()) {
            if (fallbackModId == null || fallbackModId.isBlank()) {
                return null;
            }
            Map<String, String> bundled = new LinkedHashMap<>();
            for (ModJarMetadataReader.JarInJarEntry j : nested) {
                if (j.id() != null && !j.id().isBlank()) {
                    bundled.putIfAbsent(j.id().trim().toLowerCase(Locale.ROOT), j.version() != null ? j.version() : "?");
                }
            }
            return new Entry(Instant.now().toString(), fallbackModId, fallbackVersion, null, null, List.of(), bundled);
        }
        return fromModEntry(entries.get(0));
    }

    static Entry fromModEntry(ModJarMetadataReader.ModEntry parsed) {
        String mcRange = null;
        String neoRange = null;
        List<ModJarMetadataReader.ModDependency> deps = parsed.dependencies() != null
                ? parsed.dependencies()
                : List.of();
        for (ModJarMetadataReader.ModDependency d : deps) {
            if (d == null || d.modId() == null) {
                continue;
            }
            String id = d.modId().trim().toLowerCase(Locale.ROOT);
            if ("minecraft".equals(id) && mcRange == null && d.versionRange() != null && !d.versionRange().isBlank()) {
                mcRange = d.versionRange().strip();
            } else if ("neoforge".equals(id) && neoRange == null
                    && d.versionRange() != null && !d.versionRange().isBlank()) {
                neoRange = d.versionRange().strip();
            }
        }
        Map<String, String> bundled = new LinkedHashMap<>();
        if (parsed.jarInJar() != null) {
            for (ModJarMetadataReader.JarInJarEntry j : parsed.jarInJar()) {
                if (j != null && j.id() != null && !j.id().isBlank()) {
                    bundled.putIfAbsent(j.id().trim().toLowerCase(Locale.ROOT),
                            j.version() != null && !j.version().isBlank() ? j.version() : "?");
                }
            }
        }
        return new Entry(
                Instant.now().toString(),
                parsed.id(),
                parsed.version(),
                mcRange,
                neoRange,
                deps,
                bundled);
    }

    private static Entry parseEntry(JsonObject obj) {
        String modId = Json.str(obj, "mod_id", null);
        if (modId == null || modId.isBlank()) {
            return null;
        }
        List<ModJarMetadataReader.ModDependency> deps = new ArrayList<>();
        if (obj.has("dependencies") && obj.get("dependencies").isJsonArray()) {
            for (JsonElement el : obj.getAsJsonArray("dependencies")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject d = el.getAsJsonObject();
                String depId = Json.str(d, "mod_id", null);
                if (depId == null || depId.isBlank()) {
                    continue;
                }
                String type = Json.str(d, "type", "required");
                String normType = type != null ? type.strip().toLowerCase(Locale.ROOT) : "required";
                boolean nonMandatoryType = "optional".equals(normType)
                        || "incompatible".equals(normType)
                        || "discouraged".equals(normType);
                boolean mandatory = !nonMandatoryType
                        && (d.has("mandatory") && !d.get("mandatory").isJsonNull()
                                ? d.get("mandatory").getAsBoolean()
                                : true);
                deps.add(new ModJarMetadataReader.ModDependency(
                        depId,
                        type,
                        mandatory,
                        Json.str(d, "side", null),
                        Json.str(d, "version_range", null)));
            }
        }
        Map<String, String> bundled = new LinkedHashMap<>();
        if (obj.has("bundled_mods") && obj.get("bundled_mods").isJsonObject()) {
            for (var e : obj.getAsJsonObject("bundled_mods").entrySet()) {
                if (e.getValue() != null && e.getValue().isJsonPrimitive()) {
                    bundled.put(e.getKey(), e.getValue().getAsString());
                }
            }
        }
        return new Entry(
                Json.str(obj, "checked_at", null),
                modId,
                Json.str(obj, "version", null),
                Json.str(obj, "minecraft_range", null),
                Json.str(obj, "neoforge_range", null),
                deps,
                bundled);
    }

    private static JsonObject toJson(Entry entry) {
        JsonObject o = new JsonObject();
        if (entry.checkedAt() != null && !entry.checkedAt().isBlank()) {
            o.addProperty("checked_at", entry.checkedAt());
        }
        if (entry.modId() != null) {
            o.addProperty("mod_id", entry.modId());
        }
        if (entry.version() != null) {
            o.addProperty("version", entry.version());
        }
        if (entry.minecraftRange() != null && !entry.minecraftRange().isBlank()) {
            o.addProperty("minecraft_range", entry.minecraftRange());
        }
        if (entry.neoforgeRange() != null && !entry.neoforgeRange().isBlank()) {
            o.addProperty("neoforge_range", entry.neoforgeRange());
        }
        JsonArray deps = new JsonArray();
        for (ModJarMetadataReader.ModDependency d : entry.dependencies()) {
            if (d == null || d.modId() == null || d.modId().isBlank()) {
                continue;
            }
            JsonObject dep = new JsonObject();
            dep.addProperty("mod_id", d.modId());
            if (d.versionRange() != null && !d.versionRange().isBlank()) {
                dep.addProperty("version_range", d.versionRange());
            }
            if (d.type() != null) {
                dep.addProperty("type", d.type());
            }
            dep.addProperty("mandatory", d.mandatory());
            if (d.side() != null && !d.side().isBlank()) {
                dep.addProperty("side", d.side());
            }
            deps.add(dep);
        }
        o.add("dependencies", deps);
        if (entry.bundledMods() != null && !entry.bundledMods().isEmpty()) {
            JsonObject b = new JsonObject();
            for (var e : entry.bundledMods().entrySet()) {
                b.addProperty(e.getKey(), e.getValue());
            }
            o.add("bundled_mods", b);
        }
        return o;
    }
}
