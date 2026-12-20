package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.FramePackages;
import dev.mcstatus.watchtower.core.collect.log.LogFatalCrash;
import dev.mcstatus.watchtower.core.collect.log.LogLineNormalizer;
import dev.mcstatus.watchtower.core.collect.mods.ModResolver;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deep parse of Minecraft crash report text for narrative generation.
 *
 * <p>1.0.13 additions: TRANSFORMER/mod@version stack → {@code primary_mod_id} (G-01);
 * watchdog duration in seconds → ms (G-03).
 */
public final class CrashReportParser {

    private static final Pattern DESCRIPTION = Pattern.compile("^Description:\\s*(.+)", Pattern.MULTILINE);
    private static final Pattern FAILURE_MESSAGE = Pattern.compile("^[ \\t]*Failure message:[ \\t]*(.+)", Pattern.MULTILINE);
    private static final Pattern EXCEPTION_MESSAGE = Pattern.compile("^[ \t]*Exception message:[ \t]*(.+)");
    /** The id in the brackets of a failure message such as "Example Mod (examplemod) has failed to load correctly". */
    private static final Pattern ISSUE_MOD_ID = Pattern.compile("\\(([A-Za-z][\\w-]*)\\)");
    private static final int MAX_DETAIL_LINES = 60;
    private static final int MAX_DETAIL_CHARS = 400;
    private static final Pattern CAUSED_BY = Pattern.compile("^Caused by:\\s*(.+)", Pattern.MULTILINE);
    private static final Pattern EXCEPTION_LINE = Pattern.compile(
            "^([a-z][\\w.$]*(?:Exception|Error)):\\s*(.+)", Pattern.MULTILINE);
    private static final Pattern WATCHDOG_MS = Pattern.compile(
            "single server tick took (\\d+) milliseconds", Pattern.CASE_INSENSITIVE);
    private static final Pattern WATCHDOG_SEC = Pattern.compile(
            "single server tick took ([\\d.]+)\\s*seconds", Pattern.CASE_INSENSITIVE);
    /** NeoForge/Fabric stack frame: {@code TRANSFORMER/modid@version/...}. */
    private static final Pattern TRANSFORMER_MOD = Pattern.compile(
            "TRANSFORMER/([a-z][\\w-]*)@[^/\\s]+/", Pattern.CASE_INSENSITIVE);
    /** A frame location may start with "LAYER PLUGIN/", which holds a space. */
    private static final Pattern STACK_FRAME = Pattern.compile("^\\tat\\s+((?:LAYER PLUGIN/)?\\S+)\\((.+?)\\)");
    /** Same as TRANSFORMER_MOD, plus the class text that follows it. */
    private static final Pattern MOD_FILE = Pattern.compile("Mod File:\\s*(.+)", Pattern.CASE_INSENSITIVE);
    private static final int MAX_FRAMES = 8;
    /** Corrupted watchdog counters exceed ~41 days in ms; fall back to nominal 60s. */
    private static final double WATCHDOG_SEC_CORRUPT_THRESHOLD = 3_600_000_000d;
    private static final int WATCHDOG_NOMINAL_MS = 60_000;
    private static final Set<String> VANILLA_TRANSFORMER_IDS = Set.of(
            "minecraft", "neoforge", "forge", "fabricloader", "java", "mc-bootstrap");

    private CrashReportParser() {
    }

    public record ParsedCrash(
            String summary,
            String modFile,
            String exception,
            String description,
            String failureMessage,
            String failureDetail,
            String rootException,
            String causedBy,
            JsonArray stackFrames,
            Integer watchdogTickMs,
            String primaryModId,
            TickingSection ticking,
            ReportOwner owner,
            List<String> mixinHeads,
            boolean thrownByMixin) {

        public void applyTo(JsonObject report) {
            if (ticking != null) {
                report.add("ticking", ticking.toJson());
            }
            if (summary != null && !summary.isBlank()) {
                report.addProperty("summary", summary);
            }
            if (modFile != null && !modFile.isBlank()) {
                report.addProperty("mod_file", modFile);
            }
            if (exception != null && !exception.isBlank()) {
                report.addProperty("exception", exception);
            }
            if (description != null && !description.isBlank()) {
                report.addProperty("description", description);
            }
            if (failureMessage != null && !failureMessage.isBlank()) {
                report.addProperty("failure_message", failureMessage);
            }
            if (failureDetail != null && !failureDetail.isBlank()) {
                report.addProperty("failure_detail", failureDetail);
            }
            if (rootException != null && !rootException.isBlank()) {
                report.addProperty("root_exception", rootException);
            }
            if (causedBy != null && !causedBy.isBlank()) {
                report.addProperty("caused_by", causedBy);
            }
            if (stackFrames != null && !stackFrames.isEmpty()) {
                report.add("stack_frames", stackFrames);
            }
            if (watchdogTickMs != null) {
                report.addProperty("watchdog_tick_ms", watchdogTickMs);
            }
            if (primaryModId != null && !primaryModId.isBlank()) {
                report.addProperty("primary_mod_id", primaryModId);
            }
            if (!mixinHeads.isEmpty()) {
                report.addProperty("mixin_causes", String.join("\n", mixinHeads));
            }
            if (thrownByMixin) {
                report.addProperty("thrown_by_mixin", true);
            }
            if (owner == null) {
                return;
            }
            if (owner.unclear()) {
                report.addProperty("owner_unclear", true);
            }
            if (owner.missing()) {
                report.addProperty("owner_cut", true);
                report.remove("mod_file");
            }
            if (owner.firstClass() != null) {
                report.addProperty("first_class", owner.firstClass());
            }
            if (!owner.failed().isEmpty()) {
                JsonArray failed = new JsonArray();
                owner.failed().forEach(failed::add);
                report.add("failed_mods", failed);
            }
            if (owner.inside() != null) {
                report.addProperty("inside_library", owner.inside());
            }
            if (owner.link() != null) {
                report.add("link_error", owner.link());
            }
        }
    }

    public static ParsedCrash parse(String text, List<String> knownModIds) {
        return parse(text, knownModIds, false);
    }

    /**
     * Same. {@code cut}: the text is only the head of a longer report, so a later part may hold the cause. The mod is then
     * named only when the part that decides is whole; otherwise the owner is unclear, as for any unproven one.
     */
    public static ParsedCrash parse(String report, List<String> knownModIds, boolean cut) {
        if (report == null || report.isBlank()) {
            return empty();
        }
        String text = plainText(report);
        // A log or a second report pasted into the file says nothing about this crash.
        String part = reportPart(text);
        String summary = CrashReportScanner.parseCrashSummary(part);
        String modFile = extractModFile(part);
        String description = matchGroup(DESCRIPTION, part);
        String failureMessage = allFailureMessages(part);
        String failureDetail = failureDetail(part);
        String rootException = firstException(part);
        String causedBy = firstCausedBy(part);
        String exception = causedBy != null && !causedBy.isBlank() ? causedBy : rootException;
        Integer watchdogMs = extractWatchdogMs(text, exception, summary);
        JsonArray frames = extractStackFrames(text, knownModIds);
        ReportOwner owner = ownerOf(text, knownModIds, cut);
        if (owner.missing()) {
            // Both can name the mod of a part that the rest of the report overrules.
            modFile = "";
        }
        String primaryModId = owner.id();
        TickingSection ticking = TickingSection.parse(part).orElse(null);
        CrashStack.Stack stack = thrownStack(reportPart(serverThreadView(text)));
        return new ParsedCrash(summary, modFile, exception, description, failureMessage, failureDetail,
                rootException, causedBy, frames, watchdogMs, primaryModId, ticking, owner,
                CrashStack.mixinHeads(stack), CrashStack.thrownByMixin(stack));
    }

    /**
     * Parse watchdog stall duration to milliseconds (G-03).
     * Prefers an explicit milliseconds match; otherwise converts seconds.
     * Implausibly large second counters (e.g. {@code 60000004.00 seconds}) map to a nominal 60s.
     */
    public static Integer extractWatchdogMs(String text) {
        return extractWatchdogMs(text, null, null);
    }

    private static CrashStack.Stack thrownStack(String part) {
        return CrashStack.read(CrashStack.reportLines(List.of(part.split("\\R", -1))));
    }

    private static ParsedCrash empty() {
        return new ParsedCrash("", "", "", "", "", "", "", "", new JsonArray(), null, null, null, ReportOwner.of(null),
                List.of(), false);
    }

    /** First "Mod file:" value that names a file. FML writes {@code <No mod information provided>} when it has none. */
    private static String extractModFile(String text) {
        Matcher mod = MOD_FILE.matcher(text);
        while (mod.find()) {
            String value = mod.group(1).strip();
            if (usableModFile(value)) {
                return stripJar(value);
            }
        }
        return "";
    }

    /** Every distinct "Failure message:" line, one per line. A report with several loading issues has several. */
    private static String allFailureMessages(String text) {
        Matcher m = FAILURE_MESSAGE.matcher(text);
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        while (m.find()) {
            seen.add(m.group(1).strip());
        }
        return String.join("\n", seen);
    }

    /** One mod loading issue block: the mod of its header (null when it names none) and its failure message. */
    public record LoadIssue(String mod, String message) {
    }

    /** The mod loading issue blocks of a text, such as a log excerpt, in order, each once. */
    public static List<LoadIssue> loadIssues(String text) {
        java.util.LinkedHashSet<LoadIssue> out = new java.util.LinkedHashSet<>();
        String mod = null;
        for (String line : text == null ? new String[0] : text.split("\\R")) {
            if (line.startsWith("-- ")) {
                mod = dev.mcstatus.watchtower.core.analyze.CrashClassifier.modLoadingIssueFor(line);
            }
            Matcher m = FAILURE_MESSAGE.matcher(line);
            if (m.find()) {
                out.add(new LoadIssue(mod, m.group(1).strip()));
            }
        }
        return List.copyOf(out);
    }

    /**
     * The words under each "Failure message:" line and each "Exception message:" line, one per line. FML puts the real
     * error there (the first line only says the mod "has failed to load correctly"). A line under a failure message
     * starts with the id in that message's brackets, as "id: text", so a rule can tell which mod it belongs to. The
     * lines run to the next field, which sits at the same indent as "Failure message:". The rules read this through
     * the scan text. The DR twin is {@code failureDetail} in {@code web/dr-viewer/analyze/crashScanner.js}.
     */
    static String failureDetail(String text) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        String[] lines = text.split("\\R", -1);
        for (int i = 0; i < lines.length && out.size() < MAX_DETAIL_LINES; i++) {
            Matcher head = FAILURE_MESSAGE.matcher(lines[i]);
            Matcher exc = EXCEPTION_MESSAGE.matcher(lines[i]);
            if (head.find()) {
                int indent = indentOf(lines[i]);
                Matcher id = ISSUE_MOD_ID.matcher(head.group(1));
                String prefix = id.find() ? id.group(1).toLowerCase(Locale.ROOT) + ": " : "";
                for (int j = i + 1; j < lines.length && indentOf(lines[j]) > indent; j++) {
                    String detail = lines[j].strip();
                    if (!detail.isEmpty() && out.size() < MAX_DETAIL_LINES) {
                        out.add(prefix + truncate(detail, MAX_DETAIL_CHARS));
                    }
                }
            } else if (exc.find()) {
                String detail = exc.group(1).strip();
                if (!detail.isEmpty()) {
                    out.add(truncate(detail, MAX_DETAIL_CHARS));
                }
            }
        }
        return String.join("\n", out);
    }

    /** Leading tabs and spaces; a blank line counts as no indent so it ends a block. */
    private static int indentOf(String line) {
        if (line.isBlank()) {
            return -1;
        }
        int n = 0;
        while (n < line.length() && (line.charAt(n) == '\t' || line.charAt(n) == ' ')) {
            n++;
        }
        return n;
    }

    /** A "Mod File:" value is a path or jar name. FML also writes placeholders such as NO FILE INFO and <No mod information provided>. */
    public static boolean usableModFile(String value) {
        if (value == null || value.isBlank() || value.startsWith("<")) {
            return false;
        }
        return value.toLowerCase(java.util.Locale.ROOT).endsWith(".jar") || value.matches("[A-Za-z0-9_.+/\\\\:-]+");
    }

    private static String stripJar(String raw) {
        String s = raw;
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) {
            s = s.substring(slash + 1);
        }
        if (s.endsWith(".jar")) {
            s = s.substring(0, s.length() - 4);
        }
        int dash = s.lastIndexOf('-');
        if (dash > 0 && s.substring(dash + 1).matches("\\d+.*")) {
            s = s.substring(0, dash);
        }
        return s;
    }

    private static String matchGroup(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        return m.find() ? m.group(1).strip() : "";
    }

    private static String firstException(String text) {
        Matcher m = EXCEPTION_LINE.matcher(text);
        return m.find() ? cutHead(m.group(0).strip()) : "";
    }

    private static final Pattern END_DECIDES = Pattern.compile("^java\\.(?:lang\\.UnsupportedClassVersionError|io\\.|nio\\.file\\.)");

    /** One exception line. The rules of a class version and of a file error read the end of it, so those stay longer. */
    private static String cutHead(String head) {
        return truncate(head, END_DECIDES.matcher(head).find() ? 600 : 200);
    }

    private static String firstCausedBy(String text) {
        Matcher m = CAUSED_BY.matcher(text);
        return m.find() ? cutHead(m.group(1).strip()) : "";
    }

    private static Integer extractWatchdogMs(String text, String exception, String summary) {
        String combined = (exception != null ? exception : "") + " " + (summary != null ? summary : "");
        Integer fromMs = matchWatchdogMilliseconds(combined);
        if (fromMs != null) {
            return fromMs;
        }
        fromMs = matchWatchdogMilliseconds(text);
        if (fromMs != null) {
            return fromMs;
        }
        Integer fromSec = matchWatchdogSeconds(combined);
        if (fromSec != null) {
            return fromSec;
        }
        return matchWatchdogSeconds(text);
    }

    private static Integer matchWatchdogMilliseconds(String haystack) {
        if (haystack == null || haystack.isBlank()) {
            return null;
        }
        Matcher m = WATCHDOG_MS.matcher(haystack);
        return m.find() ? Integer.parseInt(m.group(1)) : null;
    }

    private static Integer matchWatchdogSeconds(String haystack) {
        if (haystack == null || haystack.isBlank()) {
            return null;
        }
        Matcher m = WATCHDOG_SEC.matcher(haystack);
        if (!m.find()) {
            return null;
        }
        double seconds;
        try {
            seconds = Double.parseDouble(m.group(1));
        } catch (NumberFormatException e) {
            return WATCHDOG_NOMINAL_MS;
        }
        if (seconds > WATCHDOG_SEC_CORRUPT_THRESHOLD || seconds < 0) {
            return WATCHDOG_NOMINAL_MS;
        }
        long ms = Math.round(seconds * 1000d);
        if (ms > Integer.MAX_VALUE) {
            return WATCHDOG_NOMINAL_MS;
        }
        return (int) Math.max(1, ms);
    }

    /**
     * The report text without the stacks of other threads. A watchdog report ends in a dump of every thread, and a mod
     * seen only there (a worker, a map renderer) did not stall the tick. Lines of a thread other than "Server thread"
     * are cut, from its header to the next thread header or the next "-- Section --" line (LL4 patch 13).
     */
    public static String serverThreadView(String text) {
        if (text == null || text.indexOf('"') < 0) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        boolean other = false;
        for (String line : text.split("\\R", -1)) {
            String thread = CrashStack.threadOfLine(line);
            if (thread != null) {
                other = !thread.equals("Server thread");
            } else if (line.startsWith("-- ")) {
                other = false;
            }
            if (!other) {
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }

    /**
     * First non-vanilla TRANSFORMER/mod@version id in the report (G-01).
     */
    public static String extractPrimaryModId(String text) {
        return text == null ? null : ownerOf(plainText(text), null, false).id();
    }

    /** A file with bare CR line ends reads the same as one with LF. The DR twin does the same. */
    /**
     * The text with "\n" line ends and its lines unwrapped the way LogLineNormalizer reads a log: a "> " quote over a
     * pasted report and a Bootstrap:realStdoutPrintln prefix come off, so the report reads as if it were its own file
     * (LL5 Patch 12). Text with neither is returned as it is.
     */
    private static String plainText(String text) {
        String t = text.indexOf('\r') < 0 ? text : text.replace("\r\n", "\n").replace('\r', '\n');
        if (!t.contains("> ") && !t.contains("realStdoutPrintln")) {
            return t;
        }
        List<String> lines = LogLineNormalizer.unwrapWrapperPrefixes(java.util.Arrays.asList(t.split("\n", -1)));
        StringBuilder out = new StringBuilder(t.length());
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                out.append('\n');
            }
            out.append(LogLineNormalizer.normalizeLogLine(lines.get(i), false));
        }
        return out.toString();
    }

    /** The report of a crash file as {@link #reportPart} reads it, whatever its line ends are. */
    static String ownPart(String text) {
        return text == null ? "" : reportPart(plainText(text));
    }

    private static final int MAX_SAID_LINES = 20;
    private static final Pattern STACK_LINE = Pattern.compile("^\\s*(?:at |\\.\\.\\. |Suppressed:)");
    private static final Pattern LOADER_THREW = Pattern.compile("^\\S*ModLoadingException:");
    private static final Pattern TYPE_LINE = Pattern.compile("^\\s*Type: ");
    /** A report of a failed load has no Type line; the loader then says what it launched. */
    private static final Pattern CLIENT_TARGET = Pattern.compile("^\\s*ModLauncher launch target: [A-Za-z_-]*client");
    private static final Pattern CLIENT_TYPE = Pattern.compile("^\\s*Type: (?:Integrated Server|Client) \\(");

    /**
     * What the loader says under its own exception of a report ("- Example Mod (examplemod) has failed to load
     * correctly" and the line under it), up to the first frame. Empty when the thrown exception is not the loader's.
     */
    static String loaderSaid(String report) {
        List<String> out = new ArrayList<>();
        boolean open = false;
        for (String line : CrashStack.reportLines(List.of(ownPart(report).split("\n", -1)))) {
            if (line.startsWith("-- ") || STACK_LINE.matcher(line).find()) {
                break;
            }
            if (!open) {
                open = LOADER_THREW.matcher(line).find();
                continue;
            }
            if (line.startsWith("Caused by:")) {
                break;
            }
            if (!line.isBlank()) {
                out.add(line.substring(0, Math.min(line.length(), MAX_DETAIL_CHARS)));
            }
            if (out.size() >= MAX_SAID_LINES) {
                break;
            }
        }
        return String.join("\n", out);
    }

    /** True when the report's own system details say it is from a physical client. */
    static boolean clientReport(String report) {
        String text = report == null ? "" : plainText(report);
        int at = text.indexOf(SYSTEM_DETAILS);
        if (at < 0) {
            return false;
        }
        return text.substring(at).lines().filter(l -> TYPE_LINE.matcher(l).find()).findFirst()
                .map(l -> CLIENT_TYPE.matcher(l).find())
                .orElseGet(() -> text.substring(at).lines().anyMatch(l -> CLIENT_TARGET.matcher(l).find()));
    }

    private static final String REPORT_HEADER = "---- Minecraft Crash Report ----";
    private static final String SYSTEM_DETAILS = "\n-- System Details --";
    /** A line of a log: its time in brackets, or its date and time. */
    private static final Pattern LOG_LINE = Pattern.compile(
            "^(?:\\[\\d{1,2}(?::\\d\\d|[A-Za-z]{3}\\d{4})|\\d{4}-\\d\\d-\\d\\d[T ]\\d\\d:\\d\\d)", Pattern.MULTILINE);

    /**
     * The report of a text that also holds other things: from its header line on, and without what follows
     * "-- System Details --", where no stack stands. It also ends at a second report and at the first log line after its
     * description, so a report or a log pasted above or under it never names a mod.
     */
    private static String reportPart(String text) {
        int head = text.indexOf(REPORT_HEADER);
        int from = Math.max(head, 0);
        int to = text.indexOf(SYSTEM_DETAILS, from);
        String part = text.substring(from, to < 0 ? text.length() : to);
        int second = head < 0 ? -1 : part.indexOf(REPORT_HEADER, REPORT_HEADER.length());
        if (second >= 0) {
            part = part.substring(0, second);
        }
        int body = part.startsWith("Description:") ? 0 : part.indexOf("\nDescription:") + 1;
        if (body == 0 && !part.startsWith("Description:")) {
            return part;
        }
        int again = part.indexOf("\nDescription:", body);
        if (again >= 0) {
            part = part.substring(0, again);
        }
        Matcher log = LOG_LINE.matcher(part);
        return log.find(body) ? part.substring(0, log.start()) : part;
    }

    /** The "-- Mod loading issue for: id --" sections of a report: the loader says which mods it could not load. */
    private static final Pattern LOAD_ISSUE = Pattern.compile(
            "^-- Mod loading issue for:[ \\t]{0,20}([a-z][a-z0-9_-]{1,63})[ \\t]{0,20}--", Pattern.MULTILINE);

    private static List<String> loadIssueMods(String part) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        Matcher m = LOAD_ISSUE.matcher(part);
        while (m.find()) {
            if (isValidModId(m.group(1)) && !VANILLA_TRANSFORMER_IDS.contains(m.group(1))) {
                out.add(m.group(1));
            }
        }
        return List.copyOf(out);
    }

    /**
     * What a report proves about the mod that threw. {@code unclear}: the report names several mods or an unproven one,
     * so no later reader may pick one. {@code inside}: the library the first frame is in. {@code link}: a missing method
     * between two mods. {@code failed}: the mods the loader's own lines name, when there are two or more.
     * {@code missing}: only the head of the report was read, and the part that decides is below the cut.
     * {@code firstClass}: no frame names a mod, and the first one is of this class with no id ({@link CrashStack#firstClass}).
     */
    public record ReportOwner(String id, boolean unclear, String inside, JsonObject link, List<String> failed,
                              boolean missing, String firstClass) {
        public ReportOwner(String id, boolean unclear, String inside, JsonObject link, List<String> failed) {
            this(id, unclear, inside, link, failed, false, null);
        }

        static ReportOwner of(String id) {
            return new ReportOwner(id, false, null, null, List.of());
        }

        private static final ReportOwner MISSING = new ReportOwner(null, true, null, null, List.of(), true, null);
    }

    private static final ReportOwner UNPROVEN = new ReportOwner(null, true, null, null, List.of());

    /**
     * The owner of a report whose end was not read. The thrown stack must be whole and prove a mod by itself; a later
     * section (a loading issue, a frame of another section) can then not overrule it.
     */
    private static ReportOwner ownerOfHead(List<String> lines, CrashStack.Stack stack, String part, Set<String> known) {
        boolean whole = lines.stream().anyMatch(l -> l.startsWith("-- ") || l.startsWith("A detailed walkthrough"));
        boolean loading = part.contains("Mod loading")
                || stack.blocks().stream().anyMatch(b -> b.head().contains("ModLoadingException"));
        if (!whole || loading || lines.size() > CrashStack.MAX_LINES) {
            return ReportOwner.MISSING;
        }
        JsonObject link = CrashStack.linkError(stack, part, known);
        if (link != null) {
            // Whose class lacks the method is read from every frame of the report, so only the caller stands here.
            if (!link.has("caller")) {
                return ReportOwner.MISSING;
            }
            JsonObject caller = new JsonObject();
            caller.add("kind", link.get("kind"));
            caller.add("caller", link.get("caller"));
            return new ReportOwner(link.get("caller").getAsString(), false, null, caller, List.of());
        }
        CrashStack.Owner thrown = CrashStack.thrownOwner(stack, known, extractWatchdogMs(part) != null);
        return thrown.id() != null || thrown.unclear()
                ? new ReportOwner(thrown.id(), thrown.unclear(), null, null, List.of()) : ReportOwner.MISSING;
    }

    private static ReportOwner ownerOf(String text, List<String> knownModIds, boolean cut) {
        if (text == null) {
            return ReportOwner.of(null);
        }
        Set<String> known = new HashSet<>();
        if (knownModIds != null) {
            knownModIds.forEach(id -> known.add(id.toLowerCase(Locale.ROOT)));
        }
        String part = reportPart(serverThreadView(text));
        List<String> lines = CrashStack.reportLines(List.of(part.split("\\R", -1)));
        CrashStack.Stack stack = CrashStack.read(lines);
        if (cut && !text.contains(SYSTEM_DETAILS)) {
            return ownerOfHead(lines, stack, part, known);
        }
        Set<String> loaded = new HashSet<>();
        Matcher t = TRANSFORMER_MOD.matcher(text);
        while (t.find()) {
            loaded.add(t.group(1).toLowerCase(Locale.ROOT));
        }
        Set<String> accepted = new HashSet<>(known);
        if (!known.isEmpty()) {
            accepted.addAll(loaded);
        }
        Set<String> mixinAccepted = known.isEmpty() ? null : accepted;
        if (stack.blocks().stream().anyMatch(b -> b.head().contains("ModLoadingException"))) {
            if (stack.blocks().size() > 1) {
                CrashStack.Owner innerMixin = StackOwnership.resolveTopMixinOwnership(
                        stack.blocks().subList(1, stack.blocks().size()), mixinAccepted);
                if (innerMixin.id() != null) {
                    return ReportOwner.of(innerMixin.id());
                }
            }
            int end = 0;
            while (end < lines.size() && !lines.get(end).startsWith("-- ")) {
                end++;
            }
            List<String> failed = LogFatalCrash.active().bulletMods(lines, 0, end,
                    id -> known.isEmpty() || known.contains(id) || loaded.contains(id), i -> false);
            if (failed.size() == 1) {
                return ReportOwner.of(failed.get(0));
            }
            if (failed.size() > 1) {
                return new ReportOwner(null, true, null, null, failed);
            }
        }
        List<String> issues = loadIssueMods(part);
        if (issues.size() == 1) {
            CrashStack.Owner sectionMixin = sectionTopMixin(lines, mixinAccepted);
            if (sectionMixin.id() != null) {
                return ReportOwner.of(sectionMixin.id());
            }
            return ReportOwner.of(issues.get(0));
        }
        if (issues.size() > 1) {
            return new ReportOwner(null, true, null, null, issues);
        }
        if (firstSection(lines) > CrashStack.MAX_LINES) {
            // The thrown stack goes on after the lines that are read, so its cause was not seen.
            return ReportOwner.MISSING;
        }
        JsonObject link = CrashStack.linkError(stack, text, known);
        if (link != null) {
            String kind = link.get("kind").getAsString();
            String key = "no_such_method".equals(kind) || (!link.has("receiver") && link.has("caller"))
                    ? "caller" : "receiver";
            String id = link.has(key) ? link.get(key).getAsString() : null;
            return new ReportOwner(id, id == null, null, link, List.of());
        }
        CrashStack.Owner thrown = CrashStack.thrownOwner(stack, known, extractWatchdogMs(text) != null);
        if (thrown.id() != null || thrown.unclear()) {
            return new ReportOwner(thrown.id(), thrown.unclear(), null, null, List.of());
        }
        if (CrashStack.hostError(stack)) {
            return new ReportOwner(null, false, CrashStack.insideLibrary(stack), null, List.of());
        }
        CrashStack.Owner hung = CrashStack.suppressedOwner(stack, known);
        if (hung.id() != null || hung.unclear()) {
            return new ReportOwner(hung.id(), hung.unclear(), null, null, List.of());
        }
        String foreign = CrashStack.firstClass(stack);
        if (foreign != null && CrashStack.clientClassOfAnother(stack)) {
            return UNPROVEN;
        }
        if (foreign != null) {
            return new ReportOwner(null, false, null, null, List.of(), false, foreign);
        }
        boolean frames = !stack.suppressed().isEmpty() || stack.blocks().stream().anyMatch(b -> !b.frames().isEmpty());
        CrashStack.Owner section = frames ? sectionOwner(lines, known) : collapsedOwner(part, known);
        if (section != null) {
            return CrashStack.clientClassOfAnother(stack) ? UNPROVEN
                    : new ReportOwner(section.id(), section.unclear(), null, null, List.of());
        }
        return new ReportOwner(null, false, CrashStack.insideLibrary(stack), null, List.of());
    }

    /** The index of the first line after the thrown stack, or the number of lines. */
    private static int firstSection(List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith("-- ") || lines.get(i).startsWith("A detailed walkthrough")) {
                return i;
            }
        }
        return lines.size();
    }

    /** A frame of a report whose line ends were lost, so it stands in the middle of a line. */
    private static final Pattern COLLAPSED_FRAME = Pattern.compile("\\bat ([^\\s(]{1,400}\\.[^\\s(.]{1,200})\\(");

    /**
     * A report that lost its line ends has no line that is a frame. With a "Caused by:" it cannot be told which exception a
     * frame belongs to, so it then names a mod only when every frame that says anything says the same mod. A suppressed stack
     * names none.
     */
    private static CrashStack.Owner collapsedOwner(String part, Set<String> known) {
        if (part.contains("Suppressed:") || part.contains("StackOverflowError") || CrashStack.hostText(part)) {
            return null;
        }
        List<CrashStack.Frame> frames = new ArrayList<>();
        Matcher m = COLLAPSED_FRAME.matcher(part);
        while (m.find()) {
            frames.add(CrashStack.placeFrame(m.group(1)));
        }
        // With no second exception the frames are in their order.
        if (!part.contains("Caused by:")) {
            return CrashStack.framesOwner(frames, known, true);
        }
        CrashStack.Owner first = null;
        for (CrashStack.Frame f : frames) {
            CrashStack.Owner o = CrashStack.framesOwner(List.of(f), known, true);
            if (o == null) {
                continue;
            }
            if (o.unclear() || first != null && !first.equals(o)) {
                return null;
            }
            first = o;
        }
        return first;
    }

    /** Resolves top Mixin handler ownership across section stacktraces (such as Mod loading issue sections). */
    private static CrashStack.Owner sectionTopMixin(List<String> lines, Set<String> accepted) {
        List<CrashStack.Block> blocks = new ArrayList<>();
        List<CrashStack.Frame> frames = new ArrayList<>();
        boolean suppressed = false;
        for (int i = firstSection(lines); i <= lines.size(); i++) {
            String line = i == lines.size() ? "" : lines.get(i);
            if (i == lines.size() || line.startsWith("-- ")) {
                if (!frames.isEmpty()) {
                    blocks.add(new CrashStack.Block("", List.copyOf(frames)));
                    frames.clear();
                }
                suppressed = false;
                continue;
            }
            String stripped = line.strip();
            if (stripped.startsWith("Caused by:") || stripped.startsWith("Caused by ")) {
                if (!frames.isEmpty()) {
                    blocks.add(new CrashStack.Block("", List.copyOf(frames)));
                    frames.clear();
                }
                suppressed = false;
                continue;
            }
            if (stripped.startsWith("Suppressed:")) {
                suppressed = true;
                continue;
            }
            CrashStack.Frame f = suppressed ? null : CrashStack.frameOfLine(line);
            if (f != null) {
                frames.add(f);
            }
        }
        Set<String> explicit = CrashStack.explicitIdsFromBlocks(blocks);
        for (int b = blocks.size() - 1; b >= 0; b--) {
            String configOwner = StackOwnership.resolveModConfigSpecOwner(blocks.get(b).frames(), accepted, explicit);
            if (configOwner != null) {
                return new CrashStack.Owner(configOwner, false);
            }
        }
        return StackOwnership.resolveTopMixinOwnership(blocks, accepted);
    }

    /** What the sections after the thrown stack prove, the first that says anything. A suppressed stack is no part of the failure. */
    private static CrashStack.Owner sectionOwner(List<String> lines, Set<String> known) {
        boolean suppressed = false;
        List<CrashStack.Frame> frames = new ArrayList<>();
        for (int i = firstSection(lines); i <= lines.size(); i++) {
            if (i == lines.size() || lines.get(i).startsWith("-- ")) {
                CrashStack.Owner o = CrashStack.framesOwner(frames, known, false);
                if (o != null) {
                    return o;
                }
                frames.clear();
                suppressed = false;
                continue;
            }
            if (lines.get(i).strip().startsWith("Suppressed:")) {
                suppressed = true;
            }
            CrashStack.Frame f = suppressed ? null : CrashStack.frameOfLine(lines.get(i));
            if (f != null) {
                frames.add(f);
            }
        }
        return null;
    }

    private static boolean isValidModId(String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        String lower = id.toLowerCase(Locale.ROOT);
        return !lower.contains("<no mod")
                && !lower.equals("java.lang.error")
                && !lower.equals("error")
                && !lower.equals("null");
    }

    private static JsonArray extractStackFrames(String text, List<String> knownModIds) {
        Set<String> modSet = new HashSet<>();
        if (knownModIds != null) {
            knownModIds.forEach(id -> modSet.add(id.toLowerCase(Locale.ROOT)));
        }
        JsonArray arr = new JsonArray();
        List<JsonObject> guessed = new ArrayList<>();
        boolean transformerNamed = false;
        // Frames of other threads in a thread dump are not the stalled tick, so they never name a mod.
        for (String line : reportPart(serverThreadView(text)).split("\\R")) {
            // A frame line starts with a tab, so match it before any leading strip.
            Matcher m = STACK_FRAME.matcher(line.stripTrailing());
            if (!m.find()) {
                continue;
            }
            String frame = m.group(1);
            Matcher xf = TRANSFORMER_MOD.matcher(line);
            String transformerId = null;
            if (xf.find()) {
                transformerId = xf.group(1).toLowerCase(Locale.ROOT);
            }
            String classPart = FramePackages.classPart(frame);
            if (FramePackages.isFramework(classPart)) {
                continue;
            }
            if (transformerId == null && !looksModRelated(classPart, modSet)) {
                continue;
            }
            JsonObject row = new JsonObject();
            row.addProperty("method", frame);
            row.addProperty("source", m.group(2));
            boolean fromTransformer = transformerId != null && !VANILLA_TRANSFORMER_IDS.contains(transformerId);
            String modId = fromTransformer ? transformerId : guessModId(classPart, modSet);
            if (modId != null && isValidModId(modId) && !VANILLA_TRANSFORMER_IDS.contains(modId)) {
                row.addProperty("mod_id", modId);
                if (fromTransformer) {
                    transformerNamed = true;
                } else {
                    guessed.add(row);
                }
            }
            arr.add(row);
            if (arr.size() >= MAX_FRAMES) {
                break;
            }
        }
        dropLibraryGuesses(guessed, transformerNamed);
        return arr;
    }

    private static final class LibraryHolder {
        static final Set<String> MODS = joined();

        private static Set<String> joined() {
            java.util.HashSet<String> out = new java.util.HashSet<>(LimitResolver.bookOnly(RulebookService.builtinBook())
                    .list("list.mods.library"));
            for (String name : new String[]{"list.mods.server_library", "list.mods.frame_library"}) {
                var book = RulebookService.builtinBook().lists().get(name);
                if (book != null) {
                    out.addAll(book);
                }
            }
            return Set.copyOf(out);
        }
    }

    /**
     * A library mod named only by package guess loses to any other mod named in the same stack, including a
     * mod named by a transformer id. When it is the only candidate it stays, so a crash inside the library's
     * own code still names it.
     */
    private static void dropLibraryGuesses(List<JsonObject> guessed, boolean transformerNamed) {
        Set<String> library = LibraryHolder.MODS;
        boolean otherMod = transformerNamed;
        for (JsonObject row : guessed) {
            if (otherMod) {
                break;
            }
            if (!library.contains(row.get("mod_id").getAsString())) {
                otherMod = true;
                break;
            }
        }
        if (!otherMod) {
            return;
        }
        for (JsonObject row : guessed) {
            if (library.contains(row.get("mod_id").getAsString())) {
                row.remove("mod_id");
            }
        }
    }

    private static boolean looksModRelated(String frame, Set<String> knownModIds) {
        // Fallback after FramePackages: an empty framework list must still skip the platform packages.
        if (frame.startsWith("net.minecraft.") || frame.startsWith("net.neoforged.")
                || frame.startsWith("java.") || frame.startsWith("sun.")) {
            return false;
        }
        String pkg = frame.contains(".") ? frame.substring(0, frame.indexOf('.')) : frame;
        if (knownModIds.contains(pkg.toLowerCase(Locale.ROOT))) {
            return true;
        }
        return !frame.startsWith("net.minecraft") && frame.contains(".");
    }

    /**
     * The one installed mod a frame location (package, class, method) points at, or null. The rules live in
     * {@link ModResolver}. A crash report keeps today's library rule: when a library id is the only installed id in the
     * frame, the library is the guess, and a namespace hint never replaces it.
     */
    public static String guessModId(String frame, Set<String> knownModIds) {
        if (frame == null) {
            return null;
        }
        ModResolver resolver = ModResolver.builtin();
        String library = libraryOnlyGuess(resolver, frame, knownModIds);
        if (library != null) {
            return library;
        }
        // The resolver reads a frame with a bracket as "class.method(", so the class name is never a candidate.
        return resolver.resolveFrame(frame + "(", knownModIds);
    }

    /**
     * A library mod that is the only installed id in the vendor or name segment of a frame. Crash report files keep
     * naming it, so a crash inside the library's own code still points at it. Any installed non-library id in
     * segments 1 to 3, or a second library id, makes the answer none here, and the resolver decides. Log frames never
     * name a library.
     */
    private static String libraryOnlyGuess(ModResolver resolver, String frame, Set<String> knownModIds) {
        if (knownModIds == null || knownModIds.isEmpty()) {
            return null;
        }
        // Same window as the resolver: segments 1 to 3, never the class name, up to a stop word.
        java.util.List<String> words = resolver.candidateSegments(frame + "(");
        String library = null;
        for (int i = 0; i < words.size(); i++) {
            String segment = words.get(i);
            if (!knownModIds.contains(segment)) {
                continue;
            }
            if (!LibraryHolder.MODS.contains(segment) || i == 2) {
                return null;
            }
            if (library != null && !library.equals(segment)) {
                return null;
            }
            library = segment;
        }
        return library;
    }

    private static String truncate(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }
}
