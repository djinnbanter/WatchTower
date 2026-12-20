package dev.mcstatus.watchtower.core.rules;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.findings.Findings;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.StorageStoppedException;
import dev.mcstatus.watchtower.core.rulebook.LoadedSources;
import dev.mcstatus.watchtower.core.rulebook.RebuildInputs;
import dev.mcstatus.watchtower.core.rulebook.RulebookSources;
import dev.mcstatus.watchtower.core.update.RulebookUpdate;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.Source;

import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Holds the crash rules the rulebook gives the crash scan.
 *
 * <p>The rules themselves run in the rulebook engine. The built-in crash rules come from the built-in
 * rulebook and are shown as one pack called {@code builtin}. The pack and rule models stay here because
 * the dashboard and the recovery tool list them.
 */
public final class CrashRuleRegistry {

    private static final Logger LOG = Logger.getLogger(CrashRuleRegistry.class.getName());

    /** Where the built-in YAML packs used to live. Nothing reads it any more. */
    @Deprecated
    public static final String BUILTIN_PREFIX = "builtin-rules/";

    private static final String BUILTIN_PACK_ID = "builtin";
    private static final String BUILTIN_PACK_NAME = "WatchTower builtin crash rules";
    private static final String BUILTIN_SOURCE = "classpath:rulebook/builtin.json.gz";
    private static final int BUILTIN_PACK_PRIORITY = 50;

    /** Result keys that {@link #emitFor} turns into an emit spec. */
    private static final Set<String> EMIT_KEYS = Set.of("type", "confidence", "override");

    private final List<CrashRuleModels.CrashRulePack> packs;
    private final List<String> warnings;
    private final RulebookService engine;
    /** Old rule id to the id the built-in rulebook gives it now. */
    private final Map<String, String> replacedBy;

    private CrashRuleRegistry(List<CrashRuleModels.CrashRulePack> packs, List<String> warnings,
                              RulebookService engine, Map<String, String> replacedBy) {
        this(packs, warnings, engine, replacedBy, new java.util.concurrent.ConcurrentHashMap<>());
    }

    private CrashRuleRegistry(List<CrashRuleModels.CrashRulePack> packs, List<String> warnings,
                              RulebookService engine, Map<String, String> replacedBy,
                              java.util.concurrent.ConcurrentMap<String, java.util.concurrent.atomic.AtomicLong> failureCounts) {
        this.packs = List.copyOf(packs);
        this.warnings = List.copyOf(warnings);
        this.engine = engine;
        this.replacedBy = Map.copyOf(replacedBy);
        this.failureCounts = failureCounts;
    }

    /**
     * The same rules with their regex time-out counts at zero. The log counts carry over, so a rule that keeps
     * timing out still logs once and then every 100th time. Nothing calls this since R57 T9 (the kind path keeps
     * its registry while a rule is paused), and it does not go through the {@link Carry}. Kept for now.
     */
    CrashRuleRegistry refreshed() {
        Rulebook b = engine.current();
        List<Rule> fresh = new ArrayList<>();
        b.rules().forEach(r -> fresh.add(r.withFreshTimeouts()));
        Rulebook book = new Rulebook(b.id(), b.version(), fresh, b.limits(), b.lists(), b.text(), b.factsRead());
        return new CrashRuleRegistry(packs, warnings, new RulebookService(book), replacedBy, failureCounts);
    }

    public List<CrashRuleModels.CrashRulePack> packs() {
        return packs;
    }

    public List<String> warnings() {
        return warnings;
    }

    /** Rules by priority, highest first, then id. Crash hits do not use this order. */
    public List<ResolvedRule> resolvedRules() {
        List<ResolvedRule> out = new ArrayList<>();
        for (CrashRuleModels.CrashRulePack pack : packs) {
            for (CrashRuleModels.CrashRule rule : pack.rules()) {
                out.add(new ResolvedRule(pack, rule));
            }
        }
        out.sort(Comparator.comparingInt((ResolvedRule r) -> r.rule().priority()).reversed()
                .thenComparing(r -> r.rule().id()));
        return out;
    }

    public record ResolvedRule(CrashRuleModels.CrashRulePack pack, CrashRuleModels.CrashRule rule) {
        public String key() {
            return pack.id() + "/" + rule.id();
        }
    }

    /** How often each rule (or the whole run) has failed, so the log can stay short when a rule keeps failing. */
    private final java.util.concurrent.ConcurrentMap<String, java.util.concurrent.atomic.AtomicLong> failureCounts;

    /** Counts one more failure under the key (a rule id, or a name for the whole run) and returns the new total. */
    long noteFailure(String key) {
        return failureCounts.computeIfAbsent(key, k -> new java.util.concurrent.atomic.AtomicLong()).incrementAndGet();
    }

    /** The engine that runs every rule of this registry. */
    RulebookService engine() {
        return engine;
    }

    /** Test seam: the engine ids of every rule the carry holds now. */
    static Set<String> carriedIdsForTest() {
        return Carry.idsForTest();
    }

    /** Test seam: drops everything the carry holds. */
    static void forgetCarryForTest() {
        Carry.clearForTest();
    }

    /** The one entry that runs this registry's crash rules: one budget per call, shared by every crash in it. */
    Findings findings() {
        return Findings.live(engine);
    }

    /** The id the engine knows a resolved rule by: the plain rule id. */
    static String engineId(ResolvedRule rr) {
        return rr.rule().id();
    }

    /**
     * The loader for callers that have no live rulebook service (unit tests, the pre-install fallback). It reads
     * the built-in book and merges the official copy and switches from disk itself. A running server hands its
     * live service to {@link #load(Path, boolean, RulebookService)} instead.
     *
     * <p>Each load here makes new rule objects, so crash rule strikes and pauses start clean (ruling D15). Only a
     * load from a live service carries them over (see {@code Carry}).
     *
     * <p>This form has no keys, so an official copy on disk is refused and the built-in book runs (ruling D19). A
     * caller that should see a signed official copy uses {@link #load(Path, boolean, List)}.
     */
    public static CrashRuleRegistry load(Path serverDir, boolean loadBuiltin) {
        return load(serverDir, loadBuiltin, (List<byte[]>) null);
    }

    /**
     * Same, and checks the official copy against its signature with {@code publicKeys}, as boot does (ruling D25,
     * D30). Null or empty keys refuse the copy. Production passes {@link
     * dev.mcstatus.watchtower.core.rulebook.RulebookKeys#fromClasspath()}.
     */
    public static CrashRuleRegistry load(Path serverDir, boolean loadBuiltin, List<byte[]> publicKeys) {
        return load(serverDir, loadBuiltin, publicKeys, null);
    }

    /**
     * Same, and checks the official copy's WatchTower range against {@code jarVersion}, as the main load does (R15
     * D9, D18, D33). A null or blank version skips that check; out of range, the built-in book runs.
     */
    public static CrashRuleRegistry load(Path serverDir, boolean loadBuiltin, List<byte[]> publicKeys,
                                         String jarVersion) {
        return load(serverDir, loadBuiltin, builtinService(), true, publicKeys, jarVersion);
    }

    /**
     * The built-in rulebook service, read from the jar once per JVM and held by {@link RulebookHolder}. It is the
     * same object on every call, which the pause carry keys on.
     */
    private static RulebookService builtinService() {
        return RulebookHolder.builtin();
    }

    /**
     * The loader that takes the crash rules from a live rulebook service. The service's book is already merged
     * (built-in, official copy, switches), so the registry does not read the official copy from disk.
     */
    public static CrashRuleRegistry load(Path serverDir, boolean loadBuiltin, RulebookService runtime) {
        return load(serverDir, loadBuiltin, runtime, false, null, null);
    }

    private static CrashRuleRegistry load(Path serverDir, boolean loadBuiltin, RulebookService builtinSource,
                                          boolean mergeFromDisk, List<byte[]> publicKeys, String jarVersion) {
        List<String> warnings = new ArrayList<>();

        // CRASH_RULE_BUILTIN=false switches off the built-in hint rules only. The kind rules keep deciding each
        // crash's kind, as the Java checks did before the kinds moved into rules, and they stay in the rules list.
        boolean kindRulesOnly = !loadBuiltin;
        if (builtinSource == null) {
            builtinSource = builtinService();
        }
        Rulebook builtinBook = builtinSource.current();
        Rulebook engineSource = mergeFromDisk ? mergedBook(serverDir, builtinBook, publicKeys, jarVersion) : builtinBook;
        if (!builtinSource.loadProblem().isEmpty()) {
            warnings.add(builtinSource.current().rules().isEmpty()
                    ? "The built-in rulebook could not be read: " + builtinSource.loadProblem()
                    + ". Built-in crash rules are off."
                    : "The built-in rulebook has a problem: " + builtinSource.loadProblem() + ".");
        }
        List<CrashRuleModels.CrashRulePack> packs = List.of(builtinPack(engineSource, kindRulesOnly));

        // The engine book holds the built-in crash rules.
        List<Carry.Candidate> candidates = new ArrayList<>();
        Map<String, String> replacedBy = new LinkedHashMap<>();
        Set<String> factsRead = new LinkedHashSet<>();
        List<Rule> builtinRules = builtinCrashRules(engineSource, kindRulesOnly);
        Set<String> liveIds = new LinkedHashSet<>();
        builtinRules.forEach(r -> liveIds.add(r.id()));
        for (Rule r : builtinRules) {
            // A copy with its own time-out counter, so the main engine's strikes stay apart. A reload of
            // the same rule from a live service gets the copy of the last load back (the carry).
            candidates.add(Carry.builtin(engineSource, r));
            for (String old : r.replaces()) {
                // An old id that is still a rule here is no rename: a lookup must find that rule.
                if (!liveIds.contains(old)) {
                    replacedBy.put(old, r.id());
                }
            }
        }
        List<Rule> engineRules = mergeFromDisk ? Carry.fresh(candidates)
                : Carry.take(builtinSource, Carry.scope(serverDir, loadBuiltin), candidates);
        engineRules.forEach(r -> factsRead.addAll(r.factsRead()));
        // One snapshot, so the book and the resolver come from the same swap.
        RulebookService.Snapshot sourceSnap = builtinSource.snapshot();
        Rulebook base = sourceSnap.book();
        // The limit metadata (conf key, min, max, source) comes along, so a {limit:} leaf reads the conf value.
        Rulebook book = new Rulebook("crash-rules", base.version(), engineRules, base.limits(), base.lists(),
                base.text(), factsRead, "", "", base.limitDefs(), base.limitSources(), null, null);
        RulebookService crashEngine = new RulebookService(book);
        WatchtowerConf conf = limitConf(sourceSnap.resolver(), base);
        if (conf != null) {
            crashEngine.useConf(conf);
        }
        return new CrashRuleRegistry(packs, warnings, crashEngine, replacedBy);
    }

    /**
     * The conf limits the source service was given by {@link RulebookService#useConf}, as conf lines, so the crash
     * engine resolves every limit the same way (tidy-up :346). Only limits matter to crash rules: the group
     * switches skip crash rules. Null when the source has not read a conf, so the crash engine has not either.
     * A registry is loaded again on each scan, so a conf edit reaches crash rules on the next one.
     */
    private static WatchtowerConf limitConf(LimitResolver source, Rulebook book) {
        if (!source.confRead()) {
            return null;
        }
        StringBuilder lines = new StringBuilder();
        book.limitDefs().forEach((name, def) -> {
            if (source.source(name) == LimitResolver.LimitSource.CONF && def.conf() != null
                    && !def.conf().isBlank()) {
                double v = source.value(name);
                // Whole numbers go back as integers, so an INT conf key reads them again.
                String text = v == Math.rint(v) && Math.abs(v) < 1e15 ? Long.toString((long) v) : Double.toString(v);
                lines.append(def.conf()).append('=').append(text).append('\n');
            }
        });
        return WatchtowerConf.parse(lines.toString());
    }

    /**
     * The built-in book after the official copy and the saved switches are applied.
     * This is the same merge {@link RulebookSources#rebuild} does at startup; the built-in book comes from the
     * service handed in so a test can feed a damaged one. Switches are read through the state store bound for
     * this server, so the JSON file and the database behave the same.
     */
    private static Rulebook mergedBook(Path serverDir, Rulebook builtin, List<byte[]> publicKeys,
                                       String jarVersion) {
        if (serverDir == null) {
            return builtin;
        }
        // The keyed load checks the official copy's signature (D25) and its WatchTower range (D33), as boot does.
        LoadedSources sources = RulebookSources.load(serverDir, null, jarVersion, publicKeys);
        StateStore state;
        try {
            state = StorageHandles.stateStore(WatchtowerFiles.state(serverDir));
        } catch (StorageStoppedException stopped) {
            // The world is stopping: no saved switches to read and no store to build (D26). The official
            // rules still merge in; a null store reads as "no switches", as an unreadable store always did.
            state = null;
        }
        return RulebookSources.mergeWith(sources, builtin,
                state,
                new RebuildInputs(RulebookUpdate.officialEnabled(serverDir), java.util.Map.of()));
    }

    private static List<Rule> builtinCrashRules(Rulebook book, boolean kindRulesOnly) {
        List<Rule> out = new ArrayList<>();
        if (book == null) {
            return out;
        }
        for (Rule r : book.rules()) {
            if ("crashes".equals(r.showsOn()) && !r.disabled() && !r.legacy()
                    && (!kindRulesOnly || CrashKindRules.isKindRule(r))) {
                out.add(r);
            }
        }
        return out;
    }

    /** The built-in crash rules as one old-style pack. The test tree is not kept: the engine runs the rule. */
    private static CrashRuleModels.CrashRulePack builtinPack(Rulebook book, boolean kindRulesOnly) {
        List<CrashRuleModels.CrashRule> rules = new ArrayList<>();
        for (Rule r : builtinCrashRules(book, kindRulesOnly)) {
            Object summary = r.textSpec().get("summary");
            String described = r.meta().get("description");
            String description = described != null ? described : summary == null ? null : String.valueOf(summary);
            rules.add(new CrashRuleModels.CrashRule(r.id(), r.priority(), description, emitFor(r)));
        }
        return new CrashRuleModels.CrashRulePack(CrashRuleModels.SCHEMA_VERSION, BUILTIN_PACK_ID, BUILTIN_PACK_NAME,
                BUILTIN_PACK_PRIORITY, rules, BUILTIN_SOURCE, true);
    }

    private static CrashRuleModels.EmitSpec emitFor(Rule r) {
        Map<String, Object> result = r.resultSpec();
        List<String> hints = new ArrayList<>();
        if (r.textSpec().get("fix_steps") instanceof List<?> steps) {
            for (Object s : steps) {
                if (s != null) {
                    hints.add(String.valueOf(s));
                }
            }
        }
        List<String> dropped = droppedResultKeys(result);
        if (!dropped.isEmpty()) {
            LOG.warning("Built-in crash rule " + r.id() + " has result keys the crash path ignores: " + dropped);
        }
        String rawCat = r.meta().get("category");
        String category = rawCat != null && !rawCat.isBlank() ? CrashKindRules.sanitizeCategory(rawCat) : null;
        String ruleTitle = r.title().isBlank() ? null : r.title();
        String ruleSummary = asText(r.textSpec().get("summary"));
        return new CrashRuleModels.EmitSpec(
                asText(result.get("type")),
                r.meta().get("primary_mod_id"),
                asText(result.get("confidence")),
                hints,
                r.meta().get("issue_id"),
                Boolean.TRUE.equals(result.get("override")),
                "none".equals(r.meta().get("blame")),
                category,
                ruleTitle,
                ruleSummary);
    }

    /** Result keys of a built-in crash rule that {@link #emitFor} does not carry over. */
    static List<String> droppedResultKeys(Map<String, Object> result) {
        List<String> out = new ArrayList<>();
        for (String k : result.keySet()) {
            if (!EMIT_KEYS.contains(k)) {
                out.add(k);
            }
        }
        return out;
    }

    private static String asText(Object o) {
        return o == null ? null : String.valueOf(o).trim();
    }

    /**
     * Keeps each crash rule's strikes and pause across loads (maintainer ruling Q1(b), R57). The strike state
     * lives on the {@link Rule} object, so a load gives back the object of the last load when the rule's engine
     * id and the SHA-256 of its source are the same. A changed rule has a new hash, so it gets a new object and
     * starts clean. A rule the load no longer has is dropped here, and its state goes with the object.
     *
     * <p>The source of a rule is the book version plus the rule's own fields. A rule from the official copy
     * also needs the same book object it came from, because a reload of that file makes new objects even when
     * the version stays. The carry holds its rules strongly, because the strike map keys
     * are weak and a garbage collection must not drop a pause.
     *
     * <p>Only loads from a live service carry, one set per service (held weakly) and per server folder and load
     * switch. The loader with no live service (unit tests, the pre-install fallback) starts clean each time,
     * as before. The lookup and publish are under one lock; scans do not take it.
     */
    private static final class Carry {

        /** At most this many server folder and switch sets are kept per service; the oldest goes first. */
        private static final int MAX_SCOPES = 8;

        private static final Map<RulebookService, Map<String, Map<String, Held>>> BY_SERVICE = new WeakHashMap<>();

        private Carry() {
        }

        /** One rule this load would use. {@code key} null means it is never carried. */
        record Candidate(String key, Object guard, Supplier<Rule> fresh) {
        }

        private record Held(Rule rule, Object guard) {
        }

        static Candidate builtin(Rulebook book, Rule r) {
            String source = "book\n" + book.id() + "\n" + book.version() + "\n" + r.source() + "\n" + r.priority()
                    + "\n" + r.showsOn() + "\n" + r.replaces() + "\n" + new TreeSet<>(r.factsRead()) + "\n"
                    + r.meta() + "\n" + r.resultSpec() + "\n" + r.textSpec();
            // Built-in rules come from the jar, so the version says it all. Other book rules need their object.
            Object guard = r.source() == Source.BUILTIN ? null : r;
            return new Candidate("book:" + r.id() + "@" + sha256(source), guard, r::withFreshTimeouts);
        }

        static String scope(Path serverDir, boolean loadBuiltin) {
            String dir = serverDir == null ? "" : serverDir.toAbsolutePath().normalize().toString();
            return dir + "|" + loadBuiltin;
        }

        /** New objects for every rule: the loader with no live service. */
        static List<Rule> fresh(List<Candidate> candidates) {
            List<Rule> out = new ArrayList<>(candidates.size());
            candidates.forEach(c -> out.add(c.fresh().get()));
            return out;
        }

        /** The rules for this load, in order: the carried object where the key and guard match, else a new one. */
        static List<Rule> take(RulebookService service, String scope, List<Candidate> candidates) {
            Map<String, Integer> uses = new HashMap<>();
            candidates.forEach(c -> {
                if (c.key() != null) {
                    uses.merge(c.key(), 1, Integer::sum);
                }
            });
            synchronized (BY_SERVICE) {
                Map<String, Map<String, Held>> scopes = BY_SERVICE.computeIfAbsent(service, s -> scopes());
                Map<String, Held> last = scopes.getOrDefault(scope, Map.of());
                Map<String, Held> next = new HashMap<>();
                List<Rule> out = new ArrayList<>(candidates.size());
                for (Candidate c : candidates) {
                    boolean carried = c.key() != null && uses.get(c.key()) == 1;
                    Held h = carried ? last.get(c.key()) : null;
                    Rule r = h != null && h.guard() == c.guard() ? h.rule() : c.fresh().get();
                    out.add(r);
                    if (carried) {
                        next.put(c.key(), new Held(r, c.guard()));
                    }
                }
                scopes.put(scope, next);
                return out;
            }
        }

        private static Map<String, Map<String, Held>> scopes() {
            return new LinkedHashMap<>(4, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Map<String, Held>> eldest) {
                    return size() > MAX_SCOPES;
                }
            };
        }

        static Set<String> idsForTest() {
            Set<String> out = new TreeSet<>();
            synchronized (BY_SERVICE) {
                BY_SERVICE.values().forEach(scopes -> scopes.values()
                        .forEach(held -> held.values().forEach(h -> out.add(h.rule().id()))));
            }
            return out;
        }

        static void clearForTest() {
            synchronized (BY_SERVICE) {
                BY_SERVICE.clear();
            }
        }

        private static String sha256(String text) {
            try {
                return HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 is missing from this Java", e);
            }
        }
    }

    public CrashRuleModels.CrashRulePack findPack(String packId) {
        if (packId == null) {
            return null;
        }
        for (CrashRuleModels.CrashRulePack p : packs) {
            if (packId.equals(p.id())) {
                return p;
            }
        }
        return null;
    }

    /** Finds a rule by id. A built-in rule that was renamed is also found by the id it replaces. */
    public ResolvedRule findRule(String packId, String ruleId) {
        if (ruleId == null) {
            return null;
        }
        String renamed = replacedBy.get(ruleId);
        for (ResolvedRule r : resolvedRules()) {
            if (packId != null && !packId.equals(r.pack().id())) {
                continue;
            }
            if (ruleId.equals(r.rule().id()) || (renamed != null && r.pack().builtin()
                    && renamed.equals(r.rule().id()))) {
                return r;
            }
        }
        return null;
    }
}
