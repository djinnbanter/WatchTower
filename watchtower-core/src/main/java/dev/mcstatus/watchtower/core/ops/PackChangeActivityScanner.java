package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ModJarDisable;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Snapshot-poll scanner for pack changes (mod jars + config touches) → activity ledger events.
 * Pure filesystem — no NeoForge.
 */
public final class PackChangeActivityScanner {

    public static final long CONFIG_COOLDOWN_SECONDS = 300L;
    public static final String TYPE_MOD_JAR_ADDED = "mod_jar_added";
    public static final String TYPE_MOD_JAR_REMOVED = "mod_jar_removed";
    public static final String TYPE_MOD_JAR_UPDATED = "mod_jar_updated";
    public static final String TYPE_CONFIG_CHANGED = "config_changed";
    /** One folded line for config files that mods saved again at start with the same content. */
    public static final String TYPE_CONFIG_RESAVED = "config_resaved";
    /** Config files up to this size are read and hashed; larger ones are compared by size and time only. */
    public static final long CONFIG_HASH_MAX_BYTES = 512L * 1024L;
    /** A config file saved within this long after the server started counts as saved by the start-up. */
    public static final long BOOT_WINDOW_SECONDS = 900L;
    /** How early before the JVM start time a save may be and still belong to the start-up. */
    private static final long BOOT_LEAD_SECONDS = 60L;
    private static final int RESAVED_LINES_MAX = 30;
    public static final String IGNORE_LIST = "list.activity.config_ignore";
    private static final Pattern JAR_VERSION =
            Pattern.compile("^(.{2,}?)[-_ +]v?(\\d[\\w.+-]*)$");
    private static final Pattern LEADING_GAME_VERSION = Pattern.compile("^((?:1\\.(?:1[6-9]|2\\d)|26\\.\\d+)(?:\\.\\d+)?)-(.+)$");

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private PackChangeActivityScanner() {
    }

    public record Result(List<JsonObject> events, JsonObject nextSnapshot) {
        public Result {
            events = events == null ? List.of() : List.copyOf(events);
            nextSnapshot = nextSnapshot == null ? new JsonObject() : nextSnapshot;
        }
    }

    /**
     * @param prevSnapshot null or missing mods → baseline only, no events
     * @param nowEpochSeconds for cooldown + event time
     */
    public static Result scan(Path serverDir, JsonObject prevSnapshot, long nowEpochSeconds) {
        return scan(serverDir, prevSnapshot, nowEpochSeconds, 0L);
    }

    /**
     * @param serverStartEpochSeconds when the server process started; 0 when unknown. Config files saved again
     *                                with the same content soon after it are folded into one line.
     */
    public static Result scan(Path serverDir, JsonObject prevSnapshot, long nowEpochSeconds,
                              long serverStartEpochSeconds) {
        return scan(serverDir, prevSnapshot, nowEpochSeconds, Files::list, serverStartEpochSeconds, ignoreFromRulebook());
    }

    /** Paths from the rulebook that are never reported as changed. */
    static List<String> ignoreFromRulebook() {
        try {
            List<String> items = RulebookHolder.current().current().lists().get(IGNORE_LIST);
            return items == null ? List.of() : items;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    /** Directory listing seam so a test can make the listing fail. */
    interface Lister {
        Stream<Path> list(Path dir) throws IOException;
    }

    static Result scan(Path serverDir, JsonObject prevSnapshot, long nowEpochSeconds, Lister lister) {
        return scan(serverDir, prevSnapshot, nowEpochSeconds, lister, 0L, ignoreFromRulebook());
    }

    static Result scan(Path serverDir, JsonObject prevSnapshot, long nowEpochSeconds, Lister lister,
                       long serverStartEpoch, List<String> ignore) {
        if (serverDir == null) {
            return new Result(List.of(), emptySnapshot(nowEpochSeconds));
        }
        Map<String, FileMeta> scannedMods = scanMods(serverDir, lister);
        boolean listingFailed = scannedMods == null;
        Map<String, FileMeta> curMods = listingFailed ? new HashMap<>() : scannedMods;
        boolean hasPrev = prevSnapshot != null
                && prevSnapshot.has("mods")
                && prevSnapshot.get("mods").isJsonObject();
        Map<String, FileMeta> prevConfigs = prevSnapshot != null && prevSnapshot.has("configs")
                && prevSnapshot.get("configs").isJsonObject()
                ? readMods(prevSnapshot.getAsJsonObject("configs"))
                : Map.of();
        Map<String, FileMeta> curConfigs = scanConfigs(serverDir, prevConfigs, compileIgnore(ignore));

        if (!hasPrev) {
            JsonObject baseline = buildSnapshot(nowEpochSeconds, curMods, curConfigs, Map.of());
            if (listingFailed) {
                // A failed first listing is no baseline: the next scan would read the whole folder as added
                // jars. Leave "mods" out so the next scan is a first scan again. An empty folder that listed
                // fine is a real baseline and is kept, so config changes are seen on a server with no mods.
                baseline.remove("mods");
            }
            return new Result(List.of(), baseline);
        }

        Map<String, FileMeta> prevMods = readMods(prevSnapshot.getAsJsonObject("mods"));
        List<JsonObject> events = new ArrayList<>();
        if (listingFailed) {
            // A listing that failed says nothing about the jars. Keep the old entries, emit no removals.
            curMods = prevMods;
        } else {
            diffMods(prevMods, curMods, nowEpochSeconds, events);
        }

        Map<String, Long> lastEmit = readLastEmit(prevSnapshot);
        Map<String, Long> nextEmit = new HashMap<>(lastEmit);
        Set<String> cooldownHeld = new HashSet<>();
        diffConfigs(prevConfigs, curConfigs, lastEmit, nextEmit, nowEpochSeconds, events, cooldownHeld,
                serverStartEpoch);

        Map<String, FileMeta> snapConfigs = new HashMap<>(curConfigs);
        for (String path : cooldownHeld) {
            FileMeta held = prevConfigs.get(path);
            if (held != null) {
                snapConfigs.put(path, held);
            }
        }
        return new Result(events, buildSnapshot(nowEpochSeconds, curMods, snapConfigs, nextEmit));
    }

    private static void diffMods(
            Map<String, FileMeta> prev,
            Map<String, FileMeta> cur,
            long nowEpoch,
            List<JsonObject> events
    ) {
        Set<String> softPairs = softDisablePairs(prev, cur);
        List<String> addedNames = new ArrayList<>();
        List<String> removedNames = new ArrayList<>();
        for (Map.Entry<String, FileMeta> e : cur.entrySet()) {
            String name = e.getKey();
            if (softPairs.contains(name)) {
                continue;
            }
            FileMeta was = prev.get(name);
            if (was == null) {
                if (partnerInSoftPair(name, softPairs)) {
                    continue;
                }
                // added — unless this is the disabled/enabled side of a soft toggle
                if (isSoftToggleArrival(name, prev, cur)) {
                    continue;
                }
                addedNames.add(name);
            } else if (was.size != e.getValue().size || was.mtime != e.getValue().mtime) {
                events.add(event(TYPE_MOD_JAR_UPDATED, name, name, nowEpoch));
            }
        }
        for (String name : prev.keySet()) {
            if (cur.containsKey(name)) {
                continue;
            }
            if (softPairs.contains(name) || isSoftToggleDeparture(name, prev, cur)) {
                continue;
            }
            removedNames.add(name);
        }
        addedNames.sort(String::compareTo);
        removedNames.sort(String::compareTo);
        pairUpdates(addedNames, removedNames, nowEpoch, events);
        for (String name : addedNames) {
            events.add(event(TYPE_MOD_JAR_ADDED, name, name, nowEpoch));
        }
        for (String name : removedNames) {
            events.add(event(TYPE_MOD_JAR_REMOVED, name, name, nowEpoch));
        }
    }

    /**
     * A jar that left and a jar with the same base name that arrived in one scan is an update.
     * Paired names are taken out of both lists.
     */
    private static void pairUpdates(List<String> added, List<String> removed, long nowEpoch, List<JsonObject> events) {
        Map<String, List<String>> removedByBase = new HashMap<>();
        for (String name : removed) {
            String[] parts = splitJarName(name);
            if (parts != null) {
                removedByBase.computeIfAbsent(parts[0].toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(name);
            }
        }
        List<String> pairedAdded = new ArrayList<>();
        List<String> pairedRemoved = new ArrayList<>();
        for (String name : added) {
            String[] parts = splitJarName(name);
            if (parts == null) {
                continue;
            }
            List<String> candidates = removedByBase.get(parts[0].toLowerCase(Locale.ROOT));
            if (candidates == null || candidates.isEmpty()) {
                continue;
            }
            String old = candidates.remove(0);
            String[] oldParts = splitJarName(old);
            String[] shown = trimVersions(oldParts[1], parts[1]);
            if (shown[0].equals(shown[1])) {
                candidates.add(0, old);
                continue;
            }
            String detail = RulebookText.say("text.activity.jar_updated",
                    RulebookText.values("name", parts[0], "from", shown[0], "to", shown[1]));
            events.add(event(TYPE_MOD_JAR_UPDATED, detail, name, nowEpoch));
            pairedAdded.add(name);
            pairedRemoved.add(old);
        }
        added.removeAll(pairedAdded);
        removed.removeAll(pairedRemoved);
    }

    /** {base name, version} from a jar file name, or null when the name carries no version. */
    static String[] splitJarName(String fileName) {
        String stem = fileName;
        String lower = stem.toLowerCase(Locale.ROOT);
        if (lower.endsWith(ModJarDisable.DISABLED_SUFFIX)) {
            stem = stem.substring(0, stem.length() - ModJarDisable.DISABLED_SUFFIX.length());
            lower = stem.toLowerCase(Locale.ROOT);
        }
        if (lower.endsWith(".jar")) {
            stem = stem.substring(0, stem.length() - 4);
        }
        Matcher m = JAR_VERSION.matcher(stem);
        if (!m.matches()) {
            return null;
        }
        return new String[] {m.group(1), m.group(2)};
    }

    /** Drops what both versions share at the ends (a game version in front, a +mc1.21 tag behind). */
    static String[] trimVersions(String from, String to) {
        int fp = from.indexOf('+');
        int tp = to.indexOf('+');
        if (fp >= 0 && tp >= 0 && from.substring(fp).equals(to.substring(tp))) {
            from = from.substring(0, fp);
            to = to.substring(0, tp);
        }
        Matcher a = LEADING_GAME_VERSION.matcher(from);
        Matcher b = LEADING_GAME_VERSION.matcher(to);
        if (a.matches() && b.matches() && a.group(1).equals(b.group(1))) {
            from = a.group(2);
            to = b.group(2);
        }
        return new String[] {from, to};
    }

    private static boolean partnerInSoftPair(String name, Set<String> softPairs) {
        return softPairs.contains(name);
    }

    /** Names involved in a soft-disable/enable rename this scan. */
    private static Set<String> softDisablePairs(Map<String, FileMeta> prev, Map<String, FileMeta> cur) {
        Set<String> out = new HashSet<>();
        for (String name : prev.keySet()) {
            if (cur.containsKey(name)) {
                continue;
            }
            String partner = softPartner(name);
            if (partner != null && cur.containsKey(partner) && !prev.containsKey(partner)) {
                out.add(name);
                out.add(partner);
            }
        }
        for (String name : cur.keySet()) {
            if (prev.containsKey(name)) {
                continue;
            }
            String partner = softPartner(name);
            if (partner != null && prev.containsKey(partner) && !cur.containsKey(partner)) {
                out.add(name);
                out.add(partner);
            }
        }
        return out;
    }

    private static boolean isSoftToggleArrival(String name, Map<String, FileMeta> prev, Map<String, FileMeta> cur) {
        String partner = softPartner(name);
        return partner != null && prev.containsKey(partner) && !cur.containsKey(partner);
    }

    private static boolean isSoftToggleDeparture(String name, Map<String, FileMeta> prev, Map<String, FileMeta> cur) {
        String partner = softPartner(name);
        return partner != null && cur.containsKey(partner) && !prev.containsKey(partner);
    }

    private static String softPartner(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        if (ModJarDisable.isDisabledName(name)) {
            return ModJarDisable.enabledNameFor(name);
        }
        if (name.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            return ModJarDisable.disabledNameFor(name);
        }
        return null;
    }

    private static void diffConfigs(
            Map<String, FileMeta> prev,
            Map<String, FileMeta> cur,
            Map<String, Long> lastEmit,
            Map<String, Long> nextEmit,
            long nowEpoch,
            List<JsonObject> events,
            Set<String> cooldownHeld,
            long serverStartEpoch
    ) {
        Set<String> paths = new HashSet<>();
        paths.addAll(prev.keySet());
        paths.addAll(cur.keySet());
        List<String> sorted = new ArrayList<>(paths);
        sorted.sort(String::compareTo);
        List<String> resavedAtStart = new ArrayList<>();
        for (String path : sorted) {
            FileMeta was = prev.get(path);
            FileMeta now = cur.get(path);
            if (now == null) {
                nextEmit.remove(path);
                continue;
            }
            boolean metaDiffers = was == null || was.size != now.size || was.mtime != now.mtime;
            if (!metaDiffers) {
                continue;
            }
            boolean changed = true;
            if (was != null && now.hash != null) {
                if (was.hash == null) {
                    // Snapshot from before hashes were kept: this scan only learns the content, it reports nothing.
                    continue;
                }
                // An empty hash means the file could not be hashed (binary, too big, unreadable). Then only the
                // size and time can speak, and they differ: that is a change.
                changed = was.hash.isEmpty() || now.hash.isEmpty() || !was.hash.equals(now.hash);
                if (!changed) {
                    if (inBootWindow(now.mtime, serverStartEpoch)) {
                        resavedAtStart.add(path);
                    }
                    continue;
                }
            }
            long last = lastEmit.getOrDefault(path, 0L);
            if (last > 0 && nowEpoch - last < CONFIG_COOLDOWN_SECONDS) {
                cooldownHeld.add(path);
                continue;
            }
            events.add(event(TYPE_CONFIG_CHANGED, path, path, nowEpoch));
            nextEmit.put(path, nowEpoch);
        }
        if (!resavedAtStart.isEmpty()) {
            events.add(resavedEvent(resavedAtStart, nowEpoch));
        }
    }

    private static boolean inBootWindow(long mtime, long serverStartEpoch) {
        return serverStartEpoch > 0
                && mtime >= serverStartEpoch - BOOT_LEAD_SECONDS
                && mtime <= serverStartEpoch + BOOT_WINDOW_SECONDS;
    }

    private static JsonObject resavedEvent(List<String> paths, long nowEpoch) {
        String detail = paths.size() == 1
                ? RulebookText.say("text.activity.config_resaved_one", RulebookText.values())
                : RulebookText.say("text.activity.config_resaved", RulebookText.values("count", paths.size()));
        JsonObject e = event(TYPE_CONFIG_RESAVED, detail, null, nowEpoch);
        e.addProperty("count", paths.size());
        com.google.gson.JsonArray evidence = new com.google.gson.JsonArray();
        for (int i = 0; i < paths.size() && i < RESAVED_LINES_MAX; i++) {
            JsonObject q = new JsonObject();
            q.addProperty("quote", paths.get(i));
            evidence.add(q);
        }
        e.add("evidence", evidence);
        return e;
    }

    private static JsonObject event(String type, String detail, String path, long nowEpoch) {
        JsonObject e = new JsonObject();
        e.addProperty("time", formatTime(nowEpoch));
        e.addProperty("type", type);
        e.addProperty("detail", detail);
        e.addProperty("source", "scan");
        if (path != null && !path.isBlank()) {
            e.addProperty("path", path.replace('\\', '/'));
        }
        return e;
    }

    private static String formatTime(long epochSeconds) {
        return ZonedDateTime.ofInstant(Instant.ofEpochSecond(epochSeconds), ZoneId.systemDefault()).format(ISO);
    }

    private static JsonObject buildSnapshot(
            long nowEpoch,
            Map<String, FileMeta> mods,
            Map<String, FileMeta> configs,
            Map<String, Long> lastEmit
    ) {
        JsonObject next = new JsonObject();
        next.addProperty("captured_at_epoch", nowEpoch);
        next.add("mods", toMetaObject(mods));
        next.add("configs", toMetaObject(configs));
        Map<String, Long> kept = new HashMap<>();
        for (Map.Entry<String, Long> e : lastEmit.entrySet()) {
            if (configs.containsKey(e.getKey())) {
                kept.put(e.getKey(), e.getValue());
            }
        }
        next.add("config_last_emit_epoch", toEpochObject(kept));
        return next;
    }

    private static JsonObject emptySnapshot(long nowEpoch) {
        JsonObject next = new JsonObject();
        next.addProperty("captured_at_epoch", nowEpoch);
        next.add("mods", new JsonObject());
        next.add("configs", new JsonObject());
        next.add("config_last_emit_epoch", new JsonObject());
        return next;
    }

    private static JsonObject toMetaObject(Map<String, FileMeta> map) {
        JsonObject o = new JsonObject();
        for (Map.Entry<String, FileMeta> e : map.entrySet()) {
            JsonObject row = new JsonObject();
            row.addProperty("size", e.getValue().size);
            row.addProperty("mtime", e.getValue().mtime);
            row.addProperty("disabled", e.getValue().disabled);
            if (e.getValue().hash != null) {
                row.addProperty("hash", e.getValue().hash);
            }
            o.add(e.getKey(), row);
        }
        return o;
    }

    private static JsonObject toEpochObject(Map<String, Long> map) {
        JsonObject o = new JsonObject();
        for (Map.Entry<String, Long> e : map.entrySet()) {
            o.addProperty(e.getKey(), e.getValue());
        }
        return o;
    }

    private static Map<String, FileMeta> readMods(JsonObject mods) {
        Map<String, FileMeta> out = new HashMap<>();
        if (mods == null) {
            return out;
        }
        for (String key : mods.keySet()) {
            if (!mods.get(key).isJsonObject()) {
                continue;
            }
            JsonObject row = mods.getAsJsonObject(key);
            long size = row.has("size") ? row.get("size").getAsLong() : 0L;
            long mtime = row.has("mtime") ? row.get("mtime").getAsLong() : 0L;
            boolean disabled = row.has("disabled") && row.get("disabled").getAsBoolean();
            String hash = row.has("hash") && row.get("hash").isJsonPrimitive() ? row.get("hash").getAsString() : null;
            out.put(key, new FileMeta(size, mtime, disabled, hash));
        }
        return out;
    }

    private static Map<String, Long> readLastEmit(JsonObject prev) {
        Map<String, Long> out = new HashMap<>();
        if (prev == null || !prev.has("config_last_emit_epoch") || !prev.get("config_last_emit_epoch").isJsonObject()) {
            return out;
        }
        JsonObject o = prev.getAsJsonObject("config_last_emit_epoch");
        for (String key : o.keySet()) {
            try {
                out.put(key, o.get(key).getAsLong());
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    /** Returns null when the mods folder exists but could not be listed. */
    private static Map<String, FileMeta> scanMods(Path serverDir, Lister lister) {
        Map<String, FileMeta> out = new HashMap<>();
        Path mods = serverDir.resolve("mods");
        if (!Files.isDirectory(mods)) {
            return out;
        }
        try (Stream<Path> stream = lister.list(mods)) {
            stream.filter(Files::isRegularFile).forEach(p -> {
                String name = p.getFileName().toString();
                if (!isJarCandidate(name)) {
                    return;
                }
                try {
                    long size = Files.size(p);
                    long mtime = Files.getLastModifiedTime(p).toInstant().getEpochSecond();
                    out.put(name, new FileMeta(size, mtime, ModJarDisable.isDisabledName(name), null));
                } catch (IOException ignored) {
                }
            });
        } catch (IOException | java.io.UncheckedIOException e) {
            return null;
        }
        return out;
    }

    private static boolean isJarCandidate(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jar") || lower.endsWith(ModJarDisable.DISABLED_SUFFIX);
    }

    private static Map<String, FileMeta> scanConfigs(Path serverDir, Map<String, FileMeta> prev, List<Pattern> ignore) {
        Map<String, FileMeta> out = new HashMap<>();
        Path config = serverDir.resolve("config");
        if (!Files.isDirectory(config)) {
            return out;
        }
        try (Stream<Path> stream = Files.walk(config)) {
            stream.filter(Files::isRegularFile).forEach(p -> {
                String fileName = p.getFileName().toString();
                if (shouldSkipConfigName(fileName)) {
                    return;
                }
                Path rel = serverDir.relativize(p);
                String key = rel.toString().replace('\\', '/');
                if (!key.startsWith("config/")) {
                    key = "config/" + key;
                }
                if (isIgnored(key, ignore)) {
                    return;
                }
                try {
                    long size = Files.size(p);
                    long mtime = Files.getLastModifiedTime(p).toInstant().getEpochSecond();
                    FileMeta was = prev.get(key);
                    String hash;
                    // A saved hash (even the empty "could not hash" one) stands while size and time stand, so a
                    // binary file is not read on every scan. Only a snapshot from before hashes gets read once.
                    if (was != null && was.hash != null && was.size == size && was.mtime == mtime) {
                        hash = was.hash;
                    } else {
                        hash = contentHash(p, size);
                    }
                    out.put(key, new FileMeta(size, mtime, false, hash));
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
        return out;
    }

    /** A short fingerprint of a text file up to the size cap; empty for a larger file, a binary file or a read error. */
    private static String contentHash(Path p, long size) {
        if (size > CONFIG_HASH_MAX_BYTES) {
            return "";
        }
        try {
            byte[] bytes = Files.readAllBytes(p);
            for (byte b : bytes) {
                if (b == 0) {
                    return "";
                }
            }
            byte[] sum = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", sum[i]));
            }
            return hex.toString();
        } catch (IOException | NoSuchAlgorithmException e) {
            return "";
        }
    }

    static List<Pattern> compileIgnore(List<String> globs) {
        List<Pattern> out = new ArrayList<>();
        if (globs == null) {
            return out;
        }
        for (String glob : globs) {
            if (glob == null || glob.isBlank()) {
                continue;
            }
            StringBuilder re = new StringBuilder();
            String g = glob.strip();
            for (int i = 0; i < g.length(); i++) {
                char c = g.charAt(i);
                if (c == '*') {
                    if (i + 1 < g.length() && g.charAt(i + 1) == '*') {
                        i++;
                        if (i + 1 < g.length() && g.charAt(i + 1) == '/') {
                            i++;
                            re.append("(?:.*/)?");
                        } else {
                            re.append(".*");
                        }
                    } else {
                        re.append("[^/]*");
                    }
                } else {
                    re.append(Pattern.quote(String.valueOf(c)));
                }
            }
            out.add(Pattern.compile(re.toString(), Pattern.CASE_INSENSITIVE));
        }
        return out;
    }

    private static boolean isIgnored(String key, List<Pattern> ignore) {
        for (Pattern p : ignore) {
            if (p.matcher(key).matches()) {
                return true;
            }
        }
        return false;
    }

    private static boolean shouldSkipConfigName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".tmp") || lower.endsWith(".bak") || name.endsWith("~");
    }

    private record FileMeta(long size, long mtime, boolean disabled, String hash) {
    }
}
