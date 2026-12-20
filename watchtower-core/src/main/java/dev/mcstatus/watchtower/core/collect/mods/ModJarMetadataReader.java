package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ModJarDisable;
import dev.mcstatus.watchtower.core.collect.ModJarMetadataCache;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.util.Json;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarFile;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reads {@code META-INF/neoforge.mods.toml} from mod jars for offline metadata enrichment.
 */
public final class ModJarMetadataReader {

    private static final String TOML_PATH = "META-INF/neoforge.mods.toml";

    public record ModDependency(String modId, String type, boolean mandatory, String side, String versionRange) {
        public ModDependency(String modId, String type, boolean mandatory, String side) {
            this(modId, type, mandatory, side, null);
        }
    }

    public record JarInJarEntry(
            String id,
            String version,
            String displayName,
            String nestedPath) {
    }

    /** Pack logo named by {@code logoFile} in mods.toml, with its PNG pixel size. */
    public record ModLogo(String path, int width, int height) {
        public boolean square() {
            if (width <= 0 || height <= 0) {
                return false;
            }
            double ratio = (double) width / height;
            return ratio >= 0.8 && ratio <= 1.25;
        }
    }

    public record ModEntry(
            String id,
            String version,
            String displayName,
            String description,
            String modLoader,
            String modType,
            List<ModDependency> dependencies,
            String jarFile,
            boolean mcreator,
            String loaderHint,
            List<String> mixinConfigs,
            List<JarInJarEntry> jarInJar,
            ModLogo logo) {

        public ModEntry(
                String id,
                String version,
                String displayName,
                String description,
                String modLoader,
                String modType,
                List<ModDependency> dependencies,
                String jarFile,
                boolean mcreator,
                String loaderHint,
                List<String> mixinConfigs,
                List<JarInJarEntry> jarInJar) {
            this(id, version, displayName, description, modLoader, modType, dependencies,
                    jarFile, mcreator, loaderHint, mixinConfigs, jarInJar, null);
        }

        public ModEntry(
                String id,
                String version,
                String displayName,
                String description,
                String modLoader,
                String modType,
                List<ModDependency> dependencies,
                String jarFile,
                boolean mcreator,
                String loaderHint,
                List<String> mixinConfigs) {
            this(id, version, displayName, description, modLoader, modType, dependencies,
                    jarFile, mcreator, loaderHint, mixinConfigs, List.of());
        }

        public ModEntry(
                String id,
                String version,
                String displayName,
                String description,
                String modLoader,
                String modType,
                List<ModDependency> dependencies,
                String jarFile,
                boolean mcreator,
                String loaderHint) {
            this(id, version, displayName, description, modLoader, modType, dependencies,
                    jarFile, mcreator, loaderHint, List.of(), List.of());
        }

        public List<String> nestedModIds() {
            if (jarInJar == null || jarInJar.isEmpty()) {
                return List.of();
            }
            List<String> ids = new ArrayList<>();
            for (JarInJarEntry e : jarInJar) {
                if (e.id() != null && !e.id().isBlank()) {
                    ids.add(e.id());
                }
            }
            return ids;
        }
    }

    private ModJarMetadataReader() {
    }

    /** Ensure soft-disabled jars appear in optional.mods even when native list is running-only. */
    public static void mergeDisabledJarsFromDisk(JsonArray mods, String serverDir) {
        if (mods == null || serverDir == null || serverDir.isBlank()) {
            return;
        }
        Set<String> jars = new HashSet<>();
        for (var el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject m = el.getAsJsonObject();
            if (m.has("jar_file") && !m.get("jar_file").isJsonNull()) {
                jars.add(m.get("jar_file").getAsString());
            }
        }
        for (var el : listModsFromDir(serverDir)) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject disk = el.getAsJsonObject();
            if (!disk.has("disabled") || !disk.get("disabled").getAsBoolean()) {
                continue;
            }
            String jar = disk.has("jar_file") ? disk.get("jar_file").getAsString() : null;
            if (jar == null || jar.isBlank() || jars.contains(jar)) {
                continue;
            }
            mods.add(disk.deepCopy());
            jars.add(jar);
        }
    }

    public static JsonArray listModsFromDir(String serverDir) {
        return listModsFromDir(serverDir, ReportProgress.NOOP);
    }

    public static JsonArray listModsFromDir(String serverDir, ReportProgress progress) {
        List<ModEntry> entries = readFromModsDir(serverDir, progress);
        JsonArray arr = new JsonArray();
        for (ModEntry e : entries) {
            arr.add(toJson(e));
        }
        return arr;
    }

    public static List<ModEntry> readFromModsDir(String serverDir) {
        return readFromModsDir(serverDir, ReportProgress.NOOP);
    }

    public static List<ModEntry> readFromModsDir(String serverDir, ReportProgress progress) {
        return readFromModsDir(serverDir, progress, null);
    }

    /**
     * Same merged list as above. {@code hintedJars}, when given, also receives one entry per jar file that carries a
     * loader hint, taken before the mod-id merge, so a hinted jar that loses the merge is still reported.
     */
    public static List<ModEntry> readFromModsDir(String serverDir, ReportProgress progress, List<ModEntry> hintedJars) {
        ReportProgress p = progress != null ? progress : ReportProgress.NOOP;
        Path modsDir = Path.of(serverDir, "mods");
        if (!Files.isDirectory(modsDir)) {
            p.found("jars", 0);
            return List.of();
        }
        List<Path> jars = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(modsDir, ModJarMetadataReader::isModJarFile)) {
            for (Path jar : stream) {
                jars.add(jar);
            }
        } catch (IOException ignored) {
            return List.of();
        }
        jars.removeIf(jar -> {
            if (!isCliJar(jar)) {
                return false;
            }
            if (CLI_JARS_LOGGED.add(jar.toAbsolutePath().toString())) {
                LOG.info("Skipped watchtower-cli jar in mods/ (it is a tool, not a mod).");
            }
            return true;
        });
        jars.sort(Comparator.comparing(path -> path.getFileName().toString().toLowerCase(Locale.ROOT)));
        int total = jars.size();
        p.found("jars", total);
        if (total > 0) {
            p.units(0, total);
            p.detail("Found " + total + " mod jar" + (total == 1 ? "" : "s") + "…");
        }
        Map<String, ModEntry> byId = new LinkedHashMap<>();
        int index = 0;
        for (Path jar : jars) {
            index++;
            p.units(index, total);
            p.detail("Reading mod jar " + index + "/" + total + ": " + jar.getFileName());
            boolean hinted = false;
            for (ModEntry entry : readJar(jar)) {
                if (hintedJars != null && !hinted && entry.loaderHint() != null && !entry.loaderHint().isBlank()) {
                    hintedJars.add(entry);
                    hinted = true;
                }
                byId.merge(entry.id(), entry, ModJarMetadataReader::preferEntry);
            }
        }
        List<ModEntry> sorted = new ArrayList<>(byId.values());
        sorted.sort(Comparator.comparing(ModEntry::id));
        return sorted;
    }

    public static void enrichModArray(JsonArray mods, String serverDir) {
        enrichModArray(mods, serverDir, ReportProgress.NOOP);
    }

    public static void enrichModArray(JsonArray mods, String serverDir, ReportProgress progress) {
        if (mods == null || mods.isEmpty()) {
            return;
        }
        Map<String, ModEntry> fromJars = new HashMap<>();
        for (ModEntry e : readFromModsDir(serverDir, progress)) {
            fromJars.put(e.id(), e);
        }
        for (var el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            String id = Json.str(mod, "id", null);
            if (id == null || id.isBlank()) {
                continue;
            }
            ModEntry jarMeta = fromJars.get(id);
            if (jarMeta == null) {
                continue;
            }
            mergeInto(mod, jarMeta);
        }
    }

    /** Top-level {@code *.jar} and soft-disabled {@code *.jar.disabled} (Modrinth-style). */
    public static boolean isModJarFile(Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return false;
        }
        String name = path.getFileName().toString();
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jar") || lower.endsWith(ModJarDisable.DISABLED_SUFFIX);
    }

    private static ModEntry preferEntry(ModEntry existing, ModEntry incoming) {
        boolean existingDisabled = ModJarDisable.isDisabledName(existing.jarFile());
        boolean incomingDisabled = ModJarDisable.isDisabledName(incoming.jarFile());
        if (existingDisabled && !incomingDisabled) {
            return incoming;
        }
        if (!existingDisabled && incomingDisabled) {
            return existing;
        }
        if (existing.version() != null && !"?".equals(existing.version()) && !existing.version().isBlank()) {
            return existing;
        }
        return incoming;
    }

    public static void mergeInto(JsonObject mod, ModEntry jarMeta) {
        if (mod == null || jarMeta == null) {
            return;
        }
        if (!mod.has("version") || "?".equals(Json.str(mod, "version", null)) || Json.str(mod, "version", null) == null) {
            if (jarMeta.version() != null && !jarMeta.version().isBlank()) {
                mod.addProperty("version", jarMeta.version());
            }
        }
        if (!mod.has("display_name") && jarMeta.displayName() != null && !jarMeta.displayName().isBlank()) {
            mod.addProperty("display_name", jarMeta.displayName());
        }
        if (!mod.has("description") && jarMeta.description() != null && !jarMeta.description().isBlank()) {
            mod.addProperty("description", jarMeta.description());
        }
        if (!mod.has("mod_type") && jarMeta.modType() != null && !jarMeta.modType().isBlank()) {
            mod.addProperty("mod_type", jarMeta.modType());
        }
        if (!mod.has("dependencies") && !jarMeta.dependencies().isEmpty()) {
            mod.add("dependencies", dependenciesToJson(jarMeta.dependencies()));
        }
        if (jarMeta.jarFile() != null && !jarMeta.jarFile().isBlank()) {
            mod.addProperty("jar_file", jarMeta.jarFile());
            mod.addProperty("disabled", ModJarDisable.isDisabledName(jarMeta.jarFile()));
        }
        if (jarMeta.mcreator() && (!mod.has("is_mcreator") || !mod.get("is_mcreator").getAsBoolean())) {
            mod.addProperty("is_mcreator", true);
        }
        if (!mod.has("loader_hint") && jarMeta.loaderHint() != null && !jarMeta.loaderHint().isBlank()) {
            mod.addProperty("loader_hint", jarMeta.loaderHint());
        }
        if (!mod.has("mixin_configs")) {
            mod.add("mixin_configs", stringListToJson(jarMeta.mixinConfigs()));
        }
        if ((!mod.has("jar_in_jar") || mod.get("jar_in_jar").isJsonNull()
                || (mod.get("jar_in_jar").isJsonArray() && mod.getAsJsonArray("jar_in_jar").isEmpty()))
                && jarMeta.jarInJar() != null && !jarMeta.jarInJar().isEmpty()) {
            addJarInJarFields(mod, jarMeta.jarInJar());
        }
        addLogoFields(mod, jarMeta.logo());
    }

    /**
     * Nested mod id (lowercase) → parent top-level jar basename.
     * Prefers {@link ModJarMetadataCache} last-good; when cold returns empty
     * (never unzips — tick-safe). Disk rebuilds belong on the cache scheduler.
     */
    public static Map<String, String> nestedIdToParentJar(String serverDir) {
        ModJarMetadataCache cache = ModJarMetadataCache.get();
        ModJarMetadataCache.Snapshot snap = cache.snapshot();
        if (snap.ready() || !snap.entries().isEmpty()) {
            return cache.nestedIdToParentJar();
        }
        return Map.of();
    }

    public static void addJarInJarFields(JsonObject mod, List<JarInJarEntry> jarInJar) {
        if (mod == null || jarInJar == null || jarInJar.isEmpty()) {
            return;
        }
        JsonArray arr = new JsonArray();
        JsonArray ids = new JsonArray();
        for (JarInJarEntry e : jarInJar) {
            if (e.id() == null || e.id().isBlank()) {
                continue;
            }
            JsonObject row = new JsonObject();
            row.addProperty("id", e.id());
            if (e.version() != null && !e.version().isBlank()) {
                row.addProperty("version", e.version());
            }
            if (e.displayName() != null && !e.displayName().isBlank()) {
                row.addProperty("display_name", e.displayName());
            }
            if (e.nestedPath() != null && !e.nestedPath().isBlank()) {
                row.addProperty("nested_path", e.nestedPath());
            }
            arr.add(row);
            ids.add(e.id());
        }
        if (!arr.isEmpty()) {
            mod.add("jar_in_jar", arr);
            mod.add("nested_mod_ids", ids);
        }
    }

    public static JsonObject toJson(ModEntry entry) {
        JsonObject mod = new JsonObject();
        mod.addProperty("id", entry.id());
        mod.addProperty("version", entry.version() != null && !entry.version().isBlank() ? entry.version() : "?");
        if (entry.displayName() != null && !entry.displayName().isBlank()) {
            mod.addProperty("display_name", entry.displayName());
        }
        if (entry.description() != null && !entry.description().isBlank()) {
            mod.addProperty("description", entry.description());
        }
        if (entry.modType() != null && !entry.modType().isBlank()) {
            mod.addProperty("mod_type", entry.modType());
        }
        if (!entry.dependencies().isEmpty()) {
            mod.add("dependencies", dependenciesToJson(entry.dependencies()));
        }
        if (entry.jarFile() != null && !entry.jarFile().isBlank()) {
            mod.addProperty("jar_file", entry.jarFile());
            mod.addProperty("disabled", ModJarDisable.isDisabledName(entry.jarFile()));
        }
        if (entry.mcreator()) {
            mod.addProperty("is_mcreator", true);
        }
        if (entry.loaderHint() != null && !entry.loaderHint().isBlank()) {
            mod.addProperty("loader_hint", entry.loaderHint());
        }
        mod.add("mixin_configs", stringListToJson(entry.mixinConfigs()));
        if (entry.jarInJar() != null && !entry.jarInJar().isEmpty()) {
            addJarInJarFields(mod, entry.jarInJar());
        }
        addLogoFields(mod, entry.logo());
        return mod;
    }

    private static JsonArray stringListToJson(List<String> values) {
        JsonArray arr = new JsonArray();
        if (values != null) {
            for (String v : values) {
                if (v != null && !v.isBlank()) {
                    arr.add(v);
                }
            }
        }
        return arr;
    }

    private static JsonArray dependenciesToJson(List<ModDependency> deps) {
        JsonArray arr = new JsonArray();
        for (ModDependency d : deps) {
            JsonObject dep = new JsonObject();
            dep.addProperty("modId", d.modId());
            if (d.type() != null) {
                dep.addProperty("type", d.type());
            }
            dep.addProperty("mandatory", d.mandatory());
            if (d.side() != null) {
                dep.addProperty("side", d.side());
            }
            if (d.versionRange() != null && !d.versionRange().isBlank()) {
                dep.addProperty("versionRange", d.versionRange());
            }
            arr.add(dep);
        }
        return arr;
    }

    private static final Logger LOG = Logger.getLogger(ModJarMetadataReader.class.getName());
    private static final String CLI_JAR_TITLE = "watchtower-cli";
    private static final Set<String> CLI_JARS_LOGGED = ConcurrentHashMap.newKeySet();

    /** The CLI jar sets {@code Implementation-Title: watchtower-cli} in its manifest. It is a tool, not a mod. */
    private static boolean isCliJar(Path jar) {
        try (JarFile jf = new JarFile(jar.toFile(), false)) {
            var mf = jf.getManifest();
            return mf != null && CLI_JAR_TITLE.equals(mf.getMainAttributes().getValue("Implementation-Title"));
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    /**
     * The mod ids one jar declares, and those of the jars inside it, in lower case. The ids come from the jar's
     * neoforge.mods.toml or mods.toml; a Fabric jar (fabric.mod.json, no toml) gives its {@code id} and the id its
     * file name gives, which is how a Fabric jar on a NeoForge server is listed. Empty when the jar declares no mod
     * or cannot be read: unlike the mods list, this never guesses an id from the file name of a jar with no
     * metadata. A mod swap checks the new jar with it.
     */
    public static Set<String> modIdsIn(Path jarPath) {
        Set<String> out = new java.util.LinkedHashSet<>();
        if (jarPath == null || !Files.isRegularFile(jarPath)) {
            return out;
        }
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            ZipEntry toml = zip.getEntry(TOML_PATH);
            if (toml == null) {
                toml = zip.getEntry("META-INF/mods.toml");
            }
            if (toml != null) {
                try (InputStream in = zip.getInputStream(toml)) {
                    for (ParsedModBlock block : parseTomlMods(new String(in.readAllBytes(), StandardCharsets.UTF_8))) {
                        addId(out, block.modId());
                    }
                }
            }
            ZipEntry fabric = zip.getEntry("fabric.mod.json");
            if (out.isEmpty() && fabric != null) {
                try (InputStream in = zip.getInputStream(fabric)) {
                    var parsed = com.google.gson.JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    if (parsed.isJsonObject() && parsed.getAsJsonObject().has("id")
                            && parsed.getAsJsonObject().get("id").isJsonPrimitive()) {
                        addId(out, parsed.getAsJsonObject().get("id").getAsString());
                    }
                }
                addId(out, fallbackFromFilename(jarPath).id());
            }
        } catch (IOException | RuntimeException e) {
            return new java.util.LinkedHashSet<>();
        }
        if (!out.isEmpty()) {
            for (ModEntry entry : readJar(jarPath)) {
                if (entry.jarInJar() != null) {
                    for (JarInJarEntry nested : entry.jarInJar()) {
                        addId(out, nested.id());
                    }
                }
            }
        }
        return out;
    }

    private static void addId(Set<String> out, String id) {
        if (id != null && !id.isBlank()) {
            out.add(id.trim().toLowerCase(Locale.ROOT));
        }
    }

    public static List<ModEntry> readJar(Path jarPath) {
        if (!Files.isRegularFile(jarPath)) {
            return List.of();
        }
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            boolean mcreator = false;
            boolean hasFabricMeta = zip.getEntry("fabric.mod.json") != null
                    || zip.getEntry("quilt.mod.json") != null;
            boolean hasNeoToml = zip.getEntry(TOML_PATH) != null;
            boolean hasForgeToml = zip.getEntry("META-INF/mods.toml") != null;
            LinkedHashMap<String, Boolean> mixinPaths = new LinkedHashMap<>();
            List<String> nestedJarPaths = new ArrayList<>();
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry ze = entries.nextElement();
                String name = ze.getName();
                if (name == null) {
                    continue;
                }
                if (name.startsWith("net/mcreator/")) {
                    mcreator = true;
                }
                if (isMixinConfigPath(name)) {
                    mixinPaths.putIfAbsent(name, Boolean.TRUE);
                }
                if (isOneLevelNestedJar(name)) {
                    nestedJarPaths.add(name);
                }
            }
            for (String nestedPath : nestedJarPaths) {
                collectNestedMixinConfigs(zip, nestedPath, mixinPaths);
            }
            List<JarInJarEntry> jarInJar = parseNestedJarMods(zip, nestedJarPaths);
            // Fabric metadata with no NeoForge or Forge toml: a Fabric jar. A jar with only the Forge toml is a Forge
            // mod (or a NeoForge mod from before 1.20.5): NeoForge 1.21 reads neoforge.mods.toml only.
            String loaderHint = null;
            if (hasFabricMeta && !hasNeoToml) {
                loaderHint = "fabric_in_neoforge_jar";
            } else if (!hasFabricMeta && hasForgeToml && !hasNeoToml) {
                loaderHint = "forge_in_neoforge_jar";
            }

            ZipEntry entry = zip.getEntry(TOML_PATH);
            if (entry == null) {
                entry = zip.getEntry("META-INF/mods.toml");
            }
            List<String> tomlMixins = List.of();
            String toml = null;
            if (entry != null) {
                try (InputStream in = zip.getInputStream(entry)) {
                    toml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    tomlMixins = parseTomlMixinConfigs(toml);
                    for (String cfg : tomlMixins) {
                        mixinPaths.putIfAbsent(cfg, Boolean.TRUE);
                    }
                }
            }
            List<String> mixinConfigs = List.copyOf(mixinPaths.keySet());
            if (toml == null) {
                return List.of(fallbackFromFilename(jarPath, mcreator, loaderHint, mixinConfigs, jarInJar));
            }
            List<ParsedModBlock> blocks = parseTomlMods(toml);
            if (blocks.isEmpty()) {
                return List.of(fallbackFromFilename(jarPath, mcreator, loaderHint, mixinConfigs, jarInJar));
            }
            String manifestVersion = readManifestVersion(zip);
            return buildModEntries(blocks, manifestVersion, jarPath.getFileName().toString(),
                    mcreator, loaderHint, mixinConfigs, jarInJar, zip);
        } catch (IOException e) {
            return List.of(fallbackFromFilename(jarPath, false, null, List.of(), List.of()));
        }
    }

    /** Parse an already-extracted {@code META-INF/neoforge.mods.toml} string into {@link ModEntry} records. */
    public static List<ModEntry> parseToml(
            String toml,
            String manifestVersion,
            String jarFileName,
            List<JarInJarEntry> jarInJar) {
        if (toml == null || toml.isBlank()) {
            return List.of();
        }
        List<ParsedModBlock> blocks = parseTomlMods(toml);
        if (blocks.isEmpty()) {
            return List.of();
        }
        List<String> mixinConfigs = parseTomlMixinConfigs(toml);
        return buildModEntries(blocks, manifestVersion, jarFileName, false, null,
                mixinConfigs, jarInJar != null ? jarInJar : List.of(), null);
    }

    /** Parse one-level nested jar TOML bytes into {@link JarInJarEntry} rows. */
    public static List<JarInJarEntry> parseNestedToml(String nestedPath, String toml) {
        if (nestedPath == null || nestedPath.isBlank()) {
            return List.of();
        }
        if (toml == null || toml.isBlank()) {
            return List.of(nestedFallbackFromPath(nestedPath));
        }
        List<JarInJarEntry> out = new ArrayList<>();
        for (ParsedModBlock block : parseTomlMods(toml)) {
            if (block.modId() == null || block.modId().isBlank()) {
                continue;
            }
            out.add(new JarInJarEntry(
                    block.modId(),
                    block.version() != null ? block.version() : "?",
                    block.displayName(),
                    nestedPath));
        }
        return out.isEmpty() ? List.of(nestedFallbackFromPath(nestedPath)) : List.copyOf(out);
    }

    private static List<ModEntry> buildModEntries(
            List<ParsedModBlock> blocks,
            String manifestVersion,
            String jarFileName,
            boolean mcreator,
            String loaderHint,
            List<String> mixinConfigs,
            List<JarInJarEntry> jarInJar,
            ZipFile zip) {
        List<ModEntry> out = new ArrayList<>();
        Path nameOnly = jarFileName != null && !jarFileName.isBlank() ? Path.of(jarFileName) : null;
        for (ParsedModBlock block : blocks) {
            String resolvedVersion = resolveBlockVersion(block.version(), manifestVersion, nameOnly, block.modId());
            out.add(new ModEntry(
                    block.modId(),
                    resolvedVersion,
                    block.displayName(),
                    block.description(),
                    block.modLoader(),
                    block.modType(),
                    block.dependencies(),
                    jarFileName,
                    mcreator,
                    loaderHint,
                    mixinConfigs,
                    jarInJar,
                    zip != null ? readLogo(zip, block.logoFile()) : null));
        }
        return out;
    }

    private static JarInJarEntry nestedFallbackFromPath(String nestedPath) {
        String file = nestedPath.replace('\\', '/');
        int slash = file.lastIndexOf('/');
        String base = slash >= 0 ? file.substring(slash + 1) : file;
        if (base.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            base = base.substring(0, base.length() - 4);
        }
        String id = base;
        int dash = base.indexOf('-');
        if (dash > 0) {
            id = base.substring(0, dash);
        }
        return new JarInJarEntry(id, "?", null, nestedPath);
    }

    /** Filename contains {@code mixin} and ends with {@code .json}; skip paths under {@code data/}. */
    static boolean isMixinConfigPath(String entryName) {
        if (entryName == null || entryName.isBlank()) {
            return false;
        }
        String normalized = entryName.replace('\\', '/');
        if (normalized.toLowerCase(Locale.ROOT).startsWith("data/")) {
            return false;
        }
        int slash = normalized.lastIndexOf('/');
        String file = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        String lower = file.toLowerCase(Locale.ROOT);
        return lower.endsWith(".json") && lower.contains("mixin");
    }

    static boolean isOneLevelNestedJar(String entryName) {
        if (entryName == null || !entryName.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            return false;
        }
        String n = entryName.replace('\\', '/');
        return n.startsWith("META-INF/") && n.chars().filter(ch -> ch == '/').count() == 2;
    }

    private static void collectNestedMixinConfigs(ZipFile parent, String nestedPath,
                                                  LinkedHashMap<String, Boolean> mixinPaths) {
        ZipEntry nested = parent.getEntry(nestedPath);
        if (nested == null || nested.isDirectory()) {
            return;
        }
        try (InputStream in = parent.getInputStream(nested);
             java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(in)) {
            ZipEntry child;
            while ((child = zis.getNextEntry()) != null) {
                String name = child.getName();
                if (isMixinConfigPath(name)) {
                    mixinPaths.putIfAbsent(nestedPath + "!" + name, Boolean.TRUE);
                }
            }
        } catch (IOException ignored) {
            // best-effort jar-in-jar only
        }
    }


    /**
     * Parse nested jar tomls into {@link JarInJarEntry} rows (not emitted as top-level ModEntry).
     */
    static List<JarInJarEntry> parseNestedJarMods(ZipFile parent, List<String> nestedJarPaths) {
        if (nestedJarPaths == null || nestedJarPaths.isEmpty()) {
            return List.of();
        }
        LinkedHashMap<String, JarInJarEntry> byId = new LinkedHashMap<>();
        for (String nestedPath : nestedJarPaths) {
            ZipEntry nested = parent.getEntry(nestedPath);
            if (nested == null || nested.isDirectory()) {
                continue;
            }
            try (InputStream in = parent.getInputStream(nested);
                 java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(in)) {
                byte[] tomlBytes = null;
                ZipEntry child;
                while ((child = zis.getNextEntry()) != null) {
                    String name = child.getName();
                    if (name == null) {
                        continue;
                    }
                    String n = name.replace('\\', '/');
                    if (TOML_PATH.equals(n) || "META-INF/mods.toml".equals(n)) {
                        tomlBytes = zis.readAllBytes();
                        if (TOML_PATH.equals(n)) {
                            break;
                        }
                    }
                }
                if (tomlBytes == null || tomlBytes.length == 0) {
                    String file = nestedPath.replace('\\', '/');
                    int slash = file.lastIndexOf('/');
                    String base = slash >= 0 ? file.substring(slash + 1) : file;
                    if (base.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                        base = base.substring(0, base.length() - 4);
                    }
                    String id = base;
                    int dash = base.indexOf('-');
                    if (dash > 0) {
                        id = base.substring(0, dash);
                    }
                    byId.putIfAbsent(id.toLowerCase(Locale.ROOT),
                            new JarInJarEntry(id, "?", null, nestedPath));
                    continue;
                }
                String toml = new String(tomlBytes, StandardCharsets.UTF_8);
                for (ParsedModBlock block : parseTomlMods(toml)) {
                    if (block.modId() == null || block.modId().isBlank()) {
                        continue;
                    }
                    byId.putIfAbsent(block.modId().toLowerCase(Locale.ROOT),
                            new JarInJarEntry(
                                    block.modId(),
                                    block.version() != null ? block.version() : "?",
                                    block.displayName(),
                                    nestedPath));
                }
            } catch (IOException ignored) {
                // best-effort
            }
        }
        return List.copyOf(byId.values());
    }

    static List<String> parseTomlMixinConfigs(String toml) {
        LinkedHashMap<String, Boolean> out = new LinkedHashMap<>();
        if (toml == null || toml.isBlank()) {
            return List.of();
        }
        for (String rawLine : toml.split("\\R")) {
            String line = rawLine.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).strip();
            String value = unquote(line.substring(eq + 1).strip());
            if ("config".equals(key) || "mixinConfig".equalsIgnoreCase(key)
                    || "mixinConfigs".equalsIgnoreCase(key)) {
                if (value.startsWith("[") && value.endsWith("]")) {
                    String inner = value.substring(1, value.length() - 1);
                    for (String part : inner.split(",")) {
                        String cfg = unquote(part.strip());
                        if (!cfg.isBlank()) {
                            out.putIfAbsent(cfg, Boolean.TRUE);
                        }
                    }
                } else if (!value.isBlank()) {
                    out.putIfAbsent(value, Boolean.TRUE);
                }
            }
        }
        return List.copyOf(out.keySet());
    }

    private static ModEntry fallbackFromFilename(Path jarPath) {
        return fallbackFromFilename(jarPath, false, null, List.of(), List.of());
    }

    private static ModEntry fallbackFromFilename(Path jarPath, boolean mcreator, String loaderHint) {
        return fallbackFromFilename(jarPath, mcreator, loaderHint, List.of(), List.of());
    }

    private static ModEntry fallbackFromFilename(Path jarPath, boolean mcreator, String loaderHint,
                                                 List<String> mixinConfigs) {
        return fallbackFromFilename(jarPath, mcreator, loaderHint, mixinConfigs, List.of());
    }

    private static ModEntry fallbackFromFilename(Path jarPath, boolean mcreator, String loaderHint,
                                                 List<String> mixinConfigs, List<JarInJarEntry> jarInJar) {
        String name = jarPath.getFileName().toString();
        if (name.endsWith(".jar")) {
            name = name.substring(0, name.length() - 4);
        }
        String id = name;
        String version = "?";
        int dash = name.indexOf('-');
        if (dash > 0) {
            id = name.substring(0, dash);
            version = name.substring(dash + 1);
        }
        return new ModEntry(id, version, null, null, null, null, List.of(),
                jarPath.getFileName().toString(), mcreator, loaderHint,
                mixinConfigs != null ? mixinConfigs : List.of(),
                jarInJar != null ? jarInJar : List.of());
    }

    private static String readManifestVersion(ZipFile zip) {
        ZipEntry mfEntry = zip.getEntry("META-INF/MANIFEST.MF");
        if (mfEntry == null || mfEntry.isDirectory()) {
            return null;
        }
        try (InputStream in = zip.getInputStream(mfEntry)) {
            var mf = new java.util.jar.Manifest(in);
            String ver = mf.getMainAttributes().getValue("Implementation-Version");
            if (ver != null && !ver.isBlank()) {
                return ver.strip();
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    private static String resolveBlockVersion(String rawVersion, String manifestVersion, Path jarPath, String modId) {
        if (rawVersion != null && !rawVersion.isBlank() && !rawVersion.strip().startsWith("${")) {
            return rawVersion;
        }
        if (manifestVersion != null && !manifestVersion.isBlank() && !manifestVersion.startsWith("${")) {
            return manifestVersion;
        }
        return versionFromFilename(jarPath, modId);
    }

    private static String versionFromFilename(Path jarPath, String modId) {
        if (jarPath == null || jarPath.getFileName() == null) {
            return "?";
        }
        String name = jarPath.getFileName().toString();
        if (name.endsWith(".jar")) {
            name = name.substring(0, name.length() - 4);
        }
        String prefix = modId + "-";
        if (name.startsWith(prefix)) {
            return name.substring(prefix.length());
        }
        return "?";
    }

    static ModLogo readLogo(ZipFile zip, String logoFile) {
        String path = normalizeLogoPath(logoFile);
        if (path == null) {
            return null;
        }
        ZipEntry entry = zip.getEntry(path);
        if (entry == null || entry.isDirectory()) {
            return null;
        }
        try (InputStream in = zip.getInputStream(entry)) {
            int[] size = pngSize(in.readNBytes(24));
            return size == null ? null : new ModLogo(path, size[0], size[1]);
        } catch (IOException e) {
            return null;
        }
    }

    static String normalizeLogoPath(String logoFile) {
        if (logoFile == null) {
            return null;
        }
        String p = logoFile.strip().replace('\\', '/');
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        if (p.isEmpty() || p.contains("..") || !p.toLowerCase(Locale.ROOT).endsWith(".png")) {
            return null;
        }
        return p;
    }

    /** Width and height from a PNG header, or null when the bytes are not a PNG. */
    public static int[] pngSize(byte[] header) {
        if (header == null || header.length < 24) {
            return null;
        }
        int[] sig = {0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        for (int i = 0; i < sig.length; i++) {
            if ((header[i] & 0xFF) != sig[i]) {
                return null;
            }
        }
        int w = readBigEndianInt(header, 16);
        int h = readBigEndianInt(header, 20);
        return w > 0 && h > 0 ? new int[] {w, h} : null;
    }

    private static int readBigEndianInt(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    private static void addLogoFields(JsonObject mod, ModLogo logo) {
        if (logo == null || mod.has("logo_path")) {
            return;
        }
        mod.addProperty("logo_path", logo.path());
        mod.addProperty("logo_w", logo.width());
        mod.addProperty("logo_h", logo.height());
    }

    private record ParsedModBlock(
            String modId,
            String version,
            String displayName,
            String description,
            String modLoader,
            String modType,
            List<ModDependency> dependencies,
            String logoFile) {
    }

    static List<ParsedModBlock> parseTomlMods(String toml) {
        List<ParsedModBlock> mods = new ArrayList<>();
        Map<String, String> modFields = new HashMap<>();
        Map<String, List<ModDependency>> depsByMod = new HashMap<>();
        Map<String, String> depFields = new HashMap<>();
        String depOwner = null;
        boolean inMod = false;
        boolean sawSection = false;
        Map<String, String> topFields = new HashMap<>();

        for (String rawLine : toml.split("\\R")) {
            String line = rawLine.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("[")) {
                sawSection = true;
            }
            if (line.startsWith("[[mods]]")) {
                flushDep(depOwner, depFields, depsByMod);
                depOwner = null;
                depFields = new HashMap<>();
                flushMod(mods, modFields);
                modFields = new HashMap<>();
                inMod = true;
                continue;
            }
            if (line.startsWith("[[dependencies.")) {
                inMod = false;
                flushMod(mods, modFields);
                modFields = new HashMap<>();
                flushDep(depOwner, depFields, depsByMod);
                depFields = new HashMap<>();
                int end = line.indexOf(']');
                String rawOwner = end > 15 ? line.substring(15, end).strip() : null;
                depOwner = rawOwner != null ? unquote(rawOwner) : null;
                continue;
            }
            if (line.startsWith("[[dependencies]]")) {
                inMod = false;
                flushMod(mods, modFields);
                modFields = new HashMap<>();
                flushDep(depOwner, depFields, depsByMod);
                depFields = new HashMap<>();
                depOwner = null;
                continue;
            }
            if (line.startsWith("[")) {
                inMod = false;
                flushMod(mods, modFields);
                modFields = new HashMap<>();
                flushDep(depOwner, depFields, depsByMod);
                depFields = new HashMap<>();
                depOwner = null;
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).strip();
            String value = unquote(line.substring(eq + 1).strip());
            if (depOwner != null) {
                depFields.put(key, value);
            } else if (inMod && depOwner == null) {
                modFields.put(key, value);
            } else if (!sawSection) {
                topFields.put(key, value);
            }
        }
        flushDep(depOwner, depFields, depsByMod);
        flushMod(mods, modFields);

        List<ParsedModBlock> merged = new ArrayList<>();
        for (ParsedModBlock block : mods) {
            List<ModDependency> deps = depsByMod.getOrDefault(block.modId(), List.of());
            merged.add(new ParsedModBlock(
                    block.modId(),
                    block.version(),
                    block.displayName(),
                    block.description(),
                    block.modLoader(),
                    block.modType(),
                    deps,
                    block.logoFile() != null ? block.logoFile() : topFields.get("logoFile")));
        }
        return merged;
    }

    private static void flushDep(String owner, Map<String, String> fields, Map<String, List<ModDependency>> depsByMod) {
        if (owner == null || owner.isBlank()) {
            return;
        }
        ModDependency dep = parseDependency(fields);
        if (dep == null) {
            return;
        }
        depsByMod.computeIfAbsent(owner, k -> new ArrayList<>()).add(dep);
    }

    private static void flushMod(List<ParsedModBlock> mods, Map<String, String> current) {
        if (current.isEmpty()) {
            return;
        }
        String modId = current.get("modId");
        if (modId == null || modId.isBlank()) {
            return;
        }
        mods.add(new ParsedModBlock(
                modId,
                current.get("version"),
                current.get("displayName"),
                current.get("description"),
                current.get("modLoader"),
                current.get("modType"),
                List.of(),
                current.get("logoFile")));
    }

    private static ModDependency parseDependency(Map<String, String> fields) {
        String modId = fields.get("modId");
        if (modId == null || modId.isBlank()) {
            return null;
        }
        String rawType = fields.get("type");
        String normType = rawType != null ? rawType.strip().toLowerCase(Locale.ROOT) : "";
        boolean hasMandatory = fields.containsKey("mandatory");
        String type;
        boolean mandatory;
        if ("incompatible".equals(normType) || "discouraged".equals(normType) || "optional".equals(normType)) {
            type = normType;
            mandatory = false;
        } else if ("required".equals(normType)) {
            type = "required";
            mandatory = true;
        } else if (!normType.isEmpty()) {
            type = rawType.strip();
            mandatory = !hasMandatory || Boolean.parseBoolean(fields.get("mandatory"));
        } else {
            mandatory = !hasMandatory || Boolean.parseBoolean(fields.get("mandatory"));
            type = mandatory ? "required" : "optional";
        }
        String versionRange = fields.get("versionRange");
        if (versionRange != null && versionRange.isBlank()) {
            versionRange = null;
        }
        return new ModDependency(modId, type, mandatory, fields.get("side"), versionRange);
    }

    /**
     * Reads one TOML scalar: drops an end-of-line comment ({@code modId="veil" #mandatory}) that
     * sits outside quotes, then the surrounding quotes. Also used to heal ids stored by older builds.
     */
    public static String unquote(String value) {
        if (value == null) {
            return null;
        }
        value = value.strip();
        if (value.startsWith("\"\"\"")) {
            int end = value.indexOf("\"\"\"", 3);
            return end > 0 ? value.substring(3, end).strip() : value.substring(3).strip();
        }
        if (!value.startsWith("'''")) {
            value = stripTomlComment(value);
        }
        if (value.length() >= 2
                && ((value.startsWith("\"") && value.endsWith("\""))
                || (value.startsWith("'") && value.endsWith("'")))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    /** Cuts a {@code #} comment that sits outside any quotes. */
    static String stripTomlComment(String value) {
        char quote = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (quote != 0) {
                if (c == '\\' && quote == '"') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '#') {
                return value.substring(0, i).stripTrailing();
            }
        }
        return value;
    }

}
