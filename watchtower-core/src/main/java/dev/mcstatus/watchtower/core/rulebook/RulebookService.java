package dev.mcstatus.watchtower.core.rulebook;

import dev.mcstatus.watchtower.core.findings.AdviceRules;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Holds the rulebook that is live right now. A reader gets the whole book or the next whole book, never
 * a mix, because the book sits behind one atomic reference and a book never changes after it is built.
 */
public final class RulebookService {

    private static final Logger LOG = Logger.getLogger(RulebookService.class.getName());

    /** Resource path of the bundle Gradle packs from the repo's rulebook folder. */
    static final String BUILTIN_RESOURCE = "/rulebook/builtin.json.gz";

    /** The built-in rulebook file inside the mod jar, opened fresh each call; null when it is missing. */
    public static InputStream builtinResourceStream() {
        return RulebookService.class.getResourceAsStream(BUILTIN_RESOURCE);
    }

    /** The limits of the rulebook design: 100 ms per regex, 2 s per run, 256 KB of text per regex. */
    static final RunLimits DEFAULT_LIMITS = new RunLimits(Duration.ofMillis(100), Duration.ofSeconds(2), 262_144);

    /** The live book and the resolver built from it, read together so a run never mixes two books. */
    public record Snapshot(Rulebook book, LimitResolver resolver, List<Rule> sortedRules) {}

    private volatile Snapshot snap;
    private volatile java.util.function.Consumer<LimitResolver> resolverListener;
    private final RunLimits limits;
    private final java.util.concurrent.atomic.AtomicInteger sorts = new java.util.concurrent.atomic.AtomicInteger();
    /** True only for the service the running server uses; only its swaps change {@link RulebookText}. */
    private volatile boolean installsText;
    private final String loadProblem;
    private final Object resolverLock = new Object();
    /**
     * The conf last given to {@link #useConf}, or null before the first one. Null builds a resolver that says it
     * has not read the conf, so nothing deletes data on an admin setting it has not seen yet.
     */
    private volatile dev.mcstatus.watchtower.core.config.WatchtowerConf conf;

    public RulebookService(Rulebook initial) {
        this(initial, DEFAULT_LIMITS);
    }

    public RulebookService(Rulebook initial, RunLimits limits) {
        this(initial, limits, "");
    }

    /** A service that, when {@code installsText} is true, publishes each swapped book to {@link RulebookText}. */
    public RulebookService(Rulebook initial, boolean installsText) {
        this(initial, DEFAULT_LIMITS, "");
        this.installsText = installsText;
    }

    /**
     * Makes this the live service: from now on each swap reaches {@link RulebookText}, and the current book
     * is installed at once. Called by the runtime install; no other service changes the live wording.
     */
    public void markLive() {
        synchronized (resolverLock) {
            installsText = true;
            RulebookText.install(snap.book());
            AdviceRules.install(this);
        }
    }

    /** Takes the live role back (a newer service was installed), so a late swap here no longer changes the wording. */
    public void unmarkLive() {
        synchronized (resolverLock) {
            installsText = false;
            AdviceRules.uninstall(this);
        }
    }

    private RulebookService(Rulebook initial, RunLimits limits, String loadProblem) {
        if (initial == null || limits == null) {
            throw new IllegalArgumentException("RulebookService needs a rulebook and run limits.");
        }
        this.limits = limits;
        this.loadProblem = loadProblem == null ? "" : loadProblem;
        this.snap = new Snapshot(initial, new LimitResolver(initial, conf), sortRules(initial));
    }

    /** Opens the built-in bundle. A seam (public so the crash-rule tests can reach it) to feed a missing or damaged file. */
    @FunctionalInterface
    public interface BundleSource {
        /** @return the bundle bytes, or null when the file is missing */
        InputStream open() throws IOException;
    }

    /**
     * A service holding the rulebook packed into this jar. A missing or broken bundle gives an empty book,
     * a WARNING in the log and a reason from {@link #loadProblem()}. It never throws.
     */
    public static RulebookService builtin() {
        return loadBuiltinOnce(() -> RulebookService.class.getResourceAsStream(BUILTIN_RESOURCE));
    }

    /** Holds the built-in book, read once. A book is plain data; the live resolver is never cached here. */
    private static final class BuiltinBook {
        static final Rulebook BOOK = builtin().current();
    }

    /**
     * The built-in rulebook, read from the bundle once per JVM. For callers that have no live service
     * (the DR command line, the pre-install fallback) so they do not re-read the bundle on every call.
     */
    public static Rulebook builtinBook() {
        return BuiltinBook.BOOK;
    }

    /** Set once the bad-bundle WARNING has been logged by {@link #builtin()}. One line per JVM is enough. */
    private static final java.util.concurrent.atomic.AtomicBoolean BAD_BUNDLE_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean();

    /** Like {@link #loadBuiltin} but logs the bad-bundle WARNING only the first time in this JVM. */
    static RulebookService loadBuiltinOnce(BundleSource source) {
        return load(source, true);
    }

    /** Lets a test see the WARNING again. */
    static void forgetBadBundleWarning() {
        BAD_BUNDLE_LOGGED.set(false);
    }

    private static void warnBadBundle(String reason, boolean once) {
        if (!once || BAD_BUNDLE_LOGGED.compareAndSet(false, true)) {
            LOG.warning("The built-in rulebook could not be read: " + reason
                    + ". Admin wording will show text ids until it is fixed.");
        }
    }

    public static RulebookService loadBuiltin(BundleSource source) {
        return load(source, false);
    }

    private static RulebookService load(BundleSource source, boolean once) {
        String problem;
        try (InputStream in = source.open()) {
            if (in == null) {
                problem = "the file " + BUILTIN_RESOURCE.substring(1) + " is missing from the mod jar";
            } else {
                LoadResult result = RulebookLoader.loadBundle(in, Source.BUILTIN);
                String firstError = null;
                for (Diagnostic d : result.diagnostics()) {
                    if (d.level() == Diagnostic.Level.ERROR) {
                        firstError = d.message();
                        break;
                    }
                }
                if (firstError == null) {
                    return new RulebookService(result.book());
                }
                warnBadBundle(firstError, once);
                return new RulebookService(result.book(), DEFAULT_LIMITS, firstError);
            }
        } catch (IOException | RuntimeException e) {
            problem = "the file could not be read (" + e.getClass().getSimpleName() + ")";
        }
        warnBadBundle(problem, once);
        return new RulebookService(new Rulebook("", "", List.of(), Map.of(), Map.of(), Map.of(), Set.of()),
                DEFAULT_LIMITS, problem);
    }

    /** Plain-English reason the built-in book could not be read, or an empty string when it loaded fine. */
    public String loadProblem() {
        return loadProblem;
    }

    public Rulebook current() {
        return snap.book();
    }

    public void swap(Rulebook next) {
        if (next == null) {
            throw new IllegalArgumentException("The live rulebook cannot be null.");
        }
        LimitResolver built;
        synchronized (resolverLock) {
            Rulebook old = snap.book();
            built = rebuild(next, null, false);
            forgetReplaced(old, next);
            if (installsText) {
                RulebookText.install(next);
            }
        }
        notifyResolver(built);
    }

    /**
     * Drops the strike and pause state of the old book's rules that the next book no longer holds, so a pause
     * never outlives the rule it belongs to (ruling D5). A rule object the next book still holds keeps its state.
     */
    private static void forgetReplaced(Rulebook old, Rulebook next) {
        if (old == next) {
            return;
        }
        java.util.Set<Rule> kept = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        kept.addAll(next.rules());
        List<Rule> gone = new java.util.ArrayList<>();
        for (Rule r : old.rules()) {
            if (!kept.contains(r)) {
                gone.add(r);
            }
        }
        if (!gone.isEmpty()) {
            RuleStrikes.forget(gone);
        }
    }

    /**
     * Hands the service the admin's watchtower.conf. The resolver is rebuilt at once from the live book and
     * this conf. Core never writes conf; the caller re-sends it whenever the file changes.
     */
    public void useConf(dev.mcstatus.watchtower.core.config.WatchtowerConf newConf) {
        publish(null, newConf == null ? dev.mcstatus.watchtower.core.config.WatchtowerConf.empty() : newConf, true);
    }

    private void publish(Rulebook nextBook, dev.mcstatus.watchtower.core.config.WatchtowerConf nextConf, boolean confGiven) {
        LimitResolver built;
        synchronized (resolverLock) {
            built = rebuild(nextBook, nextConf, confGiven);
        }
        notifyResolver(built);
    }

    /** Builds and publishes the next snapshot. The caller holds {@code resolverLock}. */
    private LimitResolver rebuild(Rulebook nextBook, dev.mcstatus.watchtower.core.config.WatchtowerConf nextConf,
                                  boolean confGiven) {
        if (confGiven) {
            conf = nextConf;
        }
        Rulebook book = nextBook != null ? nextBook : snap.book();
        List<Rule> sorted = nextBook != null ? sortRules(book) : snap.sortedRules();
        LimitResolver built = new LimitResolver(book, conf);
        snap = new Snapshot(book, built, sorted);
        return built;
    }

    /** Tells the listener about a new resolver. Called after {@code resolverLock} is released. */
    private void notifyResolver(LimitResolver built) {
        java.util.function.Consumer<LimitResolver> l = resolverListener;
        if (l != null) {
            try {
                l.accept(built);
            } catch (RuntimeException e) {
                LOG.log(java.util.logging.Level.WARNING, "A limit listener failed.", e);
            }
        }
    }

    /**
     * True when {@code rule} is a built-in issue rule whose {@code group} conf key is off. A missing key, a blank
     * value or a conf not yet given takes the key default (on for every group key today); {@code 1}, {@code true} and {@code yes} read on and every other value
     * (for example {@code false}, {@code no}, {@code off}, {@code 0} or {@code maybe}) reads off.
     */
    public boolean groupOff(Rule rule) {
        if (rule == null || rule.group().isEmpty() || rule.source() != Source.BUILTIN) {
            return false;
        }
        return confSwitchOff(conf, rule.group());
    }

    /** A conf switch is off by {@link dev.mcstatus.watchtower.core.config.ConfSwitch}, the reading Settings uses. */
    public static boolean confSwitchOff(dev.mcstatus.watchtower.core.config.WatchtowerConf c, String key) {
        if (c == null) {
            return false;
        }
        String raw = c.raw(key).orElse(null);
        return !dev.mcstatus.watchtower.core.config.ConfSwitch.onNamed(raw, key);
    }

    /** One listener, told about the new resolver after every book swap and every useConf. Null clears it. */
    public void onResolverChange(java.util.function.Consumer<LimitResolver> listener) {
        resolverListener = listener;
    }

    /** The resolver for the live book and the conf last given to {@link #useConf}. Never null. */
    public LimitResolver limitResolver() {
        return snap.resolver();
    }

    /** The live book and its resolver read together, so a caller never pairs two different books. */
    public Snapshot snapshot() {
        return snap;
    }

    /** The run limits this service was built with. */
    public RunLimits limits() {
        return limits;
    }

    /** How many times a book was put in run order: once per book load, never per run. */
    public int sortCount() {
        return sorts.get();
    }

    private List<Rule> sortRules(Rulebook book) {
        sorts.incrementAndGet();
        return RuleRunner.sortForRun(book.rules().stream().filter(r -> !r.disabled() && r.when() != null).toList());
    }

    public RunResult run(Facts facts) {
        Snapshot sn = snap;
        return RuleRunner.run(sn.book(), facts, limits, sn.resolver(), System::nanoTime, RegexClock.live());
    }
}
