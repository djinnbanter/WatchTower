package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.Gson;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.util.Json;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Headless jar class/package index (CA-19). Nested jarjar scanned one level only.
 * Cache: {@code watchtower/forensics-cache.json} keyed by jar path + size + mtime.
 */
public final class JarClassIndex {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final long MAX_NESTED_BYTES = 64L * 1024L * 1024L;
    private static final int MAX_MATCHES = 200;

    public record Match(String modId, String jar, String innerPath, String source) {
    }

    public record BuildStats(
            String builtAt,
            int jarCount,
            int entryCount,
            boolean fromCache,
            int jarsRebuilt,
            int jarsReused
    ) {
        public BuildStats(String builtAt, int jarCount, int entryCount, boolean fromCache) {
            this(builtAt, jarCount, entryCount, fromCache,
                    fromCache ? 0 : jarCount,
                    fromCache ? jarCount : 0);
        }
    }

    private final Map<String, List<Match>> byClassPath;
    private final Map<String, List<Match>> bySimpleName;
    private final Map<String, Map<String, Integer>> packageCounts; // package -> jarKey -> count
    private final BuildStats stats;
    private final Map<String, JarFingerprint> fingerprints;

    private JarClassIndex(
            Map<String, List<Match>> byClassPath,
            Map<String, List<Match>> bySimpleName,
            Map<String, Map<String, Integer>> packageCounts,
            BuildStats stats,
            Map<String, JarFingerprint> fingerprints) {
        this.byClassPath = byClassPath;
        this.bySimpleName = bySimpleName;
        this.packageCounts = packageCounts;
        this.stats = stats;
        this.fingerprints = fingerprints;
    }

    public BuildStats stats() {
        return stats;
    }

    public static String fingerprintToken(Path modsDir) {
        StringBuilder token = new StringBuilder();
        for (Map.Entry<String, JarFingerprint> entry : fingerprintModsDir(modsDir).entrySet()) {
            token.append(entry.getKey())
                    .append('\n')
                    .append(entry.getValue().size())
                    .append('\n')
                    .append(entry.getValue().mtime())
                    .append('\n');
        }
        return token.toString();
    }

    public boolean isStale(Path modsDir) {
        if (modsDir == null || !Files.isDirectory(modsDir)) {
            return fingerprints.isEmpty();
        }
        Map<String, JarFingerprint> current = fingerprintModsDir(modsDir);
        return !current.equals(fingerprints);
    }

    public List<Match> findClass(String query, boolean includeNested) {
        String normalized = normalizeClassQuery(query);
        if (normalized == null || normalized.isBlank()) {
            return List.of();
        }
        Set<String> seen = new LinkedHashSet<>();
        List<Match> out = new ArrayList<>();
        appendMatches(out, seen, byClassPath.get(normalized), includeNested);
        if (out.isEmpty()) {
            String simple = simpleName(normalized);
            appendMatches(out, seen, bySimpleName.get(simple), includeNested);
        }
        if (out.size() > MAX_MATCHES) {
            return new ArrayList<>(out.subList(0, MAX_MATCHES));
        }
        return out;
    }

    /**
     * The mod ids whose jars hold exactly this class. An inner class is read as the class around it. A class with the
     * same simple name in another package, and a parent package, are no answer.
     */
    public Set<String> modsOwningClass(String className) {
        String normalized = normalizeClassQuery(className);
        Set<String> out = new LinkedHashSet<>();
        if (normalized == null) {
            return out;
        }
        int dollar = normalized.indexOf('$');
        for (Match m : byClassPath.getOrDefault(dollar > 0 ? normalized.substring(0, dollar) : normalized, List.of())) {
            out.add(m.modId() == null ? "" : m.modId().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    public List<Match> findPackage(String packageName, String mode) {
        String pkg = normalizePackage(packageName);
        if (pkg == null || pkg.isBlank()) {
            return List.of();
        }
        boolean prefix = mode == null || mode.isBlank()
                || "prefix".equalsIgnoreCase(mode);
        List<Match> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Map.Entry<String, Map<String, Integer>> e : packageCounts.entrySet()) {
            String key = e.getKey();
            boolean hit = prefix ? key.equals(pkg) || key.startsWith(pkg + "/")
                    : key.equals(pkg);
            if (!hit) {
                continue;
            }
            for (Map.Entry<String, Integer> jarHit : e.getValue().entrySet()) {
                String jarKey = jarHit.getKey();
                String[] parts = jarKey.split("\\|", 2);
                String modId = parts.length > 0 ? parts[0] : "unknown";
                String jar = parts.length > 1 ? parts[1] : jarKey;
                String dedupe = modId + "|" + jar + "|" + key;
                if (!seen.add(dedupe)) {
                    continue;
                }
                out.add(new Match(modId, jar, key, "jar_entry_scan"));
                if (out.size() >= MAX_MATCHES) {
                    return out;
                }
            }
        }
        return out;
    }

    /**
     * The mod ids whose jars hold classes in this package, read at the longest indexed package that is the given path
     * or a parent of it. An exact match is always allowed; a parent must have at least 3 segments. Empty when nothing matches (also for a cold index). Slashes or dots both work.
     */
    public Set<String> modsOwningPackage(String packagePath) {
        String pkg = normalizePackage(packagePath);
        Set<String> out = new LinkedHashSet<>();
        if (pkg == null || pkg.isBlank()) {
            return out;
        }
        String probe = pkg;
        while (true) {
            Map<String, Integer> jars = packageCounts.get(probe);
            if (jars != null && !jars.isEmpty()) {
                for (String jarKey : jars.keySet()) {
                    int bar = jarKey.indexOf('|');
                    out.add(bar >= 0 ? jarKey.substring(0, bar) : jarKey);
                }
                return out;
            }
            int slash = probe.lastIndexOf('/');
            if (slash <= 0) {
                return out;
            }
            probe = probe.substring(0, slash);
            // A parent with fewer than 3 segments (com, net, com.vendor) is too broad to name a mod.
            if (probe.split("/").length < 3) {
                return out;
            }
        }
    }

    public boolean truncated(List<Match> matches) {
        return matches != null && matches.size() >= MAX_MATCHES;
    }

    public static JarClassIndex build(Path modsDir, JsonArray mods, Path cacheFile) throws IOException {
        return build(modsDir, mods, cacheFile, Integer.MAX_VALUE);
    }

    public static JarClassIndex build(Path modsDir, JsonArray mods, Path cacheFile, int maxJarsPerWake)
            throws IOException {
        Map<String, String> jarToMod = jarToModId(mods);
        Map<String, JarFingerprint> currentFps = fingerprintModsDir(modsDir);
        CachedPayload prior = cacheFile != null ? loadCachePayload(cacheFile) : null;

        if (prior != null && prior.fingerprints().equals(currentFps)) {
            BuildStats stats = new BuildStats(
                    prior.builtAt(),
                    prior.jarCount(),
                    prior.entryCount(),
                    true,
                    0,
                    currentFps.size());
            return new JarClassIndex(prior.byClassPath(), prior.bySimpleName(), prior.packageCounts(), stats, currentFps);
        }

        Map<String, List<Match>> byClass = new HashMap<>();
        Map<String, List<Match>> bySimple = new HashMap<>();
        Map<String, Map<String, Integer>> packages = new HashMap<>();
        int jarsReused = 0;
        int jarsRebuilt = 0;
        int rebuildBudget = Math.max(1, maxJarsPerWake);

        if (prior != null) {
            byClass.putAll(deepCopyMatches(prior.byClassPath()));
            bySimple.putAll(deepCopyMatches(prior.bySimpleName()));
            packages.putAll(deepCopyPackages(prior.packageCounts()));

            Set<String> removedOrChanged = new LinkedHashSet<>();
            for (String jar : prior.fingerprints().keySet()) {
                if (!currentFps.containsKey(jar) || !currentFps.get(jar).equals(prior.fingerprints().get(jar))) {
                    removedOrChanged.add(jar);
                }
            }
            for (String jar : removedOrChanged) {
                stripJar(jar, byClass, bySimple, packages);
            }
            for (Map.Entry<String, JarFingerprint> e : currentFps.entrySet()) {
                String jar = e.getKey();
                JarFingerprint old = prior.fingerprints().get(jar);
                if (old != null && old.equals(e.getValue())) {
                    jarsReused++;
                } else {
                    if (jarsRebuilt >= rebuildBudget) {
                        continue;
                    }
                    jarsRebuilt++;
                    String modId = jarToMod.getOrDefault(jar.toLowerCase(Locale.ROOT), guessModId(jar));
                    Path jarPath = modsDir.resolve(jar);
                    if (Files.isRegularFile(jarPath)) {
                        scanJar(jarPath, modId, jar, byClass, bySimple, packages);
                    }
                }
            }
        } else {
            if (modsDir != null && Files.isDirectory(modsDir)) {
                try (DirectoryStream<Path> stream = Files.newDirectoryStream(modsDir, "*.jar")) {
                    for (Path jar : stream) {
                        if (jarsRebuilt >= rebuildBudget) {
                            break;
                        }
                        jarsRebuilt++;
                        String jarName = jar.getFileName().toString();
                        String modId = jarToMod.getOrDefault(jarName.toLowerCase(Locale.ROOT), guessModId(jarName));
                        scanJar(jar, modId, jarName, byClass, bySimple, packages);
                    }
                }
            }
        }

        int entryCount = countEntries(byClass);
        int jarCount = currentFps.size();
        BuildStats stats = new BuildStats(
                Instant.now().toString(),
                jarCount,
                entryCount,
                false,
                jarsRebuilt,
                jarsReused);
        JarClassIndex index = new JarClassIndex(byClass, bySimple, packages, stats, currentFps);
        if (cacheFile != null) {
            saveCache(cacheFile, index);
        }
        return index;
    }

    public static String normalizeClassQuery(String query) {
        if (query == null) {
            return null;
        }
        String q = query.strip();
        if (q.isEmpty()) {
            return null;
        }
        if (q.endsWith(".class")) {
            q = q.substring(0, q.length() - 6);
        }
        q = q.replace('.', '/');
        while (q.startsWith("/")) {
            q = q.substring(1);
        }
        return q;
    }

    public static Path defaultCachePath(String serverDir) {
        if (serverDir == null || serverDir.isBlank()) {
            return null;
        }
        return WatchtowerFiles.forensicsCache(Path.of(serverDir));
    }

    /**
     * Load forensics-cache.json only when fingerprints still match mods/. Never rebuilds
     * (status/L3 classify without {@code FORENSICS_INDEX_ON_REPORT}).
     */
    public static JarClassIndex loadCached(Path modsDir, Path cacheFile) throws IOException {
        if (cacheFile == null) {
            return null;
        }
        Map<String, JarFingerprint> fps = fingerprintModsDir(modsDir);
        return loadCache(cacheFile, fps);
    }

    /**
     * Best-effort cache header for status UI when the fingerprint is stale (no jar walk).
     */
    public static BuildStats peekCacheStats(Path cacheFile) {
        if (cacheFile == null || !Files.isRegularFile(cacheFile)) {
            return null;
        }
        // Streamed: the class list is counted and skipped, never held as one JSON object per class.
        try (JsonReader in = new JsonReader(Files.newBufferedReader(cacheFile, StandardCharsets.UTF_8))) {
            int jarCount = 0;
            int entryCount = 0;
            String builtAt = null;
            if (in.peek() != JsonToken.BEGIN_OBJECT) {
                return null;
            }
            in.beginObject();
            while (in.hasNext()) {
                String name = in.nextName();
                if ("jar_count".equals(name) && in.peek() == JsonToken.NUMBER) {
                    jarCount = in.nextInt();
                } else if ("built_at".equals(name) && in.peek() == JsonToken.STRING) {
                    builtAt = in.nextString();
                } else if ("classes".equals(name) && in.peek() == JsonToken.BEGIN_ARRAY) {
                    in.beginArray();
                    while (in.hasNext()) {
                        in.skipValue();
                        entryCount++;
                    }
                    in.endArray();
                } else {
                    in.skipValue();
                }
            }
            in.endObject();
            return new BuildStats(builtAt, jarCount, entryCount, true);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void appendMatches(List<Match> out, Set<String> seen, List<Match> src, boolean includeNested) {
        if (src == null) {
            return;
        }
        for (Match m : src) {
            if (!includeNested && m.innerPath() != null && m.innerPath().contains("!/")) {
                continue;
            }
            String key = m.modId() + "|" + m.jar() + "|" + m.innerPath();
            if (seen.add(key)) {
                out.add(m);
            }
        }
    }

    private static int scanJar(
            Path jar,
            String modId,
            String jarName,
            Map<String, List<Match>> byClass,
            Map<String, List<Match>> bySimple,
            Map<String, Map<String, Integer>> packages) {
        int count = 0;
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName().replace('\\', '/');
                if (name.endsWith(".class") && !name.contains("META-INF/")) {
                    count += recordClass(modId, jarName, name, null, byClass, bySimple, packages);
                } else if (name.toLowerCase(Locale.ROOT).endsWith(".jar") && entry.getSize() <= MAX_NESTED_BYTES) {
                    count += scanNested(zip, entry, modId, jarName, byClass, bySimple, packages);
                }
            }
        } catch (IOException ignored) {
            // leave jar unscanned; caller can still use log-based forensics
        }
        return count;
    }

    private static int scanNested(
            ZipFile zip,
            ZipEntry nested,
            String modId,
            String jarName,
            Map<String, List<Match>> byClass,
            Map<String, List<Match>> bySimple,
            Map<String, Map<String, Integer>> packages) {
        int count = 0;
        try (InputStream in = zip.getInputStream(nested);
             ZipInputStream zis = new ZipInputStream(in)) {
            ZipEntry child;
            while ((child = zis.getNextEntry()) != null) {
                if (child.isDirectory()) {
                    continue;
                }
                String childName = child.getName().replace('\\', '/');
                if (childName.endsWith(".class") && !childName.contains("META-INF/")) {
                    String inner = jarName + "!/" + nested.getName().replace('\\', '/') + "!/" + childName;
                    // one-level nested path reported as outer!/nested.jar path to class via entry name
                    String reportInner = nested.getName().replace('\\', '/') + "!/" + childName;
                    count += recordClass(modId, jarName, childName, reportInner, byClass, bySimple, packages);
                }
            }
        } catch (IOException ignored) {
            // nested jar unreadable
        }
        return count;
    }

    private static int recordClass(
            String modId,
            String jarName,
            String classPath,
            String innerPath,
            Map<String, List<Match>> byClass,
            Map<String, List<Match>> bySimple,
            Map<String, Map<String, Integer>> packages) {
        String path = classPath.endsWith(".class")
                ? classPath.substring(0, classPath.length() - 6)
                : classPath;
        path = path.replace('\\', '/');
        String reportPath = innerPath != null ? jarName + "!/" + innerPath : path;
        Match match = new Match(modId, jarName, reportPath, "jar_entry_scan");
        byClass.computeIfAbsent(path, k -> new ArrayList<>()).add(match);
        String simple = simpleName(path);
        bySimple.computeIfAbsent(simple, k -> new ArrayList<>()).add(match);
        String pkg = packageOf(path);
        if (pkg != null) {
            String jarKey = modId + "|" + jarName;
            packages.computeIfAbsent(pkg, k -> new HashMap<>())
                    .merge(jarKey, 1, Integer::sum);
        }
        return 1;
    }

    private static String simpleName(String classPath) {
        int slash = classPath.lastIndexOf('/');
        String name = slash >= 0 ? classPath.substring(slash + 1) : classPath;
        int dollar = name.indexOf('$');
        return dollar >= 0 ? name.substring(0, dollar) : name;
    }

    private static String packageOf(String classPath) {
        int slash = classPath.lastIndexOf('/');
        return slash > 0 ? classPath.substring(0, slash) : null;
    }

    private static String normalizePackage(String packageName) {
        if (packageName == null) {
            return null;
        }
        String p = packageName.strip().replace('.', '/');
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    private static Map<String, String> jarToModId(JsonArray mods) {
        Map<String, String> map = new HashMap<>();
        if (mods == null) {
            return map;
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            String id = Json.str(mod, "id", null);
            if (id == null) {
                id = Json.str(mod, "mod_id", null);
            }
            String jar = Json.str(mod, "jar_file", null);
            if (jar == null) {
                jar = Json.str(mod, "jar", null);
            }
            if (id != null && jar != null) {
                map.put(jar.toLowerCase(Locale.ROOT), id);
            }
        }
        return map;
    }

    private static String guessModId(String jarName) {
        String base = jarName;
        int dash = base.lastIndexOf('-');
        if (dash > 0) {
            base = base.substring(0, dash);
        }
        if (base.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            base = base.substring(0, base.length() - 4);
        }
        return base.toLowerCase(Locale.ROOT).replace(' ', '_');
    }

    private record JarFingerprint(long size, long mtime) {
    }

    private static Map<String, JarFingerprint> fingerprintModsDir(Path modsDir) {
        Map<String, JarFingerprint> map = new LinkedHashMap<>();
        if (modsDir == null || !Files.isDirectory(modsDir)) {
            return map;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(modsDir, "*.jar")) {
            List<Path> jars = new ArrayList<>();
            for (Path jar : stream) {
                jars.add(jar);
            }
            jars.sort(Path::compareTo);
            for (Path jar : jars) {
                try {
                    map.put(jar.getFileName().toString(),
                            new JarFingerprint(Files.size(jar), Files.getLastModifiedTime(jar).toMillis()));
                } catch (IOException ignored) {
                    // skip
                }
            }
        } catch (IOException ignored) {
            // empty
        }
        return map;
    }

    private static void saveCache(Path cacheFile, JarClassIndex index) throws IOException {
        Files.createDirectories(cacheFile.getParent());
        // Written row by row; no tree of the whole class list is built first.
        SafeFiles.writeStream(cacheFile, out -> {
            try (JsonWriter w = new JsonWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8))) {
                w.setHtmlSafe(false);
                w.beginObject();
                w.name("built_at").value(index.stats.builtAt());
                w.name("jar_count").value(index.stats.jarCount());
                w.name("entry_count").value(index.stats.entryCount());
                w.name("fingerprints").beginObject();
                for (Map.Entry<String, JarFingerprint> e : index.fingerprints.entrySet()) {
                    w.name(e.getKey()).beginObject();
                    w.name("size").value(e.getValue().size());
                    w.name("mtime").value(e.getValue().mtime());
                    w.endObject();
                }
                w.endObject();
                w.name("classes").beginArray();
                for (Map.Entry<String, List<Match>> e : index.byClassPath.entrySet()) {
                    for (Match m : e.getValue()) {
                        w.beginObject();
                        w.name("class").value(e.getKey());
                        if (m.modId() != null) {
                            w.name("mod_id").value(m.modId());
                        }
                        if (m.jar() != null) {
                            w.name("jar").value(m.jar());
                        }
                        if (m.innerPath() != null) {
                            w.name("inner_path").value(m.innerPath());
                        }
                        w.endObject();
                    }
                }
                w.endArray();
                w.endObject();
            }
        }, Durability.NO_SYNC);
    }

    private static JarClassIndex loadCache(Path cacheFile, Map<String, JarFingerprint> current)
            throws IOException {
        CachedPayload prior = loadCachePayload(cacheFile);
        if (prior == null || !prior.fingerprints().equals(current)) {
            return null;
        }
        BuildStats stats = new BuildStats(
                prior.builtAt(),
                prior.jarCount(),
                prior.entryCount(),
                true,
                0,
                current.size());
        return new JarClassIndex(
                prior.byClassPath(),
                prior.bySimpleName(),
                prior.packageCounts(),
                stats,
                current);
    }

    private record CachedPayload(
            Map<String, List<Match>> byClassPath,
            Map<String, List<Match>> bySimpleName,
            Map<String, Map<String, Integer>> packageCounts,
            Map<String, JarFingerprint> fingerprints,
            String builtAt,
            int jarCount,
            int entryCount
    ) {
    }

    private static CachedPayload loadCachePayload(Path cacheFile) throws IOException {
        if (!Files.isRegularFile(cacheFile)) {
            return null;
        }
        Map<String, JarFingerprint> fps = null;
        Map<String, List<Match>> byClass = new HashMap<>();
        Map<String, List<Match>> bySimple = new HashMap<>();
        Map<String, Map<String, Integer>> packages = new HashMap<>();
        boolean sawClasses = false;
        int entryCount = 0;
        Integer jarCountField = null;
        String builtAtField = null;
        // Streamed: each class row goes straight into the lookup maps; no tree of the whole file is held.
        try (JsonReader in = new JsonReader(Files.newBufferedReader(cacheFile, StandardCharsets.UTF_8))) {
            if (in.peek() != JsonToken.BEGIN_OBJECT) {
                return null;
            }
            in.beginObject();
            while (in.hasNext()) {
                String name = in.nextName();
                if ("fingerprints".equals(name) && in.peek() == JsonToken.BEGIN_OBJECT) {
                    fps = new LinkedHashMap<>();
                    in.beginObject();
                    while (in.hasNext()) {
                        String jarName = in.nextName();
                        if (in.peek() != JsonToken.BEGIN_OBJECT) {
                            in.skipValue();
                            continue;
                        }
                        long size = 0;
                        long mtime = 0;
                        in.beginObject();
                        while (in.hasNext()) {
                            String f = in.nextName();
                            if ("size".equals(f) && in.peek() == JsonToken.NUMBER) {
                                size = in.nextLong();
                            } else if ("mtime".equals(f) && in.peek() == JsonToken.NUMBER) {
                                mtime = in.nextLong();
                            } else {
                                in.skipValue();
                            }
                        }
                        in.endObject();
                        fps.put(jarName, new JarFingerprint(size, mtime));
                    }
                    in.endObject();
                } else if ("classes".equals(name) && in.peek() == JsonToken.BEGIN_ARRAY) {
                    sawClasses = true;
                    in.beginArray();
                    while (in.hasNext()) {
                        if (in.peek() != JsonToken.BEGIN_OBJECT) {
                            in.skipValue();
                            continue;
                        }
                        String classPath = null;
                        String modId = null;
                        String jar = null;
                        String inner = null;
                        in.beginObject();
                        while (in.hasNext()) {
                            String f = in.nextName();
                            if (in.peek() != JsonToken.STRING) {
                                in.skipValue();
                            } else if ("class".equals(f)) {
                                classPath = in.nextString();
                            } else if ("mod_id".equals(f)) {
                                modId = in.nextString();
                            } else if ("jar".equals(f)) {
                                jar = in.nextString();
                            } else if ("inner_path".equals(f)) {
                                inner = in.nextString();
                            } else {
                                in.skipValue();
                            }
                        }
                        in.endObject();
                        if (classPath == null || jar == null) {
                            continue;
                        }
                        Match match = new Match(modId != null ? modId : "unknown", jar,
                                inner != null ? inner : classPath, "jar_entry_scan");
                        byClass.computeIfAbsent(classPath, k -> new ArrayList<>()).add(match);
                        bySimple.computeIfAbsent(simpleName(classPath), k -> new ArrayList<>()).add(match);
                        String pkg = packageOf(classPath);
                        if (pkg != null) {
                            packages.computeIfAbsent(pkg, k -> new HashMap<>())
                                    .merge((modId != null ? modId : "unknown") + "|" + jar, 1, Integer::sum);
                        }
                        entryCount++;
                    }
                    in.endArray();
                } else if ("jar_count".equals(name) && in.peek() == JsonToken.NUMBER) {
                    jarCountField = in.nextInt();
                } else if ("built_at".equals(name) && in.peek() == JsonToken.STRING) {
                    builtAtField = in.nextString();
                } else {
                    in.skipValue();
                }
            }
            in.endObject();
        } catch (IOException | RuntimeException e) {
            // A cache that cannot be read is a cache that is not there: the caller rebuilds it.
            return null;
        }
        if (fps == null || !sawClasses) {
            return null;
        }
        int jarCount = jarCountField != null ? jarCountField : fps.size();
        String builtAt = builtAtField != null ? builtAtField : Instant.now().toString();
        return new CachedPayload(byClass, bySimple, packages, fps, builtAt, jarCount, entryCount);
    }

    private static void stripJar(
            String jarName,
            Map<String, List<Match>> byClass,
            Map<String, List<Match>> bySimple,
            Map<String, Map<String, Integer>> packages) {
        stripJarFromMatchMap(jarName, byClass);
        stripJarFromMatchMap(jarName, bySimple);
        List<String> emptyPkgs = new ArrayList<>();
        for (Map.Entry<String, Map<String, Integer>> e : packages.entrySet()) {
            e.getValue().entrySet().removeIf(je -> {
                String jarKey = je.getKey();
                int bar = jarKey.indexOf('|');
                String jar = bar >= 0 ? jarKey.substring(bar + 1) : jarKey;
                return jarName.equals(jar);
            });
            if (e.getValue().isEmpty()) {
                emptyPkgs.add(e.getKey());
            }
        }
        for (String pkg : emptyPkgs) {
            packages.remove(pkg);
        }
    }

    private static void stripJarFromMatchMap(String jarName, Map<String, List<Match>> map) {
        List<String> emptyKeys = new ArrayList<>();
        for (Map.Entry<String, List<Match>> e : map.entrySet()) {
            e.getValue().removeIf(m -> jarName.equals(m.jar()));
            if (e.getValue().isEmpty()) {
                emptyKeys.add(e.getKey());
            }
        }
        for (String k : emptyKeys) {
            map.remove(k);
        }
    }

    private static Map<String, List<Match>> deepCopyMatches(Map<String, List<Match>> src) {
        Map<String, List<Match>> out = new HashMap<>();
        for (Map.Entry<String, List<Match>> e : src.entrySet()) {
            out.put(e.getKey(), new ArrayList<>(e.getValue()));
        }
        return out;
    }

    private static Map<String, Map<String, Integer>> deepCopyPackages(Map<String, Map<String, Integer>> src) {
        Map<String, Map<String, Integer>> out = new HashMap<>();
        for (Map.Entry<String, Map<String, Integer>> e : src.entrySet()) {
            out.put(e.getKey(), new HashMap<>(e.getValue()));
        }
        return out;
    }

    private static int countEntries(Map<String, List<Match>> byClass) {
        int n = 0;
        for (List<Match> list : byClass.values()) {
            n += list.size();
        }
        return n;
    }

}
