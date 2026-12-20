package dev.mcstatus.watchtower.core.collect.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import dev.mcstatus.watchtower.core.collect.snapshot.ExtrasCollector;
import dev.mcstatus.watchtower.core.fs.HostProbes;
import dev.mcstatus.watchtower.core.fs.ProcessRunner;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * {@code du} scan of world dimension folders for storage breakdown.
 */
public final class DimensionStorageScanner {

    private static final int MAX_DU_CALLS = 24;
    private static final int MAX_OTHER_ENTRIES = 12;
    /** Top jars shown in storage treemap / share tables before an "Other jars" bucket. */
    private static final int MAX_MOD_ENTRIES = 40;
    private static final int DU_TIMEOUT_SEC = 15;
    /** Top-level names already covered by world / mods / logs (or backup) cards. */
    private static final Set<String> OTHER_SKIP = Set.of(
            "world", "mods", "logs", "dim-1", "dim1", "backups", "backup"
    );

    private DimensionStorageScanner() {
    }

    public static JsonObject scan(String serverDir) {
        return scan(serverDir, true);
    }

    public static JsonObject scan(String serverDir, boolean enabled) {
        return scan(serverDir, enabled, DimensionStorageScanner::duBytes);
    }

    /** Test seam: {@code du} stand-in. */
    static JsonObject scan(String serverDir, boolean enabled, Function<String, Long> du) {
        JsonObject result = new JsonObject();
        if (!enabled || serverDir == null || serverDir.isBlank()) {
            return result;
        }
        Path root = Path.of(serverDir);
        if (!Files.isDirectory(root)) {
            return result;
        }

        // The world folder is whatever server.properties says (default "world"); it may hold spaces or a sub-folder.
        String levelName = ServerPropertiesReader.read(root).levelName();
        Path worldPath = root.resolve(levelName).normalize();
        if (!worldPath.startsWith(root.normalize())) {
            worldPath = root.resolve("world").normalize();
        }

        Map<String, Target> targets = new LinkedHashMap<>();
        addIfDir(targets, worldPath, "overworld", "Overworld");
        addIfDir(targets, root.resolve("DIM-1"), "nether", "Nether");
        addIfDir(targets, root.resolve("DIM1"), "end", "End");
        addIfDir(targets, worldPath.resolve("DIM-1"), "nether", "Nether");
        addIfDir(targets, worldPath.resolve("DIM1"), "end", "End");

        try (DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
            for (Path p : stream) {
                String name = p.getFileName().toString();
                if (Files.isDirectory(p) && name.startsWith("DIM-")) {
                    String id = name.toLowerCase(Locale.ROOT).replace('-', '_');
                    addIfDir(targets, p, id, name);
                }
            }
        } catch (IOException ignored) {
            // skip
        }

        Path dimensions = worldPath.resolve("dimensions");
        if (Files.isDirectory(dimensions)) {
            try (DirectoryStream<Path> mods = Files.newDirectoryStream(dimensions)) {
                for (Path modDir : mods) {
                    if (!Files.isDirectory(modDir)) {
                        continue;
                    }
                    String modName = modDir.getFileName().toString();
                    try (DirectoryStream<Path> dims = Files.newDirectoryStream(modDir)) {
                        for (Path dimDir : dims) {
                            if (!Files.isDirectory(dimDir)) {
                                continue;
                            }
                            String dimName = dimDir.getFileName().toString();
                            String id = "mod:" + modName + "/" + dimName;
                            String label = modName + " / " + dimName;
                            addIfDir(targets, dimDir, id, label);
                        }
                    } catch (IOException ignored) {
                        // skip mod
                    }
                }
            } catch (IOException ignored) {
                // skip
            }
        }

        List<Target> list = new ArrayList<>(targets.values());
        if (list.size() > MAX_DU_CALLS) {
            list = list.subList(0, MAX_DU_CALLS);
        }

        Map<String, Long> measured = new HashMap<>();
        Function<Path, Long> once = path -> measured.computeIfAbsent(path.normalize().toString(),
                k -> du.apply(path.toString()));
        JsonArray byDimension = new JsonArray();
        boolean hasWorldDir = Files.isDirectory(worldPath);

        for (Target t : list) {
            Long bytes = once.apply(t.path);
            if (bytes == null) {
                continue;
            }
            JsonObject dim = new JsonObject();
            dim.addProperty("id", t.id);
            dim.addProperty("path", root.relativize(t.path).toString().replace('\\', '/'));
            dim.addProperty("label", t.label);
            dim.addProperty("gb", round2(bytes / (1024.0 * 1024.0 * 1024.0)));
            byDimension.add(dim);
        }

        if (byDimension.isEmpty()) {
            return ExtrasCollector.collectStorage(serverDir);
        }

        long worldTotal = 0;
        if (hasWorldDir) {
            Long worldOnly = once.apply(worldPath);
            if (worldOnly != null) {
                worldTotal += worldOnly;
            }
        }
        for (Target t : list) {
            Path normalized = t.path.toAbsolutePath().normalize();
            if (hasWorldDir && normalized.startsWith(worldPath.toAbsolutePath().normalize())) {
                continue;
            }
            if (hasWorldDir && normalized.equals(worldPath.toAbsolutePath().normalize())) {
                continue;
            }
            Long bytes = once.apply(t.path);
            if (bytes != null) {
                worldTotal += bytes;
            }
        }

        result.addProperty("world_bytes", worldTotal);
        result.addProperty("world_gb", round2(worldTotal / (1024.0 * 1024.0 * 1024.0)));
        result.add("by_dimension", byDimension);

        Long serverB = du.apply(serverDir);
        if (serverB != null) {
            result.addProperty("server_dir_bytes", serverB);
            result.addProperty("server_dir_gb", round2(serverB / (1024.0 * 1024.0 * 1024.0)));
            result.addProperty("total_gb", round2(serverB / (1024.0 * 1024.0 * 1024.0)));
        }

        attachCategoryBreakdowns(root, result);
        return result;
    }

    /** Logs file groups, top-level "other" folders, and mods folder size. */
    public static void attachCategoryBreakdowns(Path root, JsonObject result) {
        if (root == null || result == null) {
            return;
        }
        attachLogsBreakdown(root, result);
        attachModsSize(root, result);
        attachOtherBreakdown(root, result);
    }

    private static void attachLogsBreakdown(Path root, JsonObject result) {
        Path logsDir = root.resolve("logs");
        if (!Files.isDirectory(logsDir)) {
            return;
        }
        long latest = 0;
        long debug = 0;
        long archives = 0;
        long other = 0;
        try (Stream<Path> walk = Files.walk(logsDir, 4)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                if (!Files.isRegularFile(p)) {
                    continue;
                }
                long sz;
                try {
                    sz = Files.size(p);
                } catch (IOException e) {
                    continue;
                }
                String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                if (name.equals("latest.log")) {
                    latest += sz;
                } else if (name.equals("debug.log") || name.startsWith("debug.log.")) {
                    debug += sz;
                } else if (name.endsWith(".gz") || name.endsWith(".zip") || name.endsWith(".xz")
                        || name.endsWith(".bz2")) {
                    archives += sz;
                } else {
                    other += sz;
                }
            }
        } catch (IOException ignored) {
            // keep any du-based logs_* already on result
            return;
        }

        long total = latest + debug + archives + other;
        if (total <= 0) {
            return;
        }
        JsonArray byLogs = new JsonArray();
        addShareRow(byLogs, "latest", "logs/latest.log", "latest.log", latest);
        addShareRow(byLogs, "debug", "logs/debug.log", "debug.log", debug);
        addShareRow(byLogs, "archives", "logs/*.gz", "Rotated archives", archives);
        addShareRow(byLogs, "other_logs", "logs", "Other log files", other);
        result.add("by_logs", byLogs);
        result.addProperty("logs_bytes", total);
        result.addProperty("logs_mb", Math.round(total / (1024.0 * 1024.0) * 10.0) / 10.0);
        result.addProperty("logs_gb", round2(total / (1024.0 * 1024.0 * 1024.0)));
    }

    private static void attachModsSize(Path root, JsonObject result) {
        Path modsDir = root.resolve("mods");
        if (!Files.isDirectory(modsDir)) {
            return;
        }

        List<ShareRow> jars = new ArrayList<>();
        long jarTotal = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(modsDir, "*.jar")) {
            for (Path p : stream) {
                if (!Files.isRegularFile(p)) {
                    continue;
                }
                long sz;
                try {
                    sz = Files.size(p);
                } catch (IOException e) {
                    continue;
                }
                if (sz <= 0) {
                    continue;
                }
                String name = p.getFileName().toString();
                jars.add(new ShareRow("mod:" + name.toLowerCase(Locale.ROOT), "mods/" + name, name, sz));
                jarTotal += sz;
            }
        } catch (IOException ignored) {
            // still try du below
        }

        Long duBytesVal = duBytes(modsDir.toString());
        long modsBytes = duBytesVal != null ? duBytesVal : jarTotal;
        if (modsBytes <= 0) {
            return;
        }
        result.addProperty("mods_bytes", modsBytes);
        result.addProperty("mods_gb", round2(modsBytes / (1024.0 * 1024.0 * 1024.0)));

        if (jars.isEmpty()) {
            return;
        }
        jars.sort(Comparator.comparingLong((ShareRow r) -> r.bytes).reversed());
        JsonArray byMods = new JsonArray();
        long shown = 0;
        int limit = Math.min(MAX_MOD_ENTRIES, jars.size());
        for (int i = 0; i < limit; i++) {
            ShareRow r = jars.get(i);
            addShareRow(byMods, r.id, r.path, r.label, r.bytes);
            shown += r.bytes;
        }
        long rest = 0;
        for (int i = limit; i < jars.size(); i++) {
            rest += jars.get(i).bytes;
        }
        if (rest > 0) {
            addShareRow(byMods, "mod:rest", "mods", "Other jars", rest);
            shown += rest;
        }
        result.add("by_mods", byMods);
        if (shown > 0) {
            result.addProperty("mods_jars_gb", round2(shown / (1024.0 * 1024.0 * 1024.0)));
        }
    }

    private static void attachOtherBreakdown(Path root, JsonObject result) {
        List<ShareRow> rows = new ArrayList<>();
        int duBudget = MAX_DU_CALLS;
        // The top folder of level-name (for "worlds/main pack" that is "worlds") is the world card, not an "other" folder.
        String worldTop = ServerPropertiesReader.read(root).levelName().replace('\\', '/');
        int slash = worldTop.indexOf('/');
        if (slash > 0) {
            worldTop = worldTop.substring(0, slash);
        }
        worldTop = worldTop.toLowerCase(Locale.ROOT);
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
            for (Path p : stream) {
                String name = p.getFileName().toString();
                String key = name.toLowerCase(Locale.ROOT);
                if (OTHER_SKIP.contains(key) || key.equals(worldTop) || key.startsWith("dim-") || key.matches("dim\\d+")) {
                    continue;
                }
                if (key.startsWith(".")) {
                    continue;
                }
                Long bytes = null;
                if (Files.isDirectory(p)) {
                    if (duBudget <= 0) {
                        continue;
                    }
                    duBudget--;
                    bytes = duBytes(p.toString());
                } else if (Files.isRegularFile(p)) {
                    try {
                        bytes = Files.size(p);
                    } catch (IOException ignored) {
                        // skip
                    }
                }
                if (bytes == null || bytes <= 0) {
                    continue;
                }
                rows.add(new ShareRow(
                        "other:" + key,
                        name.replace('\\', '/'),
                        name,
                        bytes
                ));
            }
        } catch (IOException ignored) {
            return;
        }
        if (rows.isEmpty()) {
            return;
        }
        rows.sort(Comparator.comparingLong((ShareRow r) -> r.bytes).reversed());
        JsonArray byOther = new JsonArray();
        long shown = 0;
        int limit = Math.min(MAX_OTHER_ENTRIES, rows.size());
        for (int i = 0; i < limit; i++) {
            ShareRow r = rows.get(i);
            addShareRow(byOther, r.id, r.path, r.label, r.bytes);
            shown += r.bytes;
        }
        long rest = 0;
        for (int i = limit; i < rows.size(); i++) {
            rest += rows.get(i).bytes;
        }
        if (rest > 0) {
            addShareRow(byOther, "other:rest", ".", "Other folders", rest);
            shown += rest;
        }
        result.add("by_other", byOther);
        if (shown > 0) {
            result.addProperty("other_gb", round2(shown / (1024.0 * 1024.0 * 1024.0)));
        }
    }

    private static void addShareRow(JsonArray arr, String id, String path, String label, long bytes) {
        if (bytes <= 0) {
            return;
        }
        JsonObject row = new JsonObject();
        row.addProperty("id", id);
        row.addProperty("path", path);
        row.addProperty("label", label);
        row.addProperty("gb", round2(bytes / (1024.0 * 1024.0 * 1024.0)));
        // Keep mb for small log rows that round to 0.00 GB.
        row.addProperty("mb", Math.round(bytes / (1024.0 * 1024.0) * 10.0) / 10.0);
        arr.add(row);
    }

    private static void addIfDir(Map<String, Target> targets, Path path, String id, String label) {
        if (!Files.isDirectory(path)) {
            return;
        }
        String key = path.normalize().toString();
        if (targets.containsKey(key)) {
            return;
        }
        // The standard dimensions appear once even when both a legacy root folder and the world folder hold one.
        if (("overworld".equals(id) || "nether".equals(id) || "end".equals(id))
                && targets.values().stream().anyMatch(t -> t.id().equals(id))) {
            return;
        }
        targets.put(key, new Target(path, id, label));
    }

    private static Long duBytes(String path) {
        // du exits 1 when a file vanishes mid-scan but still prints the total: keep it (requireExit0 false).
        return new HostProbes(ProcessRunner.shared()).duBytes(path, Duration.ofSeconds(DU_TIMEOUT_SEC), false);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private record Target(Path path, String id, String label) {
    }

    private record ShareRow(String id, String path, String label, long bytes) {
    }
}
