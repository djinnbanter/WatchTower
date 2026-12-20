package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ModErrorCategory;
import dev.mcstatus.watchtower.core.analyze.ModLogCause;
import dev.mcstatus.watchtower.core.analyze.ModLogExplainer;
import dev.mcstatus.watchtower.core.collect.mods.KnownModIds;
import dev.mcstatus.watchtower.core.collect.log.StartupProfileScanner;
import dev.mcstatus.watchtower.core.collect.mods.ModResolver;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.util.LogReader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Attribute log lines to mods during a single log scan pass.
 */
public final class ModLogAnalyzer {

    private static final int MAX_MODS = 25;
    private static final int MAX_RECIPES = 5;
    private static final int MAX_SAMPLES = 10;
    /** Longest text one line of {@link #linesFor} carries. Lines are read cut to {@link LogLineCap#MAX}, as the scans read them. */
    private static final int MAX_LINE_TEXT = 1_000;
    /** Most characters {@link #linesFor} reads from one log; past it the answer says truncated. */
    static final long MAX_LOG_CHARS = 64L * 1024 * 1024;
    private static final Pattern LINE_TIME = Pattern.compile("^\\[[^\\]]*?(\\d{1,2}:\\d{2}:\\d{2})");
    private static final Pattern LINE_LEVEL =
            Pattern.compile("[/\\[](TRACE|DEBUG|INFO|WARN|WARNING|ERROR|FATAL|SEVERE)\\]");

    /**
     * One log line for the See all popup: its clock time and level when the line has them, the text, and the data
     * file and missing id the line names when it parses (null otherwise).
     */
    public record Line(String time, String level, String text, String file, String missing) {
        public Line(String time, String level, String text) {
            this(time, level, text, null, null);
        }
    }

    /**
     * Every line of one log that counts for one mod, up to a cap. {@code total} counts the lines of this log only, read
     * the way the live tail reads them; the mod's row can be bigger, because it adds up earlier logs and scans in the
     * kept days. {@code truncated} is true past the line cap or the read cap; {@code logMissing} is true when the log
     * is not there.
     */
    public record ModLines(List<Line> lines, int total, boolean truncated, boolean logMissing) {
    }

    /** The mod whose lines {@link #linesFor} collects, or null when nothing is collected. */
    private String collectFor;
    /** With a namespace: only lines whose missing id has it (the points_at rule), counted in {@link #collectMatched}. */
    private String collectPointsAt;
    private int collectMatched;
    private int collectCap;
    private final List<Line> collected = new ArrayList<>();

    private static final ModLogExplainer.Reason CLIENT_REASON = new ModLogExplainer.Reason(ModLogExplainer.CLIENT_CODE, null);

    private final Map<String, ModStats> byMod = new HashMap<>();
    private boolean bootWindowActive = true;

    /** Id of the known-issue item that stands for client-class lines on a dedicated server. */
    private static final String CLIENT_ON_SERVER_ITEM = "client-on-server";

    // ModErrorCategory.classify skips a line a known-issue item takes, so the client-class line is read here: each line
    // the client-on-server item takes counts once on the client_noise entry, with or without a mod frame. The list is
    // the live book's, fixed for this analyzer.
    private final LogKnownIssues knownLists = LogKnownIssues.active();

    /** Lines a client-class line may wait for its stack frame. */
    private static final int FRAME_WAIT = LogKnownIssues.NEAR_LINES;
    /**
     * Most client-class lines waiting at once; the oldest is counted as unnamed when more come. A guard only: each
     * wait lasts at most FRAME_WAIT (40) lines and a record start closes it, so in practice fewer than about 40 wait.
     */
    static final int MAX_WAITING = 50;

    /** Installed mod ids (lower case) the rows may name; null means not known, so nothing is checked. */
    private final Set<String> installed;
    private final ModResolver resolver;
    /** Whether an id is on the server, for what a row says. It decides no row. */
    private KnownModIds known;
    private final int maxWaiting;

    /** A client-class line waiting for the stack frame that names its mod. */
    private static final class Waiting {
        final String line;
        final boolean inBootWindow;
        final long lineEpoch;
        int left = FRAME_WAIT;

        Waiting(String line, boolean inBootWindow, long lineEpoch) {
            this.line = line;
            this.inBootWindow = inBootWindow;
            this.lineEpoch = lineEpoch;
        }
    }

    private final java.util.ArrayDeque<Waiting> waiting = new java.util.ArrayDeque<>();

    public ModLogAnalyzer() {
        this(null, null);
    }

    /** With the installed set of the scan: a row names a mod only when it is in the set. */
    public ModLogAnalyzer(Set<String> installed) {
        this(installed, null);
    }

    /** Same, with a given resolver (tests bring their own hint list); null means the built-in one. */
    public ModLogAnalyzer(Set<String> installed, ModResolver resolver) {
        this(installed, resolver, MAX_WAITING);
    }

    /** Same, with its own waiting cap (a test uses a small one: the live cap cannot be reached inside the window). */
    ModLogAnalyzer(Set<String> installed, ModResolver resolver, int maxWaiting) {
        this.installed = installed == null || installed.isEmpty() ? null : installed;
        this.resolver = resolver;
        this.known = KnownModIds.of(this.installed);
        this.maxWaiting = maxWaiting;
    }

    /** The fuller list of ids of the server (jars inside jars too). Set it before the first line. */
    public ModLogAnalyzer knownMods(KnownModIds ids) {
        this.known = ids == null ? KnownModIds.NONE : ids;
        return this;
    }

    private void countUnnamed(Waiting w) {
        ModStats noise = byMod.computeIfAbsent("client_noise", ModStats::new);
        noise.record(new ModErrorCategory.Hit(ModErrorCategory.CLIENT_ON_SERVER, "unknown", null, null),
                w.line, w.inBootWindow, w.lineEpoch);
        noise.reason(CLIENT_REASON);
    }

    /**
     * Reads a line as the stack frame of each waiting client-class line; settles the ones it ends. A line that starts a
     * new record ends every wait: only a captured id can still name the mod then, a frame cannot.
     */
    private void settleWaiting(String line) {
        // The same answer for every waiting line, so the match runs once.
        LogKnownIssues.Near near = knownLists.nearOfItem(CLIENT_ON_SERVER_ITEM, line, installed, resolver);
        boolean recordStart = LogKnownIssues.isRecordStart(line);
        boolean takes = near.matched() && !recordStart;
        for (var it = waiting.iterator(); it.hasNext(); ) {
            Waiting w = it.next();
            w.left--;
            if (takes) {
                if (near.mod() == null) {
                    countUnnamed(w);
                } else {
                    ModStats named = byMod.computeIfAbsent(near.mod(), ModStats::new);
                    named.record(new ModErrorCategory.Hit(ModErrorCategory.CLIENT_ON_SERVER, near.mod(), null, null),
                            w.line, w.inBootWindow, w.lineEpoch);
                    named.reason(CLIENT_REASON);
                }
                it.remove();
            } else if (recordStart || w.left <= 0) {
                countUnnamed(w);
                it.remove();
            }
        }
    }

    /**
     * Ends the scan: counts the lines still waiting for a frame as unnamed. Call it once the last line is read and
     * before the rows are taken, so no line is lost. Reading the rows does not do this, so it can be done mid-scan.
     */
    public void finish() {
        for (Waiting w : waiting) {
            countUnnamed(w);
        }
        waiting.clear();
    }

    /** A line with no timestamp (a stack frame or a wrapped line): it can end a wait but starts nothing. */
    public void continuationLine(String line) {
        if (installed != null && !waiting.isEmpty()) {
            settleWaiting(line);
        }
    }

    /** Mark whether the scan is still in the boot window (before {@code Done!}). */
    public void setBootComplete(boolean complete) {
        this.bootWindowActive = !complete;
    }

    public boolean isBootWindowActive() {
        return bootWindowActive;
    }

    public void processLine(String line) {
        processLine(line, bootWindowActive);
    }

    public void processLine(String line, boolean inBootWindow) {
        processLine(line, inBootWindow, 0L);
    }

    /**
     * Same, with the time of the line in epoch seconds (0 when unknown). The newest time per mod comes out as
     * {@code last_seen_epoch} on its row; a caller that passes no time gets no such field.
     */
    public void processLine(String line, boolean inBootWindow, long lineEpoch) {
        if (installed != null && !waiting.isEmpty()) {
            settleWaiting(line);
        }
        if (knownLists.takesItemLine(CLIENT_ON_SERVER_ITEM, line)) {
            if (installed == null) {
                countUnnamed(new Waiting(line, inBootWindow, lineEpoch));
            } else {
                // The mod comes from the first mod stack frame after the line. A frame that names no installed mod
                // leaves the line under client_noise: it is counted, never dropped.
                if (waiting.size() >= maxWaiting) {
                    countUnnamed(waiting.removeFirst());
                }
                waiting.addLast(new Waiting(line, inBootWindow, lineEpoch));
            }
        }
        ModErrorCategory.Hit hit = ModErrorCategory.classify(line, installed, resolver);
        if (hit == null) {
            return;
        }
        String modId = hit.primaryMod();
        if (modId == null || modId.isBlank() || "unknown".equals(modId)) {
            return;
        }
        final String key = modId;
        ModStats stats = byMod.computeIfAbsent(key, k -> new ModStats(key));
        stats.record(hit, line, inBootWindow, lineEpoch);
        JsonObject cause = ModLogCause.read(hit.category(), line, known);
        boolean proven = ModLogCause.statesAFact(hit.category()) && ModLogCause.isProven(line);
        String config = proven ? ModLogCause.configFile(hit.category(), line) : null;
        stats.facts(hit.category(), cause, proven, config);
        ModLogExplainer.Reason reason = ModLogExplainer.ofLine(hit.category(), cause, line, modId, hit.relatedMod(), known);
        stats.reason(reason);
        if (hit.relatedMod() != null && !hit.relatedMod().isBlank()) {
            ModStats related = byMod.computeIfAbsent(hit.relatedMod(), k -> new ModStats(hit.relatedMod()));
            related.record(hit, line, inBootWindow, lineEpoch);
            related.facts(hit.category(), cause, proven, config);
            related.reason(reason);
        }
    }

    /** Same as {@link #linesFor(Path, String, int, Set, KnownModIds)} with no installed set. */
    public static ModLines linesFor(Path log, String modId, int cap) {
        return linesFor(log, modId, cap, null, null);
    }

    /**
     * Reads {@code log} as a stream through the same matching the row counts use, and keeps the first {@code cap}
     * lines that count for {@code modId}. A missing or unreadable log answers {@code logMissing} and no lines.
     */
    public static ModLines linesFor(Path log, String modId, int cap, Set<String> installed, KnownModIds known) {
        return linesFor(log, modId, null, cap, installed, known);
    }

    /**
     * Same, and with {@code pointsAt} only the lines whose missing id has that namespace: the lines of one
     * {@code points_at} row in this log. Lines are read as the live tail reads them (cut to {@link LogLineCap#MAX}, a
     * line with no time only ends a wait; the tail keeps or drops a whole row by its newest line, it cuts no line by
     * age), so for the current log the counts agree; the row also adds up earlier logs, so it can be bigger. At most {@link #MAX_LOG_CHARS} are read.
     */
    public static ModLines linesFor(Path log, String modId, String pointsAt, int cap, Set<String> installed,
                                    KnownModIds known) {
        if (log == null || modId == null || modId.isBlank() || !Files.isRegularFile(log)) {
            return new ModLines(List.of(), 0, false, true);
        }
        ModLogAnalyzer analyzer = new ModLogAnalyzer(installed);
        if (known != null) {
            analyzer.knownMods(known);
        }
        analyzer.collectFor = modId;
        analyzer.collectPointsAt = pointsAt == null || pointsAt.isBlank() ? null : pointsAt.toLowerCase(java.util.Locale.ROOT);
        analyzer.collectCap = Math.max(0, cap);
        boolean readCapHit;
        try (LogReader reader = LogReader.open(log)) {
            String line;
            while ((line = reader.readLine(LogLineCap.MAX, MAX_LOG_CHARS)) != null) {
                String stripped = line.stripTrailing();
                ZonedDateTime ts = CollectSupport.parseLogTs(stripped);
                if (ts == null) {
                    analyzer.continuationLine(stripped);
                    continue;
                }
                analyzer.processLine(stripped, analyzer.isBootWindowActive(), ts.toEpochSecond());
                if (StartupProfileScanner.isDoneBootLine(stripped)) {
                    analyzer.setBootComplete(true);
                }
            }
            readCapHit = reader.charsRead() >= MAX_LOG_CHARS;
        } catch (IOException | RuntimeException unreadable) {
            return new ModLines(List.of(), 0, false, true);
        }
        analyzer.finish();
        ModStats stats = analyzer.byMod.get(modId);
        int total = analyzer.collectPointsAt != null ? analyzer.collectMatched : stats == null ? 0 : stats.total;
        List<Line> lines = List.copyOf(analyzer.collected);
        return new ModLines(lines, total, readCapHit || total > lines.size(), false);
    }

    private void collect(String modId, ModErrorCategory.Hit hit, String line) {
        if (collectFor == null || !collectFor.equals(modId)) {
            return;
        }
        JsonObject cause = null;
        if (collectPointsAt != null) {
            cause = ModLogCause.read(hit.category(), line, known);
            String missing = cause == null ? null : Json.str(cause, "missing", null);
            if (missing == null || !collectPointsAt.equals(ModLogCause.namespaceOf(missing))) {
                return;
            }
            collectMatched++;
        }
        if (collected.size() >= collectCap) {
            return;
        }
        if (cause == null) {
            cause = ModLogCause.read(hit.category(), line, known);
        }
        String text = line.strip();
        if (text.length() > MAX_LINE_TEXT) {
            text = text.substring(0, MAX_LINE_TEXT);
        }
        Matcher time = LINE_TIME.matcher(text);
        Matcher level = LINE_LEVEL.matcher(text);
        collected.add(new Line(time.find() ? time.group(1) : null, level.find() ? level.group(1) : null, text,
                cause == null ? null : Json.str(cause, "file", null), cause == null ? null : Json.str(cause, "missing", null)));
    }

    public JsonArray toJsonArray() {
        List<ModStats> sorted = new ArrayList<>(byMod.values());
        sorted.sort((a, b) -> Integer.compare(b.total, a.total));
        JsonArray arr = new JsonArray();
        int limit = Math.min(MAX_MODS, sorted.size());
        for (int i = 0; i < limit; i++) {
            arr.add(sorted.get(i).toJson(known));
        }
        return arr;
    }

    private final class ModStats {
        private final String modId;
        private int total;
        private int bootHits;
        private int runtimeHits;
        private long lastEpoch;
        private final Map<String, Integer> byCategory = new HashMap<>();
        private final List<String> topRecipes = new ArrayList<>();
        private final Set<String> recipeSeen = new HashSet<>();
        private final List<String> samples = new ArrayList<>();
        private final JsonObject facts = new JsonObject();
        private final Set<String> proven = new HashSet<>();
        /** Lines per mod namespace of the missing id, over every line of this mod. */
        private final Map<String, Integer> pointsAt = new HashMap<>();

        private ModStats(String modId) {
            this.modId = modId;
        }

        private void record(ModErrorCategory.Hit hit, String line, boolean inBootWindow, long lineEpoch) {
            total++;
            collect(modId, hit, line);
            if (lineEpoch > lastEpoch) {
                lastEpoch = lineEpoch;
            }
            if (inBootWindow) {
                bootHits++;
            } else {
                runtimeHits++;
            }
            String cat = hit.category().id();
            byCategory.merge(cat, 1, Integer::sum);
            if (hit.recipeId() != null && recipeSeen.size() < MAX_RECIPES) {
                if (recipeSeen.add(hit.recipeId())) {
                    topRecipes.add(hit.recipeId());
                }
            }
            if (samples.size() < MAX_SAMPLES) {
                String sample = line.strip();
                if (sample.length() > 200) {
                    sample = sample.substring(0, 200);
                }
                if (!samples.contains(sample)) {
                    samples.add(sample);
                }
            }
        }

        private void facts(ModErrorCategory category, JsonObject cause, boolean isProven, String config) {
            ModLogCause.add(facts, cause);
            // Every line counts here, not only the kept samples: the mod that the line's missing id belongs to.
            String missing = cause == null ? null : Json.str(cause, "missing", null);
            String ns = missing == null ? "" : ModLogCause.namespaceOf(missing);
            if (!ns.isEmpty() && !ModErrorCategory.isVanillaNamespace(ns)) {
                pointsAt.merge(ns, 1, Integer::sum);
            }
            if (isProven) {
                proven.add(category.id());
            }
            if (config != null) {
                facts.addProperty("config_file", config);
            }
        }

        private void reason(ModLogExplainer.Reason reason) {
            ModLogExplainer.count(facts, reason);
        }

        private JsonObject toJson(KnownModIds known) {
            JsonObject row = new JsonObject();
            row.addProperty("mod_id", modId);
            row.addProperty("total", total);
            if (lastEpoch > 0) {
                row.addProperty("last_seen_epoch", lastEpoch);
            }
            if (bootHits > 0 && runtimeHits == 0) {
                row.addProperty("boot_only", true);
            }
            JsonObject cats = new JsonObject();
            byCategory.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .forEach(e -> cats.addProperty(e.getKey(), e.getValue()));
            row.add("by_category", cats);
            JsonArray recipes = new JsonArray();
            topRecipes.forEach(recipes::add);
            row.add("top_recipes", recipes);
            if (!samples.isEmpty()) {
                row.addProperty("sample_line", samples.get(0));
                JsonArray sampleArr = new JsonArray();
                samples.forEach(sampleArr::add);
                row.add("sample_lines", sampleArr);
            }
            if (Boolean.TRUE.equals(known.has(modId))) {
                row.addProperty("mod_loaded", true);
            }
            facts.entrySet().stream().filter(e -> !ModLogCause.OVER_SEEN.equals(e.getKey()))
                    .forEach(e -> row.add(e.getKey(), e.getValue().deepCopy()));
            JsonArray unproven = new JsonArray();
            for (ModErrorCategory c : ModErrorCategory.values()) {
                if (byCategory.containsKey(c.id()) && ModLogCause.statesAFact(c) && !proven.contains(c.id())) {
                    unproven.add(c.id());
                }
            }
            if (!unproven.isEmpty()) {
                row.add("unproven", unproven);
            }
            ModLogCause.putPointsAt(row, pointsAt, known);
            if ("client_noise".equals(modId)) {
                row.addProperty("display_name", ModErrorCategory.CLIENT_ON_SERVER_DISPLAY);
                row.addProperty("worry_level", "informational");
                row.addProperty("action_needed", false);
                row.addProperty("explanation", ModErrorCategory.CLIENT_ON_SERVER_WHAT);
            } else if (!byCategory.isEmpty()) {
                ModErrorCategory lead = ModLogCause.leading(row);
                if (lead != null) {
                    row.addProperty("top_category", lead.id());
                    row.addProperty("category_label", lead.briefLabel());
                    row.addProperty("category_title", lead.title());
                }
            }
            ModLogExplainer.stamp(row, known, null);
            return row;
        }
    }
}
