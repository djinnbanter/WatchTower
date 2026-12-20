package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.analyze.CrashNarrator;
import dev.mcstatus.watchtower.core.collect.mods.InstalledModIds;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.status.CrashReviewProjection;
import dev.mcstatus.watchtower.core.util.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Lightweight crash-reports filesystem scan using mtime/fingerprint index in state.
 * When enrich is on, changed crashes get light classify + CrashNarrator Fix fields (Z4).
 *
 * <p>Background polls use a narrate budget and must keep catching up historical folders.
 * Files missing a fingerprint ledger entry are preferred so older crashes are not starved
 * behind newest-first ordering. Weak {@code unknown} heads without a label/exception are stamped with a
 * weak mark: they are read once more, but sort behind files that still wait, so they never hold the
 * budget; manual Scan force-reenriches everything.
 */
public final class CrashMtimeScanner {

    /** Max unreviewed crashes to narrate on first empty fingerprint ledger (boot seed). */
    public static final int BOOT_SEED_UNREVIEWED_MAX = 25;

    /** Per-poll classify/narrate budget when not force-reenrichesing (historical catch-up). */
    public static final int BACKGROUND_NARRATE_BUDGET = 20;

    /**
     * Version of what a parsed head holds. It is written into the fingerprint ledger value, so a row an
     * older jar scanned is read once more after an upgrade. Bumped in R66 (rule_summary and ticking), in LL4 task 10
     * (the mod comes from the crash report parser), and to 6 for live stack_frames, mod_file, and watchdog_tick_ms.
     */
    static final int HEAD_FORMAT = 6;

    /** Stands in for a blank rulebook version, so the stamp always has a book part. */
    private static final String NO_BOOK_VERSION = "-";

    /** Test seam: a fixed book version in place of the live rulebook. Null uses the live one. */
    private static volatile String bookVersionOverride;

    /** Test seam: supplies the book version in place of the live rulebook (counts how often a scan asks). */
    private static volatile java.util.function.Supplier<String> bookVersionSupplier;

    /** Marks a ledger value whose head came back weak: the file was read, but nothing worth keeping came out. */
    static final String WEAK_MARK = "|weak";

    /** Test seam: every freshly parsed head counts as weak. */
    private static volatile boolean forceWeakHeads;

    /** The version of the rulebook that is live now, or {@code -} when it has none. */
    static String bookVersion() {
        String version = bookVersionOverride;
        java.util.function.Supplier<String> supplier = bookVersionSupplier;
        if (version == null && supplier != null) {
            version = supplier.get();
        }
        if (version == null) {
            version = RulebookHolder.current().current().version();
        }
        return version == null || version.isBlank() ? NO_BOOK_VERSION : version;
    }

    static void setBookVersionForTest(String version) {
        bookVersionOverride = version;
    }

    static void setBookVersionSupplierForTest(java.util.function.Supplier<String> supplier) {
        bookVersionSupplier = supplier;
    }

    static void forceWeakHeadsForTest(boolean on) {
        forceWeakHeads = on;
    }

    /**
     * The ledger value for a file: its fingerprint, the head format that was parsed and the rulebook version that
     * read it. A new rulebook therefore makes every ledgered crash read again, a few at a time.
     */
    static String ledgerStamp(String fingerprint) {
        return ledgerStamp(fingerprint, bookVersion());
    }

    static String ledgerStamp(String fingerprint, String book) {
        return fingerprint + "|h" + HEAD_FORMAT + "|b" + book;
    }

    public record CrashEntry(
            String file,
            long mtime,
            long size,
            String displayLabel,
            boolean newOrUpdated,
            String failureKind,
            String primaryModId,
            String stallModId,
            String exception,
            String plainEnglish,
            String likelyCause,
            String confidence,
            JsonArray fixHints,
            Boolean manualReview,
            String fingerprint,
            String ruleId,
            String ruleSummary,
            JsonObject ticking,
            String suspectModId,
            String ownerRead,
            JsonArray stackFrames,
            String modFile,
            Integer watchdogTickMs
    ) {
        /** {@link #ownerRead}: the whole file was read in this scan, so a row with no mod has none. */
        public static final String OWNER_WHOLE = "whole";
        /** {@link #ownerRead}: only the head was read in this scan, so the mod may be named below it. */
        public static final String OWNER_CUT = "cut";

        /** Entry without live parser extras (stack_frames, mod_file, watchdog_tick_ms). */
        public CrashEntry(String file, long mtime, long size, String displayLabel, boolean newOrUpdated,
                          String failureKind, String primaryModId, String stallModId, String exception,
                          String plainEnglish, String likelyCause, String confidence, JsonArray fixHints,
                          Boolean manualReview, String fingerprint, String ruleId, String ruleSummary,
                          JsonObject ticking, String suspectModId, String ownerRead) {
            this(file, mtime, size, displayLabel, newOrUpdated, failureKind, primaryModId, stallModId, exception,
                    plainEnglish, likelyCause, confidence, fixHints, manualReview, fingerprint, ruleId,
                    ruleSummary, ticking, suspectModId, ownerRead, null, null, null);
        }

        public void writeLiveExtras(JsonObject row) {
            if (modFile != null && !modFile.isBlank()) { row.addProperty("mod_file", modFile); }
            if (stackFrames != null && !stackFrames.isEmpty()) { row.add("stack_frames", stackFrames.deepCopy()); }
            if (watchdogTickMs != null && watchdogTickMs > 0) { row.addProperty("watchdog_tick_ms", watchdogTickMs); }
        }

        /** Entry that was not read in this scan. */
        public CrashEntry(String file, long mtime, long size, String displayLabel, boolean newOrUpdated,
                          String failureKind, String primaryModId, String stallModId, String exception,
                          String plainEnglish, String likelyCause, String confidence, JsonArray fixHints,
                          Boolean manualReview, String fingerprint, String ruleId, String ruleSummary,
                          JsonObject ticking, String suspectModId) {
            this(file, mtime, size, displayLabel, newOrUpdated, failureKind, primaryModId, stallModId, exception,
                    plainEnglish, likelyCause, confidence, fixHints, manualReview, fingerprint, ruleId,
                    ruleSummary, ticking, suspectModId, null, null, null, null);
        }

        /** Entry without a suspect mod (callers that only know the primary mod). */
        public CrashEntry(String file, long mtime, long size, String displayLabel, boolean newOrUpdated,
                          String failureKind, String primaryModId, String stallModId, String exception,
                          String plainEnglish, String likelyCause, String confidence, JsonArray fixHints,
                          Boolean manualReview, String fingerprint, String ruleId, String ruleSummary,
                          JsonObject ticking) {
            this(file, mtime, size, displayLabel, newOrUpdated, failureKind, primaryModId, stallModId, exception,
                    plainEnglish, likelyCause, confidence, fixHints, manualReview, fingerprint, ruleId,
                    ruleSummary, ticking, null);
        }

        /** Entry without the rule's sentence or the ticking object (callers that never ran the rules on the text). */
        public CrashEntry(String file, long mtime, long size, String displayLabel, boolean newOrUpdated,
                          String failureKind, String primaryModId, String stallModId, String exception,
                          String plainEnglish, String likelyCause, String confidence, JsonArray fixHints,
                          Boolean manualReview, String fingerprint, String ruleId) {
            this(file, mtime, size, displayLabel, newOrUpdated, failureKind, primaryModId, stallModId, exception,
                    plainEnglish, likelyCause, confidence, fixHints, manualReview, fingerprint, ruleId, null, null, null);
        }

        /** Entry without a rule id (callers that never ran the kind rules). */
        public CrashEntry(String file, long mtime, long size, String displayLabel, boolean newOrUpdated,
                          String failureKind, String primaryModId, String stallModId, String exception,
                          String plainEnglish, String likelyCause, String confidence, JsonArray fixHints,
                          Boolean manualReview, String fingerprint) {
            this(file, mtime, size, displayLabel, newOrUpdated, failureKind, primaryModId, stallModId, exception,
                    plainEnglish, likelyCause, confidence, fixHints, manualReview, fingerprint, null);
        }
    }

    public record ScanResult(
            Instant scannedAt,
            int newCount,
            int unreviewed,
            List<CrashEntry> entries,
            Map<String, Long> updatedIndex,
            Map<String, String> updatedFingerprints
    ) {
        public ScanResult(
                Instant scannedAt,
                int newCount,
                int unreviewed,
                List<CrashEntry> entries,
                Map<String, Long> updatedIndex) {
            this(scannedAt, newCount, unreviewed, entries, updatedIndex, Map.of());
        }
    }

    static final int PARSE_HEAD_BYTES = 32_768;
    private static volatile int lastHeadBytesRead;

    /** Bytes the most recent head parse read from disk (test seam). */
    static int lastHeadBytesRead() {
        return lastHeadBytesRead;
    }

    /** Fresh head parses allowed in one reconcile pass; the rest are listed unparsed and retried next pass. */
    static final int RECONCILE_PARSE_BUDGET = 200;
    private static final int HEAD_CACHE_MAX = 1024;

    /** Parsed heads by fingerprint (name, mtime, size), so unchanged old files are parsed once. */
    private static final Map<String, ParsedHead> HEAD_CACHE = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, ParsedHead> eldest) {
                    return size() > HEAD_CACHE_MAX;
                }
            });
    private static final java.util.concurrent.atomic.AtomicLong HEAD_PARSES =
            new java.util.concurrent.atomic.AtomicLong();

    /** Number of crash heads actually parsed since start (test seam). */
    static long headParseCount() {
        return HEAD_PARSES.get();
    }

    static void clearHeadCache() {
        HEAD_CACHE.clear();
    }
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private CrashMtimeScanner() {
    }

    public static ScanResult scan(String serverDir, Path statePath) throws IOException {
        return scan(serverDir, statePath, true, false);
    }

    /**
     * @param enrichHeads when false, skip classify/narrate of crash heads (kill-switch
     *                    {@code CRASH_ENRICH_ON_MTIME=false}); still indexes mtimes/unreviewed.
     */
    public static ScanResult scan(String serverDir, Path statePath, boolean enrichHeads) throws IOException {
        return scan(serverDir, statePath, enrichHeads, false);
    }

    /**
     * @param forceReenrich when true (manual dashboard Scan), re-classify every crash head even if
     *                      the fingerprint is unchanged — used to refresh labels after a jar upgrade.
     */
    public static ScanResult scan(
            String serverDir, Path statePath, boolean enrichHeads, boolean forceReenrich) throws IOException {
        Path crashDir = Path.of(serverDir, "crash-reports");
        Map<String, Long> priorIndex = StateManager.getCrashMtimeIndex(statePath);
        Map<String, String> priorFp = StateManager.getCrashFingerprintIndex(statePath);
        Map<String, Long> updatedIndex = new HashMap<>(priorIndex);
        Map<String, String> updatedFp = new HashMap<>(priorFp);
        JsonObject acks = StateManager.getAcknowledgedCrashes(statePath);

        List<CrashEntry> entries = new ArrayList<>();
        int newCount = 0;
        boolean emptyFpLedger = priorFp.isEmpty();
        // One book version for the whole pass: an OTA swap in the middle must not give two stamps in one scan.
        String book = bookVersion();
        String currentTail = "|b" + book;

        if (Files.isDirectory(crashDir)) {
            List<Path> files;
            try (Stream<Path> stream = Files.list(crashDir)) {
                files = stream
                        .filter(p -> p.getFileName().toString().endsWith(".txt"))
                        .sorted(Comparator
                                // Prefer crashes not yet in the fingerprint ledger so historical
                                // folders catch up instead of always spending budget on newest files. Then the
                                // ones still on an old book; files that came back weak or already carry this
                                // book's stamp go last, so they never hold the budget while others wait.
                                .comparingInt((Path p) -> {
                                    String stamp = priorFp.get(p.getFileName().toString());
                                    if (stamp == null) {
                                        return 0;
                                    }
                                    return stamp.endsWith(WEAK_MARK) || stamp.endsWith(currentTail) ? 2 : 1;
                                })
                                .thenComparing(Comparator.comparingLong(CrashMtimeScanner::mtimeSec).reversed()))
                        .toList();
            }

            int bootSeedLeft = emptyFpLedger ? BOOT_SEED_UNREVIEWED_MAX : 0;
            // Manual Scan re-classifies the whole folder; background polls stay budgeted.
            int narrateBudget = forceReenrich
                    ? Math.max(files.size(), 1)
                    : BACKGROUND_NARRATE_BUDGET;

            for (Path p : files) {
                String file = p.getFileName().toString();
                long mtime = mtimeSec(p);
                long size;
                try {
                    size = Files.size(p);
                } catch (IOException e) {
                    size = 0;
                }
                String fp = fingerprint(file, mtime, size);
                String stamp = ledgerStamp(fp, book);
                Long prior = priorIndex.get(file);
                String priorFinger = priorFp.get(file);
                boolean fpChanged = priorFinger == null || !priorFinger.equals(stamp);
                boolean mtimeChanged = prior == null || prior != mtime;
                boolean changed = mtimeChanged || fpChanged;
                if (mtimeChanged) {
                    newCount++;
                }
                boolean unacked = !CrashReviewProjection.reviewed(acks, file);
                boolean bootSeed = enrichHeads && !forceReenrich && bootSeedLeft > 0 && unacked && priorFinger == null;
                if (bootSeed) {
                    bootSeedLeft--;
                }
                boolean shouldNarrate = enrichHeads
                        && (forceReenrich || fpChanged || bootSeed)
                        && narrateBudget > 0;
                ParsedHead head = ParsedHead.empty();
                if (shouldNarrate) {
                    head = parseCrashHead(p, serverDir);
                    narrateBudget--;
                }
                // A crash that was read before and comes back weak under a new book keeps its old label: the entry
                // goes out blank, which the ops merge reads as "unchanged", and the stamp is written so the next
                // poll does not read it again.
                // Only when the file itself is the one that was read before: a rewritten crash file (new mtime or
                // size) keeps its new content even when the head is weak.
                boolean sameFile = priorFinger != null && priorFinger.startsWith(fp + "|");
                boolean weak = shouldNarrate && !headWorthRemembering(head);
                boolean weakReread = weak && sameFile && !forceReenrich;
                if (weakReread) {
                    head = ParsedHead.empty();
                }
                entries.add(new CrashEntry(
                        file, mtime, size, head.displayLabel(), changed,
                        head.failureKind(), head.primaryModId(), head.stallModId(), head.exception(),
                        head.plainEnglish(), head.likelyCause(), head.confidence(),
                        head.fixHints(), head.manualReview(), fp, head.ruleId(), head.ruleSummary(), head.ticking(),
                        head.suspectModId(), head.ownerRead(),
                        head.stackFrames(), head.modFile(), head.watchdogTickMs()));
                updatedIndex.put(file, mtime);
                // Progress the ledger only for useful heads. Pure "unknown" with no label/exception
                // must not stamp the FP — otherwise historical crashes stick as Unknown until
                // Tools → Scan now (force reenrich).
                if (weakReread || (shouldNarrate && !weak)) {
                    updatedFp.put(file, stamp);
                } else if (weak) {
                    // Read, but nothing worth keeping: marked so it sorts behind the files still waiting.
                    updatedFp.put(file, stamp + WEAK_MARK);
                } else if (priorFinger != null) {
                    updatedFp.put(file, priorFinger);
                }
            }
        }

        List<String> entryFiles = new ArrayList<>(entries.size());
        for (CrashEntry entry : entries) {
            entryFiles.add(entry.file());
        }
        int unreviewed = CrashReviewProjection.unreviewedFiles(entryFiles, acks);

        Instant scannedAt = Instant.now();
        return new ScanResult(scannedAt, newCount, unreviewed, entries, updatedIndex, updatedFp);
    }

    /**
     * Full index refresh for report reconcile — parses display labels for all files in window, plus any
     * older file that is still unreviewed.
     */
    public static ScanResult scanForReconcile(String serverDir, Path statePath, double cutoffEpochSec) throws IOException {
        Path crashDir = Path.of(serverDir, "crash-reports");
        Map<String, Long> updatedIndex = new HashMap<>();
        Map<String, String> updatedFp = new HashMap<>();
        JsonObject acks = StateManager.getAcknowledgedCrashes(statePath);

        List<CrashEntry> entries = new ArrayList<>();

        if (Files.isDirectory(crashDir)) {
            List<Path> files;
            try (Stream<Path> stream = Files.list(crashDir)) {
                files = stream
                        .filter(p -> p.getFileName().toString().endsWith(".txt"))
                        .sorted(Comparator.comparingLong(CrashMtimeScanner::mtimeSec).reversed())
                        .toList();
            }

            int parseBudget = RECONCILE_PARSE_BUDGET;
            for (Path p : files) {
                long mtime = mtimeSec(p);
                String file = p.getFileName().toString();
                // Old files drop out of the window only once someone has reviewed them. An unreviewed
                // crash keeps counting however old it is, same as the routine scan.
                if (mtime < cutoffEpochSec && CrashReviewProjection.reviewed(acks, file)) {
                    continue;
                }
                long size;
                try {
                    size = Files.size(p);
                } catch (IOException e) {
                    size = 0;
                }
                String fp = fingerprint(file, mtime, size);
                String cacheKey = ledgerStamp(fp);
                ParsedHead head = HEAD_CACHE.get(cacheKey);
                boolean parsed = head != null;
                if (head == null) {
                    if (parseBudget > 0) {
                        parseBudget--;
                        head = parseCrashHead(p, serverDir);
                        HEAD_CACHE.put(cacheKey, head);
                        parsed = true;
                    } else {
                        // Over budget: the crash still counts, its label waits for the next pass.
                        head = ParsedHead.empty();
                    }
                }
                entries.add(new CrashEntry(
                        file, mtime, size, head.displayLabel(), false,
                        head.failureKind(), head.primaryModId(), head.stallModId(), head.exception(),
                        head.plainEnglish(), head.likelyCause(), head.confidence(),
                        head.fixHints(), head.manualReview(), fp, head.ruleId(), head.ruleSummary(), head.ticking(),
                        head.suspectModId(), head.ownerRead(),
                        head.stackFrames(), head.modFile(), head.watchdogTickMs()));
                updatedIndex.put(file, mtime);
                if (parsed) {
                    updatedFp.put(file, ledgerStamp(fp));
                }
            }
        }

        List<String> entryFiles = new ArrayList<>(entries.size());
        for (CrashEntry entry : entries) {
            entryFiles.add(entry.file());
        }
        int unreviewed = CrashReviewProjection.unreviewedFiles(entryFiles, acks);

        return new ScanResult(Instant.now(), 0, unreviewed, entries, updatedIndex, updatedFp);
    }

    public static String fingerprint(String file, long mtime, long size) {
        return bareKey(file) + "|" + mtime + "|" + size;
    }

    private record ParsedHead(
            String displayLabel,
            String failureKind,
            String primaryModId,
            String stallModId,
            String exception,
            String plainEnglish,
            String likelyCause,
            String confidence,
            JsonArray fixHints,
            Boolean manualReview,
            String ruleId,
            String ruleSummary,
            JsonObject ticking,
            String suspectModId,
            String ownerRead,
            JsonArray stackFrames,
            String modFile,
            Integer watchdogTickMs
    ) {
        static ParsedHead empty() {
            return new ParsedHead("", null, null, null, null, null, null, null, null, null, null, null, null, null,
                    null, null, null, null);
        }
    }

    private static ParsedHead parseCrashHead(Path crashFile, String serverDir) {
        try {
            return parseHeadBody(crashFile, serverDir).head();
        } catch (IOException ignored) {
            return ParsedHead.empty();
        }
    }

    private record HeadParse(ParsedHead head, JsonObject crashObj) {}

    /** The shared body of {@link #parseCrashHead} and {@link #headRow}: one head read, one classification, one narrative. */
    private static HeadParse parseHeadBody(Path crashFile, String serverDir) throws IOException {
        {
            HEAD_PARSES.incrementAndGet();
            CrashReportScanner.Head head = CrashReportScanner.readHead(crashFile, PARSE_HEAD_BYTES);
            lastHeadBytesRead = head.bytes();
            String text = head.text();
            CrashDetails details = CrashReportScanner.detailsOf(text);
            String label = CrashReportScanner.parseCrashSummary(CrashReportParser.ownPart(text));
            if (label.isBlank()) {
                label = details.displayLabel();
            }
            if (label.isBlank()) {
                label = details.summary();
            }
            // The same fields, the same owner and the same checks as the report row: the parser decides the mod here too.
            JsonObject crashObj = new JsonObject();
            crashObj.addProperty("file", crashFile.getFileName().toString());
            CrashReportScanner.addReportFields(crashObj, text, InstalledModIds.forServer(serverDir), head.cut());
            if (!crashObj.has("summary") && label != null && !label.isBlank()) {
                crashObj.addProperty("summary", label);
            }
            JsonArray mods = InstalledModIds.rowsForServer(serverDir);
            CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(
                    mods, MixinConfigIndex.fromMods(mods), false);
            CrashClassifier.Classified classified = CrashClassifier.classifyLive(crashObj, ctx);
            CrashClassifier.Classification classification = classified.classification();
            CrashNarrator.Narrative narrative = CrashNarrator.narrate(crashObj, mods, ctx, classification);

            String ruleId = rowRuleId(classified);
            String resolvedPrimary = classification.primaryModId() != null
                    ? classification.primaryModId() : Json.str(crashObj, "primary_mod_id", null);
            JsonArray stackFrames = (!head.cut() || (resolvedPrimary != null && !resolvedPrimary.isBlank()))
                    && crashObj.has("stack_frames") && crashObj.get("stack_frames").isJsonArray()
                    && !crashObj.getAsJsonArray("stack_frames").isEmpty()
                    ? crashObj.getAsJsonArray("stack_frames").deepCopy()
                    : null;
            String modFile = Json.str(crashObj, "mod_file", null);
            if (modFile != null && modFile.isBlank()) {
                modFile = null;
            }
            Integer watchdogTickMs = null;
            if (crashObj.has("watchdog_tick_ms") && crashObj.get("watchdog_tick_ms").isJsonPrimitive()
                    && crashObj.get("watchdog_tick_ms").getAsJsonPrimitive().isNumber()) {
                watchdogTickMs = crashObj.get("watchdog_tick_ms").getAsInt();
            }
            ParsedHead parsed = new ParsedHead(
                    label != null ? label : "",
                    classification.failureKind(),
                    classification.primaryModId() != null ? classification.primaryModId()
                            : Json.str(crashObj, "primary_mod_id", null),
                    classification.stallModId(),
                    details.exception(),
                    narrative.plainEnglish(),
                    narrative.likelyCause(),
                    narrative.confidence(),
                    narrative.fixHints(),
                    narrative.manualReview(),
                    ruleId,
                    // The same picker and the same safe-facts rule as the report path.
                    dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink
                            .ruleSummaryFor(classified.findings(), ruleId),
                    classified.ticking(),
                    classification.suspectModId(),
                    head.cut() ? CrashEntry.OWNER_CUT : CrashEntry.OWNER_WHOLE,
                    stackFrames,
                    modFile,
                    watchdogTickMs);
            return new HeadParse(parsed, crashObj);
        }
    }

    /**
     * The crash row for one crash file, built from its head: the scan's fields plus the narrative, then the fix
     * words and the fix plan. Does not change what {@link #scan} returns.
     */
    public static JsonObject headRow(Path crashFile, String serverDir) throws IOException {
        return headRow(crashFile, serverDir, java.util.Map.of());
    }

    /**
     * As above. {@code familyByKind} is the live rulebook's crash kind to family map (the Crashes tab passes the
     * same one), or empty.
     */
    public static JsonObject headRow(Path crashFile, String serverDir, java.util.Map<String, String> familyByKind)
            throws IOException {
        return headRow(crashFile, serverDir, familyByKind, null);
    }

    /**
     * As above. {@code hostMemorySteps} (from {@code HostMemorySteps}, or null) end the fix plan of a memory crash, so the
     * crash page names the owner's setup.
     */
    public static JsonObject headRow(Path crashFile, String serverDir, java.util.Map<String, String> familyByKind,
                                     java.util.List<String> hostMemorySteps) throws IOException {
        HeadParse hp = parseHeadBody(crashFile, serverDir);
        ParsedHead h = hp.head();
        JsonObject row = hp.crashObj();
        if (!row.has("summary") && h.displayLabel() != null && !h.displayLabel().isBlank()) {
            row.addProperty("summary", h.displayLabel());
        }
        putStr(row, "failure_kind", h.failureKind());
        putStr(row, "plain_english", h.plainEnglish());
        putStr(row, "likely_cause", h.likelyCause());
        putStr(row, "confidence", h.confidence());
        if (h.fixHints() != null) {
            row.add("fix_hints", h.fixHints());
        }
        if (h.manualReview() != null) {
            row.addProperty("manual_review", h.manualReview());
        }
        putStr(row, "rule_id", h.ruleId());
        // The mod fields the tab row carries; the fix plan reads them for the chip and the steps.
        putStr(row, "primary_mod_id", h.primaryModId());
        putStr(row, "suspect_mod_id", h.suspectModId());
        putStr(row, "stall_mod_id", h.stallModId());
        putStr(row, "rule_summary", h.ruleSummary());
        if (h.ticking() != null) {
            row.add("ticking", h.ticking());
        }
        JsonArray mods = InstalledModIds.rowsForServer(serverDir);
        dev.mcstatus.watchtower.core.analyze.CrashFixWords.carryCreateIssue(row);
        dev.mcstatus.watchtower.core.analyze.CrashFixWords.fill(row);
        dev.mcstatus.watchtower.core.analyze.CrashFixPlan.fill(row, mods,
                familyByKind == null ? java.util.Map.of() : familyByKind, hostMemorySteps);
        return row;
    }

    private static void putStr(JsonObject o, String key, String v) {
        if (v != null) {
            o.addProperty(key, v);
        }
    }

    /** The rule id the report row carries too: the rule that set the kind, else the matched crash rule with the highest priority. */
    private static String rowRuleId(CrashClassifier.Classified classified) {
        if (classified.ruleId() != null) {
            return classified.ruleId();
        }
        dev.mcstatus.watchtower.core.rulebook.Finding best = null;
        for (dev.mcstatus.watchtower.core.rulebook.Finding f : classified.findings()) {
            if ("crashes".equals(f.showsOn()) && (best == null || f.priority() > best.priority())) {
                best = f;
            }
        }
        return best == null ? null : best.ruleId();
    }

    /**
     * Whether a narrated head is strong enough to stamp the fingerprint ledger.
     * Blank / {@code unknown}-only results must stay unstamped so later polls retry
     * (otherwise Tools → Scan now is the only way to recover labels).
     */
    static boolean headWorthRemembering(ParsedHead head) {
        if (head == null || forceWeakHeads) {
            return false;
        }
        String kind = head.failureKind();
        boolean strongKind = kind != null && !kind.isBlank() && !"unknown".equalsIgnoreCase(kind);
        boolean hasException = head.exception() != null && !head.exception().isBlank();
        boolean hasLabel = (head.displayLabel() != null && !head.displayLabel().isBlank())
                || (head.plainEnglish() != null && !head.plainEnglish().isBlank());
        return strongKind || hasException || hasLabel;
    }

    private static String bareKey(String crashFile) {
        if (crashFile.startsWith("crash-reports/")) {
            return crashFile.substring("crash-reports/".length());
        }
        return crashFile;
    }

    private static long mtimeSec(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis() / 1000L;
        } catch (IOException e) {
            return 0;
        }
    }

    public static String formatMtimeIso(long epochSec) {
        return ZonedDateTime.ofInstant(Instant.ofEpochSecond(epochSec), ZoneId.systemDefault()).format(ISO);
    }
}
