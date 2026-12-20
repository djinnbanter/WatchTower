package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashDetails;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import dev.mcstatus.watchtower.core.collect.CrashReportScanner;
import dev.mcstatus.watchtower.core.collect.CrashStack;
import dev.mcstatus.watchtower.core.collect.mods.JarClassIndex;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import dev.mcstatus.watchtower.core.collect.mods.ModResolver;
import dev.mcstatus.watchtower.core.rulebook.VersionCompare;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Classifies crash reports into mod / host-resource / loader / unknown buckets with fix hints.
 *
 * <p>Canonical {@code failure_kind} values include 1.0.13 kinds plus 1.0.16 CA parity kinds
 * ({@code mod_load_mixin}, {@code mod_load_mixin_conflict}, …).
 */
public final class CrashClassifier {

    public static final String FK_MOD_RUNTIME = "mod_runtime";
    public static final String FK_MOD_LOAD_DEPENDENCY = "mod_load_dependency";
    public static final String FK_MOD_LOAD_FAILED = "mod_load_failed";
    public static final String FK_MOD_LOAD_SCRIPT = "mod_load_script";
    /** Script text in a mod-load crash: KubeJS, the word script or scripts on its own, or a .js file. Same as the crash rules. */
    private static final Pattern SCRIPTISH = Pattern.compile("kubejs|\\bscripts?\\b|\\.js\\b", Pattern.CASE_INSENSITIVE);
    public static final String FK_MOD_LOAD_MIXIN = "mod_load_mixin";
    public static final String FK_MOD_LOAD_MIXIN_CONFLICT = "mod_load_mixin_conflict";
    public static final String FK_MOD_LOAD_DUPLICATE = "mod_load_duplicate";
    public static final String FK_MOD_LOAD_CONFIG = "mod_load_config";
    public static final String FK_MOD_LOAD_ASSET = "mod_load_asset";
    public static final String FK_MOD_LOAD_WORLDGEN = "mod_load_worldgen";
    public static final String FK_MOD_LOAD_COMPAT = "mod_load_compat";
    public static final String FK_MOD_LOAD_ECOSYSTEM = "mod_load_ecosystem";
    public static final String FK_PLATFORM_MISMATCH = "platform_mismatch";
    public static final String FK_ENV_LOCK = "env_lock";
    public static final String FK_WORLD_NBT_CORRUPT = "world_nbt_corrupt";
    public static final String FK_WATCHDOG = "watchdog";
    public static final String FK_WATCHDOG_FOLLOWUP = "watchdog_followup";
    public static final String FK_WATCHDOG_PREGEN = "watchdog_pregen";
    public static final String FK_HOST_RESOURCE = "host_resource";
    /** External force-kill (OS OOM-killer or panel watchdog) — no Minecraft crash report. */
    public static final String FK_EXTERNAL_KILL = "external_kill";
    public static final String FK_LOADER = "loader";
    public static final String FK_UNKNOWN = "unknown";

    /** Evidence-backed Create runtime subtype (details.create_issue). */
    public static final String CREATE_ISSUE_CONTRAPTION = "contraption_collision";

    private static final Pattern MOD_LOADING = Pattern.compile(
            "Mod\\s+\\(([^)]+)\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern FML_MOD_ID = Pattern.compile(
            "mod id\\s+['\"]?([a-z][\\w-]*)['\"]?", Pattern.CASE_INSENSITIVE);
    private static final Pattern MOD_LOADING_ISSUE_FOR = Pattern.compile(
            "Mod loading issue for:\\s*([a-z0-9][\\w-]*)", Pattern.CASE_INSENSITIVE);
    private static final Pattern MIXIN_INIT_CONFIG = Pattern.compile(
            "MixinInitialisationError:\\s*Error initialising mixin config\\s+(\\S+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MIXIN_JSON_TOKEN = Pattern.compile(
            "\\b(?![\\w.\\-]{0,200}refmap)[\\w.\\-]{1,200}\\.json\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern CLASS_METADATA_MISSING = Pattern.compile(
            "ClassMetadataNotFoundException:\\s*(\\S+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CREATE_MISSING_CLASS = Pattern.compile(
            "(?i)(?:ClassNotFoundException|NoClassDefFoundError):\\s*"
                    + "(?:com[./]simibubi[./]create[./](?!foundation[./]ponder[./]PonderWorld\\b)"
                    + "|com[./]jozufozu[./]flywheel"
                    + "|dev[./]engine_room[./]flywheel"
                    + "|net[./]createmod)");
    /** Create or Railways code named in the crash: a class or a frame. A mod list line is not enough. */
    private static final Pattern CREATE_OR_RAILWAYS_CODE = Pattern.compile(
            "(?i)com[./]simibubi[./]create[./]|com[./]railwayteam[./]");
    private static final Pattern EPICFIGHT_MISSING = Pattern.compile(
            "(?i)(?:ClassNotFoundException|NoClassDefFoundError):\\s*yesman[./]epicfight");
    private static final Pattern AZURELIB_MISSING = Pattern.compile(
            "(?i)(?:ClassNotFoundException|NoClassDefFoundError):\\s*mod[./]azure[./]azurelib");
    private static final Pattern UNSUPPORTED_CLASS_VERSION = Pattern.compile(
            "java\\.lang\\.UnsupportedClassVersionError:\\s*([\\w$/]+) has been compiled by a more recent "
                    + "version of the Java Runtime \\(class file version (\\d+)(?:\\.\\d+)?\\), "
                    + "this version of the Java Runtime only recognizes class file versions up to (\\d+)",
            Pattern.CASE_INSENSITIVE);
    /** The loader's class reader (ASM) met a class newer than Java 21 (major 65); 65 itself is not a version problem. */
    private static final Pattern ASM_MAJOR_VERSION = Pattern.compile("Unsupported class file major version (6[6-9]|7\\d)\\b");
    /** The module loader read a class file newer than the running Java (major 65 and up). */
    private static final Pattern MODULE_DESCRIPTOR_VERSION = Pattern.compile(
            "InvalidModuleDescriptorException:\\s*Unsupported major\\.minor version ((?:6[5-9]|7\\d))\\.\\d", Pattern.CASE_INSENSITIVE);
    /** The loader refused to start on an older Java. */
    private static final Pattern REQUIRES_NEWER_JAVA = Pattern.compile("Current Java is (\\d+) but we require at least (\\d+)");
    private static final Pattern ENV_LOCK = Pattern.compile(
            "java\\.nio\\.file\\.FileSystemException:\\s*(.+?):\\s*"
                    + "The process cannot access the file because it is being used by another process",
            Pattern.CASE_INSENSITIVE);
    /** The Linux and vanilla text of a locked world folder: the path starts after "Exception: ". */
    private static final Pattern ENV_LOCK_SESSION = Pattern.compile(
            "Exception(?:WorldConflict)?:\\s+(?![^\\n]*?Exception(?:WorldConflict)?:\\s)(\\S[^\\n]*?session\\.lock):\\s*already locked", Pattern.CASE_INSENSITIVE);
    /** Create contraption/collision stack or exception evidence (crash reports). */
    private static final Pattern CREATE_CONTRAPTION_EVIDENCE = Pattern.compile(
            "ContraptionCollision|ControlledContraptionEntity|ContinuousOBBCollider|mf\\.axis"
                    + "|(?i)(?:create.*(?:contraption|collision)|(?:contraption|collision).*create)");
    /** The Create collider null-axis message: the JDK quotes the field, older reports may not. */
    private static final Pattern CREATE_NULL_AXIS = Pattern.compile("mf\\.axis\"?\\s+is null");
    private static final Pattern EXCEPTION_CLASS = Pattern.compile(
            "\\b((?:java|javax|sun|jdk)\\.[\\w.$]+(?:Error|Exception))\\b");
    private static final Pattern CREATE_HOT_FRAME = Pattern.compile(
            "TRANSFORMER/create@[^/\\s]+/(com\\.simibubi\\.create\\.[\\w.$]+)\\.(\\w+)\\(",
            Pattern.CASE_INSENSITIVE);

    /** Fixed order, the same as the DR classifier: when a crash names two map mods the earlier one wins. */
    private static final List<String> PREGEN_STALL_MODS = List.of(
            "squaremap", "bluemap", "chunky", "dynmap", "journeymap", "distanthorizons");
    private static final Set<String> PLACEHOLDER_MOD_IDS = Set.of(
            "<no mod information provided>",
            "no mod information provided",
            "java.lang.error",
            "error",
            "null",
            "unknown");
    private static final Set<String> VANILLA_IDS = Set.of(
            "minecraft", "neoforge", "forge", "fabricloader", "java", "mc-bootstrap");
    private static final Set<String> JAR_SUFFIX_TAGS = Set.of(
            "neoforge", "forge", "fabric", "quilt", "mc", "server", "universal", "all");
    private static final Pattern REQUIRES_OR_ABOVE = Pattern.compile(
            // A version that opens with a bracket is a range, and "a range or newer" is wrong, so it is not read.
            // The loader writes a range as "1.0 or above", "1.0 or above, and below 2.0" or "1.0 or above, and 2.0 or below".
            "Mod\\s+(\\w+)\\s+requires\\s+(\\w+)\\s+([^\\s(\\[]\\S*?)\\s+or above"
                    + "(?:,\\s+and\\s+(?:below\\s+([^\\s,]+)|([^\\s,]+)\\s+or\\s+below))?", Pattern.CASE_INSENSITIVE);
    /** Every form the loader writes, read or not. A form that is not read is quoted, and no version advice is given. */
    private static final Pattern REQUIREMENT = Pattern.compile("Mod\\s+\\w+\\s+(?:requires|only supports)\\s+\\w+\\s+"
            + "(?:any\\b|between\\s|above\\s|below\\s|[^\\s(\\[]\\S*\\s+or\\s+(?:above|below)\\b|\\d\\S*[ \\t]*(?:[\\r\\n]|$))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CURRENTLY = Pattern.compile("\\bCurrently,\\s+(\\w+)\\s+is\\s[^\\r\\n]{1,300}",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MORE_RANGE = Pattern.compile(
            "^,\\s+(?:and\\b|above\\b|below\\b|between\\b|\\S+\\s+or\\s+(?:above|below)\\b)", Pattern.CASE_INSENSITIVE);

    /** One need the log states: the mod, what it needs, and the version range (an upper end may be missing). */
    private record Need(String mod, String dep, String version, String below, String upTo) {
        boolean bounded() {
            return below != null || upTo != null;
        }

        /** "1.0 or newer", with the upper end when the log states one. */
        String range() {
            if (below != null) {
                return RulebookText.say("text.crash.range.below", RulebookText.values("version", version, "below", below));
            }
            if (upTo != null) {
                return RulebookText.say("text.crash.range.up_to", RulebookText.values("version", version, "up_to", upTo));
            }
            return RulebookText.say("text.crash.range.lower", RulebookText.values("version", version));
        }

        boolean sameRange(Need o) {
            return version.equals(o.version) && java.util.Objects.equals(below, o.below) && java.util.Objects.equals(upTo, o.upTo);
        }
    }

    private static String noTail(String version) {
        return version == null ? null : version.replaceAll("[.,;]+$", "");
    }

    /**
     * A line with a range that is not read, with the line that says what the server has of that dependency. A report row
     * holds the messages first and those lines after them, so the line is looked for in the whole text.
     */
    private record Unread(String mod, String dep, boolean needed, List<String> lines) {
    }

    /** What the log says mods need: the pairs that are read, and the lines with a range that is not read. */
    private static void readNeeds(String text, Set<Need> pairs, List<Unread> unread) {
        Matcher req = REQUIRES_OR_ABOVE.matcher(text);
        java.util.Map<String, String> has = new java.util.HashMap<>();
        Matcher c = CURRENTLY.matcher(text);
        while (c.find()) {
            has.putIfAbsent(c.group(1).toLowerCase(Locale.ROOT), c.group().strip());
        }
        Matcher m = REQUIREMENT.matcher(text);
        while (m.find()) {
            req.region(m.start(), text.length());
            if (req.lookingAt() && !MORE_RANGE.matcher(text.substring(req.end(), Math.min(text.length(), req.end() + 120))).find()) {
                pairs.add(new Need(req.group(1).toLowerCase(Locale.ROOT), req.group(2).toLowerCase(Locale.ROOT),
                        noTail(req.group(3)), noTail(req.group(4)), noTail(req.group(5))));
                continue;
            }
            String[] two = text.substring(m.start(), Math.min(text.length(), m.start() + 600)).split("\\r?\\n", 2);
            Matcher ids = REQUIREMENT_IDS.matcher(m.group());
            if (!ids.find()) {
                continue;
            }
            List<String> lines = new ArrayList<>(List.of(two[0].strip()));
            String now = has.get(ids.group(3).toLowerCase(Locale.ROOT));
            if (now != null) {
                lines.add(now);
            }
            unread.add(new Unread(ids.group(1).toLowerCase(Locale.ROOT), ids.group(3).toLowerCase(Locale.ROOT),
                    "requires".equalsIgnoreCase(ids.group(2)), lines));
        }
    }

    private static final Pattern REQUIREMENT_IDS = Pattern.compile("^Mod\\s+(\\w+)\\s+(requires|only supports)\\s+(\\w+)",
            Pattern.CASE_INSENSITIVE);

    /**
     * A range that is not read: the loader's own lines are quoted, and no version is advised. With pairs that are read,
     * their answer stands and the lines are added to it.
     */
    private static Classification quotedRequirements(List<Unread> unread, String text, ClassifyContext ctx, Classification base) {
        java.util.LinkedHashSet<String> lines = new java.util.LinkedHashSet<>();
        java.util.LinkedHashMap<String, List<String>> requirers = new java.util.LinkedHashMap<>();
        for (Unread u : unread) {
            lines.addAll(u.lines());
            addOnce(requirers.computeIfAbsent(u.mod(), k -> new ArrayList<>()), u.dep());
        }
        java.util.LinkedHashSet<String> hints = new java.util.LinkedHashSet<>();
        if (base == null) {
            hints.add(hint("backup_first"));
        } else {
            base.fixHints().forEach(h -> hints.add(h.getAsString()));
        }
        List<String> change = new ArrayList<>();
        List<String> putBack = new ArrayList<>();
        List<String> platform = new ArrayList<>();
        boolean left = false;
        for (var entry : requirers.entrySet()) {
            String mod = entry.getKey();
            String clientDep = entry.getValue().stream().filter(ModListGate::isBuiltinClientOnly).findFirst().orElse(null);
            if (clientDep != null || ModListGate.isBuiltinClientOnly(mod) || scoredClientOnly(ctx, mod)) {
                hints.add(clientDep != null ? hint("client_only_dependency", "mod", mod, "dep", clientDep)
                        : hint("client_only_mod", "mod", mod));
                left = true;
                continue;
            }
            List<String> others = entry.getValue().stream().filter(d -> !isPlatform(d)).toList();
            if (others.size() < entry.getValue().size()) {
                platform.add(mod);
            }
            if (!others.isEmpty()) {
                putBack.add(mod);
            }
            others.forEach(d -> addOnce(change, d));
        }
        if (!change.isEmpty()) {
            hints.add(hint("dependency_follow_log", "deps", joinWithAnd(change)));
        }
        if (!platform.isEmpty()) {
            hints.add(hint("dependency_platform_log", "mods", joinWithAnd(platform)));
        }
        if (base == null && putBack.size() == 1) {
            hints.add(hint("dependency_put_back", "mod", putBack.get(0)));
        } else if (base == null && putBack.size() > 1) {
            hints.add(hint("dependency_put_back_many", "mods", joinWithAnd(putBack)));
        }
        if (left) {
            hints.add(hint("client_only_keep_on_clients"));
        }
        JsonArray fabric = new JsonArray();
        addFabricJarHints(fabric, text);
        fabric.forEach(h -> hints.add(h.getAsString()));
        JsonArray hintRows = new JsonArray();
        hints.forEach(hintRows::add);
        JsonObject details = base == null ? new JsonObject() : base.details();
        java.util.LinkedHashSet<String> mods = new java.util.LinkedHashSet<>();
        if (base != null) {
            details.getAsJsonArray("requiring_mods").forEach(e -> mods.add(e.getAsString()));
        }
        mods.addAll(requirers.keySet());
        JsonArray requirerIds = new JsonArray();
        mods.forEach(requirerIds::add);
        details.add("requiring_mods", requirerIds);
        JsonArray quoted = new JsonArray();
        lines.forEach(quoted::add);
        details.add("requirement_lines", quoted);
        String only;
        if (base == null) {
            only = requirers.size() == 1 ? requirers.keySet().iterator().next() : null;
        } else {
            // "only supports" is about a mod that is not needed, so next to a need that is read it names nobody.
            boolean other = unread.stream().anyMatch(u -> u.needed() && !u.mod().equals(base.primaryModId()));
            only = other ? null : base.primaryModId();
        }
        return new Classification("mod", FK_MOD_LOAD_DEPENDENCY, only, only, null, hintRows, details);
    }

    /** One step for a range with an upper end: the server may have a version that is too old or too new. */
    private static String rangeHint(String dep, Need need, InstalledState state) {
        return state != null && state.version() != null
                ? hint("dependency_range_has", "dep", dep, "range", need.range(), "has", state.version())
                : hint("dependency_range", "dep", dep, "range", need.range());
    }

    private CrashClassifier() {
    }

    /**
     * Context for mod-gated / mixin-index rules (CA-01+).
     */
    public record ClassifyContext(
            JsonArray mods,
            MixinConfigIndex mixinIndex,
            boolean bootFailed,
            JarClassIndex classIndex) {

        public ClassifyContext(JsonArray mods, MixinConfigIndex mixinIndex, boolean bootFailed) {
            this(mods, mixinIndex, bootFailed, null);
        }

        public static ClassifyContext empty() {
            return new ClassifyContext(null, MixinConfigIndex.empty(), false, null);
        }

        public MixinConfigIndex mixinIndexOrEmpty() {
            return mixinIndex != null ? mixinIndex : MixinConfigIndex.empty();
        }

        public ModListGate gate() {
            return ModListGate.fromMods(mods);
        }
    }

    /**
     * @param category       legacy bucket: mod / host_resource / loader / unknown
     * @param failureKind    fine-grained kind
     * @param suspectModId   best-effort suspect (may equal primary)
     * @param primaryModId   TRANSFORMER / Mod File / mixin primary
     * @param stallModId     map/pregen mod on watchdog stacks
     * @param fixHints       actionable hints
     * @param details        optional extras ({@code mixin_config}, {@code exception_detail}, …)
     */
    public record Classification(
            String category,
            String failureKind,
            String suspectModId,
            String primaryModId,
            String stallModId,
            JsonArray fixHints,
            JsonObject details) {

        public Classification(
                String category,
                String failureKind,
                String suspectModId,
                String primaryModId,
                String stallModId,
                JsonArray fixHints) {
            this(category, failureKind, suspectModId, primaryModId, stallModId, fixHints, new JsonObject());
        }

        /** Back-compat ctor used by older call sites / tests. */
        public Classification(String category, String suspectModId, JsonArray fixHints) {
            this(category, categoryToFailureKind(category), suspectModId, suspectModId, null, fixHints,
                    new JsonObject());
        }
    }

    public static Classification classify(JsonObject crash) {
        return classify(crash, ClassifyContext.empty());
    }

    /**
     * Classification from a crash file head (ops-cache scan / reconcile). It reads the fields of the crash report parser,
     * as the report does, so the live row and the report row name the same mod or none.
     */
    public static Classification classifyLight(String headText) {
        return classifyLightFull(headText).classification();
    }

    /** Same answer as {@link #classifyLight}, with the id of the kind rule that set it (null when none did). */
    public static Classified classifyLightFull(String headText) {
        if (headText == null || headText.isBlank()) {
            return new Classified(new Classification("unknown", FK_UNKNOWN, null, null, null, hintsUnknown()),
                    null, null);
        }
        JsonObject crash = new JsonObject();
        CrashReportScanner.addReportFields(crash, headText, List.of(), false);
        return classifyLive(crash, ClassifyContext.empty());
    }

    /** The classification of a live row: the fields {@link CrashReportScanner#addReportFields} wrote, and nothing else. */
    public static Classified classifyLive(JsonObject crash, ClassifyContext ctx) {
        JsonObject ticking = crash.has("ticking") && crash.get("ticking").isJsonObject()
                ? crash.getAsJsonObject("ticking").deepCopy() : null;
        return classifyFull(crash, ctx).withTicking(ticking);
    }

    /** Extract primary mod from FML {@code -- Mod loading issue for: X --} banner. */
    public static String modLoadingIssueFor(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        Matcher m = MOD_LOADING_ISSUE_FOR.matcher(text);
        return m.find() ? sanitizeModId(m.group(1).strip()) : null;
    }

    /**
     * The six crash fields joined with single spaces and lower-cased: exception, mod file, summary,
     * description, failure message, root exception. A missing field counts as empty. The rulebook fact
     * {@code crash.text.combined} is this text.
     */
    public static String combinedText(JsonObject crash) {
        return (nz(Json.str(crash, "exception", null)) + " "
                + nz(Json.str(crash, "mod_file", null)) + " "
                + nz(Json.str(crash, "summary", null)) + " "
                + nz(Json.str(crash, "description", null)) + " "
                + nz(Json.str(crash, "failure_message", null)) + " "
                + nz(Json.str(crash, "root_exception", null))).toLowerCase(Locale.ROOT);
    }

    /**
     * True when the crash is a watchdog stop: the watchdog's own words in the six crash fields, the
     * {@code ServerHangWatchdog} class in the exception or root exception, or watchdog words in {@code log_excerpt}
     * when {@code exception} is blank or already watchdog-related. The rulebook fact {@code crash.is_watchdog} is this answer.
     */
    public static boolean isWatchdog(JsonObject crash) {
        String combined = combinedText(crash);
        if (combined.contains("serverhangwatchdog") || combined.contains("single server tick took")
                || combined.contains("watching server")) {
            return true;
        }
        String exception = Json.str(crash, "exception", null);
        String root = Json.str(crash, "root_exception", null);
        if ((exception != null && exception.contains("ServerHangWatchdog"))
                || (root != null && root.contains("ServerHangWatchdog"))) {
            return true;
        }
        if (isBlankOrWatchdogException(exception)) {
            String excerpt = Json.str(crash, "log_excerpt", null);
            if (excerpt != null) {
                String lower = excerpt.toLowerCase(Locale.ROOT);
                return lower.contains("serverhangwatchdog") || lower.contains("single server tick took");
            }
        }
        return false;
    }

    private static boolean isBlankOrWatchdogException(String exception) {
        if (exception == null || exception.isBlank()) {
            return true;
        }
        String lower = exception.toLowerCase(Locale.ROOT);
        return lower.contains("serverhangwatchdog")
                || lower.contains("single server tick took")
                || lower.contains("watching server")
                || lower.contains("watchdog");
    }

    private static String nz(String s) {
        return s != null ? s : "";
    }

    /**
     * What the Java side reads off a crash. The built-in kind rules decide the kind from the crash text. This hands
     * them the facts that need code to work out, and keeps the extraction (suspect, hints, details) ready.
     *
     * @param primary    the mod the crash is linked to (parsed primary, else the first TRANSFORMER mod)
     * @param stall      the mod that stalled a watchdog stack, or null
     * @param oom        true when the text shows an out-of-memory crash (heap or native)
     * @param scan       the text the checks scan: quote, exception, causes, failure message, stack and log excerpt
     * @param failure    the part of the scan text that is the failure itself
     * @param bootFailed true when the server failed to boot
     * @param modLoad    true when the shared mod-load check fires on this crash
     * @param modFrame   a mod is linked to the crash, or a stack frame sits outside the framework prefixes
     * @param modFileId  the mod file reduced to a mod id, or empty when it is a placeholder
     * @param signals    ids of the few signals that need code: counting matches, pairing text on one line,
     *                   comparing mod versions. A rule reads them as {@code crash.signals}
     * @param candidates what each rule id would answer if it wins: category, suspect, hints and details
     */
    public record Sensed(
            String primary,
            String stall,
            boolean oom,
            String scan,
            String failure,
            boolean bootFailed,
            boolean modLoad,
            boolean modFrame,
            String modFileId,
            List<String> signals,
            java.util.Map<String, Classification> candidates,
            Set<String> dropped) {
    }

    /** The answer and the sensed facts it came from, so the facts are read off the crash once. */
    public record Classified(Classification classification, Sensed sensed, String ruleId,
                             List<dev.mcstatus.watchtower.core.rulebook.Finding> findings,
                             com.google.gson.JsonObject ticking) {
        public Classified {
            findings = findings == null ? List.of() : List.copyOf(findings);
        }

        public Classified(Classification classification, Sensed sensed, String ruleId,
                          List<dev.mcstatus.watchtower.core.rulebook.Finding> findings) {
            this(classification, sensed, ruleId, findings, null);
        }

        public Classified(Classification classification, Sensed sensed, String ruleId) {
            this(classification, sensed, ruleId, List.of(), null);
        }

        /** The same answer carrying the ticking object that was read off the crash text. */
        Classified withTicking(com.google.gson.JsonObject t) {
            return new Classified(classification, sensed, ruleId, findings, t);
        }
    }

    /** Signal: no clear mixin error text, but exactly one mixin config file is named. The rules cannot count matches. */
    public static final String SIGNAL_MIXIN_SINGLE_CONFIG = "crash.mixin.single-config";
    /** Signal: a conflict phrase and mixin config names sit on one line, outside vanilla packages. */
    public static final String SIGNAL_MIXIN_CONFLICT_LINE = "crash.mixin.conflict-line";
    /** Signal: Create and Railways versions do not fit together. It compares mod versions. */
    public static final String SIGNAL_CREATE_RAILWAYS_MISMATCH = "crash.ecosystem.create-railways-mismatch";

    private static final Pattern MIXIN_CLEAR_TEXT = Pattern.compile(
            "(?i)mixininitialisationerror|error initialising mixin config");

    /** Checks that already said once in the log that they could not read a crash. */
    private static final java.util.Set<String> SENSE_FAILURES_LOGGED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(CrashClassifier.class.getName());

    /**
     * Runs one check. A check that throws on an odd crash row gives no answer, and the first time each check
     * fails it is logged with the stack, so a broken check does not go unseen.
     */
    static <T> T check(String name, java.util.function.Supplier<T> body) {
        try {
            return body.get();
        } catch (RuntimeException e) {
            if (SENSE_FAILURES_LOGGED.add(name)) {
                LOG.log(java.util.logging.Level.WARNING, "The crash check \"" + name + "\" could not read a crash ("
                        + e.getClass().getName() + "). The rules get no answer from that check for it.", e);
            }
            return null;
        }
    }

    /**
     * True when the reader that made the row already decided whether the text proves a mod: the log reader always does,
     * and the report parser says so when several mods are in the way. No later check names a mod from its frames then.
     */
    private static boolean ownerDecided(JsonObject crash) {
        return "latest_log".equals(Json.str(crash, "source", null))
                || (crash != null && crash.has("owner_unclear") && crash.get("owner_unclear").isJsonPrimitive()
                && crash.get("owner_unclear").getAsBoolean());
    }

    private static JsonArray hintsListed() {
        JsonArray out = new JsonArray();
        out.add(RulebookText.say("text.crash.narrator.hint_mod_listed_one_by_one", RulebookText.values()));
        return out;
    }

    /** True when the loader's own lines name two or more failed mods. None of them is the one that failed. */
    static boolean severalFailed(JsonObject crash) {
        return crash != null && crash.has("failed_mods") && crash.get("failed_mods").isJsonArray()
                && crash.getAsJsonArray("failed_mods").size() > 1;
    }

    /** The report names several mods or an unproven one, so a mod file or a word of the text is no proof either. */
    static boolean ownerUnclear(JsonObject crash) {
        return crash != null && Json.bool(crash, "owner_unclear", false);
    }

    /**
     * The mod a row suspects: the mod its reader decided, if it decided one. Only a row with no decided owner takes a mod
     * that a Mod File line or the text states.
     */
    private static String statedSuspect(JsonObject crash, String decidedId, String modFile, Set<String> knownIds) {
        if (decidedId != null) {
            return decidedId;
        }
        if (severalFailed(crash) || ownerUnclear(crash)) {
            return null;
        }
        return sanitizeModId(suspectModId(modFile, Json.str(crash, "exception", null), Json.str(crash, "summary", null), knownIds),
                knownIds);
    }

    /** The one installed mod whose jar holds the first class of the stack that has no id, or null. With no index: null. */
    private static String indexedOwner(JsonObject crash, ClassifyContext ctx, Set<String> known) {
        String cls = Json.str(crash, "first_class", null);
        String id = cls == null || known == null ? null : classOwner(cls, ctx, known);
        return CrashStack.notAnOwner(id) ? null : id;
    }

    private static String classOwner(String cls, ClassifyContext ctx, Set<String> known) {
        if (ctx.classIndex() == null) {
            return null;
        }
        Set<String> owners = ctx.classIndex().modsOwningClass(cls);
        String only = owners.size() == 1 ? owners.iterator().next() : null;
        return only == null || !known.contains(only) || ModResolver.builtin().isWrapper(only) ? null : only;
    }

    private static final Set<String> TEXT_OWNER_KINDS = Set.of(FK_MOD_LOAD_MIXIN, FK_MOD_LOAD_MIXIN_CONFLICT, FK_MOD_LOAD_CONFIG,
            FK_MOD_LOAD_ASSET, FK_MOD_LOAD_WORLDGEN, FK_MOD_LOAD_COMPAT, FK_MOD_LOAD_ECOSYSTEM, FK_MOD_LOAD_SCRIPT, FK_MOD_LOAD_FAILED,
            FK_MOD_RUNTIME);

    /** With two or more failed mods the list is the answer, so an answer about one of them names none. */
    static boolean listedKind(JsonObject crash, String kind) {
        return severalFailed(crash) && TEXT_OWNER_KINDS.contains(kind);
    }

    /**
     * A mixin answer for the row. Null when the mixin line is about another mod than the one that threw, and Mixin did not
     * throw: it is not this failure. When Mixin threw, the mod of a frame only loaded the class, so the text alone names.
     */
    private static Classification mixinAnswer(Classification c, String decidedId, boolean thrownByMixin, java.util.function.Supplier<String> textOwner) {
        if (c != null && thrownByMixin && c.suspectModId() == null) {
            String owner = textOwner.get();
            return new Classification(c.category(), c.failureKind(), owner, owner, c.stallModId(), c.fixHints(), c.details());
        }
        if (c == null || decidedId == null || thrownByMixin) {
            return c;
        }
        String config = Json.str(c.details(), "mixin_config", null);
        boolean other = c.suspectModId() != null ? !c.suspectModId().equals(decidedId)
                : config != null && !configAgrees(config.toLowerCase(Locale.ROOT), decidedId);
        return other ? null : c;
    }

    /**
     * The one other mod whose mixin the loader itself reports for the failed mod, or null: the single "from mod X" in the
     * loader's words about that mod (its bullet in a log, the one loading issue of a report). No stack is read.
     */
    private static String loaderMixinOwner(JsonObject crash, String decidedId, Set<String> known) {
        if (decidedId == null || known == null) {
            return null;
        }
        String said;
        if ("latest_log".equals(Json.str(crash, "source", null))) {
            said = dev.mcstatus.watchtower.core.collect.log.LogFatalCrash.active().bulletText(Json.str(crash, "log_excerpt", null), decidedId);
        } else {
            String failure = Json.str(crash, "failure_message", "");
            said = failure.contains("\n") || !failure.contains("(" + decidedId + ")") ? ""
                    : failure + "\n" + Json.str(crash, "failure_detail", "");
        }
        Set<String> ids = fromModIds(said, known);
        String only = ids.size() == 1 ? ids.iterator().next() : null;
        return only == null || only.equals(decidedId) || !MIXIN_INJECTION_TEXT.matcher(said).find() && !MIXIN_CLEAR_TEXT.matcher(said).find()
                ? null : only;
    }

    /** The installed mods of every "config.json:Class from mod X" in the text. */
    private static Set<String> fromModIds(String text, Set<String> known) {
        Set<String> ids = new java.util.LinkedHashSet<>();
        for (String[] pair : mixinFromMod(text)) {
            if (pair[0] != null && mayOwnMixin(pair[1]) && known.contains(pair[1])) {
                ids.add(pair[1]);
            }
        }
        return ids;
    }

    private static Classification namedBy(Classification c, String owner) {
        return c == null || owner == null ? c
                : new Classification(c.category(), c.failureKind(), owner, owner, c.stallModId(), c.fixHints(), c.details());
    }

    private static Classification unnamed(Classification c) {
        JsonObject details = c.details() == null ? new JsonObject() : c.details().deepCopy();
        details.remove("mixin_owner");
        details.remove("conflict_mod_id");
        return new Classification(c.category(), c.failureKind(), null, null, null, hintsListed(), details);
    }

    /** Only the head of the report was read, and the part that decides is below the cut. No text of the head is a proof. */
    static boolean ownerCut(JsonObject crash) {
        return crash != null && Json.bool(crash, "owner_cut", false);
    }

    /** Runs the Java checks once and keeps their answers. It never picks a kind. */
    public static Sensed sense(JsonObject crash, ClassifyContext ctx) {
        if (ctx == null) {
            ctx = ClassifyContext.empty();
        }
        final Set<String> knownIds = installedIds(ctx.mods());
        String primaryFromParse = sanitizeModId(Json.str(crash, "primary_mod_id", null), knownIds);
        String combined = combinedText(crash);
        String stackText = stackBlob(crash);
        String scanText = buildScanText(crash, stackText);
        final boolean decided = ownerDecided(crash) || (crash != null && crash.has("first_class"));
        final ClassifyContext linkCtx = ctx;
        final LinkMismatch link = check("api-mismatch", () -> linkMismatch(crash, linkCtx, knownIds));
        String primary = primaryFromParse;
        if (primary == null && link != null) {
            primary = link.mod();
        }
        if (primary == null) {
            final Set<String> ids = knownIds;
            primary = check("class-index", () -> indexedOwner(crash, linkCtx, ids));
        }
        // The reader of the row decided the owner. No frame of the text is asked again: the order of the text says nothing.
        final String decidedId = primary;
        java.util.Map<String, Classification> cands = new java.util.LinkedHashMap<>();
        List<String> signals = new ArrayList<>();

        cands.put("crash.world.nbt-corrupt", new Classification(
                "host_resource", FK_WORLD_NBT_CORRUPT, null, primary, null, hintsNbt()));
        // A gzip read through NbtIo can be inside a mod or datapack jar, so no region file and no mod is named.
        JsonObject dataFileDetails = new JsonObject();
        dataFileDetails.addProperty("narrator_rule", "crash.world.data-file-corrupt");
        cands.put("crash.world.data-file-corrupt", new Classification(
                "host_resource", FK_UNKNOWN, null, null, null, hintsDataFile(), dataFileDetails));

        // text-ids: text.crash.hint.disk_full_1, text.crash.hint.disk_full_2, text.crash.hint.disk_full_3
        // text-ids: text.crash.hint.open_files_1, text.crash.hint.open_files_2, text.crash.hint.open_files_3
        // text-ids: text.crash.hint.file_access_1, text.crash.hint.file_access_2, text.crash.hint.file_access_3
        dev.mcstatus.watchtower.core.rules.CrashKindRules.HOST_FILE_RULES.forEach((id, name) -> {
            JsonObject hostDetails = new JsonObject();
            hostDetails.addProperty("narrator_rule", id);
            cands.put(id, new Classification("host_resource", FK_HOST_RESOURCE, null, null, null,
                    toArray(List.of(hint(name + "_1"), hint(name + "_2"), hint(name + "_3"))), hostDetails));
        });

        String stall = stallModFrom(crash, primary, stackText, combined, knownIds);
        JsonObject watchdogDetails = new JsonObject();
        if (crash != null && Json.bool(crash, "shutdown_hang", false)) {
            watchdogDetails.addProperty("shutdown_hang", true);
        }
        cands.put("crash.watchdog.fired", new Classification(
                "host_resource", FK_WATCHDOG, primary, primary, null, hintsWatchdog(), watchdogDetails));
        if (stall != null) {
            cands.put("crash.watchdog.pregen", new Classification(
                    "host_resource", FK_WATCHDOG_PREGEN, stall, primary, stall, hintsWatchdogPregen(stall),
                    watchdogDetails.deepCopy()));
        }

        boolean oom = isOom(combined) || isNativeOom(scanText, combined);
        if (oom) {
            String oomKind = resolveOomKind(scanText, combined);
            JsonObject oomDetails = new JsonObject();
            oomDetails.addProperty("oom_kind", oomKind);
            cands.put("crash.host.resource", new Classification(
                    "host_resource", FK_HOST_RESOURCE, null, null, null,
                    hintsOom(oomKind, combined, Json.str(crash, "memory_line", null)), oomDetails));
        }

        String modFile = Json.str(crash, "mod_file", null);
        String failure = Json.str(crash, "failure_message", null);
        // Each check runs on its own: one that throws on an odd crash row gives the rules no answer for that
        // check only, and says so once in the log.
        final ClassifyContext cx = ctx;
        final String p = primary;
        final String scan = scanText;
        String summary = Json.str(crash, "summary", null);
        final String loaderOwner = check("loader-mixin", () -> loaderMixinOwner(crash, decidedId, knownIds));
        final boolean thrownByMixin = loaderOwner != null || crash != null && Json.bool(crash, "thrown_by_mixin", false);
        final java.util.function.Supplier<String> textOwner = () -> mixinTextOwner(scan, cx, knownIds);
        Classification init = check("mixin", () -> classifyMixinInit(scan, cx, p));
        Classification mixin = namedBy(check("mixin", () -> mixinAnswer(init, p, thrownByMixin, textOwner)), loaderOwner);
        cands.put("crash.mod.load-mixin", mixin);
        if (mixin != null && !MIXIN_CLEAR_TEXT.matcher(scanText).find()) {
            signals.add(SIGNAL_MIXIN_SINGLE_CONFIG);
        }
        Classification clash = check("mixin-conflict", () -> classifyMixinConflict(scan, cx, p));
        Classification conflict = namedBy(check("mixin-conflict", () -> mixinAnswer(clash, p, thrownByMixin, textOwner)), loaderOwner);
        cands.put("crash.mod.load-mixin-conflict", conflict);
        Classification inject = check("mixin-injection", () -> classifyMixinInjection(scan, cx, knownIds, p, thrownByMixin));
        cands.put("crash.mod.mixin-injection-failed",
                namedBy(check("mixin-injection", () -> mixinAnswer(inject, p, thrownByMixin, textOwner)), loaderOwner));
        // A mixin text that is about other mods is not this failure, so its kind may not win without an answer.
        Set<String> dropped = new java.util.LinkedHashSet<>();
        boolean others = p != null && !thrownByMixin && knownIds != null
                && check("mixin-others", () -> !fromModIds(scan, knownIds).isEmpty() && !fromModIds(scan, knownIds).contains(p)) == Boolean.TRUE;
        if (others) {
            dev.mcstatus.watchtower.core.rules.CrashKindRules.MIXIN_RULES.forEach(cands::remove);
        }
        if (others || init != null && mixin == null || clash != null && conflict == null
                || inject != null && cands.get("crash.mod.mixin-injection-failed") == null) {
            for (String id : dev.mcstatus.watchtower.core.rules.CrashKindRules.MIXIN_RULES) {
                if (cands.get(id) == null) {
                    dropped.add(id);
                }
            }
        }
        // A report of a physical client says nothing about a server.
        if (crash != null && Json.bool(crash, "client_report", false)
                || p != null && check("client-elsewhere", () -> clientClassElsewhere(crash, p)) == Boolean.TRUE) {
            dropped.add("crash.mod.client-on-server");
        }
        if (conflict != null) {
            signals.add(SIGNAL_MIXIN_CONFLICT_LINE);
        }
        final String said = failureText(crash);
        cands.put("crash.mod.client-on-server", check("client-on-server", () -> classifyClientOnServer(said, cx, p)));
        cands.put("crash.mod.load-config", check("config", () -> classifyServerConfig(scan, p, knownIds)));
        cands.put("crash.mod.load-asset", check("asset", () -> classifyInvalidResourceLocation(scan, p, knownIds)));
        cands.put("crash.mod.load-duplicate", check("duplicate", () -> classifyDuplicateMods(scan, cx, p)));
        cands.put("crash.mod.load-provider-mismatch",
                check("provider-mismatch", () -> classifyLanguageProviderMismatch(scan, cx, p)));
        cands.put("crash.mod.load-worldgen", check("worldgen", () -> classifyFeatureOrderCycle(scan, p)));
        cands.put("crash.mod.load-compat", check("compat", () -> classifyFerriteNeighborTable(scan, p)));
        Classification create = check("create", () -> classifyCreateEcosystem(scan, cx, p));
        Classification eco = create != null ? create : check("epicfight", () -> classifyEpicFightOrAzure(scan, cx, p));
        cands.put("crash.mod.load-ecosystem", eco);
        if (create != null && create.details() != null && create.details().has("ecosystem_issue")
                && "create_railways_mismatch".equals(create.details().get("ecosystem_issue").getAsString())) {
            signals.add(SIGNAL_CREATE_RAILWAYS_MISMATCH);
        }
        cands.put("crash.mod.load-kubejs-datapack", check("kubejs-datapack", () -> classifyKubeJsDatapack(scan, cx, p)));
        if (scan.contains("KotlinLanguageLoader")) {
            JsonObject kotlinDetails = new JsonObject();
            kotlinDetails.addProperty("narrator_rule", "crash.mod.kotlin-missing-library");
            JsonArray kotlinHints = new JsonArray();
            kotlinHints.add(hint("kotlin_backup"));
            kotlinHints.add(hint("kotlin_reinstall"));
            cands.put("crash.mod.kotlin-missing-library", new Classification("mod", FK_MOD_LOAD_DEPENDENCY,
                    "kotlinforforge", "kotlinforforge", null, kotlinHints, kotlinDetails));
        }
        cands.put("crash.platform.mismatch", check("platform", () -> classifyUnsupportedClassVersion(scan, p, cx)));
        cands.put("crash.env.lock", check("env-lock", () -> classifyEnvLock(scan, p)));

        Classification dependency = check("dependency", () -> classifyMissingDependency(
                (failure != null ? failure : "") + "\n" + (scan != null ? scan : ""), p, cx));
        Boolean modLoadAnswer = check("mod-load", () -> isModLoad(combined, failure, Json.str(crash, "exception", null)));
        boolean modLoadSignal = modLoadAnswer != null && modLoadAnswer;
        Classification modLoad = !modLoadSignal ? null : check("mod-load", () -> {
            boolean scriptish = SCRIPTISH.matcher(combined).find();
            // The report's own failure message says which language provider is missing. One file only: two name none.
            if (failure != null && NEEDS_LANGUAGE_PROVIDER.matcher(failure).results().count() == 1
                    && scan != null && WE_HAVE_FOUND.matcher(scan).find()) {
                return languageProvider(failure + "\n" + scan, cx, p);
            }
            String suspect = statedSuspect(crash, decidedId, modFile, knownIds);
            if (suspect == null) {
                suspect = p;
            }
            String linked = p != null ? p : suspect;
            JsonObject details = enrichModRuntimeDetails(scan, linked, Json.str(crash, "exception", null));
            return new Classification("mod", scriptish ? FK_MOD_LOAD_SCRIPT : FK_MOD_LOAD_FAILED,
                    suspect, linked, null, severalFailed(crash) ? hintsListed() : hintsMod(suspect, combined, details, cx, scan, crash),
                    details);
        });
        if (modLoad != null && FK_MOD_LOAD_SCRIPT.equals(modLoad.failureKind())) {
            cands.put("crash.mod.load-script", modLoad);
        }
        if (modLoad != null && FK_MOD_LOAD_FAILED.equals(modLoad.failureKind())) {
            cands.put("crash.mod.load-error", modLoad);
        }
        // The rule says a dependency is the cause. With no pair to read, the mod and the steps are the general ones.
        if (dependency != null) {
            cands.put("crash.mod.load-dependency", dependency);
        } else if (modLoad != null && !FK_MOD_LOAD_SCRIPT.equals(modLoad.failureKind())) {
            cands.put("crash.mod.load-dependency", new Classification(modLoad.category(), FK_MOD_LOAD_DEPENDENCY,
                    modLoad.suspectModId(), modLoad.primaryModId(), modLoad.stallModId(), modLoad.fixHints(), modLoad.details()));
        }

        cands.put("crash.mod.runtime", check("mod-runtime", () -> {
            String suspect = statedSuspect(crash, decidedId, modFile, knownIds);
            if (suspect == null) {
                suspect = p;
            }
            String linked = p != null ? p : suspect;
            JsonObject details = enrichModRuntimeDetails(scan, linked, Json.str(crash, "exception", null));
            String[] early = p == null && decided ? null : calledTooEarly(Json.str(crash, "exception", null), scan, knownIds);
            // The frames are read in the order of the text, so the mod that was called early must be the one that threw.
            if (early != null && decidedId != null && !early[0].equals(decidedId)) {
                early = null;
            }
            if (early != null) {
                suspect = early[1];
                // The caller is the mod to update or remove, so primary follows suspect. Fix words, the digest
                // and the Modrinth lookup read primary_mod_id; the thrower stays in the details.
                linked = early[1];
                details.addProperty("thrower_mod", early[0]);
                details.addProperty("caller_mod", early[1]);
            }
            JsonArray runtimeHints = hintsMod(suspect, combined, details, cx, scan, crash);
            if (early == null && link != null) {
                suspect = link.mod();
                linked = link.mod();
                details.addProperty(link.lacks() ? "api_lacks" : "api_caller", link.mod());
                details.addProperty(link.lacks() ? "api_expects" : "api_called", link.other());
                runtimeHints = new JsonArray();
                runtimeHints.add(RulebookText.say("text.crash.narrator.hint_api_mismatch_backup", RulebookText.values()));
                runtimeHints.add(RulebookText.say("text.crash.narrator.hint_api_mismatch_update",
                        RulebookText.values("mod", link.mod(), "other", link.other())));
            }
            return new Classification("mod", FK_MOD_RUNTIME, suspect, linked,
                    null, runtimeHints, details);
        }));
        cands.put("crash.loader.failed",
                new Classification("loader", FK_LOADER, null, primary, null, hintsLoader()));
        cands.values().removeIf(java.util.Objects::isNull);
        for (java.util.Map.Entry<String, Classification> e : cands.entrySet()) {
            Classification c = e.getValue();
            if (listedKind(crash, c.failureKind())) {
                e.setValue(unnamed(c));
            } else if (ownerCut(crash) && c.primaryModId() != null && decidedId == null) {
                // A word of the head may be suspected. What the whole report proves is not known yet.
                e.setValue(new Classification(c.category(), c.failureKind(), c.suspectModId(), null, c.stallModId(),
                        c.fixHints(), c.details()));
            }
        }

        // Unknown has no rule: a crash nothing matches carries no rule hit. The fallback answer is kept here.
        cands.put("crash.other.unknown",
                new Classification("unknown", FK_UNKNOWN, null, primary, null, hintsUnknown()));
        String modFileId = sanitizeModId(modFile, knownIds);
        return new Sensed(primary, stall, oom, scanText != null ? scanText : "", said, ctx.bootFailed(), modLoadSignal,
                hasModFrame(crash, scanText, primary),
                modFileId != null ? modFileId : "", List.copyOf(signals), java.util.Map.copyOf(cands),
                Set.copyOf(dropped));
    }

    public static Classification classify(JsonObject crash, ClassifyContext ctx) {
        return classifyFull(crash, ctx).classification();
    }

    /** Same answer as {@link #classify}, with the facts it was worked out from. */
    public static Classified classifyFull(JsonObject crash, ClassifyContext ctx) {
        if (ctx == null) {
            ctx = ClassifyContext.empty();
        }
        Sensed sensed = sense(crash, ctx);
        dev.mcstatus.watchtower.core.rules.CrashKindRules.RuledRun run =
                dev.mcstatus.watchtower.core.rules.CrashKindRules.classifyRuledRun(crash, ctx.mods(), sensed);
        dev.mcstatus.watchtower.core.rules.CrashKindRules.Ruled ruled = run.ruled();
        // No rule matched (or the rulebook could not load): unknown, with what the checks gathered.
        return ruled != null ? new Classified(ruled.classification(), sensed, ruled.ruleId(), run.findings())
                : new Classified(sensed.candidates().get("crash.other.unknown"), sensed, null, run.findings());
    }

    /** Prefer crash body; when scanning a long log, use last ~1000 lines. */
    static String buildScanText(JsonObject crash, String stackText) {
        return joinText(crash, stackText, dev.mcstatus.watchtower.core.collect.log.LogFatalCrash::loudText);
    }

    /** The part of the scan text that is the failure itself: for a log row its fatal entries only. */
    static String failureText(JsonObject crash) {
        String said = Json.str(crash, "loader_said", null);
        String text = joinText(crash, stackBlob(crash),
                dev.mcstatus.watchtower.core.collect.log.LogFatalCrash.active()::fatalText);
        return said == null ? text : text + "\n" + said;
    }

    private static final Pattern COLOUR = Pattern.compile("\u00a7[0-9a-fk-or]", Pattern.CASE_INSENSITIVE);

    private static String joinText(JsonObject crash, String stackText, java.util.function.UnaryOperator<String> ofLog) {
        StringBuilder sb = new StringBuilder();
        appendScan(sb, Json.str(crash, "quote", null));
        appendScan(sb, Json.str(crash, "exception", null));
        appendScan(sb, Json.str(crash, "root_exception", null));
        appendScan(sb, Json.str(crash, "caused_by", null));
        appendScan(sb, Json.str(crash, "mixin_causes", null));
        appendScan(sb, Json.str(crash, "failure_message", null));
        appendScan(sb, Json.str(crash, "failure_detail", null));
        appendScan(sb, Json.str(crash, "description", null));
        appendScan(sb, Json.str(crash, "summary", null));
        appendScan(sb, stackText);
        String excerpt = Json.str(crash, "log_excerpt", null);
        appendScan(sb, "latest_log".equals(Json.str(crash, "source", null)) ? ofLog.apply(excerpt) : excerpt);
        // The loader colours the names in its sentences.
        String full = COLOUR.matcher(sb).replaceAll("");
        String[] lines = full.split("\\R");
        if (lines.length <= 1000) {
            return full;
        }
        StringBuilder tail = new StringBuilder();
        for (int i = lines.length - 1000; i < lines.length; i++) {
            if (tail.length() > 0) {
                tail.append('\n');
            }
            tail.append(lines[i]);
        }
        return tail.toString();
    }

    private static void appendScan(StringBuilder sb, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append('\n');
        }
        sb.append(value);
    }

    /**
     * CA-01: mixin config initialisation failure → {@link #FK_MOD_LOAD_MIXIN}.
     */
    static Classification classifyMixinInit(String scanText, ClassifyContext ctx, String fallbackPrimary) {
        if (scanText == null || scanText.isBlank()) {
            return null;
        }
        String lower = scanText.toLowerCase(Locale.ROOT);
        boolean clearInit = lower.contains("mixininitialisationerror")
                || lower.contains("error initialising mixin config");
        String config = null;
        Matcher init = MIXIN_INIT_CONFIG.matcher(scanText);
        if (init.find()) {
            config = stripTrailingPunct(init.group(1));
            clearInit = true;
        }

        final boolean named = config != null;
        String detail = null;
        if (lower.contains("compatibility level") || lower.contains("java/asm")
                || lower.contains("asm api")) {
            detail = "java_asm_level";
        } else if (lower.contains("invalid resource") || lower.contains("corrupt")) {
            detail = "corrupt_config";
        }

        Matcher missing = CLASS_METADATA_MISSING.matcher(scanText);
        if (missing.find()) {
            detail = "missing_class";
            // config may stay null
        }

        if (config == null && !clearInit) {
            // Other sponge mixin Caused-by: exactly one non-refmap .json
            List<String> configs = new ArrayList<>();
            configs.addAll(extractMixinConfigs(scanText));
            if (configs.size() != 1) {
                return null;
            }
            // Only attribute when mixin-related
            if (!lower.contains("mixin") && !lower.contains("spongepowered.asm")) {
                return null;
            }
            config = configs.get(0);
            clearInit = true;
        }

        if (!clearInit && config == null && detail == null) {
            return null;
        }
        if (!clearInit && detail == null) {
            return null;
        }
        // Need a clear mixin signal
        if (!clearInit && !"missing_class".equals(detail)) {
            return null;
        }
        if (!clearInit && "missing_class".equals(detail)
                && !lower.contains("mixin") && !lower.contains("spongepowered")) {
            return null;
        }

        String primary = null;
        if (config != null) {
            Optional<MixinConfigIndex.Hit> hit = ctx.mixinIndexOrEmpty().resolve(config);
            if (hit.isPresent()) {
                primary = hit.get().modId();
            } else if (named && config.endsWith(".mixins.json")) {
                // The usual name of a mod's own config. The mod must be installed.
                String own = config.substring(0, config.length() - ".mixins.json".length());
                Set<String> have = installedIds(ctx.mods());
                primary = mayOwnMixin(own) && have != null && have.contains(own) ? own : null;
            }
        }
        JsonObject details = new JsonObject();
        if (config != null) {
            details.addProperty("mixin_config", config);
        }
        if (detail != null) {
            details.addProperty("exception_detail", detail);
        }
        JsonArray hints = new JsonArray();
        if (primary != null) {
            hints.add("Update or temporarily remove mod '" + primary + "' (mixin config "
                    + (config != null ? config : "?") + ").");
        } else if (config != null) {
            hints.add("Mixin config '" + config + "' failed to load. Identify the owning mod and update or remove it.");
        } else {
            hints.add("A mixin failed during class lookup. Update recent mods or check mixin conflicts.");
        }
        if ("java_asm_level".equals(detail)) {
            hints.add("Check the Java version required by the mixin config (ASM compatibility level).");
        }
        return new Classification(
                "mod",
                FK_MOD_LOAD_MIXIN,
                primary,
                primary != null ? primary : fallbackPrimary,
                null,
                hints,
                details);
    }

    /** Same text as the rule crash.mod.mixin-injection-failed. The rule decides; this reads the owner. */
    private static final Pattern MIXIN_INJECTION_TEXT = Pattern.compile(
            "Critical injection failure|failed injection check|Mixin application of \\S+ from [^()\\n]{1,100}\\([a-z][a-z0-9_.-]*\\) has failed",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MIXIN_APPLICATION_ID = Pattern.compile(
            "Mixin application of \\S+ from [^()\\n]{1,100}\\(([a-z][a-z0-9_]{0,63}(?:[-.][a-z0-9_]{1,63}){0,8})\\) has failed",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MIXIN_OWNER_ID = Pattern.compile("^[a-z][a-z0-9_]{0,63}(?:[-.][a-z0-9_]{1,63}){0,8}");
    private static final Pattern OWN_CONFIG = Pattern.compile("^[a-z][a-z0-9_-]*\\.mixins$");
    private static final int MAX_MIXIN_WORD = 400;

    /** The config of a "config.json:Class" word, without what opens it, or null. */
    private static String mixinConfigOf(String word) {
        int at = word.lastIndexOf(".json:");
        if (at <= 0 || at + ".json:".length() >= word.length()) {
            return null;
        }
        int from = at;
        while (from > 0 && isConfigChar(word.charAt(from - 1))) {
            from--;
        }
        // "pl:mixin:APP:x.mixins.json:Class from mod x" in a frame lists every mixin of a class, whether it failed or not.
        if (from == at || word.substring(0, from).endsWith("APP:")) {
            return null;
        }
        return word.substring(from, at).toLowerCase(Locale.ROOT);
    }

    private static boolean isConfigChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-';
    }

    /** True when a part of the config name is the id, alone or with a suffix: betamod.mixins, mixins.betamod-common. */
    private static boolean configAgrees(String config, String id) {
        if (config == null) {
            return false;
        }
        for (String p : config.split("\\.")) {
            if (p.equals(id) || p.startsWith(id + "-") || p.startsWith(id + "_")) {
                return true;
            }
        }
        return false;
    }

    /** Every "x from mod y" pair as {config or null, id or null}: the word before the marker and the id after it. */
    private static List<String[]> mixinFromMod(String text) {
        List<String[]> out = new ArrayList<>();
        String low = text.toLowerCase(Locale.ROOT);
        String marker = " from mod ";
        for (int at = low.indexOf(marker); at >= 0; at = low.indexOf(marker, at + 1)) {
            String before = text.substring(Math.max(0, at - MAX_MIXIN_WORD), at);
            String word = before.substring(Math.max(before.lastIndexOf(' '), before.lastIndexOf('\n')) + 1);
            int after = at + marker.length();
            Matcher m = MIXIN_OWNER_ID.matcher(low.substring(after, Math.min(low.length(), after + MAX_MIXIN_WORD)));
            out.add(new String[] {mixinConfigOf(word), m.find() ? m.group() : null});
        }
        // "Mixin apply for mod y failed config.json:Class"
        String apply = "mixin apply for mod ";
        for (int at = low.indexOf(apply); at >= 0; at = low.indexOf(apply, at + 1)) {
            int after = at + apply.length();
            String[] words = low.substring(after, Math.min(low.length(), after + MAX_MIXIN_WORD)).split(" ");
            Matcher m = MIXIN_OWNER_ID.matcher(words.length == 0 ? "" : words[0]);
            if (words.length > 2 && words[1].equals("failed") && m.find()) {
                out.add(new String[] {mixinConfigOf(words[2]), m.group()});
            }
        }
        return out;
    }

    /** The configs written as "config.json:Class" anywhere in the text, without the .json. */
    private static Set<String> mixinConfigWords(String text) {
        Set<String> out = new java.util.LinkedHashSet<>();
        for (int at = text.indexOf(".json:"); at >= 0; at = text.indexOf(".json:", at + 1)) {
            int end = Math.min(text.length(), at + ".json:".length() + 1);
            String config = mixinConfigOf(text.substring(Math.max(0, at - MAX_MIXIN_WORD), end));
            if (config != null) {
                out.add(config);
            }
        }
        return out;
    }

    private static boolean mayOwnMixin(String id) {
        return id != null && !VANILLA_IDS.contains(id) && !ModResolver.builtin().isWrapper(id);
    }

    /**
     * The one mod the mixin text names as the owner, or null: the id in "config.json:Class from mod X" or in "(id) has
     * failed", else the jar index owner or the installed prefix of a "config.json:Class" word. With no mod list an id
     * after "from mod" counts only when the config name agrees, so half an id of a cut line is not taken.
     */
    private static String mixinTextOwner(String text, ClassifyContext ctx, Set<String> known) {
        boolean list = known != null && !known.isEmpty();
        Set<String> named = new java.util.LinkedHashSet<>();
        for (String[] pair : mixinFromMod(text)) {
            if (pair[0] != null && mayOwnMixin(pair[1])
                    && (list ? known.contains(pair[1]) : configAgrees(pair[0], pair[1]))) {
                named.add(pair[1]);
            }
        }
        Matcher m = MIXIN_APPLICATION_ID.matcher(text);
        while (m.find()) {
            String id = m.group(1).toLowerCase(Locale.ROOT);
            if (mayOwnMixin(id) && (!list || known.contains(id))) {
                named.add(id);
            }
        }
        if (named.isEmpty()) {
            for (String config : mixinConfigWords(text)) {
                String id = resolveMixinMod(ctx, config + ".json");
                if (id == null && OWN_CONFIG.matcher(config).find()) {
                    id = config.substring(0, config.length() - ".mixins".length());
                }
                if (mayOwnMixin(id) && list && known.contains(id)) {
                    named.add(id);
                }
            }
        }
        return named.size() == 1 ? named.iterator().next() : null;
    }

    /**
     * LL4 #4: a mixin could not attach to the code it expects. The sentence and the step name only the mod the text gives
     * as the owner. A mod the report already blames stays the blamed mod, unless Mixin itself threw: the frames around it
     * only say which code loaded the class. Null when the failure text is absent.
     */
    static Classification classifyMixinInjection(String scanText, ClassifyContext ctx, Set<String> known, String fallbackPrimary) {
        return classifyMixinInjection(scanText, ctx, known, fallbackPrimary, false);
    }

    static Classification classifyMixinInjection(String scanText, ClassifyContext ctx, Set<String> known, String fallbackPrimary,
                                                 boolean thrownByMixin) {
        if (scanText == null || !MIXIN_INJECTION_TEXT.matcher(scanText).find()) {
            return null;
        }
        String owner = mixinTextOwner(scanText, ctx, known);
        JsonObject details = new JsonObject();
        details.addProperty("mixin_failure", "injection");
        if (owner != null) {
            details.addProperty("mixin_owner", owner);
        }
        JsonArray hints = new JsonArray();
        hints.add(RulebookText.say("text.crash.narrator.hint_mixin_inject_backup", RulebookText.values()));
        hints.add(owner != null
                ? RulebookText.say("text.crash.narrator.hint_mixin_inject_update", RulebookText.values("mod", owner))
                : RulebookText.say("text.crash.narrator.hint_mixin_inject_update_generic", RulebookText.values()));
        return new Classification("mod", FK_MOD_LOAD_MIXIN, owner,
                fallbackPrimary != null && (owner == null || !thrownByMixin) ? fallbackPrimary : owner, null, hints, details);
    }

    /** CA-02: mixin apply conflict phrases (no jar class walk). */
    static Classification classifyMixinConflict(String scanText, ClassifyContext ctx, String fallbackPrimary) {
        if (scanText == null || scanText.isBlank()) {
            return null;
        }
        String[] conflictPhrases = {
                "conflict. Skipping",
                " merged by ",
                " previously written by ",
                " was not located in the target class "
        };
        String[] lines = scanText.split("\\R");
        for (String line : lines) {
            boolean matched = false;
            String afterPhrase = null;
            for (String phrase : conflictPhrases) {
                int idx = line.indexOf(phrase);
                if (idx >= 0) {
                    matched = true;
                    afterPhrase = line.substring(idx + phrase.length()).strip();
                    break;
                }
            }
            if (!matched) {
                continue;
            }
            if (afterPhrase != null) {
                String pkg = afterPhrase.split("\\s+")[0];
                if (isVanillaPackage(pkg)) {
                    continue;
                }
            }
            List<String> configs = extractMixinConfigs(line);
            if (configs.isEmpty()) {
                // Search nearby lines for configs on conflict.Skipping style
                continue;
            }
            String configA = configs.get(0);
            String configB = configs.size() > 1 ? configs.get(1) : null;
            if (line.contains("conflict. Skipping") && configs.size() >= 2) {
                configA = configs.get(0);
                configB = configs.get(1);
            }
            String primary = resolveMixinMod(ctx, configA);
            String conflictMod = configB != null ? resolveMixinMod(ctx, configB) : null;
            JsonObject details = new JsonObject();
            details.addProperty("mixin_config", configA);
            if (configB != null) {
                details.addProperty("mixin_config_conflict", configB);
            }
            if (conflictMod != null) {
                details.addProperty("conflict_mod_id", conflictMod);
            }
            JsonArray hints = new JsonArray();
            if (primary != null && conflictMod != null) {
                hints.add("Update or align mods '" + primary + "' and '" + conflictMod
                        + "' — mixin configs conflict.");
            } else if (primary != null) {
                hints.add("Update or temporarily remove mod '" + primary
                        + "' (mixin conflict on " + configA + ").");
            } else {
                hints.add("Two mods' mixins conflict — update both or remove one.");
            }
            return new Classification(
                    "mod",
                    FK_MOD_LOAD_MIXIN_CONFLICT,
                    primary,
                    primary != null ? primary : fallbackPrimary,
                    null,
                    hints,
                    details);
        }
        // Second pass: conflict.Skipping may list configs without package token
        for (String line : lines) {
            if (!line.contains("conflict. Skipping")) {
                continue;
            }
            List<String> configs = extractMixinConfigs(line);
            if (configs.size() < 2) {
                continue;
            }
            String configA = configs.get(0);
            String configB = configs.get(1);
            String primary = resolveMixinMod(ctx, configA);
            String conflictMod = resolveMixinMod(ctx, configB);
            JsonObject details = new JsonObject();
            details.addProperty("mixin_config", configA);
            details.addProperty("mixin_config_conflict", configB);
            if (conflictMod != null) {
                details.addProperty("conflict_mod_id", conflictMod);
            }
            JsonArray hints = new JsonArray();
            hints.add("Mixin configs conflict (" + configA + " vs " + configB
                    + ") — update both mods to versions tested together.");
            return new Classification(
                    "mod",
                    FK_MOD_LOAD_MIXIN_CONFLICT,
                    primary,
                    primary != null ? primary : fallbackPrimary,
                    null,
                    hints,
                    details);
        }
        return null;
    }

    private static final Pattern SERVER_TOML = Pattern.compile(
            "ConfigLoadingException:\\s*Failed (?:loading|to load) config file\\s+(\\S+\\.toml)\\s+of type (\\w+) for mod(?:id)?\\s+(\\S+)",
            Pattern.CASE_INSENSITIVE);
    /** NeoForge's fatal config lines: the file could not be rewritten, or a default file could not be created. */
    private static final Pattern NEOFORGE_CONFIG_FAIL = Pattern.compile(
            "Failed to (?:recreate|create default) config file\\s+(\\S+\\.toml)\\s+of type (\\w+) for modid\\s+(\\S+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern INVALID_RESOURCE_LOCATION = Pattern.compile(
            "ResourceLocationException:\\s*Non \\[[a-z0-9/._-]+\\] character in (?:path|namespace) of location:\\s*'?([^\\s']+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DUPLICATE_ID_LINE = Pattern.compile(
            "Mod ID:\\s*'([^']+)'\\s+from mod files:\\s*\\[([^\\]]+)\\]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NEEDS_LANGUAGE_PROVIDER = Pattern.compile(
            "Mod File\\s+(\\S+)\\s+needs language provider\\s+(\\S+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern WE_HAVE_FOUND = Pattern.compile("We have found\\s+(.+)", Pattern.CASE_INSENSITIVE);

    /** True for a path from a folder of the server: no drive, no start at the root, no step up. */
    private static boolean insideServer(String path) {
        return !path.contains("..") && !path.startsWith("/") && !path.contains("\\") && !path.contains(":");
    }

    /** CA-04: SERVER toml config parse failure. */
    static Classification classifyServerConfig(String scanText, String fallbackPrimary) {
        return classifyServerConfig(scanText, fallbackPrimary, null);
    }

    static Classification classifyServerConfig(String scanText, String fallbackPrimary, Set<String> known) {
        if (scanText == null) {
            return null;
        }
        Matcher nf = NEOFORGE_CONFIG_FAIL.matcher(scanText);
        if (nf.find()) {
            String file = nf.group(1);
            String type = nf.group(2).toUpperCase(Locale.ROOT);
            String id = sanitizeModId(nf.group(3).replaceAll("[,.]+$", ""), known);
            JsonObject nfDetails = new JsonObject();
            nfDetails.addProperty("config_type", type);
            JsonArray nfHints = new JsonArray();
            if (insideServer(file)) {
                nfDetails.addProperty("config_file", file);
                nfDetails.addProperty("config_path", file);
                nfHints.add("Back up the server first. The server could not rewrite the config file " + file
                        + (id != null ? " of mod '" + id + "'" : "") + ".");
                nfHints.add("Check that the file is not read-only, that the user running the server may write to its folder, and that the disk is not full. Then move the file out of its folder. A new file with the default settings is written at the next start.");
            } else {
                nfHints.add("Back up the server first. The server could not rewrite a config file"
                        + (id != null ? " of mod '" + id + "'" : "") + ".");
                nfHints.add("Read the crash report for the name of the file, and check its permissions and the free disk space.");
            }
            return new Classification("mod", FK_MOD_LOAD_CONFIG, id, id != null ? id : fallbackPrimary, null,
                    nfHints, nfDetails);
        }
        Matcher m = SERVER_TOML.matcher(scanText);
        if (!m.find()) {
            return null;
        }
        if (!scanText.contains("ParsingException")
                && !scanText.toLowerCase(Locale.ROOT).contains("com.electronwill.nightconfig")) {
            return null;
        }
        String configFile = m.group(1);
        String modId = sanitizeModId(m.group(3).replaceAll("[,.]+$", ""), known);
        JsonObject details = new JsonObject();
        details.addProperty("config_type", m.group(2).toUpperCase(Locale.ROOT));
        JsonArray hints = new JsonArray();
        // A path that can lead out of the server folder is not shown, and nothing is said about moving it.
        if (insideServer(configFile)) {
            details.addProperty("config_file", configFile);
            details.addProperty("config_path", configFile);
            hints.add("Back up the server first. The server could not read the config file " + configFile
                    + (modId != null ? " of mod '" + modId + "'" : "") + ".");
            hints.add("Correct that file, or move it out of its folder. A new file with the default settings is written at the next start.");
        } else {
            hints.add("Back up the server first. The server could not read a config file"
                    + (modId != null ? " of mod '" + modId + "'" : "") + ".");
            hints.add("Read the crash report for the name of the file. If you changed that file, correct it, or put back the copy from before the change.");
        }
        return new Classification(
                "mod",
                FK_MOD_LOAD_CONFIG,
                modId,
                modId != null ? modId : fallbackPrimary,
                null,
                hints,
                details);
    }

    /** CA-05: invalid ResourceLocation character. */
    static Classification classifyInvalidResourceLocation(String scanText, String fallbackPrimary) {
        return classifyInvalidResourceLocation(scanText, fallbackPrimary, null);
    }

    static Classification classifyInvalidResourceLocation(String scanText, String fallbackPrimary, Set<String> known) {
        if (scanText == null) {
            return null;
        }
        Matcher m = INVALID_RESOURCE_LOCATION.matcher(scanText);
        if (!m.find()) {
            return null;
        }
        String location = m.group(1);
        String ns = null;
        int colon = location.indexOf(':');
        if (colon > 0) {
            ns = sanitizeModId(location.substring(0, colon), known);
        }
        // Plan: namespace → primary_mod_id unless minecraft
        if (ns != null && ModErrorCategory.isVanillaNamespace(ns)) {
            ns = null;
        }
        JsonObject details = new JsonObject();
        details.addProperty("invalid_location", location);
        JsonArray hints = new JsonArray();
        hints.add("A resource path has an illegal character: " + location
                + " — fix the datapack/mod asset name (only a-z 0-9 / . _ -).");
        return new Classification(
                "mod",
                FK_MOD_LOAD_ASSET,
                ns,
                ns != null ? ns : fallbackPrimary,
                null,
                hints,
                details);
    }

    /** CA-03: duplicate mods (boot failed only). */
    static Classification classifyDuplicateMods(String scanText, ClassifyContext ctx, String fallbackPrimary) {
        if (scanText == null || ctx == null || !ctx.bootFailed()) {
            return null;
        }
        String lower = scanText.toLowerCase(Locale.ROOT);
        if (!lower.contains("found duplicate mods:")) {
            return null;
        }
        if (!lower.contains("earlyloadingexception") && !lower.contains("modloadingexception")) {
            return null;
        }
        if (!lower.contains("duplicate mods")) {
            return null;
        }
        JsonObject details = new JsonObject();
        JsonArray dupIds = new JsonArray();
        JsonArray dupJars = new JsonArray();
        Matcher idMatcher = DUPLICATE_ID_LINE.matcher(scanText);
        while (idMatcher.find()) {
            String id = idMatcher.group(1).strip();
            dupIds.add(id);
            for (String jar : idMatcher.group(2).split(",")) {
                String j = jar.strip();
                if (!j.isEmpty()) {
                    dupJars.add(j);
                }
            }
        }
        if (dupIds.size() > 0) {
            details.add("duplicate_mod_ids", dupIds);
        }
        if (dupJars.size() > 0) {
            details.add("duplicate_jars", dupJars);
        }
        JsonArray hints = new JsonArray();
        if (dupJars.size() > 0) {
            hints.add("Remove duplicate jar(s) from mods/: " + dupJars.get(0).getAsString()
                    + (dupJars.size() > 1 ? " (and other listed copies)." : "."));
        } else {
            hints.add("Remove duplicate mod jars from mods/ (same mod id installed twice).");
        }
        hints.add("Keep only one jar per mod id, then restart.");
        String primary = dupIds.size() > 0 ? sanitizeModId(dupIds.get(0).getAsString(), installedIds(ctx.mods())) : null;
        return new Classification(
                "mod",
                FK_MOD_LOAD_DUPLICATE,
                primary,
                primary != null ? primary : fallbackPrimary,
                null,
                hints,
                details);
    }

    /** CA-06: language provider mismatch (boot only). */
    static Classification classifyLanguageProviderMismatch(
            String scanText, ClassifyContext ctx, String fallbackPrimary) {
        if (scanText == null || ctx == null || !ctx.bootFailed()) {
            return null;
        }
        if (!scanText.contains("needs language provider")) {
            return null;
        }
        if (!scanText.contains("We have found")) {
            return null;
        }
        return languageProvider(scanText, ctx, fallbackPrimary);
    }

    /** The answer for a text that names a missing language provider. */
    private static Classification languageProvider(String scanText, ClassifyContext ctx, String fallbackPrimary) {
        JsonObject details = new JsonObject();
        Matcher nm = NEEDS_LANGUAGE_PROVIDER.matcher(scanText);
        String suspect = null;
        if (nm.find()) {
            String file = nm.group(1);
            details.addProperty("mod_file", file);
            details.addProperty("required_provider", nm.group(2).replaceAll("[,:]+$", ""));
            suspect = sanitizeModId(file, installedIds(ctx == null ? null : ctx.mods()));
        }
        Matcher fm = WE_HAVE_FOUND.matcher(scanText);
        if (fm.find()) {
            JsonArray providers = new JsonArray();
            String rest = fm.group(1).strip();
            // "0 language providers" or a list
            if (rest.toLowerCase(Locale.ROOT).startsWith("0 ")) {
                // empty list
            } else {
                for (String part : rest.split("[,;]")) {
                    String p = part.strip().replaceAll("(?i)\\s*language providers?.*$", "").strip();
                    if (!p.isEmpty() && !p.matches("\\d+")) {
                        providers.add(p);
                    }
                }
            }
            details.add("found_providers", providers);
        }
        JsonArray hints = new JsonArray();
        String provider = Json.str(details, "required_provider", null);
        if (provider != null && isLoaderProvider(provider)) {
            hints.add(hint("backup_first"));
            hints.add(hint("provider_platform", "mod", suspect != null ? suspect : Json.str(details, "mod_file", ""),
                    "provider", provider));
            return new Classification("mod", FK_MOD_LOAD_DEPENDENCY, suspect,
                    suspect != null ? suspect : fallbackPrimary, null, hints, details);
        }
        hints.add(hint("backup_first"));
        hints.add("Install the missing language provider or dependency named in the FML banner.");
        if (suspect != null) {
            hints.add("Suspect mod file points to '" + suspect
                    + "'. Update that jar or install the provider/library it requires.");
        }
        if (details.has("found_providers") && details.get("found_providers").isJsonArray()
                && details.getAsJsonArray("found_providers").size() > 0) {
            hints.add("Found providers listed in the report. Compare them to what the mod declares it needs.");
        }
        return new Classification(
                "mod",
                FK_MOD_LOAD_DEPENDENCY,
                suspect,
                suspect != null ? suspect : fallbackPrimary,
                null,
                hints,
                details);
    }

    /** True for a provider such as "javafml:47" that comes with the mod loader (or is the loader), so it is never installed. */
    private static boolean isLoaderProvider(String provider) {
        int colon = provider.indexOf(':');
        String id = (colon < 0 ? provider : provider.substring(0, colon)).toLowerCase(Locale.ROOT);
        return isPlatform(id);
    }

    /** The name of a dependency as an owner knows it: "Minecraft" for minecraft, the id itself for a mod. */
    static String dependencyName(String id) {
        String name = platformName(id);
        return name != null ? name : id;
    }

    /** True for the game, the loader, Java or a provider inside the loader: never a jar in mods/. */
    private static boolean isPlatform(String id) {
        return platformName(id) != null;
    }

    private static String platformName(String id) {
        // text-ids: text.crash.platform.minecraft, text.crash.platform.neoforge, text.crash.platform.forge, text.crash.platform.fabricloader, text.crash.platform.java, text.crash.platform.javafml, text.crash.platform.lowcodefml
        return RulebookText.template("text.crash.platform." + id);
    }

    /** CA-07: worldgen feature order cycle. */
    static Classification classifyFeatureOrderCycle(String scanText, String fallbackPrimary) {
        if (scanText == null) {
            return null;
        }
        String lower = scanText.toLowerCase(Locale.ROOT);
        if (!lower.contains("feature order cycle")
                && !lower.contains("featurecycleexception")
                && !lower.contains("a feature cycle was found")) {
            return null;
        }
        JsonArray hints = new JsonArray();
        hints.add("Remove the last-added biome/terrain mod first, then retest boot.");
        hints.add("Worldgen feature order cycle — remove or update the conflicting worldgen/biome mods.");
        hints.add("Check Cyanide / feature-cycle reports in the log for the exact cycle path.");
        return new Classification(
                "mod",
                FK_MOD_LOAD_WORLDGEN,
                null,
                fallbackPrimary,
                null,
                hints);
    }

    /** CA-08: FerriteCore neighbor table. */
    static Classification classifyFerriteNeighborTable(String scanText, String fallbackPrimary) {
        if (scanText == null) {
            return null;
        }
        if (!scanText.contains("populateNeighborTable")
                && !scanText.contains("state neighbor table directly")) {
            return null;
        }
        if (!scanText.contains("FerriteCore") && !scanText.toLowerCase(Locale.ROOT).contains("ferritecore")) {
            // Still match the UnsupportedOperationException message that names FerriteCore issues URL
            if (!scanText.contains("malte0811/FerriteCore")) {
                return null;
            }
        }
        JsonArray hints = new JsonArray();
        hints.add("A mod read a block table that FerriteCore removes to save memory. Back up config/ferritecore-mixin.toml, set populateNeighborTable = true, and restart. This uses a little more memory.");
        hints.add("Report the crash to FerriteCore as its message asks.");
        return new Classification(
                "mod",
                FK_MOD_LOAD_COMPAT,
                "ferritecore",
                "ferritecore",
                null,
                hints);
    }

    /** CA-09: Create 6 / Railways / missing Create classes. */
    static Classification classifyCreateEcosystem(String scanText, ClassifyContext ctx, String fallbackPrimary) {
        if (scanText == null || ctx == null) {
            return null;
        }
        ModListGate gate = ctx.gate();
        if (!gate.requiresMod("create")) {
            return null;
        }
        String createVer = modVersion(ctx.mods(), "create");
        String railwaysVer = modVersion(ctx.mods(), "railways");
        boolean railwaysMismatch = false;
        if (createVer != null && railwaysVer != null) {
            String railwaysBase = railwaysVer.split("-")[0];
            boolean create6 = createVer.startsWith("6");
            // An unparseable Railways version is unknown, not a mismatch (R13 D12).
            VersionCompare.Result vs = VersionCompare.compare(railwaysBase, "1.6.10");
            if (create6) {
                // Railways for 1.21.1 restarted its numbers at 0.3.x, which is the current line for Create 6.0.x.
                railwaysMismatch = vs == VersionCompare.Result.LESS && !railwaysBase.startsWith("0.");
            } else {
                railwaysMismatch = vs == VersionCompare.Result.EQUAL || vs == VersionCompare.Result.GREATER;
            }
            // The installed versions alone never decide a crash. The crash must name Create or Railways code.
            railwaysMismatch = railwaysMismatch && CREATE_OR_RAILWAYS_CODE.matcher(scanText).find();
        }
        boolean missingCreateClass = CREATE_MISSING_CLASS.matcher(scanText).find();
        if (!railwaysMismatch && !missingCreateClass) {
            return null;
        }
        JsonObject details = new JsonObject();
        details.addProperty("ecosystem", "create6");
        if (createVer != null) {
            details.addProperty("create_version", createVer);
        }
        if (railwaysVer != null) {
            details.addProperty("railways_version", railwaysVer);
            details.addProperty("related_mod_id", "railways");
        }
        if (railwaysMismatch) {
            details.addProperty("ecosystem_issue", "create_railways_mismatch");
        } else {
            details.addProperty("ecosystem_issue", "create_missing_class");
        }
        JsonArray hints = new JsonArray();
        if (railwaysMismatch) {
            hints.add("Update Create Steam 'n' Rails (Railways) to ≥ 1.6.10 for Create 6.x (or align Create major with your Railways build).");
        } else {
            hints.add("Align Create and Create Steam 'n' Rails (Railways) versions. On 1.21.1, Create 6.0.x goes with Railways 0.3.x.");
        }
        hints.add("Align Create addons to the same Create major version, then restart.");
        if (hasModId(ctx.mods(), "flywheel") || scanMentionsFlywheel(scanText)) {
            hints.add("If a separate Flywheel jar is installed, remove conflicting copies — Create already bundles the matching Flywheel.");
        }
        return new Classification(
                "mod",
                FK_MOD_LOAD_ECOSYSTEM,
                railwaysMismatch ? "railways" : "create",
                "create",
                null,
                hints,
                details);
    }

    /** CA-10: epicfight / azurelib CNFE gated by mod presence. */
    static Classification classifyEpicFightOrAzure(String scanText, ClassifyContext ctx, String fallbackPrimary) {
        if (scanText == null || ctx == null) {
            return null;
        }
        ModListGate gate = ctx.gate();
        if (gate.requiresMod("epicfight") && EPICFIGHT_MISSING.matcher(scanText).find()) {
            JsonObject details = new JsonObject();
            details.addProperty("ecosystem", "epicfight");
            JsonArray hints = new JsonArray();
            hints.add("Epic Fight class missing — update Epic Fight and its addons together.");
            return new Classification(
                    "mod",
                    FK_MOD_LOAD_ECOSYSTEM,
                    "epicfight",
                    "epicfight",
                    null,
                    hints,
                    details);
        }
        if (gate.requiresMod("azurelib") && AZURELIB_MISSING.matcher(scanText).find()) {
            JsonObject details = new JsonObject();
            details.addProperty("ecosystem", "azurelib");
            JsonArray hints = new JsonArray();
            hints.add("AzureLib class missing — update AzureLib and mods that depend on it.");
            return new Classification(
                    "mod",
                    FK_MOD_LOAD_ECOSYSTEM,
                    "azurelib",
                    "azurelib",
                    null,
                    hints,
                    details);
        }
        return null;
    }

    /** CA-12: KubeJS datapack parse (gated). */
    static Classification classifyKubeJsDatapack(String scanText, ClassifyContext ctx, String fallbackPrimary) {
        if (scanText == null || ctx == null || !ctx.gate().requiresMod("kubejs")) {
            return null;
        }
        if (!scanText.contains("Failed to parse ")
                || !scanText.contains("KubeJS Resource Pack [data]")) {
            return null;
        }
        JsonArray hints = new JsonArray();
        hints.add("Fix or remove the broken KubeJS datapack script cited in the log.");
        hints.add("Check kubejs/data for invalid JSON or recipes.");
        return new Classification(
                "mod",
                FK_MOD_LOAD_SCRIPT,
                "kubejs",
                "kubejs",
                null,
                hints);
    }

    /** CA-14: UnsupportedClassVersionError → platform_mismatch. */
    static Classification classifyUnsupportedClassVersion(
            String scanText, String fallbackPrimary, ClassifyContext ctx) {
        if (scanText == null) {
            return null;
        }
        Matcher m = UNSUPPORTED_CLASS_VERSION.matcher(scanText);
        if (!m.find()) {
            return javaVersionFromLoader(scanText);
        }
        String className = m.group(1);
        if (isVanillaPackage(className)) {
            return null;
        }
        int compiledCf = Integer.parseInt(m.group(2));
        int runtimeCf = Integer.parseInt(m.group(3));
        String primary = fallbackPrimary;
        JsonObject details = new JsonObject();
        details.addProperty("class_name", className);
        details.addProperty("compiled_java", compiledCf - 44);
        details.addProperty("runtime_java", runtimeCf - 44);
        if (ctx != null && ctx.classIndex() != null) {
            List<JarClassIndex.Match> matches = ctx.classIndex().findClass(className, true);
            // A class of the same simple name in another mod, or a class two mods ship, is no answer.
            if (!matches.isEmpty() && ctx.classIndex().modsOwningClass(className).size() == 1) {
                JarClassIndex.Match hit = matches.get(0);
                primary = hit.modId() != null ? hit.modId() : primary;
                details.addProperty("owning_jar", hit.jar());
                if (hit.innerPath() != null) {
                    details.addProperty("inner_path", hit.innerPath());
                }
            }
        }
        int compiledJava = compiledCf - 44;
        int runtimeJava = runtimeCf - 44;
        JsonObject javaMismatch = new JsonObject();
        javaMismatch.addProperty("compiled_java", compiledJava);
        javaMismatch.addProperty("runtime_java", runtimeJava);
        javaMismatch.addProperty("class_name", className);
        details.add("java_mismatch", javaMismatch);
        JsonArray hints = new JsonArray();
        if (isJavaTooNew(compiledJava, runtimeJava)) {
            // A mod built for a Java newer than any Minecraft line uses on this Java: moving the server up is wrong.
            details.addProperty("java_too_new", true);
            javaTooNewHints(hints, compiledJava);
        } else {
            hints.add(hint("java_version_1"));
            hints.add(hint("java_version_2", "needs", String.valueOf(compiledJava), "runs", String.valueOf(runtimeJava)));
            hints.add(hint("java_version_3", "needs", String.valueOf(compiledJava)));
        }
        if (details.has("owning_jar")) {
            hints.add("Owning jar: " + details.get("owning_jar").getAsString()
                    + (primary != null ? " (" + primary + ")" : ""));
        }
        return new Classification(
                "loader",
                FK_PLATFORM_MISMATCH,
                primary,
                primary,
                null,
                hints,
                details);
    }

    /**
     * A class built for Java 22 or newer met a server on Java 21 or newer. Minecraft before 26.1 runs on Java 21 and
     * 26.1 on Java 25, so "move the server to Java 22" is the wrong answer: the words name both Javas and the mod.
     * Java 25 is left out: a Java 25 class may be a 26.1 mod on a server that should move to Java 25 (LL4 task 15).
     */
    static boolean isJavaTooNew(int compiledJava, int runtimeJava) {
        return compiledJava > 21 && compiledJava != 25 && runtimeJava >= 21;
    }

    private static void javaTooNewHints(JsonArray hints, int compiledJava) {
        hints.add(hint("java_version_1"));
        hints.add(hint("java_too_new_2"));
        hints.add(hint("java_too_new_3", "needs", String.valueOf(compiledJava)));
    }

    /**
     * The loader's own Java words: its class reader met a class for Java 22 or newer ("Unsupported class file major
     * version 66"), or it refused an older Java ("Current Java is 17 but we require at least 21"). No class names a
     * mod, so none is blamed.
     */
    private static Classification javaVersionFromLoader(String scanText) {
        Matcher asm = ASM_MAJOR_VERSION.matcher(scanText);
        if (asm.find()) {
            int compiledJava = Integer.parseInt(asm.group(1)) - 44;
            JsonObject details = new JsonObject();
            details.addProperty("compiled_java", compiledJava);
            details.addProperty("java_too_new", true);
            JsonArray hints = new JsonArray();
            javaTooNewHints(hints, compiledJava);
            return new Classification("loader", FK_PLATFORM_MISMATCH, null, null, null, hints, details);
        }
        Matcher req = REQUIRES_NEWER_JAVA.matcher(scanText);
        if (req.find()) {
            int hostJava = Integer.parseInt(req.group(1));
            int requiredJava = Integer.parseInt(req.group(2));
            if (hostJava >= requiredJava) {
                return null;
            }
            JsonObject details = new JsonObject();
            details.addProperty("required_java", requiredJava);
            details.addProperty("host_java", hostJava);
            JsonObject javaMismatch = new JsonObject();
            javaMismatch.addProperty("compiled_java", requiredJava);
            javaMismatch.addProperty("runtime_java", hostJava);
            details.add("java_mismatch", javaMismatch);
            JsonArray hints = new JsonArray();
            hints.add(hint("java_version_1"));
            hints.add(hint("java_version_2", "needs", String.valueOf(requiredJava), "runs", String.valueOf(hostJava)));
            return new Classification("loader", FK_PLATFORM_MISMATCH, null, null, null, hints, details);
        }
        Matcher module = MODULE_DESCRIPTOR_VERSION.matcher(scanText);
        if (module.find()) {
            int needs = Integer.parseInt(module.group(1)) - 44;
            JsonObject details = new JsonObject();
            details.addProperty("compiled_java", needs);
            JsonObject javaMismatch = new JsonObject();
            javaMismatch.addProperty("compiled_java", needs);
            details.add("java_mismatch", javaMismatch);
            JsonArray hints = new JsonArray();
            hints.add(hint("java_version_module", "needs", String.valueOf(needs)));
            return new Classification("loader", FK_PLATFORM_MISMATCH, null, null, null, hints, details);
        }
        return null;
    }

    /** CA-15: Windows file lock. */
    static Classification classifyEnvLock(String scanText, String fallbackPrimary) {
        if (scanText == null) {
            return null;
        }
        Matcher m = ENV_LOCK.matcher(scanText);
        if (!m.find()) {
            m = ENV_LOCK_SESSION.matcher(scanText);
            if (!m.find()) {
                return null;
            }
        }
        String path = m.group(1);
        JsonObject details = new JsonObject();
        details.addProperty("locked_path", path);
        JsonArray hints = new JsonArray();
        hints.add("Stop other Java/Minecraft instances (and close Explorer previews / antivirus locks) holding: "
                + path);
        String pathLower = path.toLowerCase(Locale.ROOT);
        if (pathLower.endsWith("session.lock") || pathLower.contains("session.lock")) {
            hints.add("Stop the other server or program that uses this folder, then start again. Back up the world first. Do not delete session.lock unless you are sure nothing else is running.");
        } else {
            hints.add("If the lock persists after all Minecraft/Java processes are closed, reboot once, then start the server.");
        }
        return new Classification(
                "host_resource",
                FK_ENV_LOCK,
                null,
                fallbackPrimary,
                null,
                hints,
                details);
    }

    /** CA-16 helper: heap, native or metaspace OOM kind (crash kind stays host_resource). */
    public static String resolveOomKind(String scanText, String combined) {
        String blob = ((scanText != null ? scanText : "") + " " + (combined != null ? combined : ""))
                .toLowerCase(Locale.ROOT);
        if (blob.contains("outofmemoryerror: metaspace")
                || blob.contains("outofmemoryerror: compressed class space")) {
            return "metaspace";
        }
        if (blob.contains("direct buffer memory")
                || blob.contains("unable to create new native thread")
                || blob.contains("unable to create native thread")
                || blob.contains("insufficient memory for the java runtime")
                || blob.contains("native memory allocation")) {
            return "native";
        }
        return "heap";
    }

    public static boolean isNativeOom(String scanText, String combined) {
        String blob = ((scanText != null ? scanText : "") + " " + (combined != null ? combined : ""))
                .toLowerCase(Locale.ROOT);
        return blob.contains("insufficient memory for the java runtime")
                || blob.contains("native memory allocation");
    }

    private static String resolveMixinMod(ClassifyContext ctx, String config) {
        if (ctx == null || config == null) {
            return null;
        }
        return ctx.mixinIndexOrEmpty().resolve(config).map(MixinConfigIndex.Hit::modId).orElse(null);
    }

    private static List<String> extractMixinConfigs(String line) {
        List<String> configs = new ArrayList<>();
        if (line == null) {
            return configs;
        }
        Matcher json = MIXIN_JSON_TOKEN.matcher(line);
        while (json.find()) {
            String token = json.group();
            // "pl:mixin:APP:x.mixins.json:Class" in a frame lists the mixins of a class, whether they failed or not.
            if (token.toLowerCase(Locale.ROOT).contains("refmap") || line.startsWith("APP:", Math.max(json.start() - 4, 0))) {
                continue;
            }
            configs.add(token);
        }
        return configs;
    }

    private static boolean isVanillaPackage(String pkg) {
        if (pkg == null || pkg.isBlank()) {
            return false;
        }
        String p = pkg.replace('/', '.').toLowerCase(Locale.ROOT);
        return p.startsWith("net.minecraft")
                || p.startsWith("com.mojang")
                || p.equals("minecraft");
    }

    private static String modVersion(JsonArray mods, String id) {
        if (mods == null || id == null) {
            return null;
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            String mid = Json.str(mod, "id", null);
            if (mid == null) {
                mid = Json.str(mod, "mod_id", null);
            }
            if (id.equalsIgnoreCase(mid)) {
                return Json.str(mod, "version", null);
            }
        }
        return null;
    }

    // A frame line may start with a layer name that holds a space, such as "LAYER PLUGIN/alpha@4/com.x.Y.z(".
    private static final Pattern STACK_FRAME = Pattern.compile("\\bat\\s+(?:[A-Z]+(?: [A-Z]+)*/)?(\\S+?)\\(");

    /**
     * True when a mod is linked to the crash or the stack holds a frame outside the framework prefixes
     * (list.frames.framework_prefixes). The loader rule fires only when this is false (LL4 patch 11).
     */
    static boolean hasModFrame(JsonObject crash, String scanText, String primary) {
        if (primary != null) {
            return true;
        }
        // A parsed crash report keeps its frames in stack_frames (method, source, mod_id), not as "at x(" lines.
        if (crash != null && crash.has("stack_frames") && crash.get("stack_frames").isJsonArray()) {
            for (JsonElement el : crash.getAsJsonArray("stack_frames")) {
                if (el.isJsonObject() && isModFrameRow(el.getAsJsonObject())) {
                    return true;
                }
            }
        }
        if (scanText == null || scanText.isBlank()) {
            return false;
        }
        Matcher m = STACK_FRAME.matcher(scanText);
        while (m.find()) {
            String cls = FramePackages.classPart(m.group(1));
            // A real frame names a class in a package. Prose such as "at startup(foo)" has no dot.
            if (cls.indexOf('.') > 0 && !FramePackages.isFramework(cls)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isModFrameRow(JsonObject frame) {
        String modId = Json.str(frame, "mod_id", null);
        if (modId != null && !modId.isBlank() && !VANILLA_IDS.contains(modId.toLowerCase(Locale.ROOT))) {
            return true;
        }
        String cls = FramePackages.classPart(Json.str(frame, "method", ""));
        return cls.indexOf('.') > 0 && !FramePackages.isFramework(cls);
    }

    /**
     * The answer for crash.mod.client-on-server if it wins. The rule decides whether the crash is this kind; this only
     * names the mod and words the fix. The mod is the parsed primary mod, else the first mod whose own failure line names
     * a client class. A package word of a frame names none. No mod found means no candidate.
     */
    static Classification classifyClientOnServer(String scanText, ClassifyContext cx, String primary) {
        String mod = primary;
        List<String> failing = clientClassFailingMods(scanText);
        if (mod == null && !failing.isEmpty()) {
            mod = failing.get(0);
        }
        if (mod == null) {
            return null;
        }
        JsonArray hints = new JsonArray();
        JsonObject details = null;
        // Only mods the lists or the side scorer confirm as client-only go in the flat "remove" list. A server mod
        // with a dist bug fails with the same line, so the rest get the hedged sentence.
        List<String> confirmed = failing.stream().filter(id -> confirmedClientOnly(cx, id)).toList();
        hints.add(hint("backup_first"));
        if (confirmed.size() >= 2) {
            details = new JsonObject();
            JsonArray ids = new JsonArray();
            confirmed.forEach(ids::add);
            details.add("client_only_mods", ids);
            hints.add(hint("client_only_mods", "mods", String.join(", ", confirmed)));
            hints.add(hint("client_only_keep_on_clients"));
            for (String id : failing) {
                if (!confirmed.contains(id)) {
                    hints.add(clientOnServerStep(cx, id));
                }
            }
        } else {
            Set<String> ids = new java.util.LinkedHashSet<>();
            ids.add(mod);
            if (primary == null || failing.contains(mod)) {
                ids.addAll(failing);
            }
            if (confirmedClientOnly(cx, mod)) {
                details = new JsonObject();
                details.addProperty("client_only", "mod");
            }
            ids.forEach(id -> hints.add(clientOnServerStep(cx, id)));
            if (ids.stream().anyMatch(id -> confirmedClientOnly(cx, id))) {
                hints.add(hint("client_only_keep_on_clients"));
            }
        }
        return new Classification("mod", "mod_client_on_server", mod, mod, null, hints, details);
    }

    private static boolean confirmedClientOnly(ClassifyContext cx, String id) {
        return ModListGate.isBuiltinClientOnly(id) || scoredClientOnly(cx, id);
    }

    private static String clientOnServerStep(ClassifyContext cx, String id) {
        return confirmedClientOnly(cx, id) ? hint("client_only_mod", "mod", id)
                : RulebookText.say("text.crash.client_on_server.fix", RulebookText.values("mod", id));
    }

    private static final Pattern THROWN_LINE = Pattern.compile("^\\s*(?:[A-Za-z_$][\\w$]*\\.)+[A-Za-z_$][\\w$]*(?:Exception|Error)\\b");

    /** True when a line of the text names a client class, as the failure line of a mod would. */
    public static boolean namesClientClass(String text) {
        return text.lines().anyMatch(line -> !clientClassFailingMods("x: " + line.strip()).isEmpty());
    }

    /**
     * True when the text about the decided mod shows another failure than the client class, so the client class is of
     * something else: the loader's own words about it state another exception, or the fatal log entries about it name no
     * client class.
     */
    private static boolean clientClassElsewhere(JsonObject crash, String mod) {
        dev.mcstatus.watchtower.core.collect.log.LogFatalCrash lists =
                dev.mcstatus.watchtower.core.collect.log.LogFatalCrash.active();
        boolean log = "latest_log".equals(Json.str(crash, "source", null));
        String excerpt = Json.str(crash, "log_excerpt", null);
        String said = lists.bulletText(log ? lists.fatalText(excerpt) : Json.str(crash, "loader_said", null), mod);
        if (said.lines().anyMatch(l -> THROWN_LINE.matcher(l).find())) {
            return !namesClientClass(said);
        }
        if (!log) {
            return false;
        }
        String frame = "transformer/" + mod + "@";
        List<String> about = lists.fatalEntryTexts(excerpt).stream()
                .filter(e -> e.toLowerCase(Locale.ROOT).contains(frame) || !lists.bulletText(e, mod).isEmpty()).toList();
        return !about.isEmpty() && about.stream().noneMatch(CrashClassifier::namesClientClass);
    }

    /**
     * Mod ids from the report's failure detail ("id: text" lines, see CrashReportParser.failureDetail) whose error text
     * names a Minecraft client class. Two or more means several client-only mods sit on the server. The line shape is
     * the rulebook list {@code list.crash.client_class_lines}.
     */
    static List<String> clientClassFailingMods(String scanText) {
        List<String> out = new ArrayList<>();
        if (scanText == null) {
            return out;
        }
        for (Pattern linePattern : dev.mcstatus.watchtower.core.collect.LogDetectionLists.clientClassLines()) {
            Matcher m = linePattern.matcher(scanText);
            while (m.find()) {
                if (!out.contains(m.group(1))) {
                    out.add(m.group(1));
                }
            }
        }
        return out;
    }

    /** One fix hint, from the rulebook text key {@code text.crash.hint.<name>}. */
    private static String hint(String name, Object... values) {
        return RulebookText.say("text.crash.hint." + name, RulebookText.values(values));
    }

    /** Fix hints for a compressed data file that would not read (LL4 task 12 audit patch 15). */
    private static JsonArray hintsDataFile() {
        return toArray(List.of(hint("data_file_1"), hint("data_file_2"), hint("data_file_3")));
    }

    private static final java.util.regex.Pattern MEMORY_LINE = java.util.regex.Pattern.compile(
            "^\\s*(.+?)\\s*/\\s*(.+?)\\s+up to\\s+(.+?)\\s*$");
    private static final java.util.regex.Pattern MEMORY_BRACKET = java.util.regex.Pattern.compile("\\(([^)]*)\\)");
    private static final java.util.regex.Pattern MEMORY_FIGURE = java.util.regex.Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s*(bytes|[KMGT]i?B)\\b", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** One figure of the Memory line as {@code [MiB, text]}, preferring the readable one in brackets; null when none. */
    private static Object[] memoryFigure(String part) {
        java.util.regex.Matcher paren = MEMORY_BRACKET.matcher(part);
        String from = paren.find() ? paren.group(1) : part;
        java.util.regex.Matcher m = MEMORY_FIGURE.matcher(from);
        if (!m.find()) {
            return null;
        }
        double n = Double.parseDouble(m.group(1));
        String unit = m.group(2);
        String u = unit.toLowerCase(Locale.ROOT);
        double mib = u.equals("bytes") ? n / 1048576.0
                : u.startsWith("k") ? n / 1024.0
                : u.startsWith("g") ? n * 1024.0
                : u.startsWith("t") ? n * 1048576.0 : n;
        return new Object[] {mib, m.group(1) + " " + unit};
    }

    /**
     * Fix hints for an out-of-memory crash. A heap crash whose report shows the heap well under its limit
     * (used under 80 percent of max, from the Memory line) does not get the "raise -Xmx" advice.
     */
    static JsonArray hintsOom(String oomKind, String combined, String memoryLine) {
        if ("heap".equals(oomKind) && combined != null && combined.contains("java heap space") && memoryLine != null) {
            java.util.regex.Matcher m = MEMORY_LINE.matcher(memoryLine);
            if (m.find()) {
                Object[] used = memoryFigure(m.group(1));
                Object[] max = memoryFigure(m.group(3));
                if (used != null && max != null && (double) max[0] > 0 && (double) used[0] < 0.8 * (double) max[0]) {
                    // text-ids: text.crash.hint.oom_heap_lowuse_1, text.crash.hint.oom_heap_lowuse_2
                    return toArray(List.of(hint("oom_heap_lowuse_1", "used", (String) used[1], "max", (String) max[1]),
                            hint("oom_heap_lowuse_2")));
                }
            }
        }
        return hintsOom(oomKind);
    }

    static JsonArray hintsOom(String oomKind) {
        if ("metaspace".equals(oomKind)) {
            return toArray(List.of(hint("oom_metaspace_1"), hint("oom_metaspace_2"), hint("oom_metaspace_3")));
        }
        if ("native".equals(oomKind)) {
            return toArray(List.of(hint("oom_native_1"), hint("oom_native_2"), hint("oom_native_3")));
        }
        return toArray(List.of(hint("oom_heap_1"), hint("oom_heap_2"), hint("oom_heap_3")));
    }

    /**
     * Fix hints when the OS / container OOM-killer terminated the JVM (no Minecraft crash report).
     */
    public static JsonArray hintsExternalKillOom() {
        return toArray(List.of(hint("external_kill_oom_1"), hint("external_kill_oom_2"),
                hint("external_kill_oom_3"), hint("external_kill_oom_4")));
    }

    /**
     * Fix hints when the process was force-killed from outside (panel watchdog / SIGKILL) with no crash report.
     *
     * @param kernelLogReadable when false, also warn that an OOM kill cannot be ruled out
     */
    public static JsonArray hintsExternalKillPanel(boolean kernelLogReadable) {
        List<String> hints = new ArrayList<>();
        hints.add(hint("external_kill_panel_1"));
        hints.add(hint("external_kill_panel_2"));
        hints.add(hint("external_kill_panel_3"));
        if (!kernelLogReadable) {
            hints.add(hint("external_kill_panel_kernel"));
        }
        return toArray(hints);
    }

    private static String stripTrailingPunct(String s) {
        if (s == null) {
            return null;
        }
        return s.replaceAll("[,:;]+$", "").strip();
    }

    private static String categoryToFailureKind(String category) {
        if (category == null) {
            return FK_UNKNOWN;
        }
        return switch (category) {
            case "mod" -> FK_MOD_RUNTIME;
            case "host_resource" -> FK_HOST_RESOURCE;
            case "loader" -> FK_LOADER;
            default -> FK_UNKNOWN;
        };
    }


    /** The one out-of-memory check. Input must be lower-case. */
    public static boolean isOom(String combined) {
        return combined.contains("outofmemoryerror")
                || combined.contains("java heap space")
                || combined.contains("direct buffer memory")
                || combined.contains("gc overhead limit")
                || combined.contains("unable to create new native thread")
                || combined.contains("unable to create native thread")
                || combined.contains("native memory allocation")
                || combined.contains("insufficient memory for the java runtime");
    }



    /**
     * Shared mod-load phrase test (sprint R34). Input must be lower-case.
     *
     * <p>Callers: {@code isModLoad} (crash reports) and {@code StartupProfileScanner}
     * (boot windows). Boot lines go here, never to {@code isModLoad}. R10 removed the
     * narrator's copy. Copies still live in {@code ModErrorCategory},
     * {@code DrCrashLoopAnalyzer}, {@code DrLogCorrelation} and the dr-viewer.
     */
    public static boolean hasModLoadPhrase(String lowerText) {
        return lowerText != null
                && (lowerText.contains("modloadingcrash")
                || lowerText.contains("mod loading has failed")
                || lowerText.contains("modloadingexception")
                || lowerText.contains("fmlmodloading")
                || lowerText.contains("mod loading error"));
    }

    /** The one mod-load check for crash rows. Input {@code combined} must be lower-case. */
    static boolean isModLoad(String combined, String failure, String exception) {
        if (hasModLoadPhrase(combined)) {
            return true;
        }
        if (failure != null && failure.toLowerCase(Locale.ROOT).contains("mod")) {
            return true;
        }
        return exception != null && (exception.contains("ModLoading") || exception.contains("ModException"));
    }

    private static String stallModFrom(JsonObject crash, String primary, String stackText, String combined, Set<String> known) {
        String existing = sanitizeModId(Json.str(crash, "stall_mod_id", null), known);
        if (existing != null && PREGEN_STALL_MODS.contains(existing)) {
            return existing;
        }
        if (primary != null && PREGEN_STALL_MODS.contains(primary)) {
            return primary;
        }
        if (ownerCut(crash)) {
            return null;
        }
        // A mod counts only when its frames are on the Server thread. A mention in the text, or a frame of another
        // thread in the dump, does not prove it held the tick (LL4 patch 13).
        String serverStack = stackText == null ? "" : CrashReportParser.serverThreadView(stackText).toLowerCase(Locale.ROOT);
        for (String id : PREGEN_STALL_MODS) {
            if (hasWord(serverStack, id)) {
                return id;
            }
        }
        // Pre-crash chunk_gen hint (optional enrichment path)
        if (crash.has("pre_crash") && crash.get("pre_crash").isJsonObject()) {
            JsonObject pre = crash.getAsJsonObject("pre_crash");
            if (pre.has("chunk_gen") && pre.get("chunk_gen").isJsonObject()) {
                JsonObject cg = pre.getAsJsonObject("chunk_gen");
                String source = Json.str(cg, "source", null);
                if (source != null) {
                    String s = source.toLowerCase(Locale.ROOT);
                    if (s.contains("squaremap")) {
                        return "squaremap";
                    }
                    if (s.contains("bluemap")) {
                        return "bluemap";
                    }
                    if (s.contains("chunky")) {
                        return "chunky";
                    }
                }
            }
        }
        return null;
    }

    /** The id as a whole word, so a frame of another mod (chunkyborder) is not read as chunky. */
    private static boolean hasWord(String text, String id) {
        for (int at = text.indexOf(id); at >= 0; at = text.indexOf(id, at + 1)) {
            int end = at + id.length();
            boolean opens = at == 0 || !isConfigChar(text.charAt(at - 1)) || text.charAt(at - 1) == '.';
            boolean closes = end == text.length() || !isConfigChar(text.charAt(end)) || text.charAt(end) == '.';
            if (opens && closes) {
                return true;
            }
        }
        return false;
    }

    private static String stackBlob(JsonObject crash) {
        String light = Json.str(crash, "light_stack", null);
        if (light != null && !light.isBlank()) {
            return light;
        }
        if (crash == null || !crash.has("stack_frames") || !crash.get("stack_frames").isJsonArray()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (JsonElement el : crash.getAsJsonArray("stack_frames")) {
            if (el.isJsonObject()) {
                JsonObject o = el.getAsJsonObject();
                if (o.has("method")) {
                    sb.append(o.get("method").getAsString()).append(' ');
                }
                if (o.has("mod_id")) {
                    sb.append(o.get("mod_id").getAsString()).append(' ');
                }
            }
        }
        return sb.toString();
    }

    private static final Pattern NOT_READY_MESSAGE = Pattern.compile(
            "(?i)\\b(?:is|was|are|not yet|isn't)?\\s*not\\s+(?:yet\\s+)?(?:loaded|ready|initiali[sz]ed|available|started|registered)\\b");
    private static final Pattern MOD_FRAME = Pattern.compile(
            "TRANSFORMER/([a-z][\\w-]*)@[^/\\s]+/([\\w.$]+)\\.[\\w$<>]+(?=[\\s(]|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PROVIDER_CLASS = Pattern.compile("(Provider|Api|API|Accessor)$");

    /**
     * {@code lacks} false: {@code mod} called a method that {@code other} does not have. {@code lacks} true: {@code mod}
     * does not have a method that {@code other} asked it for.
     */
    private record LinkMismatch(boolean lacks, String mod, String other) {
    }

    /**
     * A missing method between two mods (LL4 G3), from the parser's {@code link_error}, or null. Both owners are proven by
     * the report (a TRANSFORMER frame in the same package) or by the jar class index, when exactly one installed mod owns
     * the package. A package word is never an owner.
     */
    private static LinkMismatch linkMismatch(JsonObject crash, ClassifyContext ctx, Set<String> known) {
        if (crash == null || !crash.has("link_error") || !crash.get("link_error").isJsonObject()) {
            return null;
        }
        JsonObject e = crash.getAsJsonObject("link_error");
        boolean lacks = "abstract_method".equals(Json.str(e, "kind", null));
        String mod = lacks ? linkOwner(e, "receiver", ctx, known) : Json.str(e, "caller", null);
        String other = linkOwner(e, "target", ctx, known);
        if (mod == null || other == null || mod.equals(other) || VANILLA_IDS.contains(other)) {
            return null;
        }
        return new LinkMismatch(lacks, mod, other);
    }

    private static String linkOwner(JsonObject e, String key, ClassifyContext ctx, Set<String> known) {
        String id = Json.str(e, key, null);
        String cls = Json.str(e, key + "_class", null);
        return id != null || cls == null || known == null ? id : classOwner(cls, ctx, known);
    }

    /**
     * When the mod that threw is only a provider that was not ready yet, the fault is in the mod that called it.
     * Returns {thrower, caller}: the first mod frame, and the first later frame from a different mod. Null unless the
     * message says "not loaded / not ready" and the throwing class is a provider, API or accessor, and another
     * mod called it.
     */
    private static String[] calledTooEarly(String exception, String scan, Set<String> known) {
        if (scan == null) {
            return null;
        }
        String ex = exception != null ? exception : "";
        String thrower = null;
        boolean provider = false;
        Matcher m = MOD_FRAME.matcher(scan);
        while (m.find()) {
            String id = sanitizeModId(m.group(1), known);
            if (id == null || VANILLA_IDS.contains(id) || FramePackages.isFramework(m.group(2))) {
                continue;
            }
            if (thrower == null) {
                thrower = id;
                String cls = m.group(2);
                provider = PROVIDER_CLASS.matcher(cls.substring(cls.lastIndexOf('.') + 1)).find();
                if (!provider || !NOT_READY_MESSAGE.matcher(ex).find()) {
                    return null;
                }
            } else if (!id.equals(thrower)) {
                return new String[] {thrower, id};
            }
        }
        return null;
    }

    /** G-13: reject placeholder / useless mod ids. */
    public static String sanitizeModId(String raw) {
        return sanitizeModId(raw, null);
    }

    /**
     * Same, and an id the server has installed passes even when its shape is odd (a leading digit, say). The set holds
     * lower-case ids; null or empty means no list is known and only the id shape counts.
     */
    public static String sanitizeModId(String raw, Set<String> installed) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.strip();
        if (s.endsWith(".jar")) {
            s = s.substring(0, s.length() - 4);
        }
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) {
            s = s.substring(slash + 1);
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (PLACEHOLDER_MOD_IDS.contains(lower) || lower.contains("<no mod")) {
            return null;
        }
        if (lower.startsWith("java.") || lower.equals("error")) {
            return null;
        }
        // Jar names carry versions and loader tags after the id: supplementaries-1.21-3.2.0-neoforge
        while (s.contains("-")) {
            String tail = s.substring(s.lastIndexOf('-') + 1);
            if (!tail.matches(".*\\d.*") && !JAR_SUFFIX_TAGS.contains(tail.toLowerCase(Locale.ROOT))) {
                break;
            }
            s = s.substring(0, s.lastIndexOf('-'));
            lower = s.toLowerCase(Locale.ROOT);
        }
        if (PLACEHOLDER_MOD_IDS.contains(lower) || VANILLA_IDS.contains(lower)) {
            return null;
        }
        // A mod id is lower case letters, digits, underscore, dot and hyphen, and starts with a letter. "no file info" and
        // display names such as "[xx] some-mod" are not ids (LL4 task 7).
        if (!lower.matches("[a-z][a-z0-9_.-]*")) {
            return installed != null && installed.contains(lower) ? lower : null;
        }
        return lower;
    }

    private static final Pattern FABRIC_JAR = Pattern.compile(
            "([\\w.+()\\[\\] -]{1,200}\\.jar) is a Fabric mod and cannot be loaded", Pattern.CASE_INSENSITIVE);

    /** A crash can list several loading failures. A Fabric jar on a NeoForge server gets its own advice. */
    private static void addFabricJarHints(JsonArray hints, String text) {
        Matcher m = FABRIC_JAR.matcher(text);
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        while (m.find()) {
            String jar = m.group(1).strip();
            if (jar.contains("/")) {
                jar = jar.substring(jar.lastIndexOf('/') + 1);
            }
            if (seen.add(jar)) {
                hints.add(hint("fabric_jar", "jar", jar));
            }
        }
    }

    private static final Pattern FIRST_WORD = Pattern.compile("\\S+");

    /** "Mod X requires Y 1.3 or above. Currently, Y is not installed": add or update Y, do not remove X. */
    static Classification classifyMissingDependency(String text, String fallbackPrimary) {
        return classifyMissingDependency(text, fallbackPrimary, null);
    }

    static Classification classifyMissingDependency(String text, String fallbackPrimary, ClassifyContext ctx) {
        if (text == null) {
            return null;
        }
        java.util.LinkedHashSet<Need> read = new java.util.LinkedHashSet<>();
        List<Unread> unread = new ArrayList<>();
        readNeeds(text, read, unread);
        List<Need> pairs = List.copyOf(read);
        if (pairs.isEmpty()) {
            return unread.isEmpty() ? null : quotedRequirements(unread, text, ctx, null);
        }
        // The log lists pairs (mod, missing dependency, version). They are never merged: a pair keeps its own
        // version, and every pair is decided for itself (review of LL4 task 9, round 2).
        java.util.LinkedHashSet<String> requirers = new java.util.LinkedHashSet<>();
        pairs.forEach(p -> requirers.add(p.mod()));
        if (!unread.isEmpty()) {
            return quotedRequirements(unread, text, ctx, classifyDependencyPairs(pairs, requirers, text, ctx));
        }
        if (pairs.size() > 1) {
            return classifyDependencyPairs(pairs, requirers, text, ctx);
        }
        Need need = pairs.get(0);
        String modId = need.mod();
        String dep = need.dep();
        String minVersion = need.version();
        JsonObject details = new JsonObject();
        details.addProperty("missing_mod_id", dep);
        details.addProperty("min_version", minVersion);
        if (need.bounded()) {
            details.addProperty("range", need.range());
        }
        // The state line comes from places 6 and 7 of mod_load_failed in list.log.mod_errors.
        InstalledState state = installedState(text, dep);
        String installed = state == null ? null : state.version();
        if (state != null) {
            details.addProperty("installed_version", installed);
        }
        JsonArray hints = new JsonArray();
        hints.add(hint("backup_first"));
        // A client-only dependency (sodium for a sodium add-on) or a client-only failing mod never belongs on a
        // server: the fix is to remove the failing mod, not to install the dependency.
        boolean depClientOnly = ModListGate.isBuiltinClientOnly(dep);
        // The failing mod is on disk, so the mod-side scorer may already have put it in its confident client-only
        // bucket (side_score on the mod row). The missing dependency is not on disk, so only the list can name it.
        boolean modClientOnly = ModListGate.isBuiltinClientOnly(modId) || scoredClientOnly(ctx, modId);
        if (depClientOnly || modClientOnly) {
            details.addProperty("client_only", depClientOnly ? "dependency" : "mod");
            // Only the mod the log names as failed. Another client-only mod on the server that did not fail can stay.
            hints.add(depClientOnly
                    ? hint("client_only_dependency", "mod", modId, "dep", dep)
                    : hint("client_only_mod", "mod", modId));
            hints.add(hint("client_only_keep_on_clients"));
            addFabricJarHints(hints, text);
            return new Classification("mod", FK_MOD_LOAD_DEPENDENCY, modId,
                    modId, null, hints, details);
        }
        String who = "the " + modId + " version";
        if (isPlatform(dep)) {
            hints.add(hint("dependency_platform", "mod", modId, "platform", dependencyName(dep), "range", need.range()));
        } else if (need.bounded()) {
            hints.add(rangeHint(dep, need, state));
            hints.add("Or put back " + who + " that worked before.");
        } else if (!details.has("installed_version")) {
            hints.add("Install or update " + dep + " to " + minVersion + " or newer, then restart.");
            hints.add("Or put back " + who + " that worked before.");
        } else if (installed != null) {
            hints.add("Update " + dep + " to " + minVersion + " or newer (the server has " + installed + "), then restart.");
            hints.add("Or put back " + who + " that worked before.");
        } else {
            hints.add("Install " + dep + " " + minVersion + " or newer in mods/, then restart.");
            hints.add("Or put back the " + modId + " version that worked before, or remove " + modId + ".");
        }
        addFabricJarHints(hints, text);
        return new Classification("mod", FK_MOD_LOAD_DEPENDENCY, modId, modId, null, hints, details);
    }

    private static String joinWithAnd(List<String> items) {
        return items.size() < 2 ? String.join("", items)
                : String.join(", ", items.subList(0, items.size() - 1)) + " and " + items.get(items.size() - 1);
    }

    /** Adds the item unless the list has it. */
    private static void addOnce(List<String> list, String item) {
        if (!list.contains(item)) {
            list.add(item);
        }
    }

    /**
     * Several pairs: one backup step, the mods that leave, then one step per dependency of the mods that stay. The
     * mods that leave are decided first, so none of them gets an install step for its other needs.
     */
    private static Classification classifyDependencyPairs(List<Need> pairs, Set<String> requirers, String text,
            ClassifyContext ctx) {
        // Client-only mods leave, and so does a mod that needs a client-only mod itself. A mod that needs one of those
        // does not: the log does not prove that the version it asks for would leave too.
        Set<String> leaving = new java.util.LinkedHashSet<>();
        Set<String> clientOnly = new java.util.HashSet<>();
        for (String mod : requirers) {
            if (ModListGate.isBuiltinClientOnly(mod) || scoredClientOnly(ctx, mod)) {
                clientOnly.add(mod);
                leaving.add(mod);
            }
        }
        for (Need p : pairs) {
            if (ModListGate.isBuiltinClientOnly(p.dep())) {
                leaving.add(p.mod());
            }
        }
        JsonArray hints = new JsonArray();
        hints.add(hint("backup_first"));
        // One reason per mod that leaves, in the order of the log: a client-only need first.
        java.util.LinkedHashMap<String, List<String>> byClientDep = new java.util.LinkedHashMap<>();
        List<String> told = new ArrayList<>();
        for (Need p : pairs) {
            if (ModListGate.isBuiltinClientOnly(p.dep()) && !told.contains(p.mod())) {
                told.add(p.mod());
                byClientDep.computeIfAbsent(p.dep(), k -> new ArrayList<>()).add(p.mod());
            }
        }
        byClientDep.forEach((dep, mods) -> hints.add(mods.size() > 1
                ? hint("client_only_dependency_many", "mods", joinWithAnd(mods), "dep", dep)
                : hint("client_only_dependency", "mod", mods.get(0), "dep", dep)));
        for (String mod : requirers) {
            if (clientOnly.contains(mod) && !told.contains(mod)) {
                told.add(mod);
                hints.add(hint("client_only_mod", "mod", mod));
            }
        }
        // The steps of the mods that stay, one per dependency that stays. The game, the loader and Java are never
        // installed as a mod.
        java.util.LinkedHashMap<String, List<Need>> byDep = new java.util.LinkedHashMap<>();
        for (Need p : pairs) {
            if (!leaving.contains(p.mod()) && !leaving.contains(p.dep())) {
                byDep.computeIfAbsent(p.dep(), k -> new ArrayList<>()).add(p);
            }
        }
        List<String> putBack = new ArrayList<>();
        for (var entry : byDep.entrySet()) {
            String dep = entry.getKey();
            if (isPlatform(dep)) {
                java.util.LinkedHashMap<String, List<String>> byVersion = new java.util.LinkedHashMap<>();
                for (Need p : entry.getValue()) {
                    addOnce(byVersion.computeIfAbsent(p.range(), k -> new ArrayList<>()), p.mod());
                }
                byVersion.forEach((range, mods) -> hints.add(mods.size() > 1
                        ? hint("dependency_platform_many", "mods", joinWithAnd(mods), "platform", dependencyName(dep), "range", range)
                        : hint("dependency_platform", "mod", mods.get(0), "platform", dependencyName(dep), "range", range)));
                continue;
            }
            Need first = entry.getValue().get(0);
            String version = first.version();
            boolean same = true;
            java.util.Map<String, List<String>> byMod = new java.util.LinkedHashMap<>();
            for (Need p : entry.getValue()) {
                same &= p.sameRange(first);
                addOnce(byMod.computeIfAbsent(p.mod(), k -> new ArrayList<>()), p.bounded() ? p.range() : p.version());
                addOnce(putBack, p.mod());
            }
            InstalledState state = installedState(text, dep);
            if (!same) {
                // "alphamod: 2.0 and 3.0, betamod: 4.0": each mod once, with every version it asks for.
                List<String> each = new ArrayList<>();
                byMod.forEach((mod, versions) -> each.add(mod + ": " + joinWithAnd(versions)));
                hints.add(hint("dependency_install_versions", "dep", dep, "list", String.join(", ", each)));
            } else if (first.bounded()) {
                hints.add(rangeHint(dep, first, state));
            } else if (state == null) {
                hints.add(hint("dependency_install", "dep", dep, "version", version));
            } else if (state.version() == null) {
                hints.add(hint("dependency_add", "dep", dep, "version", version));
            } else {
                hints.add(hint("dependency_update", "dep", dep, "version", version, "has", state.version()));
            }
        }
        if (putBack.size() == 1) {
            hints.add(hint("dependency_put_back", "mod", putBack.get(0)));
        } else if (putBack.size() > 1) {
            hints.add(hint("dependency_put_back_many", "mods", joinWithAnd(putBack)));
        }
        if (!leaving.isEmpty()) {
            hints.add(hint("client_only_keep_on_clients"));
        }
        addFabricJarHints(hints, text);
        JsonArray pairRows = new JsonArray();
        for (Need p : pairs) {
            JsonObject row = new JsonObject();
            row.addProperty("mod", p.mod());
            row.addProperty("dependency", p.dep());
            row.addProperty("version", p.version());
            if (p.bounded()) {
                row.addProperty("range", p.range());
            }
            InstalledState state = installedState(text, p.dep());
            if (state != null) {
                row.addProperty("installed_version", state.version());
            }
            pairRows.add(row);
        }
        JsonArray requirerIds = new JsonArray();
        requirers.forEach(requirerIds::add);
        JsonObject details = new JsonObject();
        details.add("requiring_mods", requirerIds);
        details.add("dependency_pairs", pairRows);
        // One mod with several needs is the mod that failed. Several mods name none.
        String only = requirers.size() == 1 ? requirers.iterator().next() : null;
        return new Classification("mod", FK_MOD_LOAD_DEPENDENCY, only, only, null, hints, details);
    }

    /** What the log says is installed for a dependency: a version, or null for "not installed". */
    private record InstalledState(String version) {
    }

    /** The state line of a dependency (places 6 and 7 of mod_load_failed in list.log.mod_errors), or null when there is none. */
    private static InstalledState installedState(String text, String dep) {
        ModErrorPatterns patterns = ModErrorPatterns.active();
        String state = patterns.installedState(text, dep);
        if (state == null) {
            return null;
        }
        if (patterns.found(ModErrorCategory.MOD_LOAD_FAILED, 6, state)) {
            return new InstalledState(null);
        }
        Matcher word = FIRST_WORD.matcher(state);
        return new InstalledState(word.find() ? word.group().replaceAll("[.,;]+$", "").strip() : null);
    }

    private static String suspectModId(String modFile, String exception, String summary, Set<String> known) {
        String fromFile = sanitizeModId(modFile, known);
        if (fromFile != null) {
            return fromFile;
        }
        Matcher mod = MOD_LOADING.matcher(exception != null ? exception : "");
        if (mod.find()) {
            return sanitizeModId(mod.group(1).strip(), known);
        }
        Matcher fml = FML_MOD_ID.matcher((exception != null ? exception : "") + " " + (summary != null ? summary : ""));
        if (fml.find()) {
            return sanitizeModId(fml.group(1).strip(), known);
        }
        return null;
    }

    private static final Pattern BAD_JAR = Pattern.compile("zip|corrupt|invalid cen|end header");

    /** True when one text of the error names a jar file and says it cannot be read. The jar in a stack frame is no such proof. */
    private static boolean namesABadJar(JsonObject crash) {
        for (String key : crash == null ? List.<String>of() : List.of("exception", "root_exception", "failure_message")) {
            String text = Json.str(crash, key, "");
            text = text == null ? "" : text.toLowerCase(Locale.ROOT);
            if (text.contains(".jar") && BAD_JAR.matcher(text).find()) {
                return true;
            }
        }
        return false;
    }

    static JsonArray hintsMod(String suspectModId, String combined, JsonObject details, ClassifyContext ctx, String scanText) {
        return hintsMod(suspectModId, combined, details, ctx, scanText, null);
    }

    static JsonArray hintsMod(
            String suspectModId,
            String combined,
            JsonObject details,
            ClassifyContext ctx,
            String scanText,
            JsonObject crash) {
        List<String> hints = new ArrayList<>();
        boolean createContraption = details != null
                && CREATE_ISSUE_CONTRAPTION.equals(Json.str(details, "create_issue", null));
        String createVer = ctx != null ? modVersion(ctx.mods(), "create") : null;
        boolean nullAxis = createContraption && details.has("collider_null_axis")
                && details.get("collider_null_axis").getAsBoolean();
        if (suspectModId != null && "create".equals(suspectModId)) {
            if (nullAxis) {
                if (createVer != null && createVer.startsWith("6.0.10")) {
                    hints.add(hint("mod_create_null_axis_cause"));
                    hints.add(hint("mod_create_null_axis_fix"));
                } else {
                    hints.add(hint("mod_create_null_axis_other"));
                }
            } else if (createContraption) {
                hints.add(hint("mod_create_contraption_break"));
                hints.add(hint("mod_create_contraption_reduce"));
                if (createVer != null && createVer.startsWith("6.0.10")) {
                    hints.add(hint("mod_create_contraption_known_npe"));
                } else {
                    hints.add(hint("mod_create_contraption_update"));
                }
                List<String> colliderAddons = colliderMixinAddonsPresent(ctx);
                if (!colliderAddons.isEmpty()) {
                    hints.add(hint("mod_create_contraption_addons", "addons", String.join(", ", colliderAddons)));
                }
            } else {
                boolean outdated = details != null && details.has("modrinth_outdated")
                        && details.get("modrinth_outdated").getAsBoolean();
                if (outdated || (createVer != null && createVer.startsWith("6.0.10"))) {
                    hints.add(hint("mod_create_update_matching"));
                } else {
                    hints.add(hint("mod_create_inspect"));
                }
                hints.add(hint("mod_create_restart"));
                if (scanMentionsFlywheel(scanText) || scanMentionsFlywheel(combined)) {
                    hints.add(hint("mod_create_flywheel"));
                }
            }
        } else if (suspectModId != null) {
            hints.add(hint("mod_update_or_remove", "mod", suspectModId));
            if (namesABadJar(crash)) {
                hints.add(hint("mod_redownload_jar"));
            }
        } else {
            hints.add(hint("mod_open_report"));
            hints.add(hint("mod_update_or_remove_suspect"));
        }
        if (combined != null && combined.contains("mixin") && !createContraption) {
            hints.add(hint("mod_mixin_pair"));
        }
        return toArray(hints);
    }

    private static final List<String> COLLIDER_MIXIN_ADDONS = List.of(
            "createbigcannons", "aeronautics", "sable", "create_sa", "createaddition");

    private static List<String> colliderMixinAddonsPresent(ClassifyContext ctx) {
        List<String> found = new ArrayList<>();
        if (ctx == null || ctx.mods() == null) {
            return found;
        }
        for (String id : COLLIDER_MIXIN_ADDONS) {
            if (hasModId(ctx.mods(), id)) {
                found.add(id);
            }
        }
        return found;
    }

    private static boolean scoredClientOnly(ClassifyContext ctx, String modId) {
        if (ctx == null || ctx.mods() == null || modId == null) {
            return false;
        }
        JsonObject row = findModRow(ctx.mods(), modId);
        return row != null && "likely_removable".equals(Json.str(row, "side_score", ""));
    }

    /** The lower-cased ids of the installed mod rows (id or mod_id). */
    static Set<String> installedIdSet(JsonArray mods) {
        return installedIds(mods);
    }

    private static Set<String> installedIds(JsonArray mods) {
        Set<String> out = new java.util.HashSet<>();
        if (mods == null) {
            return out;
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            String id = Json.str(mod, "id", null);
            if (id == null) {
                id = Json.str(mod, "mod_id", null);
            }
            if (id != null) {
                out.add(id.toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    private static boolean hasModId(JsonArray mods, String id) {
        return modVersion(mods, id) != null || findModRow(mods, id) != null;
    }

    private static JsonObject findModRow(JsonArray mods, String id) {
        if (mods == null || id == null) {
            return null;
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            String mid = Json.str(mod, "id", null);
            if (mid == null) {
                mid = Json.str(mod, "mod_id", null);
            }
            if (id.equalsIgnoreCase(mid)) {
                return mod;
            }
        }
        return null;
    }

    private static boolean scanMentionsFlywheel(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("flywheel") || lower.contains("dev.engine_room.flywheel")
                || lower.contains("com.jozufozu.flywheel");
    }

    /**
     * Evidence-backed Create runtime subtype. Only set when stack/exception support it —
     * never infer from mod id alone.
     */
    static String detectCreateIssue(String scanText) {
        if (scanText == null || scanText.isBlank()) {
            return null;
        }
        if (CREATE_CONTRAPTION_EVIDENCE.matcher(scanText).find()) {
            return CREATE_ISSUE_CONTRAPTION;
        }
        return null;
    }

    static String exceptionClassFrom(String exception, String scanText) {
        if (exception != null && !exception.isBlank()) {
            String first = exception.strip();
            int colon = first.indexOf(':');
            String head = colon > 0 ? first.substring(0, colon).strip() : first;
            if (head.contains(".") && (head.endsWith("Exception") || head.endsWith("Error"))) {
                return head;
            }
            Matcher m = EXCEPTION_CLASS.matcher(exception);
            if (m.find()) {
                return m.group(1);
            }
        }
        if (scanText != null) {
            Matcher m = EXCEPTION_CLASS.matcher(scanText);
            if (m.find()) {
                return m.group(1);
            }
        }
        return null;
    }

    static JsonObject enrichModRuntimeDetailsForTest(String scanText, String linkedMod, String exception) {
        return enrichModRuntimeDetails(scanText, linkedMod, exception);
    }

    private static JsonObject enrichModRuntimeDetails(String scanText, String linkedMod, String exception) {
        JsonObject details = new JsonObject();
        String exClass = exceptionClassFrom(exception, scanText);
        if (exClass != null) {
            details.addProperty("exception_class", exClass);
        }
        if ("create".equalsIgnoreCase(linkedMod)) {
            String issue = detectCreateIssue(scanText);
            if (issue != null) {
                details.addProperty("create_issue", issue);
            }
            if (scanText != null && CREATE_NULL_AXIS.matcher(scanText).find()) {
                details.addProperty("collider_null_axis", true);
            }
            if (scanText != null) {
                Matcher hot = CREATE_HOT_FRAME.matcher(scanText);
                if (hot.find()) {
                    details.addProperty("hot_frame", hot.group(1) + "." + hot.group(2));
                }
            }
        }
        return details;
    }

    static JsonArray hintsWatchdogPregen(String stallMod) {
        List<String> hints = new ArrayList<>();
        hints.add(hint("watchdog_pregen_1"));
        hints.add(hint("watchdog_pregen_2", "mod", stallMod));
        hints.add(hint("watchdog_pregen_3"));
        return toArray(hints);
    }

    static JsonArray hintsWatchdog() {
        return toArray(List.of(hint("watchdog_1"), hint("watchdog_2"), hint("watchdog_3")));
    }

    private static JsonArray hintsNbt() {
        return toArray(List.of(
                "Stop the server and copy the whole world folder. Then find the file name in the lines around the error. If it is a region file (.mca), restore that file from a backup. If it is under playerdata, restore only that player's file. If it is level.dat, use level.dat_old.",
                "If you have no backup, removing a bad region file makes the game rebuild that area, and builds in it are lost.",
                "Check disk health; ZLIB/EOF errors often mean incomplete writes."));
    }


    private static JsonArray hintsLoader() {
        return toArray(List.of(
                "Look at the lines just above the crash in latest.log.",
                "Note what changed last, such as a new mod, an update, or a config edit.",
                "Back up the server first. Then undo the most recent change and start the server again."));
    }

    private static JsonArray hintsUnknown() {
        return toArray(List.of(
                "Read the full crash report under crash-reports/ for the root exception.",
                "Search the mod id or exception online or in your pack's issue tracker.",
                "Acknowledge after review if the crash is historical and already resolved."));
    }

    private static JsonArray toArray(List<String> hints) {
        JsonArray arr = new JsonArray();
        hints.forEach(arr::add);
        return arr;
    }

}
