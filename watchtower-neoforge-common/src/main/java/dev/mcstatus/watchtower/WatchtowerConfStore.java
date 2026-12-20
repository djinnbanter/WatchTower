package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The one locked way to read and write one {@code watchtower.conf}.
 *
 * <p>{@link #current()} hands out the parsed conf. It looks at the file at most once a second and re-reads only
 * when the file's time or size changed, so a hand edit shows up without a restart. Every write goes through
 * {@link #update}, which holds {@link WatchtowerConfWriter#CONF_LOCK} (the same lock the settings routes use),
 * reads the file once and writes it once.
 *
 * <p>A listener must not call write() or update(). Do not call current() while holding
 * WatchtowerConfWriter.CONF_LOCK.
 *
 * <p>{@link #currentFresh()} checks the file on every call and parses only when it changed; use it where a hand
 * edit must be seen at once. {@link #current()} checks at most once a second.
 */
public final class WatchtowerConfStore {

    private static final Logger LOG = LoggerFactory.getLogger(WatchtowerConfStore.class);
    private static final long CHECK_EVERY_MILLIS = 1000L;

    private static final Map<Path, WatchtowerConfStore> BY_PATH = new ConcurrentHashMap<>();

    private final Path confFile;
    private final Clock clock;
    private final List<Consumer<WatchtowerConf>> listeners = new CopyOnWriteArrayList<>();
    private final AtomicInteger fileReads = new AtomicInteger();

    private final Object stateLock = new Object();
    private WatchtowerConf current = WatchtowerConf.empty();
    private long seenMtime = -1L;
    private long seenSize = -1L;
    private long lastCheckMillis;
    private long generation;
    private boolean readFailing;

    /** Delivery order: only one notification runs at a time, and an older conf never follows a newer one. */
    private final Object notifyLock = new Object();
    private long lastDelivered;

    /** Test seam: runs with the generation just before delivery starts. */
    volatile java.util.function.LongConsumer beforeDeliverForTest;

    /** Handle from {@link #onChange}; closing it never throws. */
    public interface Registration extends AutoCloseable {
        @Override
        void close();
    }

    public WatchtowerConfStore(Path confFile, Clock clock) {
        this.confFile = confFile.toAbsolutePath().normalize();
        this.clock = clock;
        synchronized (stateLock) {
            try {
                loadFromDisk();
            } catch (IOException e) {
                LOG.warn("Could not read watchtower.conf; starting empty", e);
            }
            lastCheckMillis = clock.millis();
        }
    }

    /** One store per conf file in this process, so every caller of a server folder shares the same state. */
    public static WatchtowerConfStore forServerDir(Path serverDir) {
        return forConfFile(WatchtowerPaths.confPath(serverDir.toAbsolutePath().normalize()));
    }

    /** The one store for this conf file, for callers that hold the conf path and not the server folder. */
    public static WatchtowerConfStore forConfFile(Path confFile) {
        Path conf = confFile.toAbsolutePath().normalize();
        return BY_PATH.computeIfAbsent(conf, p -> new WatchtowerConfStore(p, Clock.systemUTC()));
    }

    /** The parsed conf. Picks up a hand edit within about a second. */
    public WatchtowerConf current() {
        return read(false);
    }

    /**
     * The parsed conf, checking the file now instead of waiting for the one-second gap. For boot-time and
     * one-off decisions; hot paths use {@link #current()}.
     */
    public WatchtowerConf currentFresh() {
        return read(true);
    }

    private WatchtowerConf read(boolean force) {
        WatchtowerConf changed = null;
        long changedGen = 0;
        WatchtowerConf result;
        synchronized (stateLock) {
            long now = clock.millis();
            if (force || now - lastCheckMillis >= CHECK_EVERY_MILLIS) {
                lastCheckMillis = now;
                long[] stat = stat();
                if (stat[0] != seenMtime || stat[1] != seenSize) {
                    try {
                        loadFromDisk();
                        readFailing = false;
                        changed = current;
                        changedGen = ++generation;
                    } catch (IOException e) {
                        if (!readFailing) {
                            LOG.warn("Could not re-read watchtower.conf; keeping the last good copy", e);
                        }
                        readFailing = true;
                    }
                }
            }
            result = current;
        }
        if (changed != null) {
            notifyListeners(changedGen, changed);
        }
        return result;
    }

    /**
     * Throws when the file is not valid UTF-8. The store itself decodes leniently; boot-time callers use this to
     * keep treating a damaged conf as unreadable.
     */
    public void requireDecodable() throws IOException {
        readStrictText();
    }

    /** One byte read, decoded strictly. Empty when the file is missing; throws when it is not valid UTF-8. */
    private String readStrictText() throws IOException {
        fileReads.incrementAndGet();
        if (!Files.isRegularFile(confFile)) {
            return "";
        }
        return StandardCharsets.UTF_8.newDecoder()
                .decode(java.nio.ByteBuffer.wrap(Files.readAllBytes(confFile))).toString();
    }

    /** Key and value pairs, in order, for {@link #write}: {@code pairs(KEY_A, "a", KEY_B, "b")}. */
    public static Map<ConfKey, String> pairs(Object... keysAndValues) {
        Map<ConfKey, String> pairs = new java.util.LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            pairs.put((ConfKey) keysAndValues[i], (String) keysAndValues[i + 1]);
        }
        return pairs;
    }

    /** Sets the given keys in one read and one write. */
    public void write(Map<ConfKey, String> changes) throws IOException {
        Map<ConfKey, String> copy = new java.util.LinkedHashMap<>(changes);
        update(text -> {
            String out = text;
            for (Map.Entry<ConfKey, String> e : copy.entrySet()) {
                out = WatchtowerConfWriter.upsertLine(out, e.getKey().name(), e.getValue());
            }
            return out;
        });
    }

    /**
     * Reads the file text once (empty when the file is missing), applies {@code transform}, and writes the result
     * once. Nothing is written when the text did not change. A transform that throws leaves the file and the
     * current conf as they were. Listeners run after the lock is released.
     */
    public void update(UnaryOperator<String> transform) throws IOException {
        update(transform, null);
    }

    /**
     * Like {@link #update(UnaryOperator)}, and when the text changes and {@code keepCopyAs} is not null, first
     * saves the old file beside the conf under that name (owner-only, never replacing an existing copy). Returns
     * true when the conf was rewritten. Used by the one-time TPS_WARN move.
     */
    public boolean update(UnaryOperator<String> transform, String keepCopyAs) throws IOException {
        boolean wrote = false;
        WatchtowerConf changed = null;
        long changedGen = 0;
        synchronized (WatchtowerConfWriter.CONF_LOCK) {
            // A damaged (not UTF-8) conf is refused and left alone, never rewritten with replacement characters.
            String text = readStrictText();
            String out = transform.apply(text);
            if (out == null) {
                throw new NullPointerException("the conf transform returned null; return the text to keep it");
            }
            if (!out.equals(text)) {
                Path parent = confFile.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                if (keepCopyAs != null) {
                    Path copy = confFile.resolveSibling(keepCopyAs);
                    if (!Files.exists(copy)) {
                        dev.mcstatus.watchtower.core.fs.SafeFiles.write(copy, text.getBytes(StandardCharsets.UTF_8),
                                dev.mcstatus.watchtower.core.fs.Durability.SYNC, true);
                    }
                }
                WatchtowerConfWriter.writeAtomic(confFile, out);
                wrote = true;
                WatchtowerConf parsed = WatchtowerConf.parse(out);
                synchronized (stateLock) {
                    long[] stat = stat();
                    current = parsed;
                    seenMtime = stat[0];
                    seenSize = stat[1];
                    lastCheckMillis = clock.millis();
                    readFailing = false;
                    changedGen = ++generation;
                }
                changed = parsed;
            }
        }
        if (changed != null) {
            notifyListeners(changedGen, changed);
        }
        return wrote;
    }

    /** Calls {@code listener} after a write and after a hand edit is noticed. Close the handle to stop. */
    public Registration onChange(Consumer<WatchtowerConf> listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    /** How many times the file text was read. Tests use it to check the once-a-second rule. */
    int fileReads() {
        return fileReads.get();
    }

    private void notifyListeners(long gen, WatchtowerConf conf) {
        java.util.function.LongConsumer hook = beforeDeliverForTest;
        if (hook != null) {
            hook.accept(gen);
        }
        synchronized (notifyLock) {
            if (gen <= lastDelivered) {
                return;
            }
            lastDelivered = gen;
            for (Consumer<WatchtowerConf> l : listeners) {
                if (lastDelivered != gen) {
                    // a listener started a newer delivery (it called current()); never hand out the older conf now
                    break;
                }
                try {
                    l.accept(conf);
                } catch (RuntimeException e) {
                    LOG.warn("A watchtower.conf listener failed", e);
                }
            }
        }
    }

    private String readText() throws IOException {
        fileReads.incrementAndGet();
        if (!Files.isRegularFile(confFile)) {
            return "";
        }
        return new String(Files.readAllBytes(confFile), StandardCharsets.UTF_8);
    }

    /** Caller holds stateLock. */
    private void loadFromDisk() throws IOException {
        long[] stat = stat();
        String text = readText();
        current = WatchtowerConf.parse(text);
        seenMtime = stat[0];
        seenSize = stat[1];
    }

    private long[] stat() {
        try {
            if (Files.isRegularFile(confFile)) {
                return new long[] {Files.getLastModifiedTime(confFile).toMillis(), Files.size(confFile)};
            }
        } catch (IOException ignored) {
            // treated as missing
        }
        return new long[] {-1L, -1L};
    }
}
