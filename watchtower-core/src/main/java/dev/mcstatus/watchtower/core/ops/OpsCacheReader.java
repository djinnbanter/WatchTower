package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectionWarnings;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.Times;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Loads {@code watchtower/ops-cache.json}.
 */
public final class OpsCacheReader {

    /** Moves a damaged file aside; the seam a test replaces to make the move fail. */
    @FunctionalInterface
    interface Mover {
        void move(Path from, Path to) throws java.io.IOException;
    }

    static volatile Mover mover = SafeFiles::moveNoReplace;

    /** Test seam: the clock that names a quarantined file. */
    static volatile java.time.Clock clock = java.time.Clock.systemUTC();

    /** Ops caches that were unreadable and could not be moved aside. A save must not overwrite them. */
    private static final Set<Path> UNMOVED = ConcurrentHashMap.newKeySet();

    /** Raise the kept-copy notice at most this often per file. */
    private static final long NOTICE_EVERY_NANOS = 60_000_000_000L;

    private static final java.util.Map<Path, Long> LAST_NOTICE = new ConcurrentHashMap<>();

    private OpsCacheReader() {
    }

    public static JsonObject load(Path opsCachePath) throws IOException {
        if (opsCachePath == null || !Files.isRegularFile(opsCachePath)) {
            return empty();
        }
        try {
            String text = decodeStrict(Files.readAllBytes(opsCachePath));
            JsonObject root = JsonParser.parseString(text).getAsJsonObject();
            if (!root.has(OpsCacheSchema.SCHEMA_VERSION_KEY)) {
                root.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            }
            return root;
        } catch (CharacterCodingException | RuntimeException e) {
            return empty();
        }
    }

    /** Decodes UTF-8 and fails on a bad byte, so a file with one is treated as damaged and not as a read error. */
    private static String decodeStrict(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString();
    }

    /**
     * Read for a writer. A file that is not a JSON object is moved to {@code ops-cache.broken-<time>.json} beside it
     * and a warning is held for the next collection. A missing or blank file is an empty cache and nothing is moved.
     * The caller holds the path lock and the file lock.
     */
    public static JsonObject loadForWrite(Path opsCachePath) throws IOException {
        if (opsCachePath == null || !Files.isRegularFile(opsCachePath)) {
            if (opsCachePath != null) {
                noteKeptCopies(opsCachePath);
            }
            return empty();
        }
        String text;
        try {
            text = decodeStrict(Files.readAllBytes(opsCachePath));
        } catch (CharacterCodingException e) {
            quarantine(opsCachePath);
            return empty();
        }
        if (text.isBlank()) {
            noteKeptCopies(opsCachePath);
            return empty();
        }
        try {
            JsonObject root = JsonParser.parseString(text).getAsJsonObject();
            if (!root.has(OpsCacheSchema.SCHEMA_VERSION_KEY)) {
                root.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            }
            UNMOVED.remove(key(opsCachePath));
            noteKeptCopies(opsCachePath);
            return root;
        } catch (Exception e) {
            quarantine(opsCachePath);
            return empty();
        }
    }

    /**
     * While a kept damaged copy sits beside the cache, holds a notice naming the newest one, so the admin still sees it
     * after the first scan and after a restart. Raised at most once a minute per file; a repeat is held only once.
     */
    private static void noteKeptCopies(Path opsCachePath) {
        Path k = key(opsCachePath);
        long now = System.nanoTime();
        Long last = LAST_NOTICE.get(k);
        if (last != null && now - last < NOTICE_EVERY_NANOS) {
            return;
        }
        LAST_NOTICE.put(k, now);
        Path parent = k.getParent();
        if (parent == null) {
            return;
        }
        String newest = null;
        try (java.util.stream.Stream<Path> files = Files.list(parent)) {
            newest = files.map(p -> p.getFileName().toString())
                    .filter(n -> n.startsWith("ops-cache.broken-") && n.endsWith(".json"))
                    .max(String::compareTo).orElse(null);
        } catch (IOException | RuntimeException ignored) {
            // A folder that cannot be listed has nothing to report here.
        }
        if (newest != null) {
            CollectionWarnings.raise(RulebookText.say("text.common.ops_cache_kept_copy", RulebookText.values("file", newest)));
        }
    }

    /** Moves a damaged cache aside and holds a warning. Never throws: the caller checks {@link #checkWritable}. */
    static void quarantine(Path opsCachePath) {
        String name = opsCachePath.getFileName().toString();
        boolean moved = false;
        try {
            String stamp = Times.pattern("yyyyMMdd-HHmmssSSS", Locale.ROOT)
                    .format(ZonedDateTime.now(clock.withZone(Times.displayZone())));
            Path parent = opsCachePath.toAbsolutePath().getParent();
            Path target = parent.resolve("ops-cache.broken-" + stamp + ".json");
            for (int i = 2; Files.exists(target) && i < 100; i++) {
                target = parent.resolve("ops-cache.broken-" + stamp + "-" + i + ".json");
            }
            mover.move(opsCachePath, target);
            moved = true;
            UNMOVED.remove(key(opsCachePath));
        } catch (IOException | RuntimeException ignored) {
            // The file stays where it is, so it must not be overwritten.
        }
        if (moved) {
            CollectionWarnings.raise(RulebookText.say("text.common.ops_cache_damaged", RulebookText.values("file", name)));
        } else {
            UNMOVED.add(key(opsCachePath));
            CollectionWarnings.raise(RulebookText.say("text.common.ops_cache_not_moved", RulebookText.values("file", name)));
        }
    }

    /**
     * Throws while a damaged file that could not be moved aside is still in place and still unreadable, so a save
     * never overwrites it. Once the file is fixed or removed, saving works again.
     */
    static void checkWritable(Path opsCachePath) throws IOException {
        if (opsCachePath == null) {
            return;
        }
        Path k = key(opsCachePath);
        if (!UNMOVED.contains(k)) {
            return;
        }
        if (Files.isRegularFile(opsCachePath)) {
            String text;
            try {
                text = decodeStrict(Files.readAllBytes(opsCachePath));
            } catch (CharacterCodingException e) {
                throw new IOException(opsCachePath.getFileName() + " is damaged and could not be moved aside, "
                        + "so it was not overwritten.");
            }
            if (!text.isBlank()) {
                try {
                    JsonParser.parseString(text).getAsJsonObject();
                } catch (Exception e) {
                    throw new IOException(opsCachePath.getFileName() + " is damaged and could not be moved aside, "
                            + "so it was not overwritten.");
                }
            }
        }
        UNMOVED.remove(k);
    }

    private static Path key(Path p) {
        return p.toAbsolutePath().normalize();
    }

    public static JsonObject empty() {
        JsonObject root = new JsonObject();
        root.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
        return root;
    }
}
