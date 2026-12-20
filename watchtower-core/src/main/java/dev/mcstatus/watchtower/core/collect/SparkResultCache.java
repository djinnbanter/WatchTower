package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.lang.ref.SoftReference;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Keeps the built Spark profile, so Overview does not parse and rebuild it on every poll. The parser layer
 * already caches the file listing; this caches the finished result.
 *
 * <p>A cached profile is reused only while the newest profile file (path, size, mtime), the newest heap file,
 * whether the capture still counts as fresh, the fresh-hours setting, the limits and the live rulebooks are
 * all unchanged. Any change builds a new one. Stats are read on each poll; the file is not hashed.
 *
 * <p>Holds at most a couple of entries, least recently used out first, and holds them softly: a profile
 * carries its whole call tree, so the JVM may drop one under memory pressure and the next poll rebuilds it. One lock covers a build, so concurrent polls
 * build once. The returned object is shared: callers must only read it.
 */
public final class SparkResultCache {

    private static final int SHARED_ENTRIES = 2;
    private static final SparkResultCache SHARED = new SparkResultCache(SHARED_ENTRIES);

    private final int max;
    private final Map<Object, SoftReference<JsonObject>> entries;
    private int builds;

    SparkResultCache(int max) {
        this.max = Math.max(1, max);
        this.entries = new LinkedHashMap<>(16, 0.75f, true);
    }

    public static SparkResultCache shared() {
        return SHARED;
    }

    /**
     * The newest profile on disk, built and enriched under {@code limits}; {@code null} when there is none or
     * it cannot be built. Equal to {@code SparkProfileBuilder.build(SparkCollector.collect(...), ...)} but
     * reuses the last build when nothing it depends on changed. Exceptions from the build pass through and
     * nothing is cached for them.
     */
    public JsonObject profile(String serverDir, ReportConfig config, LimitResolver limits) {
        List<SparkProfileEntry> listed = SparkCollector.listProfiles(serverDir, config);
        if (listed.isEmpty()) {
            return null;
        }
        SparkProfileEntry newest = listed.get(0);
        Key key = new Key(
                serverDir,
                newest.sourcePath(),
                newest.mtime(),
                newest.sizeBytes(),
                SparkProfileFacts.isFreshInstant(newest.capturedAt(), config.sparkFreshHours()),
                config.sparkFreshHours(),
                config.sparkUploadDir(),
                SparkHeapCollector.stamp(serverDir, config),
                limits == null ? null : limits.cacheKey(),
                new Ref(RulebookText.installedBook()),
                new Ref(AdviceRules.liveBook()));
        return get(key, () -> {
            var collected = SparkCollector.readProfile(serverDir, config, newest.sourcePath());
            return collected.isEmpty() ? null : SparkProfileBuilder.build(collected.get(), serverDir, config, limits);
        });
    }

    /** The cached value for {@code key}, or {@code loader}'s result, which is kept unless it is null. */
    JsonObject get(Object key, Supplier<JsonObject> loader) {
        synchronized (this) {
            SoftReference<JsonObject> ref = entries.get(key);
            JsonObject hit = ref == null ? null : ref.get();
            if (hit != null) {
                return hit;
            }
            entries.remove(key);
            builds++;
            JsonObject built = loader.get();
            if (built != null) {
                entries.put(key, new SoftReference<>(built));
                while (entries.size() > max) {
                    var eldest = entries.entrySet().iterator();
                    eldest.next();
                    eldest.remove();
                }
            }
            return built;
        }
    }

    /** How many times a build ran. For tests. */
    public synchronized int builds() {
        return builds;
    }

    synchronized int size() {
        return entries.size();
    }

    private record Key(String serverDir, String sourcePath, java.time.Instant mtime, long size, boolean fresh,
                       int freshHours, String uploadDir, String heapStamp, Object limits, Ref textBook,
                       Ref liveBook) {
    }

    /** Equal only to a reference to the very same object (a rulebook swap makes a new one). */
    private record Ref(Object target) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Ref r && r.target == target;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(target);
        }
    }
}
