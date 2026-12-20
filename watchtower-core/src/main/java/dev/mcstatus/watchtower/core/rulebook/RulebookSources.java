package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Loads rules from the two places they live (the jar and an official copy on disk), merges them by id and
 * lists every rule for Settings. This and {@link RulebookLoader} are the
 * only files in the package that touch the disk.
 */
public final class RulebookSources {

    private static final Logger LOG = Logger.getLogger(RulebookSources.class.getName());

    /** Official copy written by the update step. Only that step writes it, after checking the signature. */
    static final String OFFICIAL_FILE = "watchtower/rulebook/current/rulebook.json.gz";
    private static final long MAX_PEEK_BYTES = 1024 * 1024;
    /** Same words as the download's refusal: text key text.outbound.rulebook_jar. BundleRangeTest pins the match. */
    private static String outOfRange() {
        return RulebookText.say("text.outbound.rulebook_jar", RulebookText.values());
    }
    /** Same words as the download's refusal: text key text.outbound.rulebook_signature. RulebookBootVerifyTest pins it. */
    private static String badSignature() {
        return RulebookText.say("text.outbound.rulebook_signature", RulebookText.values());
    }

    private RulebookSources() {}

    // ------------------------------------------------------------------ load

    public static LoadedSources load(Path serverDir, InputStream builtinBundle) {
        return load(serverDir, builtinBundle, null);
    }

    /**
     * Same, and checks the official copy's WatchTower range against {@code jarVersion} (ruling D9, D18). A null or
     * blank version skips that check, as before.
     */
    public static LoadedSources load(Path serverDir, InputStream builtinBundle, String jarVersion) {
        return new LoadedSources(loadBuiltin(builtinBundle), loadOfficial(serverDir, jarVersion, false, null));
    }

    /**
     * Same, and checks the official copy against its {@code .sig} with {@code publicKeys}, the download's keys and
     * verify code (R15 T13, RC L406, ruling D19). A missing or bad signature, or null or empty keys, refuses the
     * copy: the built-in book runs and the official source carries the download's signature error. Production
     * passes {@link RulebookKeys#fromClasspath()}.
     */
    public static LoadedSources load(Path serverDir, InputStream builtinBundle, String jarVersion,
                                     List<byte[]> publicKeys) {
        return new LoadedSources(loadBuiltin(builtinBundle), loadOfficial(serverDir, jarVersion, true, publicKeys));
    }

    /** The official copy on disk, or null when there is none. Read-only: only the update step writes it. */
    public static Path officialCopy(Path serverDir) {
        Path file = serverDir == null ? null : serverDir.resolve(OFFICIAL_FILE);
        return file != null && Files.isRegularFile(file) ? file : null;
    }

    /** The signature file that sits next to the official copy, or null when there is none. */
    public static Path officialSignature(Path serverDir) {
        Path copy = officialCopy(serverDir);
        Path sig = copy == null ? null : copy.resolveSibling(copy.getFileName() + ".sig");
        return sig != null && Files.isRegularFile(sig) ? sig : null;
    }

    private static LoadResult loadBuiltin(InputStream in) {
        if (in == null) {
            return failed("", "The built-in rulebook is missing from this jar.");
        }
        try (InputStream s = in) {
            return RulebookLoader.loadBundle(s, Source.BUILTIN);
        } catch (IOException | RuntimeException e) {
            return failed("", "The built-in rulebook could not be read.");
        }
    }

    private static LoadResult loadOfficial(Path serverDir, String jarVersion, boolean checkSignature,
                                           List<byte[]> publicKeys) {
        Path file = serverDir.resolve(OFFICIAL_FILE);
        if (!Files.isRegularFile(file)) {
            return empty();
        }
        byte[] gz;
        try {
            gz = Files.readAllBytes(file);
        } catch (IOException | RuntimeException e) {
            return failed(OFFICIAL_FILE, "The official rulebook copy could not be read.");
        }
        // Same keys and verify code as the download (RulebookUpdate.verified), on the bytes that are then loaded.
        // No keys never means "skip": the copy is refused (D19).
        if (checkSignature && !signed(file, gz, publicKeys)) {
            return failed(OFFICIAL_FILE, badSignature());
        }
        LoadResult loaded;
        try {
            loaded = RulebookLoader.loadBundle(new java.io.ByteArrayInputStream(gz), Source.OFFICIAL);
        } catch (RuntimeException e) {
            return failed(OFFICIAL_FILE, "The official rulebook copy could not be read.");
        }
        // Same range check as the download (RulebookUpdate.check), on every load (D9). No version known: skip (D18).
        String refused = rangeRefusal(loaded.book(), jarVersion);
        return refused == null ? loaded : failed(OFFICIAL_FILE, refused);
    }

    /** True when the {@code .sig} beside {@code file} is a good signature of {@code gz} by one of {@code keys}. */
    private static boolean signed(Path file, byte[] gz, List<byte[]> keys) {
        if (keys == null || keys.isEmpty()) {
            return false;
        }
        Path sig = file.resolveSibling(file.getFileName() + ".sig");
        try {
            if (!Files.isRegularFile(sig) || Files.size(sig) > MAX_PEEK_BYTES) {
                return false;
            }
            byte[] raw = RulebookSignature.decodeHex(Files.readString(sig, StandardCharsets.UTF_8));
            return RulebookSignature.verify(gz, raw, keys);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Why {@code book} cannot run on WatchTower {@code jarVersion}, or null when it can. Same rules as the download:
     * below {@code min_watchtower}, above {@code max_watchtower}, or not comparable with either bound is refused. A
     * null or blank version is not checked (R15 D18). The CLI calls it on the bytes it verified.
     */
    public static String rangeRefusal(Rulebook book, String jarVersion) {
        if (book == null || jarVersion == null || jarVersion.isBlank()) {
            return null;
        }
        String min = book.minWatchtower() == null ? "" : book.minWatchtower();
        String max = book.maxWatchtower() == null ? "" : book.maxWatchtower();
        if (!min.isBlank()) {
            VersionCompare.Result r = VersionCompare.compare(jarVersion, min);
            if (r == VersionCompare.Result.INCOMPARABLE || r == VersionCompare.Result.LESS) {
                return outOfRange();
            }
        }
        if (!max.isBlank()) {
            VersionCompare.Result r = VersionCompare.compare(jarVersion, max);
            if (r == VersionCompare.Result.INCOMPARABLE || r == VersionCompare.Result.GREATER) {
                return outOfRange();
            }
        }
        return null;
    }

    private static LoadResult empty() {
        return new LoadResult(emptyBook(), List.of());
    }

    private static LoadResult failed(String file, String message) {
        return new LoadResult(emptyBook(), List.of(new Diagnostic(Level.ERROR, file, 0, null, message)));
    }

    private static Rulebook emptyBook() {
        return new Rulebook("", "", List.of(), Map.of(), Map.of(), Map.of(), Set.of());
    }

    // ------------------------------------------------------------------ rebuild

    /** State section the switches live in. */
    static final String SWITCHES_SECTION = "rulebook_switches";

    /**
     * Load the two sources, read the saved switches and merge. Used at startup and after a switch changes. Never
     * throws: an unreadable state store means no switches.
     */
    public static Rulebook rebuild(Path serverDir, InputStream builtinBundle, StateStore state, RebuildInputs in) {
        LoadedSources loaded = in != null && in.checkSignature()
                ? load(serverDir, builtinBundle, in.jarVersion(), in.publicKeys())
                : load(serverDir, builtinBundle, in == null ? null : in.jarVersion());
        return mergeWith(loaded, null, state, in);
    }

    /**
     * The one place that decides what the live book is: official on or off, saved switches, merge. Both
     * {@code rebuild} and the crash registry call it so they cannot drift. Public only because the registry
     * lives in another package; it is not a second rebuild entry point. {@code builtinOverride} replaces the
     * built-in book from {@code loaded} (the registry hands in the service's book so a test can feed a
     * damaged one); null keeps the loaded one.
     */
    public static Rulebook mergeWith(LoadedSources loaded, Rulebook builtinOverride, StateStore state,
                                     RebuildInputs in) {
        RebuildInputs inputs = in == null ? RebuildInputs.defaults() : in;
        Rulebook builtin = builtinOverride != null ? builtinOverride : loaded.builtin().book();
        Rulebook official = inputs.includeOfficial() ? loaded.official().book() : emptyBook();
        return merge(builtin, official, switchesFrom(state), inputs.conf());
    }

    /**
     * Old rule id to the id that replaced it, from the built-in rules and, while official updates are on, the
     * official rules. Switches and "disabled" do not matter here: a renamed rule moves
     * its history even while the admin has it switched off. The one-argument form counts official rules.
     */
    public static Map<String, String> replacesOf(LoadedSources loaded) {
        return replacesOf(loaded, true);
    }

    /** Same, on today's date in UTC. */
    public static Map<String, String> replacesOf(LoadedSources loaded, boolean includeOfficial) {
        return replacesOf(loaded, includeOfficial, java.time.Clock.systemUTC());
    }

    /** Same, on {@code clock}'s date (ruling D31). Production passes {@code Clock.systemUTC()}. */
    public static Map<String, String> replacesOf(LoadedSources loaded, boolean includeOfficial,
                                                java.time.Clock clock) {
        return replacesOf(loaded, includeOfficial, java.time.LocalDate.now(clock));
    }

    /**
     * Same, on the given day. A book's renames stop once its aliases have expired (ruling D14,
     * {@link RuleIdMigration#aliasesExpired}); its rules still count as live ids.
     */
    public static Map<String, String> replacesOf(LoadedSources loaded, boolean includeOfficial,
                                                java.time.LocalDate today) {
        // Only the built-in book and official rules that are switched on may rename an id.
        Rulebook builtin = loaded.builtin().book();
        Rulebook official = loaded.official().book();
        List<Rule> all = new ArrayList<>();
        List<Rule> renamers = new ArrayList<>();
        all.addAll(builtin.rules());
        if (!RuleIdMigration.aliasesExpired(builtin, builtin, today)) {
            renamers.addAll(builtin.rules());
        }
        if (includeOfficial) {
            all.addAll(official.rules());
            if (!RuleIdMigration.aliasesExpired(official, builtin, today)) {
                renamers.addAll(official.rules());
            }
        }
        // An id is still a rule when the last source that has it does not mark it disabled (as the merge reads it).
        Map<String, Rule> lastById = new LinkedHashMap<>();
        all.forEach(r -> lastById.put(r.id(), r));
        Set<String> live = new LinkedHashSet<>();
        lastById.values().forEach(r -> {
            if (!r.disabled()) {
                live.add(r.id());
            }
        });
        Rulebook b = emptyBook();
        return RuleIdMigration.fromReplaces(new Rulebook(b.id(), b.version(), renamers, b.limits(), b.lists(),
                b.text(), b.factsRead()), live);
    }

    public static Rulebook rebuild(Path serverDir, InputStream builtinBundle, StateStore state) {
        return rebuild(serverDir, builtinBundle, state, RebuildInputs.defaults());
    }

    /** The saved switches in this state store. A store that cannot be read gives no switches. */
    public static Switches switchesFrom(StateStore state) {
        if (state == null) {
            return Switches.none();
        }
        try {
            JsonObject doc = state.read();
            return doc.has(SWITCHES_SECTION) && doc.get(SWITCHES_SECTION).isJsonObject()
                    ? Switches.fromJson(doc.getAsJsonObject(SWITCHES_SECTION)) : Switches.none();
        } catch (IOException | RuntimeException e) {
            return Switches.none();
        }
    }

    // ------------------------------------------------------------------ merge

    public static Rulebook merge(Rulebook builtin, Rulebook official, Switches switches) {
        return merge(builtin, official, switches, Map.of());
    }

    /**
     * Built-in first, an official rule with the same id replaces it. Then rules
     * marked {@code disabled} and rules the admin switched off are dropped. {@code conf} is accepted for
     * group switches (sprint R11) and is not read yet. Limits, lists and text merge by name in the same
     * order: the last source that has the name wins, and the source maps record which one that was. An entry
     * with metadata replaces the whole entry; a limit with no metadata keeps the earlier conf key, display flag
     * and range and takes only the new value, which must fit that range (else the earlier value stays).
     */
    public static Rulebook merge(Rulebook builtin, Rulebook official, Switches switches,
                                 Map<String, String> conf) {
        Rulebook b = builtin == null ? emptyBook() : builtin;
        Rulebook o = official == null ? emptyBook() : official;
        Switches sw = switches == null ? Switches.none() : switches;
        Map<String, Rule> byId = new LinkedHashMap<>();
        for (Rulebook book : List.of(b, o)) {
            for (Rule r : book.rules()) {
                byId.put(r.id(), r);
            }
        }
        List<Rule> kept = new ArrayList<>();
        for (Rule r : byId.values()) {
            if (!r.disabled() && !sw.isOff(r.id())) {
                kept.add(r);
            }
        }
        // Priority high to low, then id. R0 3.6 puts specificity between the two; R3 does not compute it.
        kept.sort(Comparator.comparingInt(Rule::priority).reversed().thenComparing(Rule::id));
        Set<String> read = new LinkedHashSet<>();
        kept.forEach(r -> read.addAll(r.factsRead()));
        // No downloaded copy: the version is the built-in one alone, not "2026.12.15+-".
        String version = o.version().isBlank() ? b.version() : b.version() + "+" + o.version();
        Source[] order = {Source.BUILTIN, Source.OFFICIAL};
        Rulebook[] books = {b, o};
        Map<String, Object> limits = new LinkedHashMap<>();
        Map<String, LimitDef> defs = new LinkedHashMap<>();
        Map<String, Source> limitSources = new LinkedHashMap<>();
        Map<String, List<String>> lists = new LinkedHashMap<>();
        Map<String, Source> listSources = new LinkedHashMap<>();
        Map<String, String> text = new LinkedHashMap<>();
        Map<String, Source> textSources = new LinkedHashMap<>();
        Map<String, List<String>> textArgs = new LinkedHashMap<>();
        // An entry that states metadata is replaced whole; a number-only entry keeps the earlier metadata.
        for (int i = 0; i < books.length; i++) {
            Rulebook book = books[i];
            final int bi = i;
            Set<String> rejected = new LinkedHashSet<>();
            book.limits().forEach((name, value) -> {
                LimitDef d = book.limitDefs().get(name);
                LimitDef prev = defs.get(name);
                if (d != null && prev != null && !d.hasMeta()) {
                    // A number-only entry keeps the earlier conf key, display flag and range (conf beats every book).
                    LimitDef merged = new LimitDef(d.value(), prev.conf(), prev.display(), prev.min(), prev.max());
                    if (merged.outOfRange()) {
                        rejected.add(name);
                        LOG.warning("The " + order[bi].toString().toLowerCase(java.util.Locale.ROOT)
                                + " rulebook sets '" + name + "' to " + d.value()
                                + ", which is outside its allowed range. WatchTower keeps the earlier number "
                                + prev.value() + ".");
                        return;
                    }
                    limits.put(name, value);
                    defs.put(name, merged);
                    return;
                }
                limits.put(name, value);
                if (d == null) {
                    defs.remove(name);
                } else {
                    defs.put(name, d);
                }
            });
            for (String name : book.limits().keySet()) {
                if (!rejected.contains(name)) {
                    limitSources.put(name, order[i]);
                }
            }
            book.lists().forEach((name, items) -> lists.put(name, items));
            for (String name : book.lists().keySet()) {
                listSources.put(name, order[i]);
            }
            Set<String> refusedText = new LinkedHashSet<>();
            book.text().forEach((name, words) -> {
                List<String> earlier = textArgs.get(name);
                if (text.containsKey(name) && earlier != null) {
                    List<String> stray = new ArrayList<>();
                    for (String slot : TextFormatter.names(words)) {
                        if (!earlier.contains(slot) && !stray.contains(slot)) {
                            stray.add(slot);
                        }
                    }
                    if (!stray.isEmpty()) {
                        refusedText.add(name);
                        LOG.warning("The " + order[bi].toString().toLowerCase(java.util.Locale.ROOT)
                                + " rulebook text '" + name + "' uses {" + String.join("}, {", stray)
                                + "}, which WatchTower does not fill in for that text. WatchTower keeps the earlier words.");
                        return;
                    }
                }
                text.put(name, words);
                List<String> declared = book.textArgs().get(name);
                if (declared != null) {
                    textArgs.put(name, declared);
                } else {
                    textArgs.remove(name);
                }
            });
            for (String name : book.text().keySet()) {
                if (!refusedText.contains(name)) {
                    textSources.put(name, order[i]);
                }
            }
        }
        // The catalogue: the built-in one, then each book's own list on top, so the installed book's entry wins.
        FactCatalogue catalogue = null;
        for (Rulebook book : books) {
            if (book.declaredFacts() != null) {
                catalogue = (catalogue == null ? FactCatalogue.builtin() : catalogue).overlay(book.declaredFacts());
            }
        }
        return new Rulebook(b.id(), version, kept, limits, lists, text, read, b.minWatchtower(), b.maxWatchtower(),
                defs, limitSources, listSources, textSources, textArgs, catalogue);
    }

    // ------------------------------------------------------------------ listing

    /**
     * Every rule from both sources after replacement, including switched-off ones, plus the rules a
     * source skipped because they read a fact this WatchTower does not know (needsNewer, never on).
     * Sorted by id.
     */
    public static List<RuleListing> listing(LoadedSources sources, Switches switches) {
        return listing(sources, switches, null);
    }

    /**
     * The same listing, where a built-in rule whose {@code group} key is off in {@code conf} shows as off
     * (the group is one switch, so every rule of it reads the same).
     */
    public static List<RuleListing> listing(LoadedSources sources, Switches switches,
            dev.mcstatus.watchtower.core.config.WatchtowerConf conf) {
        return listing(sources, switches, conf, Map.of());
    }

    /** The same listing; a row whose id is in {@code paused} (id to minutes left) gets the paused note. */
    public static List<RuleListing> listing(LoadedSources sources, Switches switches,
            dev.mcstatus.watchtower.core.config.WatchtowerConf conf, Map<String, Long> paused) {
        Switches sw = switches == null ? Switches.none() : switches;
        Source[] order = {Source.BUILTIN, Source.OFFICIAL};
        LoadResult[] results = {sources.builtin(), sources.official()};
        Map<String, Integer> winner = new LinkedHashMap<>();
        Map<String, Rule> winRule = new LinkedHashMap<>();
        Set<String> replaced = new HashSet<>();
        for (int i = 0; i < results.length; i++) {
            for (Rule r : results[i].book().rules()) {
                if (winner.containsKey(r.id())) {
                    replaced.add(r.id());
                }
                winner.put(r.id(), i);
                winRule.put(r.id(), r);
            }
        }
        List<RuleListing> rows = new ArrayList<>();
        for (Map.Entry<String, Integer> e : winner.entrySet()) {
            String id = e.getKey();
            Rule rule = winRule.get(id);
            int at = e.getValue();
            String note = "";
            Long left = paused == null ? null : paused.get(id);
            if (left != null && left > 0) {
                String add = "paused for about " + left + " more minutes after slow regex searches";
                note = note.isEmpty() ? add : note + "; " + add;
            }
            boolean waiting = at != 0 && FactCatalogue.builtin().overlay(results[at].book().facts()).firstPlanned(rule.factsRead()).isPresent();
            rows.add(new RuleListing(id, rule.title(), order[at], results[at].book().version(), rule.showsOn(),
                    !rule.disabled() && !sw.isOff(id) && !(at == 0 && !rule.group().isEmpty()
                            && RulebookService.confSwitchOff(conf, rule.group())), false, waiting,
                    replaced.contains(id) ? order[at].name().toLowerCase(java.util.Locale.ROOT) : null, note));
        }
        // A rule a source skipped for an unknown fact. With no lower copy it gets its own row; with a lower
        // copy (which still runs) that row keeps its state and gains a note.
        for (int i = results.length - 1; i >= 0; i--) {
            for (Diagnostic d : results[i].diagnostics()) {
                if (d.level() != Level.WARNING || d.ruleId() == null
                        || !d.message().startsWith(Diagnostic.UNKNOWN_FACT)) {
                    continue;
                }
                String id = d.ruleId();
                Integer lower = winner.get(id);
                if (lower == null) {
                    if (rows.stream().noneMatch(r -> r.id().equals(id))) {
                        rows.add(new RuleListing(id, "", order[i], results[i].book().version(), "", false, true,
                                false, null, ""));
                    }
                } else if (i > lower) {
                    String add = "A newer " + order[i].name().toLowerCase(java.util.Locale.ROOT)
                            + " copy needs a newer WatchTower.";
                    for (int k = 0; k < rows.size(); k++) {
                        RuleListing r = rows.get(k);
                        if (r.id().equals(id) && !r.note().contains(add)) {
                            rows.set(k, new RuleListing(r.id(), r.title(), r.source(), r.version(), r.showsOn(), r.on(),
                                    r.needsNewer(), r.waitingForData(), r.replacedBy(),
                                    r.note().isEmpty() ? add : r.note() + "; " + add));
                        }
                    }
                }
            }
        }
        rows.sort(Comparator.comparing(RuleListing::id));
        return rows;
    }

    // ------------------------------------------------------------------ manifest

    /**
     * What a support pack or recovery bundle says about the rulebook this server ran.
     * {@code official_version} is the word "none" when there is no official copy.
     */
    public static JsonObject manifestEntry(LoadedSources sources, Switches switches) {
        return manifestEntry(sources, switches, Map.of());
    }

    /** The same entry, with {@code paused_for_time}: the ids of rules paused for time, sorted, ids only. */
    public static JsonObject manifestEntry(LoadedSources sources, Switches switches, Map<String, Long> paused) {
        Switches sw = switches == null ? Switches.none() : switches;
        JsonObject o = new JsonObject();
        o.addProperty("merged_version", mergedVersion(sources));
        o.addProperty("builtin_version", sources.builtin().book().version());
        o.addProperty("official_version", officialVersion(sources));
        com.google.gson.JsonArray off = new com.google.gson.JsonArray();
        new java.util.TreeSet<>(sw.byRuleId().keySet()).stream().filter(sw::isOff).forEach(off::add);
        o.add("switched_off", off);
        com.google.gson.JsonArray pausedIds = new com.google.gson.JsonArray();
        if (paused != null) {
            new java.util.TreeSet<>(paused.keySet()).forEach(pausedIds::add);
        }
        o.add("paused_for_time", pausedIds);
        com.google.gson.JsonArray needsNewer = new com.google.gson.JsonArray();
        for (RuleListing row : listing(sources, sw, null, paused)) {
            if (row.needsNewer()) {
                needsNewer.add(row.id());
            }
        }
        o.add("needs_newer", needsNewer);
        return o;
    }

    /** The version a reader sees: built-in, then "+" and the official one when a downloaded copy is in use. */
    public static String mergedVersion(LoadedSources sources) {
        String official = sources.official().book().version();
        return official.isBlank() ? sources.builtin().book().version() : sources.builtin().book().version() + "+" + official;
    }

    private static String officialVersion(LoadedSources sources) {
        String v = sources.official().book().version();
        return v.isBlank() ? "none" : v;
    }

    /** First line the recovery CLI prints, so a reader knows which rulebook produced the answers. */
    public static String summaryLine(LoadedSources sources) {
        return "Rulebook: " + mergedVersion(sources) + " (built-in " + sources.builtin().book().version()
                + ", official " + officialVersion(sources) + ")";
    }
}
