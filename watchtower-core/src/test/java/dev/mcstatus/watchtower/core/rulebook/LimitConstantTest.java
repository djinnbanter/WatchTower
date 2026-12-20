package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Architecture test (R7 spec 3.5, rulings D5). Decision numbers and mod-id sets live in the rulebook, not in
 * Java. Two checks over an explicit class list:
 * <ul>
 *   <li>a numeric {@code static final} (field or array) must be on {@link #ALLOWED_NUMBERS};</li>
 *   <li>a {@code static final} collection or array built from string literals, or an inline
 *       {@code Set.of(...).contains(...)} (or {@code List.of}) of two or more id-like literals, must be on {@link #STAYS}.</li>
 * </ul>
 */
class LimitConstantTest {

    private static final String CORE = "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/";
    private static final String COMMON = "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/";

    /** Classes whose numeric constants are checked (spec 3.5). */
    private static final Map<String, String> NUMERIC_CLASSES = classes(
            "analyze/GcAdvisor", "analyze/RamSizingAdvisor", "analyze/PerformanceInsightEngine",
            "ops/IssuesLiveEvaluators", "analyze/WeeklyDigestBuilder", "analyze/SoftHangThreshold",
            "ops/LagIssueBuilder", "analyze/SafeRestartAdvisor", "analyze/RestartHygieneAdvisor",
            "collect/mods/ModSideScorer", "analyze/SecurityModScanner", "analyze/TechModHints",
            "analyze/ModListGate", "analyze/DiskNudgeEvaluator", "ops/issues/IssueLifecycle", "ops/issues/IssueKeys",
            "findings/IssueFactsProducer", "analyze/WorldPressureAnalyzer", "analyze/ChunkWritePressureAnalyzer",
            "collect/SparkBytebinImport", "collect/SparkCallTrees", "collect/SparkCollector",
            "collect/SparkHeapParser", "collect/spark/SparkParser", "collect/spark/SparkReader",
            "collect/spark/SparkModel", "collect/spark/SparkSummary", "collect/SparkProfileUpload",
            "collect/spark/SparkRecommendationBuilder", "collect/SparkRecRules", "collect/SparkSourceRules",
            "collect/SparkWorldRules", "collect/SparkProfileRules",
            "analyze/DiskIoLagAlign", "analyze/PerformanceContextMerger", "analyze/PerformanceBaselineTracker");

    /**
     * The Spark rule classes. Their literal comparison cuts live only in the frozen HEAD copy ({@code frozen}) and
     * the quiet test ({@code quiet}); those are the reference the rules are checked against, not decisions.
     */
    private static final List<String> FROZEN_COPY_CLASSES = List.of("SparkRecRules", "SparkWorldRules",
            "SparkProfileRules", "SparkSourceRules");

    /** Classes checked for mod-id sets: the numeric list plus every F1 class whose set joined a list. */
    private static final Map<String, String> SET_CLASSES = new java.util.LinkedHashMap<>(NUMERIC_CLASSES);

    static {
        SET_CLASSES.putAll(classes("collect/spark/SparkParser", "collect/spark/SparkReader",
                "collect/spark/SparkModel", "collect/spark/SparkSummary", "collect/spark/SparkRecommendationBuilder",
                "analyze/CrashClassifier"));
        SET_CLASSES.put("SparkAutoCaptureTrigger", COMMON + "SparkAutoCaptureTrigger.java");
    }

    /** Not decision thresholds: sample-size floors and list caps (spec 3.5, review fix 31 Oct). */
    private static final Map<String, String> ALLOWED_NUMBERS = Map.ofEntries(
            Map.entry("PerformanceInsightEngine.MIN_MINUTES_PER_HOUR_BUCKET", "sample floor for one hour bucket"),
            Map.entry("PerformanceInsightEngine.MAX_OUTLIER_MINUTES", "outlier trim width, maths not a verdict"),
            Map.entry("ModSideScorer.PROTECTION_DEPTH", "graph walk depth"),
            Map.entry("RestartHygieneAdvisor.MIN_CELL_SAMPLES", "sample count"),
            Map.entry("RestartHygieneAdvisor.MIN_SAMPLE_MINUTES", "sample count"),
            Map.entry("WeeklyDigestBuilder.MIN_SAMPLE_MINUTES", "sample count"),
            Map.entry("WeeklyDigestBuilder.MAX_NOTES_PER_DAY", "list cap"),
            Map.entry("SafeRestartAdvisor.MAX_REASONS", "list cap"),
            Map.entry("WorldPressureAnalyzer.LEARNING_MIN_MINUTES", "sample count"),
            Map.entry("WorldPressureAnalyzer.CORRELATION_MIN_MINUTES", "sample count"),
            Map.entry("WorldPressureAnalyzer.ITEMS_BASELINE_WEIGHT", "smoothing weight of a slow average, maths not a verdict"),
            // Baseline tracker (R14 T5): capture and compare windows, sample floors. The 10 percent regression
            // cut is the limit limit.baseline.regression_pct.
            Map.entry("PerformanceBaselineTracker.MIN_HEALTHY_MINUTES", "sample floor"),
            Map.entry("PerformanceBaselineTracker.CAPTURE_WINDOW_HOURS", "window width, not a verdict"),
            Map.entry("PerformanceBaselineTracker.COMPARE_WINDOW_HOURS", "window width, not a verdict"),
            Map.entry("PerformanceBaselineTracker.MIN_HEALTHY_STREAK", "sample floor"),
            Map.entry("PerformanceBaselineTracker.MOD_MTIME_SLACK_SEC", "time slack for matching a mod file date"),
            Map.entry("DiskIoLagAlign.MIN_CO_OCCUR_MINUTES", "single-use cut, becomes a literal in its rule file (D9)"),
            Map.entry("PerformanceContextMerger.MAX_RELATED_EVENTS", "list cap"),
            // Spark (R13 T13): sizes, caps and parser limits. None of them decides a verdict.
            Map.entry("SparkBytebinImport.MAX_DOWNLOAD_BYTES", "download size cap"),
            Map.entry("SparkCallTrees.PROFILE_PREVIEW_NODES", "preview size cap"),
            Map.entry("SparkCallTrees.FIXTURE_PREVIEW_NODES", "preview size cap"),
            Map.entry("SparkCollector.MAX_PROFILES", "list cap"),
            Map.entry("SparkHeapParser.TOP_ENTRIES", "list cap"),
            Map.entry("SparkParser.TOP_METHODS", "list cap"),
            Map.entry("SparkParser.DEEP_METHODS", "list cap"),
            Map.entry("SparkParser.MOD_HINTS", "list cap"),
            Map.entry("SparkParser.TOP_ENTITIES", "list cap"),
            Map.entry("SparkParser.TOP_ENTITY_HOTSPOTS", "list cap"),
            Map.entry("SparkParser.TOP_WORLD_ENTITIES", "list cap"),
            Map.entry("SparkParser.NOTABLE_ENTITIES", "list cap"),
            Map.entry("SparkParser.DATAPACKS_CAP", "list cap"),
            Map.entry("SparkParser.CONCENTRATION_TOP_N", "which top-N shares are reported, not a verdict"),
            Map.entry("SparkParser.MAX_SOURCE_LEN", "text length cap"),
            Map.entry("SparkParser.OTHER_THREAD_MIN_PCT", "which threads are listed, not a verdict"),
            Map.entry("SparkParser.MAX_TREE_NODES", "parser size cap"),
            Map.entry("SparkParser.MAX_TREE_DEPTH", "parser depth cap"),
            Map.entry("SparkParser.MAX_TREE_CHILDREN", "parser size cap"),
            Map.entry("SparkProfileUpload.MAX_FILE_NAME", "file name length cap"),
            Map.entry("SparkSourceRules.INVOLVEMENT_CUT", "the frozen HEAD copy's cut, the reference for the rule"),
            Map.entry("SparkSourceRules.CREATE_INVOLVEMENT_CUT", "the frozen HEAD copy's cut, the reference for the rule"));

    /** Literal sets that stay in Java, each with the reason (F1 inventory, rulings T2 c1). */
    private static final Map<String, String> STAYS = Map.ofEntries(
            Map.entry("CrashClassifier.PREGEN_STALL_MODS", "maintainer edits in flight, tidy-up-later"),
            Map.entry("CrashClassifier.PLACEHOLDER_MOD_IDS", "maintainer edits in flight, tidy-up-later"),
            Map.entry("CrashClassifier.VANILLA_IDS", "maintainer edits in flight, tidy-up-later"),
            Map.entry("CrashClassifier.COLLIDER_MIXIN_ADDONS", "maintainer edits in flight, tidy-up-later"),
            Map.entry("CrashClassifier.JAR_SUFFIX_TAGS", "jar-file name tags, not mod ids"),
            Map.entry("SparkParser.SELECTED_SERVER_PROPERTY_KEYS", "server.properties keys, not mod ids"),
            Map.entry("SparkParser.SECRET_SERVER_PROPERTY_KEYS", "server.properties keys, not mod ids"),
            Map.entry("SparkParser.FLAGGED_GAMERULES", "gamerule names, not mod ids"),
            Map.entry("IssueFactsProducer.TABLE", "fact name to ops-cache path, not a decision"),
            Map.entry("SparkBytebinImport.ALLOWED_HOSTS", "download host names, not mod ids"),
            Map.entry("SparkRecRules.WORD", "family to verdict word, not mod ids"),
            Map.entry("SparkWorldRules.WORD", "family to verdict word, not mod ids"),
            Map.entry("SparkWorldRules.VARIANTS", "family to wording variants, not mod ids"),
            Map.entry("SparkProfileRules.WORDS", "family to verdict word, not mod ids"));

    /** Comparisons with a number outside the frozen copy that are data shape, not a verdict cut. */
    private static final Map<String, String> ALLOWED_LITERAL_CUTS = Map.of(
            "SparkProfileRules literal cut: >= 2", "a timeline needs two windows before windows can be aligned");

    private static final Pattern NUMERIC_FIELD = Pattern.compile(
            "(?:static\\s+final|final\\s+static)\\s+(?:int|long|double|float|short|Integer|Long|Double)(?:\\[\\])?\\s+(\\w+)\\s*=");
    private static final Pattern SET_FIELD = Pattern.compile(
            "(?:static\\s+final|final\\s+static)\\s+(?:(?:java\\.util\\.)?(?:Set|List|Collection)<String>"
                    + "|String\\[\\]|(?:java\\.util\\.)?Map<String\\s*,[^=;]*?>)\\s+(\\w+)\\s*=([^;]*);",
            Pattern.DOTALL);
    private static final Pattern INLINE = Pattern.compile(
            "(?:(?:java\\.util\\.)?(?:Set|List)\\.of|(?:java\\.util\\.)?Arrays\\.asList)\\(\\s*"
                    + "((?:\"[a-z0-9_.\\-]+\"\\s*,\\s*)*\"[a-z0-9_.\\-]+\")\\s*\\)"
                    + "\\s*\\.(?:contains|stream|anyMatch|containsAll)\\(");

    private static Map<String, String> classes(String... core) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (String c : core) {
            out.put(c.substring(c.lastIndexOf('/') + 1), CORE + c + ".java");
        }
        return out;
    }

    private static String stripComments(String src) {
        return src.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
    }

    static List<String> numericViolations(String className, String source) {
        List<String> out = new ArrayList<>();
        Matcher m = NUMERIC_FIELD.matcher(stripComments(source));
        while (m.find()) {
            String key = className + "." + m.group(1);
            if (!ALLOWED_NUMBERS.containsKey(key)) {
                out.add(key);
            }
        }
        return out;
    }

    private static final Pattern FROZEN_METHOD = Pattern.compile(
            "static\\s+[\\w<>\\[\\], .]+?\\s+(?:frozen|quiet)\\s*\\([^)]*\\)\\s*\\{");
    private static final Pattern LITERAL_CUT = Pattern.compile(
            "(?:<=|>=|<|>)\\s*-?\\d[\\d_]*(?:\\.\\d+)?");

    /** The source with the body of every {@code frozen} and {@code quiet} method taken out. */
    private static String withoutFrozenCopy(String source) {
        String src = stripComments(source);
        Matcher m = FROZEN_METHOD.matcher(src);
        StringBuilder out = new StringBuilder();
        int from = 0;
        while (m.find(from)) {
            out.append(src, from, m.start());
            int depth = 1;
            int i = m.end();
            while (i < src.length() && depth > 0) {
                char c = src.charAt(i++);
                if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth--;
                }
            }
            from = i;
        }
        out.append(src.substring(Math.min(from, src.length())));
        return out.toString();
    }

    /** A comparison against a number other than zero, outside the frozen copy: a cut that belongs in the rulebook. */
    static List<String> literalCutViolations(String className, String source) {
        List<String> out = new ArrayList<>();
        Matcher m = LITERAL_CUT.matcher(withoutFrozenCopy(source));
        while (m.find()) {
            String number = m.group().replaceAll("^[<>=]+\\s*", "").replace("_", "");
            if (Double.parseDouble(number) != 0.0 && !ALLOWED_LITERAL_CUTS.containsKey(className + " literal cut: " + m.group())) {
                out.add(className + " literal cut: " + m.group());
            }
        }
        return out;
    }

    static List<String> setViolations(String className, String source) {
        List<String> out = new ArrayList<>();
        String src = stripComments(source);
        Matcher m = SET_FIELD.matcher(src);
        while (m.find()) {
            String key = className + "." + m.group(1);
            if (m.group(2).contains("\"") && !STAYS.containsKey(key)) {
                out.add(key);
            }
        }
        Matcher inline = INLINE.matcher(src);
        while (inline.find()) {
            int line = 1 + (int) src.substring(0, inline.start()).chars().filter(c -> c == '\n').count();
            out.add(className + " inline set at line " + line + ": " + inline.group(1));
        }
        return out;
    }

    @Test
    void failsOnFixtureConstant() {
        String src = "class X { static final double HEAP_BOUND_PCT = 90.0; }";
        assertEquals(List.of("GcAdvisor.HEAP_BOUND_PCT"), numericViolations("GcAdvisor", src));
    }

    @Test
    void literalCutsAreAllowedOnlyInTheFrozenCopy() {
        String frozen = "class X { static AdviceDecision frozen(String f, Inputs in) { return in.a() >= 40 ? x : y; }"
                + " private static boolean quiet(Inputs in) { return in.m() <= 10; } }";
        assertEquals(List.of(), literalCutViolations("SparkRecRules", frozen));
        String loose = "class X { boolean decide(Inputs in) { return in.a() >= 40 && in.b() < 12.5; } }";
        assertEquals(List.of("SparkRecRules literal cut: >= 40", "SparkRecRules literal cut: < 12.5"),
                literalCutViolations("SparkRecRules", loose));
        String zero = "class X { boolean decide(Inputs in) { return in.a() > 0 && in.b() >= 0; } }";
        assertEquals(List.of(), literalCutViolations("SparkRecRules", zero));
        String afterFrozen = "class X { static A frozen() { return a >= 8; } boolean g() { return b >= 8; } }";
        assertEquals(List.of("SparkRecRules literal cut: >= 8"), literalCutViolations("SparkRecRules", afterFrozen));
    }

    @Test
    void failsOnNumericArrayFixture() {
        String src = "class X { private static final int[] CUTS = {1, 2, 3}; }";
        assertEquals(List.of("GcAdvisor.CUTS"), numericViolations("GcAdvisor", src));
    }

    @Test
    void allowlistByClass() {
        String src = "class X { static final int MIN_SAMPLE_MINUTES = 60; }";
        assertEquals(List.of(), numericViolations("WeeklyDigestBuilder", src));
        assertEquals(List.of("GcAdvisor.MIN_SAMPLE_MINUTES"), numericViolations("GcAdvisor", src));
    }

    @Test
    void commentsAreIgnored() {
        String src = "// static final int OLD = 3;\n/* static final int OLDER = 4; */ class X { }";
        assertEquals(List.of(), numericViolations("GcAdvisor", src));
    }

    @Test
    void noModIdSetsLeft() {
        String field = "class X { static final Set<String> X = Set.of(\"a\"); }";
        assertEquals(List.of("GcAdvisor.X"), setViolations("GcAdvisor", field));
        String array = "class X { private static final String[] DENY = {\"a\", \"b\"}; }";
        assertEquals(List.of("GcAdvisor.DENY"), setViolations("GcAdvisor", array));
        String inline = "class X { boolean f(String s) { return Set.of(\"minecraft\", \"forge\").contains(s); } }";
        assertEquals(1, setViolations("GcAdvisor", inline).size());
        String prose = "class X { var a = List.of(\"One sentence here.\", \"Another one.\"); }";
        assertEquals(List.of(), setViolations("GcAdvisor", prose));
        String stays = "class X { private static final Set<String> VANILLA_IDS = Set.of(\"a\"); }";
        assertEquals(List.of(), setViolations("CrashClassifier", stays));
    }

    @Test
    void catchesSingleLiteralAndOtherUses() {
        for (String use : List.of(".contains(s)", ".stream().count()", ".containsAll(x)", ".stream()")) {
            String one = "class X { boolean f(String s) { return Set.of(\"kubejs\")" + use + "; } }";
            assertEquals(1, setViolations("GcAdvisor", one).size(), use);
        }
        String any = "class X { boolean f() { return List.of(\"a\", \"b\").stream().anyMatch(x -> true); } }";
        assertEquals(1, setViolations("GcAdvisor", any).size());
        String asList = "class X { boolean f(String s) { return Arrays.asList(\"create\").contains(s); } }";
        assertEquals(1, setViolations("GcAdvisor", asList).size());
        String prose = "class X { var a = List.of(\"One sentence.\").stream(); }";
        assertEquals(List.of(), setViolations("GcAdvisor", prose));
    }

    @Test
    void catchesOtherFieldShapes() {
        String reordered = "class X { private final static Set<String> A = Set.of(\"a\"); }";
        assertEquals(List.of("GcAdvisor.A"), setViolations("GcAdvisor", reordered));
        String qualified = "class X { static final java.util.Set<String> B = java.util.Set.of(\"a\"); "
                + "static final java.util.List<String> C = List.of(\"b\"); }";
        assertEquals(List.of("GcAdvisor.B", "GcAdvisor.C"), setViolations("GcAdvisor", qualified));
        String map = "class X { private static final Map<String, Integer> D = Map.of(\"create\", 1); }";
        assertEquals(List.of("GcAdvisor.D"), setViolations("GcAdvisor", map));
        String num = "class X { final static int E = 4; }";
        assertEquals(List.of("GcAdvisor.E"), numericViolations("GcAdvisor", num));
    }

    @Test
    void newShapesStillPassWhenOnStays() {
        String reordered = "class X { private final static Set<String> VANILLA_IDS = Set.of(\"a\"); }";
        assertEquals(List.of(), setViolations("CrashClassifier", reordered));
        String qualified = "class X { static final java.util.List<String> COLLIDER_MIXIN_ADDONS = List.of(\"b\"); }";
        assertEquals(List.of(), setViolations("CrashClassifier", qualified));
    }

    @Test
    void realSourcesClean() throws IOException {
        Path root = root();
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, String> e : SET_CLASSES.entrySet()) {
            Path file = root.resolve(e.getValue());
            assertTrue(Files.isRegularFile(file), "class list entry has no source file: " + e.getValue());
            String src = Files.readString(file);
            if (NUMERIC_CLASSES.containsKey(e.getKey())) {
                problems.addAll(numericViolations(e.getKey(), src));
            }
            problems.addAll(setViolations(e.getKey(), src));
            if (FROZEN_COPY_CLASSES.contains(e.getKey())) {
                problems.addAll(literalCutViolations(e.getKey(), src));
            }
        }
        assertEquals(List.of(), problems, "decision constants or mod-id sets still in Java");
    }

    private static Path root() {
        Path here = Path.of("").toAbsolutePath();
        return Files.isDirectory(here.resolve("watchtower-core")) ? here : here.getParent();
    }
}
