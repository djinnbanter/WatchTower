package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.FramePackages;
import dev.mcstatus.watchtower.core.collect.log.LogFatalCrash;
import dev.mcstatus.watchtower.core.collect.mods.ModResolver;
import dev.mcstatus.watchtower.core.report.SupportRedactor;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Known log-line problems, {@code list.log.known_issues} in the rulebook. The rulebook says what to look for; this
 * class only reads the list and matches lines, so a new log-only mod fix is a rulebook edit, not Java.
 *
 * <p>Each item is {@code <id> <severity> line=<regex>} with an optional {@code near=<regex>}:
 * <ul>
 *   <li>{@code id} is lower-kebab and unique; a hit becomes a silent-failure row of kind {@code known.<id>};</li>
 *   <li>{@code severity} is {@code info}, {@code warning} or {@code critical};</li>
 *   <li>an optional {@code record} word (after {@code group}) limits the item to lines in a WARN, ERROR or FATAL record
 *       that is not a chat line; the lines that follow such a record's first line count too;</li>
 *   <li>{@code record-if-known} is the same, and a line also counts while no record start has been seen;</li>
 *   <li>an optional {@code first} word (after {@code record}): a near id of a wrapper mod or a frame library names no mod;</li>
 *   <li>an optional {@code next} word (instead of {@code first}): near= must be found in the first line of the next record;</li>
 *   <li>a {@code stack} word (instead of {@code first}): line= is the first line of a record that holds a caught error. The mod
 *       is the one {@link CrashStack#caughtOwner} decides from that record. No near= is read. The hit has a count;</li>
 *   <li>a {@code stop} word (instead of {@code first}): the record of a server that stops on an error. When near= is found in a
 *       later line the crash row tells that error, so a stack hit of the same error is dropped;</li>
 *   <li>{@code line=} must be found in the log line;</li>
 *   <li>{@code near=} must be found in one of the next {@value #NEAR_LINES} lines of the same record (stack frames follow
 *       the message).</li>
 * </ul>
 * Patterns are case-insensitive, at most {@value #MAX_PATTERN} characters, and read the line cut by
 * {@link LogLineCap}. The mod is capture group 1 of {@code near=} when it has one, else group 1 of {@code line=}.
 * Items are tried in list order and the first one that completes wins, so specific items go above generic ones.
 *
 * <p>A {@code near=} pattern may also have group 2, a stack frame: the first frame line that is not a framework frame
 * ends the wait, and the mod is the one installed mod the frame's package points at ({@link ModResolver}). With an
 * installed set, a plain item's captured id must be an installed mod too, or the row names no mod. With no installed
 * set (none known) a captured id is kept as the log gives it and a frame names nothing, as before.
 */
public final class LogKnownIssues {

    public static final String LIST = "list.log.known_issues";
    public static final String BENIGN_NATIVE_FALLBACKS_LIST = "list.native.benign_fallbacks";
    private static final String MISSING_SYSTEM_LIBRARY_ID = "missing-system-library";
    public static final int MAX_PATTERN = 200;
    public static final int NEAR_LINES = 40;

    private static final Pattern ID = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");
    private static final Set<String> SEVERITIES = Set.of("info", "warning", "critical");
    private static final String NEAR = " near=";

    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(LogKnownIssues.class.getName());

    /** One item of the list. */
    private record Entry(String id, String severity, boolean group, boolean record, boolean ifKnown, boolean first, boolean next, boolean stack, boolean stop, boolean bare, Pattern line, Pattern near, boolean stopsOnReflection) {}

    /** What a near= line gave: whether it ends the wait, and the mod (or null) it names. */
    /** viaFrame is true when the answer came from a stack frame and not from a captured id. */
    public record Near(boolean matched, String mod, boolean viaFrame) {
        public Near(boolean matched, String mod) {
            this(matched, mod, false);
        }
    }

    /** A line of the game's own error stream: the log writes each printed line as an INFO record of the print stream logger. */
    // Forge and NeoForge use the logger STDERR and may print the calling class, method and line before the text.
    private static final Pattern STDERR = Pattern.compile(
            "^\\[[^\\]]{1,60}\\] \\[[^\\]]{1,80}\\] \\[(?:[^\\]]{0,80}LoggedPrintStream/?\\]: \\[STDERR\\][^ ]{0,200}?: "
                    + "|STDERR/?\\]: (?:\\[[^\\] ]{1,300}:-?\\d{1,9}\\]: )?)");
    /** The date is written in the server's own language, so only the time and the level are read. */
    private static final Pattern ANY_DATE_START = Pattern.compile("^\\[[^\\]]{0,40}\\d{1,2}:\\d{2}:\\d{2}[^\\]]{0,10}\\] "
            + "\\[[^\\]]{1,80}/(?:TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\\]");
    private static final Pattern STACK_TEXT = Pattern.compile("^(?:\\s+at |Caused by: |\\s*\\.\\.\\. \\d+ (?:more|common))");

    /** What the line says when it is a line of the error stream, else null. */
    private static String stderrText(String line) {
        Matcher m = STDERR.matcher(line);
        return m.find() ? line.substring(m.end()) : null;
    }

    /** The text the patterns read: an error-stream line without its log prefix. */
    private static String readText(String line) {
        String capped = LogLineCap.cap(line);
        String err = stderrText(capped);
        return err == null ? capped : err;
    }

    /** What the line says when it is a line of the error stream and no chat, else null. */
    public static String streamText(String line) {
        String err = line == null ? null : stderrText(LogLineCap.cap(line));
        return err != null && !CHAT.matcher(err).find() ? err : null;
    }

    /** True when a record start line is a line of the error stream and is not a chat line. */
    private static boolean isErrorStream(String line) {
        String err = stderrText(LogLineCap.cap(line));
        return err != null && !CHAT.matcher(err).find();
    }

    /**
     * True when the line starts a new log record (a dated timestamp, or a time-only [HH:MM:SS] [ prefix); stack frames
     * and wraps do not, and neither does a stack line of the error stream.
     */
    public static boolean isRecordStart(String line) {
        if (line != null) {
            String err = stderrText(LogLineCap.cap(line));
            if (err != null && STACK_TEXT.matcher(err).find()) {
                return false;
            }
        }
        return line != null
                && (dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport.parseLogTs(line) != null
                || LogPatterns.RECORD_START_TIME_ONLY.matcher(line).find()
                || ANY_DATE_START.matcher(LogLineCap.cap(line)).find());
    }

    private static final Pattern RECORD_LEVEL = Pattern.compile("[/\\[](?:WARN|ERROR|FATAL)\\]");
    private static final Pattern CHAT = Pattern.compile("^(?:\\[[^\\]]{1,40}\\] ){0,2}<[^>]{1,40}> ");

    /** True when a record start line is at WARN, ERROR or FATAL and is not a chat line (used by items marked {@code record}). */
    public static boolean isWarnRecord(String line) {
        String s = LogLineCap.cap(line);
        int at = s.indexOf("]: ");
        String prefix = at < 0 ? s : s.substring(0, at + 1);
        if (!RECORD_LEVEL.matcher(prefix).find()) {
            return false;
        }
        return at < 0 || !CHAT.matcher(s.substring(at + 3)).find();
    }

    /** A completed match: the item id, its severity, the mod (or null) and the line that started it. */
    public record Hit(String id, String severity, String mod, String sampleLine, boolean group, int count, boolean drop,
            CrashStack.Caught error) {
        public Hit(String id, String severity, String mod, String sampleLine, boolean group) {
            this(id, severity, mod, sampleLine, group, 0, false, null);
        }

        public Hit(String id, String severity, String mod, String sampleLine) {
            this(id, severity, mod, sampleLine, false);
        }
    }

    private final List<Entry> entries;
    private final List<String> benignFallbacks;

    private LogKnownIssues(List<Entry> entries, List<String> benignFallbacks) {
        this.entries = List.copyOf(entries);
        this.benignFallbacks = List.copyOf(benignFallbacks);
    }

    private static final class Holder {
        static final LogKnownIssues BUILTIN = ofBook(RulebookService.builtinBook());

        /** Reads the lists without keeping the book: only RulebookHolder holds a rulebook (ruling D10). */
        private static LogKnownIssues ofBook(Rulebook book) {
            return of(book.lists().get(LIST), book.lists().get(BENIGN_NATIVE_FALLBACKS_LIST));
        }
    }

    /** The built-in book's list, parsed once. A missing list means no known issues, never an error. */
    public static LogKnownIssues builtin() {
        return Holder.BUILTIN;
    }

    /** The list of the book a lookup was built for, so a later lookup on the same book reuses it. */
    private record Cached(Rulebook book, LogKnownIssues lists) {}

    private static final AtomicReference<Cached> ACTIVE = new AtomicReference<>();

    /**
     * The list of the live rulebook, parsed once per book and rebuilt after a swap. Scanners call this, so an
     * OTA or pack list reaches them. {@link #builtin()} stays the jar's own list for the rulebook check and tests.
     */
    public static LogKnownIssues active() {
        Rulebook book = RulebookHolder.current().current();
        Cached c = ACTIVE.get();
        if (c != null && c.book() == book) {
            return c.lists();
        }
        List<String> items = book.lists().get(LIST);
        // A book that leaves the list out reads the built-in one, as LogFatalCrash and LogModList do.
        LogKnownIssues built = items == null ? builtin()
                : of(items, book.lists().get(BENIGN_NATIVE_FALLBACKS_LIST));
        ACTIVE.set(new Cached(book, built));
        return built;
    }

    /** Parses a list; bad items are logged and skipped. */
    public static LogKnownIssues of(List<String> items) {
        return of(items, List.of());
    }

    /** Parses a list along with benign native library fallbacks; bad items are logged and skipped. */
    public static LogKnownIssues of(List<String> items, List<String> benignFallbacks) {
        List<Entry> out = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (String item : items == null ? List.<String>of() : items) {
            List<String> problems = new ArrayList<>();
            Entry e = parse(item, ids, problems);
            if (e != null) {
                out.add(e);
            } else {
                problems.forEach(p -> LOG.warning(p + " The item is skipped."));
            }
        }
        List<String> fallbacks = new ArrayList<>();
        if (benignFallbacks != null) {
            for (String f : benignFallbacks) {
                if (f != null && !f.isBlank()) {
                    fallbacks.add(f.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        return new LogKnownIssues(out, fallbacks);
    }

    /** Every problem in a list, for the rulebook check. An empty or missing list is fine. */
    public static List<String> problems(List<String> items) {
        List<String> out = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (String item : items == null ? List.<String>of() : items) {
            parse(item, ids, out);
        }
        return out;
    }

    private static boolean isBenignNativeFallback(String id, String text, List<String> benignFallbacks) {
        if (!MISSING_SYSTEM_LIBRARY_ID.equals(id) || benignFallbacks.isEmpty() || text == null) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String token : benignFallbacks) {
            if (lower.contains(token)) {
                return true;
            }
        }
        return false;
    }

    /** True when the line starts any item. Other log classifiers skip such a line, so it is not raised twice. */
    public boolean takesLine(String line) {
        if (line == null || entries.isEmpty()) {
            return false;
        }
        String capped = LogLineCap.cap(line);
        for (Entry e : entries) {
            if (!e.stop() && e.line().matcher(capped).find() && !isBenignNativeFallback(e.id(), capped, benignFallbacks)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the line matches the line= pattern of the item with this id; near= is not looked at. A reader that
     * counts lines per item (the client_noise count) uses this instead of a scan.
     */
    public boolean takesItemLine(String id, String line) {
        if (line == null) {
            return false;
        }
        String capped = LogLineCap.cap(line);
        for (Entry e : entries) {
            if (e.id().equals(id) && e.line().matcher(capped).find()
                    && !isBenignNativeFallback(e.id(), capped, benignFallbacks)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reads one line as the near= line of the item with this id, with the installed set: matched is true when the line
     * ends the wait, mod is the installed mod it names or null. A framework frame never ends the wait. With no
     * installed set a frame does not end it either, so the answer is the same as before frames were read.
     */
    public Near nearOfItem(String id, String line, Set<String> installed) {
        return nearOfItem(id, line, installed, null);
    }

    /** Same, with a given resolver (a test brings its own hint list); null means the built-in one. */
    public Near nearOfItem(String id, String line, Set<String> installed, ModResolver resolver) {
        if (line == null) {
            return new Near(false, null);
        }
        for (Entry e : entries) {
            if (!e.id().equals(id) || e.near() == null) {
                continue;
            }
            Matcher m = e.near().matcher(readText(line));
            if (!m.find()) {
                return new Near(false, null);
            }
            String word = group1(m);
            String frame = word == null ? frameOf(m) : null;
            if (word == null && frameMatch(m)) {
                // A frame ends the wait only when it names one installed mod. A frame that names nothing (a library, a
                // class of no installed mod, two mods) keeps the wait open for a later id in the same record.
                String mod = frameMod(frame, installed, resolver);
                return mod == null ? new Near(false, null, false) : new Near(true, mod, true);
            }
            return new Near(true, nameMod(e, word, null, null, installed, resolver), false);
        }
        return new Near(false, null);
    }

    /** The installed mod a near= frame points at, or null: no frame, no set, a framework class, or no single owner. */
    private static String frameMod(String frame, Set<String> installed, ModResolver resolver) {
        if (frame == null || installed == null || installed.isEmpty() || FramePackages.isFramework(frame)) {
            return null;
        }
        return (resolver != null ? resolver : ModResolver.builtin()).resolveFrameClass(frame, installed);
    }

    /** True when the pattern matched through its group 2 (a stack frame). A pattern with no groups matches as before. */
    private static boolean frameMatch(Matcher m) {
        return m.groupCount() >= 2 && m.group(2) != null;
    }

    /** Group 2 of a near= match as a class, or null: the frame's class part, so a module prefix is dropped. */
    private static String frameOf(Matcher m) {
        if (m.groupCount() < 2 || m.group(2) == null || m.group(2).isBlank()) {
            return null;
        }
        String cls = FramePackages.classPart(m.group(2).strip());
        return cls.isEmpty() ? null : cls;
    }

    /**
     * The id a line= pattern captured: its first group that matched. A pattern with two ways to say one thing
     * ("Plugin (\S+)|enabling (\S+)") has the id in group 1 or group 2 (LL5 Patch 14).
     */
    private static String lineWord(Matcher m) {
        for (int g = 1; g <= m.groupCount(); g++) {
            String v = m.group(g);
            if (v != null && !v.isBlank()) {
                return v.strip().toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    private static String group1(Matcher m) {
        if (m.groupCount() < 1 || m.group(1) == null || m.group(1).isBlank()) {
            return null;
        }
        return m.group(1).strip().toLowerCase(Locale.ROOT);
    }

    /**
     * The mod a hit names. A near id beats a frame, which beats a line capture. A grouped item captures ids that are
     * not mods (recipe ids), so it is left as captured. With an installed set an id must resolve to one installed mod
     * and a frame must point at exactly one; with none, an id is kept and a frame names nothing.
     */
    private static String nameMod(Entry e, String nearWord, String nearFrame, String lineWord, Set<String> installed,
            ModResolver resolver) {
        ModResolver r = resolver != null ? resolver : ModResolver.builtin();
        boolean known = installed != null && !installed.isEmpty();
        if (e.first() && nearWord != null && (r.isWrapper(nearWord) || r.isFrameLibrary(nearWord))) {
            return null;
        }
        String word = nearWord != null ? nearWord : (nearFrame == null ? lineWord : null);
        if (e.group()) {
            return word;
        }
        if (word != null) {
            return known ? r.resolveWord(word, installed) : word;
        }
        if (nearFrame != null && known) {
            return r.resolveFrameClass(nearFrame, installed);
        }
        return null;
    }

    /** A fresh matcher for one pass over a log. */
    public Scan newScan() {
        return new Scan(entries, benignFallbacks, null);
    }

    /** Same, naming a mod only when it is in the installed set (null or empty: not known, nothing is filtered). */
    public Scan newScan(Set<String> installed) {
        return new Scan(entries, benignFallbacks, installed);
    }

    /**
     * A matcher that carries on from the state a scanner kept at the end of its last poll. A malformed entry, or
     * one whose item is no longer at the same place in the list, is dropped.
     */
    public static Scan resume(LogKnownIssues lists, JsonObject pending) {
        return resume(lists, pending, null);
    }

    /** Same, with the installed set the scan names mods from. */
    public static Scan resume(LogKnownIssues lists, JsonObject pending, Set<String> installed) {
        Scan scan = lists.newScan(installed);
        scan.open = readOpen(scan.entries, pending);
        scan.readBoot(pending);
        scan.readPlain(pending);
        if (pending == null || !pending.has("pending") || !pending.get("pending").isJsonArray()) {
            return scan;
        }
        for (var el : pending.getAsJsonArray("pending")) {
            Scan.Pending p = readPending(scan.entries, el);
            if (p != null) {
                p.open = p.recordClosed ? null : scan.open;
                p.rec = p.recordClosed ? p.rec : scan.rec;
                scan.pending.add(p);
            }
        }
        return scan;
    }

    /** The open stack or stop record of {@link Scan#pendingState}, or null. */
    private static Scan.Open readOpen(List<Entry> entries, JsonObject state) {
        try {
            if (state == null || !state.has("stack")) {
                return null;
            }
            JsonObject o = state.getAsJsonObject("stack");
            for (Entry e : entries) {
                if ((e.stack() || e.stop()) && e.id().equals(o.get("id").getAsString())) {
                    Scan.Open open = new Scan.Open(e, o.get("sample").getAsString(), o.get("word").getAsString());
                    o.getAsJsonArray("lines").forEach(l -> open.lines.add(l.getAsString()));
                    open.told = o.get("told").getAsBoolean();
                    open.stamp = o.has("stamp") ? o.get("stamp").getAsString() : null;
                    open.after = o.has("after") ? o.get("after").getAsString() : null;
                    open.over = o.get("over").getAsBoolean();
                    return open;
                }
            }
            return null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Scan.Pending readPending(List<Entry> entries, com.google.gson.JsonElement el) {
        try {
            JsonObject po = el.getAsJsonObject();
            List<Scan.Candidate> cs = new ArrayList<>();
            for (var ce : po.getAsJsonArray("candidates")) {
                JsonObject co = ce.getAsJsonObject();
                int idx = co.get("idx").getAsInt();
                if (idx < 0 || idx >= entries.size() || !entries.get(idx).id().equals(co.get("id").getAsString())) {
                    return null;
                }
                Scan.Candidate c = new Scan.Candidate(entries.get(idx), co.has("line_mod") ? co.get("line_mod").getAsString() : null);
                c.matched = co.get("matched").getAsBoolean();
                c.nearMod = co.has("near_mod") ? co.get("near_mod").getAsString() : null;
                c.nearFrame = co.has("near_frame") ? co.get("near_frame").getAsString() : null;
                cs.add(c);
            }
            if (cs.isEmpty()) {
                return null;
            }
            Scan.Pending p = new Scan.Pending(cs, po.get("sample").getAsString());
            p.left = Math.min(NEAR_LINES, Math.max(1, po.get("left").getAsInt()));
            p.recordClosed = po.has("record_closed") && po.get("record_closed").getAsBoolean();
            if (po.has("rec")) {
                p.rec = Scan.readFlags(po.getAsJsonObject("rec"));
            }
            return p;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** A record header with no time, as in a pasted part of a log. */
    private static final Pattern LEVEL_START = Pattern.compile("^\\[[^\\]/]{1,60}/(?:TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\\]");
    /** The time of a record, down to the millisecond. */
    private static final Pattern STAMP = Pattern.compile("^\\[?[^\\]]{0,40}?(\\d{2}:\\d{2}:\\d{2}[.,]\\d{3})");
    private static final int MAX_STACK_LINE = 600;
    /** How much of the text of a header tells one header of an error from another: the game logs one error under two of them. */
    private static final int WORD = 14;

    private static String cutStack(String line) {
        return line.length() > MAX_STACK_LINE ? line.substring(0, MAX_STACK_LINE) : line;
    }

    /** The most lines of an open record that are kept for the next poll. A longer one names no mod. */
    private static final int MAX_KEPT_LINES = 400;
    private static final Pattern DONE = Pattern.compile("/INFO\\].*Done \\([\\d.]{1,12}s\\)!", Pattern.CASE_INSENSITIVE);

    /** Matches one log in order. Not thread-safe; one per scan. */
    public static final class Scan {
        private final List<Entry> entries;
        private final List<String> benignFallbacks;
        private final List<Pending> pending = new ArrayList<>();
        private final Set<String> seen = new HashSet<>();
        private final Set<String> installed;
        /** The record the last line belongs to is WARN, ERROR or FATAL and not chat. */
        private boolean warnRecord;
        /** A record start has been seen in this pass. */
        private boolean recordSeen;
        /** The record the last line belongs to is of the error stream: only an item marked record-if-known reads it. */
        private boolean streamRecord;
        /** The record of a stack or stop item that is being read. */
        private Open open;
        private final Map<String, Map<String, Integer>> counts = new LinkedHashMap<>();
        private final Map<String, Set<String>> heads = new LinkedHashMap<>();
        /** The errors the server stopped on, and the mod each stack proves or null. */
        private final Map<String, String> stopHeads = new LinkedHashMap<>();
        private final Set<String> toldHeads = new HashSet<>();
        private final Pattern announce;
        private final List<Entry> bare;
        /** The errors of the stack records, each with the mods they prove. */
        private final Map<String, Set<String>> caught = new LinkedHashMap<>();
        /** Hits that wait for the Done line. */
        private final List<Hit> held = new ArrayList<>();
        /** The first task error of the boot, which an announcement below turns into the crash row, and its mod or null. */
        private String taskKey;
        private String taskMod;
        /** The line that starts a boot has been read, and no Done line after it. */
        private boolean booting;
        /**
         * The error of the stack record that was closed last, while no other record followed it. An announcement right below
         * it stops the boot when the log has no Done line.
         */
        private String lastHead;
        private String lastMod;
        private boolean done;
        /** The row, the error and the time of the stack record that was closed last, while no other record followed it. */
        private String lastEntry;
        /** The record the last line belongs to, as the plain items see it. */
        private Rec rec = new Rec();
        /** Hits a crash row tells unless the boot reaches Done. */
        private final Map<String, Hit> heldPlain = new LinkedHashMap<>();
        /** Hits of the records that name a failed mod: the crash row tells them once a fatal line follows in this boot. */
        private final Map<String, Hit> bulletPlain = new LinkedHashMap<>();
        /** Hits of the records of a stop. */
        private final Map<String, Hit> stopPlain = new LinkedHashMap<>();
        /** The failed mods the record of such a hit names, by key, and the mods the fatal records of this boot list. */
        private final Map<String, Set<String>> failedOf = new LinkedHashMap<>();
        private final Set<String> listed = new java.util.TreeSet<>();

        private Scan(List<Entry> entries, List<String> benignFallbacks, Set<String> installed) {
            this.entries = entries;
            this.benignFallbacks = benignFallbacks;
            this.installed = installed;
            this.announce = entries.stream().filter(e -> e.stop() && e.near() != null).map(Entry::near).findFirst().orElse(null);
            this.bare = entries.stream().filter(Entry::bare).toList();
        }

        /** One record as the plain items see it: its lines, whether a crash row tells it, and its hits by key. */
        private static final class Rec {
            final List<String> lines = new ArrayList<>();
            final Map<String, Hit> hits = new LinkedHashMap<>();
            /** The failed mods of the lines an earlier poll read. */
            final Set<String> failed = new HashSet<>();
            boolean fatal;
            boolean stop;

            /** Looks at the lines only when somebody asks: most records have no hit. */
            boolean isFatal() {
                fatal = fatal || lines.stream().anyMatch(LogFatalCrash.active()::fatalByText);
                return fatal;
            }

            /** The failed mods its lines name. */
            Set<String> failedMods() {
                Set<String> out = new java.util.TreeSet<>(failed);
                lines.forEach(l -> out.addAll(LogFatalCrash.active().failedMods(l)));
                return out;
            }
        }

        /** The record of a stack or stop item: its first line's sample, and the lines below it. */
        private static final class Open {
            final Entry entry;
            final String sample;
            final String word;
            final List<String> lines = new ArrayList<>();
            /** Another item has told this error already. */
            boolean told;
            /** The lines were cut when the scan was carried to the next poll. */
            boolean over;
            /** The time of its header, down to the millisecond, and {@link Scan#lastEntry} when it was opened. */
            String stamp;
            String after;

            Open(Entry entry, String sample, String word) {
                this.entry = entry;
                this.sample = sample;
                this.word = word;
            }
        }

        private void closeRecord(boolean cut, List<Hit> hits) {
            Open o = open;
            open = null;
            if (o == null) {
                return;
            }
            if (o.entry.stop()) {
                // A line that ends a boot makes no crash row in a log that reached Done.
                if (o.entry.near() == null && done) {
                    return;
                }
                CrashStack.Stack stack = CrashStack.read(o.lines);
                if (!stack.blocks().isEmpty()) {
                    CrashStack.Caught stopped = CrashStack.caughtOwner(o.lines, cut, installed);
                    stopHeads.put(ToldErrors.hash(CrashStack.errorKey(stack)), stopped == null || o.over ? null : stopped.id());
                }
                if (o.entry.near() == null || cut && CrashStack.stackEnds(o.lines)) {
                    dropStopped(hits);
                }
                return;
            }
            CrashStack.Caught owner = o.told ? null : CrashStack.caughtOwner(o.lines, cut, installed);
            if (owner == null) {
                return;
            }
            String mod = o.over ? null : owner.id();
            String key = o.entry.id() + "|" + (mod == null ? "" : mod);
            String error = ToldErrors.hash(owner.key());
            String entry = o.stamp == null ? null : key + "|" + error + "|" + o.stamp;
            lastEntry = entry;
            // Two appenders write the same record twice, one right after the other: that is one error.
            if (entry != null && entry.equals(o.after)) {
                lastHead = error;
                lastMod = mod;
                return;
            }
            Map<String, Integer> n = counts.computeIfAbsent(key, k -> new LinkedHashMap<>());
            n.merge(o.word, 1, Integer::sum);
            heads.computeIfAbsent(key, k -> new HashSet<>()).add(error);
            Set<String> proven = caught.computeIfAbsent(error, k -> new HashSet<>());
            if (mod != null) {
                proven.add(mod);
            }
            LogFatalCrash fatal = done ? null : LogFatalCrash.active();
            if (fatal != null && taskKey == null && fatal.firstTaskLine(o.sample)) {
                taskKey = error;
                taskMod = mod;
            }
            lastHead = error;
            lastMod = mod;
            int most = n.values().stream().mapToInt(Integer::intValue).max().orElse(1);
            Hit hit = new Hit(o.entry.id(), o.entry.severity(), mod, o.sample, false, most, false, owner);
            (fatal != null && o.lines.stream().anyMatch(fatal::fatalByText) ? held : hits).add(hit);
        }

        private static Hit drop(Hit hit) {
            return new Hit(hit.id(), "info", hit.mod(), "", false, 0, true, null);
        }

        /** Takes the hit back, from this pass and from the rows that are already saved. */
        private void takeBack(String key, Hit hit, List<Hit> hits) {
            seen.remove(key);
            hits.add(drop(hit));
            hits.add(new Hit("", "info", hit.mod(), "", false, 0, true,
                    new CrashStack.Caught(hit.mod(), ToldErrors.rowKey("known." + key), "", "")));
        }

        /** The hit waits for a fatal line: its record names failed mods. */
        private void holdFailed(Rec r, String key, Hit hit) {
            Set<String> ids = r.failedMods();
            if (!ids.isEmpty()) {
                bulletPlain.put(key, hit);
                failedOf.computeIfAbsent(key, k -> new java.util.TreeSet<>()).addAll(ids);
            }
        }

        /** The mods a line of a fatal record lists. One that is not on the server is in no crash row. */
        private void listLine(String line) {
            for (String id : LogFatalCrash.active().failedMods(line)) {
                if (installed == null || installed.isEmpty() || installed.contains(id)) {
                    listed.add(id);
                }
            }
        }

        /** The fatal records list failed mods, and none of them is a mod of the hit, so the crash row does not tell it. */
        private boolean leftOut(String key) {
            Set<String> ids = failedOf.get(key);
            return ids != null && !listed.isEmpty() && ids.stream().noneMatch(listed::contains);
        }

        /** The list grew: what it leaves out is a row again, and what it lists is told by the crash row. */
        private void sortByList(List<Hit> hits) {
            for (var it = heldPlain.entrySet().iterator(); it.hasNext(); ) {
                var e = it.next();
                if (leftOut(e.getKey())) {
                    it.remove();
                    bulletPlain.put(e.getKey(), e.getValue());
                    if (seen.add(e.getKey())) {
                        hits.add(e.getValue());
                    }
                }
            }
            holdListed(Set.of(), hits);
        }

        /** The waiting hits a crash row tells: each one that is not left out. */
        private void holdListed(Set<String> other, List<Hit> hits) {
            for (var it = bulletPlain.entrySet().iterator(); it.hasNext(); ) {
                var e = it.next();
                if (!other.contains(e.getKey()) && !leftOut(e.getKey())) {
                    it.remove();
                    holdPlain(e.getKey(), e.getValue(), hits);
                }
            }
        }

        private void clearBoot() {
            heldPlain.clear();
            bulletPlain.clear();
            failedOf.clear();
            listed.clear();
        }

        /** The crash row of this boot tells the hit, as long as no Done line follows. */
        private void holdPlain(String key, Hit hit, List<Hit> hits) {
            heldPlain.put(key, hit);
            takeBack(key, hit, hits);
        }

        /** A hit of a plain item: a row, unless a crash row tells its record. A grouped row is about many lines. */
        private void plainHit(Rec r, String key, Hit hit, List<Hit> hits) {
            if (!hit.group()) {
                if (r.stop) {
                    stopPlain.put(key, hit);
                }
                if (!done && r.isFatal()) {
                    holdPlain(key, hit, hits);
                    return;
                }
                r.hits.put(key, hit);
                if (!done) {
                    holdFailed(r, key, hit);
                }
            }
            // A grouped hit that names no mod counts every line: the row's count is how often the line came (LL5 Patch 13).
            if (seen.add(key) || (hit.group() && hit.mod() == null)) {
                hits.add(hit);
            }
        }

        /** What a line of the open record says about the hits before it. */
        private void plainLine(String line, List<Hit> hits) {
            if (rec.lines.size() < CrashStack.MAX_LINES) {
                rec.lines.add(line);
            }
            if (!done && rec.fatal && !(heldPlain.isEmpty() && bulletPlain.isEmpty())) {
                int before = listed.size();
                listLine(line);
                if (listed.size() > before) {
                    sortByList(hits);
                }
            }
            if (done || rec.fatal || rec.hits.isEmpty() && bulletPlain.isEmpty()) {
                return;
            }
            if (LogFatalCrash.active().fatalByText(line)) {
                rec.fatal = true;
                rec.lines.forEach(this::listLine);
                rec.hits.forEach((key, hit) -> holdPlain(key, hit, hits));
                holdListed(rec.hits.keySet(), hits);
            } else if (!rec.hits.isEmpty() && !LogFatalCrash.active().failedMods(line).isEmpty()) {
                rec.hits.forEach((key, hit) -> holdFailed(rec, key, hit));
            }
        }

        /**
         * The server stopped on the errors of stopHeads: a row that holds no other error, and no other mod, is dropped. Each
         * error is told once more on its own, for the rows an earlier poll left.
         */
        private void dropStopped(List<Hit> hits) {
            stopPlain.forEach((key, hit) -> {
                heldPlain.remove(key);
                takeBack(key, hit, hits);
            });
            stopPlain.clear();
            for (var it = heads.entrySet().iterator(); it.hasNext(); ) {
                var e = it.next();
                int bar = e.getKey().indexOf('|');
                String mod = e.getKey().substring(bar + 1);
                if (!e.getValue().stream().allMatch(h -> stopHeads.containsKey(h)
                        && (mod.isEmpty() || stopHeads.get(h) == null || stopHeads.get(h).equals(mod)))) {
                    continue;
                }
                it.remove();
                counts.remove(e.getKey());
                hits.add(new Hit(e.getKey().substring(0, bar), "info", mod.isEmpty() ? null : mod, "", false, 0, true, null));
            }
            stopHeads.forEach((head, mod) -> {
                if (toldHeads.add(head)) {
                    hits.add(new Hit("", "info", mod, "", false, 0, true, new CrashStack.Caught(mod, head, "", "")));
                }
            });
        }

        /** The mods the caught errors with this key prove. */
        public Set<String> caught(String key) {
            return Set.copyOf(caught.getOrDefault(ToldErrors.hash(key), Set.of()));
        }

        /** The pass starts inside a log of a server that may be running, not at the start of the file. */
        public void startInside() {
            done = true;
        }

        /** {@code warn}, {@code stream} (the error stream) or {@code other}, the kind of record the last line belongs to, or null before any record start. */
        public String recordState() {
            return recordSeen ? (warnRecord ? "warn" : streamRecord ? "stream" : "other") : null;
        }

        /** Carries on inside the record of {@link #recordState()} of an earlier pass over the same file. */
        public void resumeRecord(String state) {
            recordSeen = "warn".equals(state) || "stream".equals(state) || "other".equals(state);
            done = recordSeen && !booting;
            warnRecord = "warn".equals(state);
            streamRecord = "stream".equals(state);
        }

        /** One candidate item waiting for its {@code near=} line. */
        private static final class Candidate {
            final Entry entry;
            final String lineMod;
            boolean matched;
            String nearMod;
            String nearFrame;

            Candidate(Entry entry, String lineMod) {
                this.entry = entry;
                this.lineMod = lineMod;
                this.matched = entry.near() == null;
            }
        }

        /** The items one message line started, in list order. */
        private static final class Pending {
            final List<Candidate> candidates;
            final String sample;
            int left = NEAR_LINES;
            /** A new record has started since the line: a stack frame can no longer name its mod. */
            boolean recordClosed;
            /** The stack record the line stands in, or null. */
            Open open;
            /** The record the line stands in. */
            Rec rec = new Rec();

            Pending(List<Candidate> candidates, String sample) {
                this.candidates = candidates;
                this.sample = sample;
            }
        }

        /** Feeds the next log line and returns the hits it completes. */
        public List<Hit> line(String line) {
            List<Hit> hits = new ArrayList<>();
            if (line == null || entries.isEmpty()) {
                return hits;
            }
            String capped = readText(line);
            boolean isStart = isRecordStart(line);
            if (isStart) {
                warnRecord = isWarnRecord(line);
                streamRecord = isErrorStream(line);
                recordSeen = true;
            }
            boolean recordStart = !pending.isEmpty() && isStart;
            for (var it = pending.iterator(); it.hasNext(); ) {
                Pending p = it.next();
                for (Candidate c : p.candidates) {
                    if (!c.matched && c.entry.near() != null && !p.recordClosed) {
                        if (!c.entry.next() && !recordStart && c.entry.stopsOnReflection()
                                && StackOwnership.isReflectionLookupFrame(CrashStack.frameOfLine(capped))) {
                            c.matched = true;
                            c.nearMod = null;
                            c.nearFrame = null;
                            continue;
                        }
                        Matcher m = c.entry.near().matcher(capped);
                        if (m.find()) {
                            String word = group1(m);
                            String frame = word == null ? frameOf(m) : null;
                            // An id or a frame counts only inside the record that holds the line, and a frame only when
                            // it points at one installed mod. An item marked next is the other way round: the first
                            // line of the next record.
                            boolean usable = c.entry.next() ? recordStart && (!c.entry.record() || warnRecord)
                                    : recordStart ? word == null && !frameMatch(m)
                                    : word != null || !frameMatch(m) || frameMod(frame, installed, null) != null;
                            if (usable) {
                                c.matched = true;
                                c.nearMod = word;
                                c.nearFrame = frame;
                            }
                        }
                    }
                }
                p.left--;
                // A stack below the line, or a next record that does not name the mod, is no skip.
                p.candidates.removeIf(c -> !c.matched && c.entry.next());
                if (recordStart) {
                    p.recordClosed = true;
                    p.candidates.removeIf(c -> !c.matched);
                }
                if (resolve(p, p.left <= 0, hits)) {
                    it.remove();
                }
            }
            boolean header = isStart || LEVEL_START.matcher(capped).find();
            if (header) {
                lastHead = null;
                lastEntry = null;
                if (DONE.matcher(capped).find()) {
                    done = true;
                    booting = false;
                    hits.addAll(held);
                    held.clear();
                    heldPlain.forEach((key, hit) -> {
                        if (seen.add(key)) {
                            hits.add(hit);
                        }
                    });
                    clearBoot();
                }
                if (line.contains("ModLauncher starting")) {
                    booting = !done;
                    held.clear();
                    clearBoot();
                    stopPlain.clear();
                    taskKey = null;
                }
                closeRecord(false, hits);
                if (announce != null && warnRecord && announce.matcher(capped).find()) {
                    if (lastHead != null && !done) {
                        stopHeads.put(lastHead, lastMod);
                    }
                    if (taskKey != null && !done) {
                        stopHeads.put(taskKey, taskMod);
                    }
                    dropStopped(hits);
                }
                rec = new Rec();
            } else {
                Entry b = bare.stream().filter(e -> e.line().matcher(capped).find()).findFirst().orElse(null);
                if (b != null) {
                    closeRecord(false, hits);
                    open = new Open(b, line.length() > 300 ? line.substring(0, 300) : line, "");
                    open.lines.add(cutStack(b.line().matcher(line).replaceFirst("")));
                    rec.stop = true;
                } else if (open != null && open.lines.size() < CrashStack.MAX_LINES) {
                    open.lines.add(cutStack(line));
                }
            }
            plainLine(line, hits);
            List<Candidate> started = new ArrayList<>();
            for (Entry e : entries) {
                if (e.bare() || (e.stack() || e.stop()) && (open != null || !header || streamRecord)) {
                    continue;
                }
                if (e.record() && !warnRecord && !(e.ifKnown() && (!recordSeen || streamRecord))) {
                    continue;
                }
                if (isBenignNativeFallback(e.id(), capped, benignFallbacks)) {
                    continue;
                }
                Matcher m = e.line().matcher(capped);
                if (!m.find()) {
                    continue;
                }
                if (e.stack() || e.stop()) {
                    int at = m.start() + m.group().lastIndexOf(']') + 1;
                    String word = capped.substring(at, Math.min(capped.length(), at + WORD)).toLowerCase(Locale.ROOT);
                    open = new Open(e, line.length() > 300 ? line.substring(0, 300) : line, word);
                    Matcher stamp = STAMP.matcher(capped);
                    open.stamp = stamp.find() ? stamp.group(1) : null;
                    open.after = lastEntry;
                    rec.stop |= e.stop();
                } else {
                    started.add(new Candidate(e, lineWord(m)));
                }
            }
            if (!started.isEmpty()) {
                Pending p = new Pending(started, line.length() > 300 ? line.substring(0, 300) : line);
                p.open = open;
                p.rec = rec;
                if (!resolve(p, false, hits)) {
                    pending.add(p);
                }
            }
            return hits;
        }

        /**
         * What is still waiting for a {@code near=} line, for a scanner that reads a log in polls. Empty when
         * nothing waits. Each entry keeps the item's place in the list and its id, so a changed list drops it.
         */
        public JsonObject pendingState() {
            JsonObject out = new JsonObject();
            if (open != null) {
                JsonObject o = new JsonObject();
                o.addProperty("id", open.entry.id());
                o.addProperty("sample", SupportRedactor.redactLine(open.sample));
                o.addProperty("word", open.word);
                o.addProperty("told", open.told);
                if (open.stamp != null) {
                    o.addProperty("stamp", open.stamp);
                }
                if (open.after != null) {
                    o.addProperty("after", open.after);
                }
                o.addProperty("over", open.over || open.lines.size() > MAX_KEPT_LINES);
                JsonArray lines = new JsonArray();
                open.lines.stream().limit(MAX_KEPT_LINES).map(SupportRedactor::redactLine).forEach(lines::add);
                o.add("lines", lines);
                out.add("stack", o);
            }
            if (!done && (booting || !held.isEmpty() || !heldPlain.isEmpty() || !bulletPlain.isEmpty())) {
                out.add("boot", boot());
            }
            if (!stopPlain.isEmpty()) {
                out.add("stop_rows", rowsOf(stopPlain));
            }
            if (pending.isEmpty()) {
                return out;
            }
            JsonArray arr = new JsonArray();
            for (Pending p : pending) {
                JsonObject po = new JsonObject();
                po.addProperty("sample", p.sample);
                po.addProperty("left", p.left);
                if (p.recordClosed) {
                    po.addProperty("record_closed", true);
                    po.add("rec", flags(p.rec));
                }
                JsonArray cs = new JsonArray();
                for (Candidate c : p.candidates) {
                    JsonObject co = new JsonObject();
                    co.addProperty("idx", entries.indexOf(c.entry));
                    co.addProperty("id", c.entry.id());
                    if (c.lineMod != null) {
                        co.addProperty("line_mod", c.lineMod);
                    }
                    co.addProperty("matched", c.matched);
                    if (c.nearMod != null) {
                        co.addProperty("near_mod", c.nearMod);
                    }
                    if (c.nearFrame != null) {
                        co.addProperty("near_frame", c.nearFrame);
                    }
                    cs.add(co);
                }
                po.add("candidates", cs);
                arr.add(po);
            }
            out.add("pending", arr);
            return out;
        }

        private JsonObject boot() {
            JsonObject out = new JsonObject();
            if (taskKey != null) {
                out.addProperty("task", taskKey);
                if (taskMod != null) {
                    out.addProperty("task_mod", taskMod);
                }
            }
            JsonArray rows = new JsonArray();
            for (Hit h : held) {
                JsonObject o = new JsonObject();
                o.addProperty("id", h.id());
                o.addProperty("severity", h.severity());
                if (h.mod() != null) {
                    o.addProperty("mod", h.mod());
                }
                o.addProperty("sample", SupportRedactor.redactLine(h.sampleLine()));
                o.addProperty("count", h.count());
                o.add("error", ToldErrors.ids(h.error()));
                rows.add(o);
            }
            out.add("held", rows);
            out.add("held_rows", rowsOf(heldPlain));
            out.add("failed_rows", rowsOf(bulletPlain));
            if (!listed.isEmpty()) {
                JsonArray ids = new JsonArray();
                listed.forEach(ids::add);
                out.add("listed", ids);
            }
            JsonObject last = flags(rec);
            last.add("rows", rowsOf(rec.hits));
            out.add("rec", last);
            return out;
        }

        /** Whether a crash row may tell the record. After Done nobody asks. */
        private JsonObject flags(Rec r) {
            JsonObject out = new JsonObject();
            out.addProperty("fatal", !done && r.isFatal());
            JsonArray ids = new JsonArray();
            if (!done) {
                r.failedMods().forEach(ids::add);
            }
            out.add("failed", ids);
            out.addProperty("stop", r.stop);
            return out;
        }

        private static Rec readFlags(JsonObject o) {
            Rec r = new Rec();
            r.fatal = o.get("fatal").getAsBoolean();
            if (o.has("failed")) {
                o.getAsJsonArray("failed").forEach(e -> r.failed.add(e.getAsString()));
            }
            r.stop = o.get("stop").getAsBoolean();
            return r;
        }

        private JsonArray rowsOf(Map<String, Hit> map) {
            JsonArray out = new JsonArray();
            map.forEach((key, h) -> {
                JsonObject o = new JsonObject();
                o.addProperty("id", h.id());
                o.addProperty("severity", h.severity());
                if (h.mod() != null) {
                    o.addProperty("mod", h.mod());
                }
                o.addProperty("sample", SupportRedactor.redactLine(h.sampleLine()));
                if (failedOf.containsKey(key)) {
                    JsonArray ids = new JsonArray();
                    failedOf.get(key).forEach(ids::add);
                    o.add("failed", ids);
                }
                out.add(o);
            });
            return out;
        }

        private void readRows(JsonObject from, String name, Map<String, Hit> to) {
            if (!from.has(name)) {
                return;
            }
            for (var el : from.getAsJsonArray(name)) {
                JsonObject o = el.getAsJsonObject();
                String mod = o.has("mod") ? o.get("mod").getAsString() : null;
                String id = o.get("id").getAsString();
                String key = id + "|" + (mod == null ? "" : mod);
                if (o.has("failed")) {
                    Set<String> ids = failedOf.computeIfAbsent(key, k -> new java.util.TreeSet<>());
                    o.getAsJsonArray("failed").forEach(e -> ids.add(e.getAsString()));
                }
                to.put(key, new Hit(id, o.get("severity").getAsString(), mod, o.get("sample").getAsString(), false));
            }
        }

        /** The rows of the records of a stop, and the open record. */
        private void readPlain(JsonObject state) {
            try {
                if (state != null) {
                    readRows(state, "stop_rows", stopPlain);
                }
                rec.stop = open != null && open.entry.stop();
            } catch (RuntimeException e) {
                stopPlain.clear();
            }
        }

        private void readBoot(JsonObject state) {
            try {
                if (state == null || !state.has("boot")) {
                    return;
                }
                JsonObject o = state.getAsJsonObject("boot");
                booting = true;
                taskKey = o.has("task") ? o.get("task").getAsString() : null;
                taskMod = o.has("task_mod") ? o.get("task_mod").getAsString() : null;
                for (var el : o.getAsJsonArray("held")) {
                    JsonObject h = el.getAsJsonObject();
                    JsonArray e = h.getAsJsonArray("error");
                    String mod = h.has("mod") ? h.get("mod").getAsString() : null;
                    held.add(new Hit(h.get("id").getAsString(), h.get("severity").getAsString(), mod, h.get("sample").getAsString(),
                            false, h.get("count").getAsInt(), false, new CrashStack.Caught(mod, e.get(0).getAsString(),
                            e.get(1).getAsString(), e.get(2).getAsString())));
                }
                readRows(o, "held_rows", heldPlain);
                readRows(o, "failed_rows", bulletPlain);
                if (o.has("listed")) {
                    o.getAsJsonArray("listed").forEach(e -> listed.add(e.getAsString()));
                }
                if (o.has("rec")) {
                    rec = readFlags(o.getAsJsonObject("rec"));
                    readRows(o.getAsJsonObject("rec"), "rows", rec.hits);
                }
            } catch (RuntimeException e) {
                held.clear();
                clearBoot();
            }
        }

        /** Ends the log: the windows close, and a hit that still waits for the Done line is dropped. */
        public List<Hit> finish() {
            List<Hit> hits = closeWindows();
            held.clear();
            heldPlain.clear();
            return hits;
        }

        /** Items still waiting for a {@code near=} line fall through to the next item, and the open record ends. */
        public List<Hit> closeWindows() {
            List<Hit> hits = new ArrayList<>();
            for (Pending p : pending) {
                resolve(p, true, hits);
            }
            pending.clear();
            closeRecord(true, hits);
            return hits;
        }

        /**
         * Picks the first candidate in list order that has completed. A waiting candidate blocks the ones after it
         * until its window closes. Returns true when the pending entry is settled.
         */
        private boolean resolve(Pending p, boolean windowClosed, List<Hit> hits) {
            for (Candidate c : p.candidates) {
                if (c.matched) {
                    if (p.open != null && !"info".equals(c.entry.severity())) {
                        p.open.told = true;
                    }
                    String mod = nameMod(c.entry, c.nearMod, c.nearFrame, c.lineMod, installed, null);
                    String key = c.entry.id() + "|" + (mod == null ? "" : mod);
                    plainHit(p.rec, key, new Hit(c.entry.id(), c.entry.severity(), mod, p.sample, c.entry.group()), hits);
                    return true;
                }
                if (!windowClosed) {
                    return false;
                }
            }
            return true;
        }

    }

    /** Most ids a grouped row lists as examples. */
    private static final int GROUP_EXAMPLES = 3;

    /**
     * Turns hits into silent-failure rows of kind {@code known.<id>}, one place for the live tail and the full scan.
     * A plain item gives one row per mod; a grouped item gives one row for the whole log with a distinct-id
     * {@code count} and the first {@value #GROUP_EXAMPLES} ids as {@code examples}. The caller owns the row list
     * and the key set, so other signatures can share them.
     */
    public static final class Rows {
        private final List<JsonObject> rows;
        private final Set<String> keys;
        private final List<JsonObject> told = new ArrayList<>();

        public Rows(List<JsonObject> rows, Set<String> keys) {
            this.rows = rows;
            this.keys = keys;
        }

        /** One {@link ToldErrors#marker} for each error the server stopped on, for the rows that are already saved. */
        public List<JsonObject> told() {
            return List.copyOf(told);
        }

        /** Adds the hits; {@code isoTime} is the time of the latest log line, or null when none is known. */
        public void add(List<Hit> hits, String isoTime) {
            for (Hit hit : hits) {
                String kind = "known." + hit.id();
                String dedupeKey = kind + "|" + (hit.mod() == null ? "" : hit.mod());
                if (hit.drop() && hit.error() != null) {
                    told.add(ToldErrors.marker(hit.mod(), hit.error().key()));
                    continue;
                }
                if (hit.drop()) {
                    keys.remove(dedupeKey);
                    rows.removeIf(r -> r.has("key") && dropped(r, kind + "|" + (hit.mod() == null ? "" : hit.mod())));
                    continue;
                }
                if (hit.group() && hit.mod() != null && !keys.add(kind + "#" + hit.mod())) {
                    continue;
                }
                if (hit.group() && !keys.add(kind)) {
                    addToGroup(kind, hit.mod());
                    continue;
                }
                if (hit.group()) {
                    dedupeKey = kind;
                } else if (!keys.add(dedupeKey)) {
                    if (hit.count() > 0) {
                        setCount(dedupeKey, hit.count(), hit.error());
                    }
                    continue;
                }
                String rowKey = dedupeKey;
                told.removeIf(m -> ToldErrors.isRowMarker(m, rowKey));
                JsonObject row = new JsonObject();
                row.addProperty("kind", kind);
                row.addProperty("key", dedupeKey);
                row.addProperty("severity", hit.severity());
                row.addProperty("title", "");
                if (isoTime != null) {
                    row.addProperty("time", isoTime);
                }
                if (hit.mod() != null) {
                    row.addProperty("mod_id", hit.mod());
                }
                if (hit.group()) {
                    row.addProperty("count", 1);
                    JsonArray ex = new JsonArray();
                    if (hit.mod() != null) {
                        ex.add(hit.mod());
                    }
                    row.add("examples", ex);
                }
                if (hit.count() > 0) {
                    row.addProperty("count", hit.count());
                }
                ToldErrors.add(row, hit.error());
                row.addProperty("sample_line", hit.sampleLine());
                rows.add(row);
            }
        }

        private static boolean dropped(JsonObject row, String key) {
            return key.equals(row.get("key").getAsString());
        }

        private void setCount(String key, int count, CrashStack.Caught error) {
            for (JsonObject row : rows) {
                if (row.has("key") && dropped(row, key)) {
                    row.addProperty("count", count);
                    ToldErrors.add(row, error);
                }
            }
        }

        private void addToGroup(String kind, String id) {
            for (JsonObject row : rows) {
                if (row.has("key") && kind.equals(row.get("key").getAsString())) {
                    row.addProperty("count", row.get("count").getAsInt() + 1);
                    JsonArray ex = row.getAsJsonArray("examples");
                    if (id != null && ex.size() < GROUP_EXAMPLES) {
                        ex.add(id);
                    }
                    return;
                }
            }
        }
    }

    private static Entry parse(String item, Set<String> ids, List<String> problems) {
        String[] p = item == null ? new String[0] : item.split(" ", 3);
        boolean group = p.length >= 3 && p[2].startsWith("group ");
        if (group) {
            p[2] = p[2].substring("group ".length());
        }
        boolean ifKnown = p.length >= 3 && p[2].startsWith("record-if-known ");
        boolean record = ifKnown || p.length >= 3 && p[2].startsWith("record ");
        if (record) {
            p[2] = p[2].substring((ifKnown ? "record-if-known " : "record ").length());
        }
        boolean first = p.length >= 3 && p[2].startsWith("first ");
        if (first) {
            p[2] = p[2].substring("first ".length());
        }
        boolean next = p.length >= 3 && p[2].startsWith("next ");
        if (next) {
            p[2] = p[2].substring("next ".length());
        }
        boolean stack = p.length >= 3 && p[2].startsWith("stack ");
        if (stack) {
            p[2] = p[2].substring("stack ".length());
        }
        boolean stop = p.length >= 3 && p[2].startsWith("stop ");
        if (stop) {
            p[2] = p[2].substring("stop ".length());
        }
        boolean bare = stop && p[2].startsWith("bare ");
        if (bare) {
            p[2] = p[2].substring("bare ".length());
        }
        if (p.length < 3 || !p[2].startsWith("line=")) {
            problems.add(LIST + ": '" + shorten(item) + "' needs '<id> <severity> [group] [record|record-if-known] [first|next|stack|stop] line=<regex> [near=<regex>]'.");
            return null;
        }
        if (!ID.matcher(p[0]).matches()) {
            problems.add(LIST + ": '" + p[0] + "' is not a lower-kebab id.");
            return null;
        }
        // A stack item may have more lines, each an item with the same id and severity.
        boolean again = stack && !ids.add(p[0] + " " + p[1] + " stack");
        if (!ids.add(p[0]) && !again) {
            problems.add(LIST + ": id '" + p[0] + "' is listed twice.");
            return null;
        }
        if (!SEVERITIES.contains(p[1])) {
            problems.add(LIST + ": '" + p[0] + "' has severity '" + p[1] + "', not info, warning or critical.");
            return null;
        }
        String rest = p[2].substring("line=".length());
        String nearText = null;
        int at = rest.indexOf(NEAR);
        if (at >= 0) {
            nearText = rest.substring(at + NEAR.length());
            rest = rest.substring(0, at);
        }
        Pattern line = compile(p[0], "line", rest, problems);
        Pattern near = nearText == null ? null : compile(p[0], "near", nearText, problems);
        if (line == null || (nearText != null && near == null)) {
            return null;
        }
        if (stack && near != null) {
            problems.add(LIST + ": '" + p[0] + "' is a stack item and takes no near=.");
            return null;
        }
        boolean stopsOnReflection = near != null
                && near.matcher("\tat java.base/java.lang.Class.forName(Class.java:1)").find();
        return new Entry(p[0], p[1], group, record, ifKnown, first, next, stack, stop, bare, line, near, stopsOnReflection);
    }

    private static Pattern compile(String id, String part, String regex, List<String> problems) {
        if (regex.isEmpty()) {
            problems.add(LIST + ": '" + id + "' has an empty " + part + "= pattern.");
            return null;
        }
        if (regex.length() > MAX_PATTERN) {
            problems.add(LIST + ": '" + id + "' has a " + part + "= pattern over " + MAX_PATTERN + " characters.");
            return null;
        }
        try {
            return Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
        } catch (PatternSyntaxException e) {
            problems.add(LIST + ": '" + id + "' has a " + part + "= pattern that does not compile: " + e.getDescription());
            return null;
        }
    }

    private static String shorten(String item) {
        if (item == null) {
            return "null";
        }
        return item.length() > 80 ? item.substring(0, 80) + "..." : item;
    }
}
