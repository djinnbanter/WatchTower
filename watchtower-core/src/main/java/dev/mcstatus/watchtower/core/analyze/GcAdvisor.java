package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.JvmFlagsClassifier;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceFallback;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rule-based GC / heap / flags advisor (research-locked for 1.1.2).
 */
public final class GcAdvisor {

    public static final String VERDICT_HEAP_BOUND = "heap_bound";
    public static final String VERDICT_GC_BOUND = "gc_bound";
    public static final String VERDICT_SINGLE_THREAD = "single_thread_bound";
    public static final String VERDICT_HEALTHY = "healthy";


    public static final String ACTION_FIX_JAVA_FIRST = "fix_java_first";
    public static final String ACTION_ADOPT_BASELINE = "adopt_baseline";
    public static final String ACTION_COMPLETE_BASELINE = "complete_baseline";
    public static final String ACTION_APPLY_LARGE_OVERRIDES = "apply_large_overrides";
    public static final String ACTION_KEEP = "keep";
    public static final String ACTION_KEEP_ADVANCED = "keep_advanced";
    /** Java 21 or newer on plain default flags with no cleanup trouble: the defaults are fine (D13b). */
    public static final String ACTION_DEFAULTS_OK = "defaults_ok";
    public static final String ACTION_OPTIONAL_ZGC = "optional_zgc";

    /**
     * The facts {@link #verdictDecision} puts in the advice bag. Set here, not by a fact producer, so the
     * fact-supply check reads this list.
     */
    public static Set<String> factNames() {
        return Set.of("jvm.heap_after_gc_pct", "gc.pause_pct", "gc.mspt", "gc.tick_lag",
                "gc.sustained_heap_pressure");
    }

    /** The advice family of the four verdict rules. */
    static final String FAMILY_VERDICT = "gc.verdict";

    private GcAdvisor() {
    }

    public static JsonObject evaluate(JsonObject input, LimitResolver limits) {
        double heapPressure = Json.num(input, "heap_pressure_pct", Double.NaN);
        double gcPausePct = Json.num(input, "gc_pause_pct_of_wall", Double.NaN);
        double mspt = Json.num(input, "mspt", Double.NaN);
        boolean sustainedPressure = Json.bool(input, "sustained_heap_pressure", false);
        int javaMajor = (int) Json.num(input, "java_major", -1);
        String mcVersion = Json.str(input, "mc_version", null);
        String loader = Json.str(input, "loader", null);
        String profile = Json.str(input, "flags_profile", null);
        if (profile == null || profile.isBlank()) {
            profile = JvmFlagsClassifier.PROFILE_UNKNOWN;
        }
        boolean xmsEq = Json.bool(input, "xms_equals_xmx", true);
        boolean largeOk = Json.bool(input, "large_heap_overrides_ok", true);
        double xmxGb = Json.num(input, "xmx_gb", Double.NaN);
        boolean tickLag = Json.bool(input, "tick_lag", false);
        int cpuCount = (int) Json.num(input, "cpu_count", -1);

        JsonArray missingFlags = new JsonArray();
        if (input.has("missing_flags") && input.get("missing_flags").isJsonArray()) {
            missingFlags = input.getAsJsonArray("missing_flags").deepCopy();
        }
        JsonObject coverage = null;
        if (input.has("flags_coverage") && input.get("flags_coverage").isJsonObject()) {
            coverage = input.getAsJsonObject("flags_coverage").deepCopy();
        }

        boolean largeHeap = !Double.isNaN(xmxGb) && xmxGb >= limits.value("limit.gc.large_heap_gb");
        String baselineVariant = largeHeap ? "large_heap" : "standard";
        String baselineName = RulebookText.say("text.advice.gc.baseline_name", RulebookText.values());

        String verdict = verdictDecision(heapPressure, gcPausePct, mspt, tickLag, sustainedPressure,
                mcVersion, loader, limits).verdict();
        Recommendation reco = resolveRecommendation(
                verdict, profile, javaMajor, mcVersion, loader, xmxGb, xmsEq, largeOk,
                gcPausePct, cpuCount, missingFlags, limits);

        String advice = buildAdvice(
                verdict, profile, javaMajor, mcVersion, loader, xmxGb, xmsEq, largeOk,
                heapPressure, gcPausePct, cpuCount, reco, limits);

        JsonObject out = new JsonObject();
        out.addProperty("verdict", verdict);
        out.addProperty("advice", advice);
        out.addProperty("recommend_action", reco.action);
        out.addProperty("baseline_name", baselineName);
        out.addProperty("baseline_variant", baselineVariant);
        if (reco.recommendedFlags != null) {
            out.addProperty("recommended_flags", reco.recommendedFlags);
        } else {
            out.add("recommended_flags", com.google.gson.JsonNull.INSTANCE);
        }
        if (reco.optionalZgcFlags != null) {
            out.addProperty("optional_zgc_flags", reco.optionalZgcFlags);
        }
        out.add("missing_flags", reco.exposeMissing ? reco.missingFlags : new JsonArray());
        out.add("missing_flags_paste", JvmFlagsClassifier.missingFlagsToPaste(
                reco.exposeMissing ? reco.missingFlags : new JsonArray()));
        if (coverage != null) {
            out.add("flags_coverage", coverage);
        }
        JsonObject context = new JsonObject();
        if (javaMajor >= 0) {
            context.addProperty("java_major", javaMajor);
        }
        if (mcVersion != null && !mcVersion.isBlank()) {
            context.addProperty("mc_version", mcVersion);
        }
        if (loader != null && !loader.isBlank()) {
            context.addProperty("loader", loader);
        }
        if (!Double.isNaN(xmxGb)) {
            context.addProperty("xmx_gb", round2(xmxGb));
        }
        out.add("context", context);

        boolean raise = VERDICT_HEAP_BOUND.equals(verdict) || VERDICT_GC_BOUND.equals(verdict);
        // Lifetime/uptime GC % is diluted on long-running servers — only raise gc_bound Issues
        // when we have a sustained (L1) window or an explicit live delta sample.
        if (raise && VERDICT_GC_BOUND.equals(verdict)) {
            String pauseSource = Json.str(input, "pause_source", null);
            boolean sustained = Json.bool(input, "sustained_gc_pause", false)
                    || Json.bool(input, "sustained_heap_pressure", false);
            boolean liveDelta = "delta".equals(pauseSource);
            if (!sustained && !liveDelta) {
                raise = false;
            }
        }
        out.addProperty("raise_gc_pressure_issue", raise);
        return out;
    }

    /**
     * Build full {@code optional.jvm_health} from collector + advisor inputs.
     */
    public static JsonObject buildJvmHealth(
            JsonObject collectorSample, JsonObject advisorInput, LimitResolver limits) {
        JsonObject flags = collectorSample.has("flags") && collectorSample.get("flags").isJsonObject()
                ? collectorSample.getAsJsonObject("flags") : new JsonObject();
        JsonObject heap = collectorSample.has("heap") && collectorSample.get("heap").isJsonObject()
                ? collectorSample.getAsJsonObject("heap") : new JsonObject();
        JsonObject gc = collectorSample.has("jvm_gc") && collectorSample.get("jvm_gc").isJsonObject()
                ? collectorSample.getAsJsonObject("jvm_gc") : new JsonObject();

        JsonObject input = advisorInput != null ? advisorInput.deepCopy() : new JsonObject();
        if (!input.has("flags_profile") && flags.has("flags_profile")) {
            input.add("flags_profile", flags.get("flags_profile"));
        }
        if (!input.has("xms_equals_xmx") && flags.has("xms_equals_xmx")) {
            input.add("xms_equals_xmx", flags.get("xms_equals_xmx"));
        }
        if (!input.has("large_heap_overrides_ok") && flags.has("large_heap_overrides_ok")) {
            input.add("large_heap_overrides_ok", flags.get("large_heap_overrides_ok"));
        }
        if (!input.has("xmx_gb") && flags.has("xmx_gb")) {
            input.add("xmx_gb", flags.get("xmx_gb"));
        }
        if (!input.has("java_major") && collectorSample.has("java_major")) {
            input.add("java_major", collectorSample.get("java_major"));
        }
        // The verdict reads the heap after the last collection. A sample peak (pressure_pct) is a sawtooth
        // reading and is not copied here; with no after-GC reading the heap stays missing.
        if (!input.has("heap_pressure_pct") && heap.has("after_gc_pct")) {
            input.add("heap_pressure_pct", heap.get("after_gc_pct"));
        }
        if (!input.has("gc_pause_pct_of_wall") && gc.has("pause_pct_of_wall")) {
            input.add("gc_pause_pct_of_wall", gc.get("pause_pct_of_wall"));
        }
        if (!input.has("pause_source") && gc.has("pause_source")) {
            input.add("pause_source", gc.get("pause_source"));
        }
        if (!input.has("missing_flags") && flags.has("missing_flags")) {
            input.add("missing_flags", flags.get("missing_flags").deepCopy());
        }
        if (!input.has("flags_coverage") && flags.has("flags_coverage")) {
            input.add("flags_coverage", flags.get("flags_coverage").deepCopy());
        }

        JsonObject advice = evaluate(input, limits);

        JsonObject health = new JsonObject();
        if (collectorSample.has("java_version")) {
            health.addProperty("java_version", collectorSample.get("java_version").getAsString());
        }
        if (collectorSample.has("java_major")) {
            health.addProperty("java_major", collectorSample.get("java_major").getAsInt());
        }
        if (collectorSample.has("current_flags") && collectorSample.get("current_flags").isJsonPrimitive()) {
            health.addProperty("current_flags", collectorSample.get("current_flags").getAsString());
        }
        if (collectorSample.has("flags_source") && collectorSample.get("flags_source").isJsonPrimitive()) {
            health.addProperty("flags_source", collectorSample.get("flags_source").getAsString());
        }
        health.addProperty("flags_profile", Json.str(flags, "flags_profile", null) != null
                ? Json.str(flags, "flags_profile", null) : JvmFlagsClassifier.PROFILE_UNKNOWN);
        if (flags.has("flags_matched")) {
            health.add("flags_matched", flags.get("flags_matched").deepCopy());
        } else {
            health.add("flags_matched", new JsonArray());
        }
        if (flags.has("xmx_gb")) {
            health.add("xmx_gb", flags.get("xmx_gb"));
        }
        if (flags.has("xms_equals_xmx")) {
            health.add("xms_equals_xmx", flags.get("xms_equals_xmx"));
        }
        if (flags.has("large_heap_overrides_ok")) {
            health.add("large_heap_overrides_ok", flags.get("large_heap_overrides_ok"));
        }
        if (gc.has("pause_pct_of_wall")) {
            health.add("gc_pause_pct_of_wall", gc.get("pause_pct_of_wall"));
        }
        if (heap.has("pressure_pct")) {
            health.add("heap_pressure_pct", heap.get("pressure_pct"));
        }
        if (heap.has("used_mb")) {
            health.addProperty("heap_used_gb", round2(heap.get("used_mb").getAsDouble() / 1024.0));
        }
        if (heap.has("max_mb")) {
            health.addProperty("heap_max_gb", round2(heap.get("max_mb").getAsDouble() / 1024.0));
        }
        health.addProperty("verdict", advice.get("verdict").getAsString());
        health.addProperty("advice", advice.get("advice").getAsString());
        health.addProperty("recommend_action", advice.get("recommend_action").getAsString());
        health.addProperty("baseline_name", advice.get("baseline_name").getAsString());
        health.addProperty("baseline_variant", advice.get("baseline_variant").getAsString());
        if (advice.has("recommended_flags") && !advice.get("recommended_flags").isJsonNull()) {
            health.add("recommended_flags", advice.get("recommended_flags"));
        } else {
            health.add("recommended_flags", com.google.gson.JsonNull.INSTANCE);
        }
        if (advice.has("optional_zgc_flags") && !advice.get("optional_zgc_flags").isJsonNull()) {
            health.add("optional_zgc_flags", advice.get("optional_zgc_flags"));
        }
        if (advice.has("missing_flags")) {
            health.add("missing_flags", advice.get("missing_flags").deepCopy());
        } else {
            health.add("missing_flags", new JsonArray());
        }
        if (advice.has("missing_flags_paste")) {
            health.add("missing_flags_paste", advice.get("missing_flags_paste").deepCopy());
        } else if (flags.has("missing_flags_paste")) {
            health.add("missing_flags_paste", flags.get("missing_flags_paste").deepCopy());
        } else {
            health.add("missing_flags_paste", new JsonArray());
        }
        if (advice.has("flags_coverage")) {
            health.add("flags_coverage", advice.get("flags_coverage").deepCopy());
        } else if (flags.has("flags_coverage")) {
            health.add("flags_coverage", flags.get("flags_coverage").deepCopy());
        }
        if (advice.has("context")) {
            health.add("context", advice.get("context").deepCopy());
        }
        if (collectorSample.has("sampled_at")) {
            health.add("sampled_at", collectorSample.get("sampled_at"));
        }
        health.addProperty("raise_gc_pressure_issue",
                advice.get("raise_gc_pressure_issue").getAsBoolean());
        return health;
    }

    static final class Recommendation {
        final String action;
        final String recommendedFlags;
        final String optionalZgcFlags;
        final JsonArray missingFlags;
        final boolean exposeMissing;

        Recommendation(
                String action,
                String recommendedFlags,
                String optionalZgcFlags,
                JsonArray missingFlags,
                boolean exposeMissing) {
            this.action = action;
            this.recommendedFlags = recommendedFlags;
            this.optionalZgcFlags = optionalZgcFlags;
            this.missingFlags = missingFlags != null ? missingFlags : new JsonArray();
            this.exposeMissing = exposeMissing;
        }
    }

    /**
     * Research §6 matrix: always pick a recommend_action; paste baseline when adopt/complete/large. The action
     * word comes from the {@code advice.gc.*} action rules, after the ZGC gate rule. The flag pastes and the
     * missing list are built here from that word. If no rule answers, today's matrix answers whole.
     */
    static Recommendation resolveRecommendation(
            String verdict,
            String profile,
            int javaMajor,
            String mcVersion,
            String loader,
            double xmxGb,
            boolean xmsEq,
            boolean largeOk,
            double gcPausePct,
            int cpuCount,
            JsonArray missingFlagsIn,
            LimitResolver limits) {
        JsonArray missing = missingFlagsIn != null ? missingFlagsIn.deepCopy() : new JsonArray();
        boolean zgc = zgcEligible(zgcDecision(verdict, profile, javaMajor, mcVersion, loader, xmxGb, cpuCount,
                limits));
        AdviceDecision d = actionDecision(verdict, profile, javaMajor, mcVersion, loader, xmxGb, xmsEq, largeOk,
                gcPausePct, cpuCount, missing, zgc, limits);
        if (d.fromFallback()) {
            return frozenRecommendation(verdict, profile, javaMajor, mcVersion, xmxGb, xmsEq, largeOk,
                    gcPausePct, cpuCount, missing, limits);
        }
        String optionalZgc = zgc ? optionalZgcFlags(xmxGb, javaMajor, limits) : null;
        String aikar = aikarsSnippetForHeapGb(xmxGb, limits);
        JsonArray gaps = missing.deepCopy();
        switch (d.action()) {
            case ACTION_FIX_JAVA_FIRST, ACTION_KEEP_ADVANCED, ACTION_KEEP, ACTION_DEFAULTS_OK:
                return new Recommendation(d.action(), null, null, new JsonArray(), false);
            case ACTION_OPTIONAL_ZGC:
                return new Recommendation(d.action(), null, optionalZgc, new JsonArray(), false);
            case ACTION_COMPLETE_BASELINE:
                // The Xms=Xmx gap is added only when it is the reason for this answer (Aikar set, large OK).
                if (!JvmFlagsClassifier.PROFILE_G1_BASIC.equals(profile) && !hasMaterialMissingFlags(gaps)
                        && !containsMissing(gaps, "Xms=Xmx")) {
                    gaps.add("Xms=Xmx");
                }
                return new Recommendation(d.action(), aikar, optionalZgc, gaps, true);
            default:
                return new Recommendation(d.action(), aikar, optionalZgc, gaps, true);
        }
    }

    private static String optionalZgcFlags(double xmxGb, int javaMajor, LimitResolver limits) {
        double n = Math.max(1, Math.round(xmxGb));
        String paste = RulebookText.say("text.advice.gc.flags_optional_zgc",
                RulebookText.values("gb", String.format(java.util.Locale.US, "%.0f", n)));
        return takesZGenerational(javaMajor, limits)
                ? paste + RulebookText.say("text.advice.gc.flags_optional_zgenerational", RulebookText.values())
                : paste;
    }

    /** True while the Java major still wants -XX:+ZGenerational (it is the default from JDK 23). */
    static boolean takesZGenerational(int javaMajor, LimitResolver limits) {
        return javaMajor <= limits.value("limit.gc.zgenerational_max_java");
    }

    /** The advice family of the ZGC gate rule. */
    static final String FAMILY_ZGC = "gc.zgc";
    /** The advice family of the action rules. */
    static final String FAMILY_ACTION = "gc.action";

    /** The facts the ZGC gate and the action rules read, set here by the advisor. */
    public static Set<String> actionFactNames() {
        return Set.of("gc.verdict", "gc.flags_profile", "gc.large_heap_overrides_ok", "gc.xms_equals_xmx",
                "gc.material_missing_flags", "gc.java_major", "gc.xmx_gb", "gc.cpu_count", "gc.zgc_eligible",
                "jvm.java_upgrade_needed");
    }

    /**
     * True when the Java version is too old for this Minecraft. It is the condition behind the Java tip, with
     * no wording in it, so a text override cannot change it.
     */
    static boolean javaUpgradeNeeded(int javaMajor, String mcVersion) {
        if (javaMajor < 0) {
            return false;
        }
        boolean modernMc = mcVersion == null || mcVersion.isBlank() || mcAtLeast(mcVersion, 1, 20, 5);
        if (modernMc && javaMajor < 21) {
            return true;
        }
        return mcVersion != null && !mcVersion.isBlank() && mcInRange171204(mcVersion) && javaMajor < 17;
    }

    private static boolean isKnownProfile(String p) {
        return switch (p == null ? "" : p) {
            case JvmFlagsClassifier.PROFILE_AIKARS, JvmFlagsClassifier.PROFILE_G1_BASIC,
                 JvmFlagsClassifier.PROFILE_G1_BRUCE, JvmFlagsClassifier.PROFILE_G1_MEOWICE,
                 JvmFlagsClassifier.PROFILE_ZGC, JvmFlagsClassifier.PROFILE_ZGC_MEOWICE,
                 JvmFlagsClassifier.PROFILE_SHENANDOAH, JvmFlagsClassifier.PROFILE_GRAAL_G1,
                 JvmFlagsClassifier.PROFILE_OPENJ9, JvmFlagsClassifier.PROFILE_DEFAULT,
                 JvmFlagsClassifier.PROFILE_CUSTOM, JvmFlagsClassifier.PROFILE_UNKNOWN -> true;
            default -> false;
        };
    }

    /**
     * The bag the ZGC gate and the action rules read. A profile string the classifier does not know is
     * published as {@code other}, so a rule never matches it by case-folding. A missing number is left out.
     * {@code zgcEligible} is null for the gate pass, which is what decides it.
     */
    static Facts actionBag(String verdict, String profile, int javaMajor, String mcVersion, String loader,
                           double xmxGb, boolean xmsEq, boolean largeOk, int cpuCount, boolean materialGaps,
                           boolean javaUpgrade, Boolean zgcEligible) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin())
                .put("gc.verdict", verdict)
                .put("gc.flags_profile", isKnownProfile(profile) ? profile : "other")
                .put("gc.large_heap_overrides_ok", largeOk)
                .put("gc.xms_equals_xmx", xmsEq)
                .put("gc.material_missing_flags", materialGaps)
                .put("jvm.java_upgrade_needed", javaUpgrade)
                .scope(new ServerScope(mcVersion, loader));
        if (javaMajor >= 0) {
            b.put("gc.java_major", (double) javaMajor);
        }
        AdviceBags.putFinite(b, "gc.xmx_gb", xmxGb);
        if (cpuCount > 0) {
            b.put("gc.cpu_count", (double) cpuCount);
        }
        if (zgcEligible != null) {
            b.put("gc.zgc_eligible", zgcEligible);
        }
        return b.build();
    }

    /**
     * The ZGC gate, decided by {@code advice.gc.optional-zgc}. A match carries {@code zgc: true}; no match is
     * not eligible. If the rules cannot answer at all (a broken book), today's gate answers.
     */
    static AdviceDecision zgcDecision(String verdict, String profile, int javaMajor, String mcVersion,
                                      String loader, double xmxGb, int cpuCount, LimitResolver limits) {
        Facts bag = actionBag(verdict, profile, javaMajor, mcVersion, loader, xmxGb, true, true, cpuCount,
                false, false, null);
        AdviceFallback frozen = (family, facts) -> new AdviceDecision(AdviceDecision.FALLBACK_ID, "", "",
                Map.of("zgc", frozenZgcGate(verdict, profile, javaMajor, xmxGb, cpuCount, limits)));
        AdviceDecision d = AdviceRules.decide(FAMILY_ZGC, bag, frozen, limits);
        if (AdviceBags.anyInfinite(xmxGb) || !(d.data().get("zgc") instanceof Boolean)) {
            // A winning rule with a missing or non-boolean zgc value: today's gate answers instead.
            return frozen.answer(FAMILY_ZGC, bag);
        }
        return d;
    }

    /** True when the gate passes. {@link #zgcDecision} has already replaced an odd answer. */
    static boolean zgcEligible(AdviceDecision d) {
        Object v = d.data().get("zgc");
        return v instanceof Boolean b && b;
    }

    /** Today's ZGC gate, frozen. It is the answer of last resort and the reference a test compares with. */
    static boolean frozenZgcGate(String verdict, String profile, int javaMajor, double xmxGb, int cpuCount,
                                 LimitResolver limits) {
        return VERDICT_GC_BOUND.equals(verdict)
                && javaMajor >= limits.value("limit.gc.zgc_min_java")
                && !Double.isNaN(xmxGb) && xmxGb >= limits.value("limit.gc.zgc_min_gb")
                && (JvmFlagsClassifier.PROFILE_AIKARS.equals(profile)
                || JvmFlagsClassifier.PROFILE_G1_BASIC.equals(profile)
                || JvmFlagsClassifier.PROFILE_G1_BRUCE.equals(profile)
                || JvmFlagsClassifier.PROFILE_DEFAULT.equals(profile))
                && (cpuCount <= 0 || cpuCount >= limits.value("limit.gc.zgc_min_cores"));
    }

    /** The action word, decided by the {@code advice.gc.*} action rules. The gate is decided first. */
    static AdviceDecision actionDecision(String verdict, String profile, int javaMajor, String mcVersion,
                                         String loader, double xmxGb, boolean xmsEq, boolean largeOk,
                                         double gcPausePct, int cpuCount, JsonArray missing,
                                         LimitResolver limits) {
        boolean zgc = zgcEligible(zgcDecision(verdict, profile, javaMajor, mcVersion, loader, xmxGb, cpuCount,
                limits));
        return actionDecision(verdict, profile, javaMajor, mcVersion, loader, xmxGb, xmsEq, largeOk, gcPausePct,
                cpuCount, missing, zgc, limits);
    }

    private static AdviceDecision actionDecision(String verdict, String profile, int javaMajor, String mcVersion,
                                                 String loader, double xmxGb, boolean xmsEq, boolean largeOk,
                                                 double gcPausePct, int cpuCount, JsonArray missing, boolean zgc,
                                                 LimitResolver limits) {
        boolean gaps = hasMaterialMissingFlags(missing != null ? missing : new JsonArray());
        Facts bag = actionBag(verdict, profile, javaMajor, mcVersion, loader, xmxGb, xmsEq, largeOk, cpuCount,
                gaps, javaUpgradeNeeded(javaMajor, mcVersion), zgc);
        AdviceFallback frozen = (family, facts) -> new AdviceDecision(AdviceDecision.FALLBACK_ID, "",
                frozenRecommendation(verdict, profile, javaMajor, mcVersion, xmxGb, xmsEq, largeOk, gcPausePct,
                        cpuCount, missing, limits).action, Map.of());
        AdviceDecision d = AdviceRules.decide(FAMILY_ACTION, bag, frozen, limits);
        if (AdviceBags.anyInfinite(xmxGb) || !isActionWord(d.action())) {
            // A rule answered with a blank or unknown word: today's matrix answers instead.
            return frozen.answer(FAMILY_ACTION, bag);
        }
        return d;
    }

    private static boolean isActionWord(String a) {
        return ACTION_FIX_JAVA_FIRST.equals(a) || ACTION_ADOPT_BASELINE.equals(a)
                || ACTION_COMPLETE_BASELINE.equals(a) || ACTION_APPLY_LARGE_OVERRIDES.equals(a)
                || ACTION_KEEP.equals(a) || ACTION_KEEP_ADVANCED.equals(a) || ACTION_OPTIONAL_ZGC.equals(a)
                || ACTION_DEFAULTS_OK.equals(a);
    }

    /**
     * Today's recommendation matrix, frozen. It is the answer of last resort for {@link #resolveRecommendation},
     * and the reference a test compares the rules against. It goes with the Java audit (R15).
     */
    static Recommendation frozenRecommendation(
            String verdict,
            String profile,
            int javaMajor,
            String mcVersion,
            double xmxGb,
            boolean xmsEq,
            boolean largeOk,
            double gcPausePct,
            int cpuCount,
            JsonArray missingFlagsIn,
            LimitResolver limits) {
        JsonArray missing = missingFlagsIn != null ? missingFlagsIn.deepCopy() : new JsonArray();
        if (javaUpgradeNeeded(javaMajor, mcVersion)) {
            return new Recommendation(ACTION_FIX_JAVA_FIRST, null, null, new JsonArray(), false);
        }

        String aikar = aikarsSnippetForHeapGb(xmxGb, limits);
        boolean advanced = isAdvancedNeutral(profile);
        // Markers alone shouldn't force complete when profile is already aikars + large OK.
        boolean materialGaps = hasMaterialMissingFlags(missing);

        String optionalZgc = null;
        if (frozenZgcGate(verdict, profile, javaMajor, xmxGb, cpuCount, limits)) {
            double n = Math.max(1, Math.round(xmxGb));
            optionalZgc = RulebookText.say("text.advice.gc.flags_optional_zgc",
                    RulebookText.values("gb", String.format(java.util.Locale.US, "%.0f", n)));
            if (takesZGenerational(javaMajor, limits)) {
                optionalZgc += RulebookText.say("text.advice.gc.flags_optional_zgenerational",
                        RulebookText.values());
            }
        }

        if (advanced) {
            // Never overwrite healthy advanced sets with Aikar paste.
            if (optionalZgc != null && VERDICT_GC_BOUND.equals(verdict)
                    && JvmFlagsClassifier.PROFILE_G1_BRUCE.equals(profile)) {
                return new Recommendation(ACTION_OPTIONAL_ZGC, null, optionalZgc, new JsonArray(), false);
            }
            return new Recommendation(ACTION_KEEP_ADVANCED, null, null, new JsonArray(), false);
        }

        if (JvmFlagsClassifier.PROFILE_AIKARS.equals(profile) && !largeOk) {
            return new Recommendation(ACTION_APPLY_LARGE_OVERRIDES, aikar, optionalZgc, missing, true);
        }

        // The literal 21 mirrors the rule advice.gc.defaults-ok (C-13: no new limit).
        if (javaMajor >= 21 && JvmFlagsClassifier.PROFILE_DEFAULT.equals(profile) && !VERDICT_GC_BOUND.equals(verdict)) {
            return new Recommendation(ACTION_DEFAULTS_OK, null, null, new JsonArray(), false);
        }

        if (JvmFlagsClassifier.PROFILE_DEFAULT.equals(profile)
                || JvmFlagsClassifier.PROFILE_UNKNOWN.equals(profile)) {
            return new Recommendation(ACTION_ADOPT_BASELINE, aikar, optionalZgc, missing, true);
        }

        if (JvmFlagsClassifier.PROFILE_G1_BASIC.equals(profile) || materialGaps) {
            return new Recommendation(ACTION_COMPLETE_BASELINE, aikar, optionalZgc, missing, true);
        }

        if (JvmFlagsClassifier.PROFILE_AIKARS.equals(profile) && largeOk) {
            if (!xmsEq) {
                if (!containsMissing(missing, "Xms=Xmx")) {
                    missing.add("Xms=Xmx");
                }
                return new Recommendation(ACTION_COMPLETE_BASELINE, aikar, optionalZgc, missing, true);
            }
            if (optionalZgc != null) {
                return new Recommendation(ACTION_OPTIONAL_ZGC, null, optionalZgc, new JsonArray(), false);
            }
            return new Recommendation(ACTION_KEEP, null, null, new JsonArray(), false);
        }

        // Fallback: treat as adopt baseline.
        return new Recommendation(ACTION_ADOPT_BASELINE, aikar, optionalZgc, missing, true);
    }

    private static boolean containsMissing(JsonArray missing, String key) {
        for (int i = 0; i < missing.size(); i++) {
            if (key.equals(missing.get(i).getAsString())) {
                return true;
            }
        }
        return false;
    }

    /** Ignore soft aikars.marker-only gaps when deciding whether to force complete. */
    private static boolean hasMaterialMissingFlags(JsonArray missing) {
        for (int i = 0; i < missing.size(); i++) {
            String m = missing.get(i).getAsString();
            if (!"aikars.marker".equals(m)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The GC verdict, decided by the {@code advice.gc.*} rules on the five GC facts. If no rule answers (a
     * broken book), today's tree answers from {@link #resolveVerdict}. A missing number is left out of the bag,
     * so a rule never sees a guess. The caller's limits are the numbers the rules read.
     */
    static AdviceDecision verdictDecision(
            double heapPressure,
            double gcPausePct,
            double mspt,
            boolean tickLag,
            boolean sustainedPressure,
            String mcVersion,
            String loader,
            LimitResolver limits) {
        Facts bag = verdictBag(heapPressure, gcPausePct, mspt, tickLag, sustainedPressure, mcVersion, loader);
        AdviceFallback frozen = (family, facts) -> new AdviceDecision(AdviceDecision.FALLBACK_ID,
                resolveVerdict(heapPressure, gcPausePct, mspt, tickLag, sustainedPressure, limits), "", Map.of());
        AdviceDecision d = AdviceRules.decide(FAMILY_VERDICT, bag, frozen, limits);
        if (AdviceBags.anyInfinite(heapPressure, gcPausePct, mspt) || !isVerdictWord(d.verdict())) {
            // A rule answered with a blank or unknown word: today's tree answers instead.
            return frozen.answer(FAMILY_VERDICT, bag);
        }
        return d;
    }

    private static boolean isVerdictWord(String v) {
        return VERDICT_HEAP_BOUND.equals(v) || VERDICT_GC_BOUND.equals(v)
                || VERDICT_SINGLE_THREAD.equals(v) || VERDICT_HEALTHY.equals(v);
    }

    /** The advice bag for the GC verdict. A missing number is left out, never guessed. */
    static Facts verdictBag(double heapPressure, double gcPausePct, double mspt, boolean tickLag,
                            boolean sustainedPressure, String mcVersion, String loader) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin())
                .put("gc.sustained_heap_pressure", sustainedPressure)
                .put("gc.tick_lag", tickLag)
                .scope(new ServerScope(mcVersion, loader));
        AdviceBags.putFinite(b, "jvm.heap_after_gc_pct", heapPressure);
        AdviceBags.putFinite(b, "gc.pause_pct", gcPausePct);
        AdviceBags.putFinite(b, "gc.mspt", mspt);
        return b.build();
    }

    /**
     * Today's verdict tree, frozen. It is the answer of last resort for {@link #verdictDecision}, and the
     * reference a test compares the rules against. It goes with the Java audit (R15).
     */
    static String resolveVerdict(
            double heapPressure,
            double gcPausePct,
            double mspt,
            boolean tickLag,
            boolean sustainedPressure,
            LimitResolver limits) {
        double heapBoundPct = limits.value("limit.band.heap_pct.danger");
        double heapSoftPct = limits.value("limit.band.heap_pct.warn");
        double gcBoundPausePct = limits.value("limit.gc.pause_pct");
        double msptHighCut = limits.value("limit.band.mspt.danger");
        double singleThreadHeapMax = limits.value("limit.gc.single_thread_heap");
        double singleThreadPauseMax = limits.value("limit.gc.single_thread_pause");
        boolean heapBound = (!Double.isNaN(heapPressure) && heapPressure > heapBoundPct)
                || (sustainedPressure && !Double.isNaN(heapPressure) && heapPressure >= heapSoftPct)
                // Spec 9.4: heap at the warn line with the pause at its line, even when not sustained.
                || (!Double.isNaN(heapPressure) && heapPressure >= heapSoftPct
                        && !Double.isNaN(gcPausePct) && gcPausePct >= gcBoundPausePct);
        if (heapBound) {
            return VERDICT_HEAP_BOUND;
        }
        if (!Double.isNaN(gcPausePct) && gcPausePct >= gcBoundPausePct
                && (Double.isNaN(heapPressure) || heapPressure < heapSoftPct)) {
            return VERDICT_GC_BOUND;
        }
        boolean msptHigh = !Double.isNaN(mspt) && mspt >= msptHighCut;
        if ((msptHigh || tickLag)
                && (Double.isNaN(heapPressure) || heapPressure < singleThreadHeapMax)
                && (Double.isNaN(gcPausePct) || gcPausePct < singleThreadPauseMax)) {
            return VERDICT_SINGLE_THREAD;
        }
        return VERDICT_HEALTHY;
    }

    /** Same as the limits overload, reading the built-in book's numbers (no conf key sits on these limits). */
    static String buildAdvice(
            String verdict,
            String profile,
            int javaMajor,
            String mcVersion,
            String loader,
            double xmxGb,
            boolean xmsEq,
            boolean largeOk,
            double heapPressure,
            double gcPausePct,
            int cpuCount,
            Recommendation reco) {
        return buildAdvice(verdict, profile, javaMajor, mcVersion, loader, xmxGb, xmsEq, largeOk,
                heapPressure, gcPausePct, cpuCount, reco, builtinLimits());
    }

    private static LimitResolver builtinLimits() {
        return LimitResolver.bookOnly(dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook());
    }

    static String buildAdvice(
            String verdict,
            String profile,
            int javaMajor,
            String mcVersion,
            String loader,
            double xmxGb,
            boolean xmsEq,
            boolean largeOk,
            double heapPressure,
            double gcPausePct,
            int cpuCount,
            Recommendation reco,
            LimitResolver limits) {
        String text = adviceBody(verdict, profile, javaMajor, mcVersion, loader, xmxGb, xmsEq, largeOk,
                heapPressure, gcPausePct, cpuCount, reco, limits);
        // Q2: with no after-GC reading the advice says so for every verdict, whichever way the verdict was
        // reached (rule or frozen tree). The single-thread sentences already say it themselves, and a heap-bound
        // verdict always has a reading.
        if (Double.isNaN(heapPressure)
                && !VERDICT_SINGLE_THREAD.equals(verdict) && !VERDICT_HEAP_BOUND.equals(verdict)) {
            return text + RulebookText.say("text.advice.gc.no_heap_reading", RulebookText.values());
        }
        return text;
    }

    private static String adviceBody(
            String verdict,
            String profile,
            int javaMajor,
            String mcVersion,
            String loader,
            double xmxGb,
            boolean xmsEq,
            boolean largeOk,
            double heapPressure,
            double gcPausePct,
            int cpuCount,
            Recommendation reco,
            LimitResolver limits) {
        String javaTip = javaVersionAdvice(javaMajor, mcVersion);
        if (javaTip != null && ACTION_FIX_JAVA_FIRST.equals(reco.action)) {
            return javaTip;
        }

        String contextLead = contextLead(javaMajor, mcVersion, loader, xmxGb);
        String gapsProse = missingFlagsProse(reco.exposeMissing ? reco.missingFlags : new JsonArray());

        String core = switch (verdict) {
            case VERDICT_HEAP_BOUND -> RulebookText.say("text.advice.gc.heap_bound",
                    RulebookText.values("pressure", fmt(heapPressure)));
            case VERDICT_GC_BOUND -> gcBoundAdvice(profile, xmxGb, largeOk, gcPausePct, javaMajor, mcVersion,
                    loader, cpuCount, limits);
            // Q2: no after-GC reading, so say the memory number is missing instead of printing a "?".
            case VERDICT_SINGLE_THREAD -> Double.isNaN(heapPressure) && Double.isNaN(gcPausePct)
                    ? RulebookText.say("text.advice.gc.single_thread_no_data", RulebookText.values())
                    : Double.isNaN(heapPressure)
                    ? RulebookText.say("text.advice.gc.single_thread_no_heap",
                            RulebookText.values("pause", fmt(gcPausePct)))
                    : RulebookText.say("text.advice.gc.single_thread",
                            RulebookText.values("heap", fmt(heapPressure), "pause", fmt(gcPausePct)));
            default -> healthyAdvice(profile, xmxGb, xmsEq, largeOk, javaMajor, mcVersion);
        };

        String actionTail = switch (reco.action) {
            case ACTION_ADOPT_BASELINE -> adoptTail(contextLead);
            case ACTION_COMPLETE_BASELINE -> gapsProse.isEmpty()
                    ? RulebookText.say("text.advice.gc.tail_complete", RulebookText.values())
                    : RulebookText.say("text.advice.gc.tail_complete_gaps", RulebookText.values("gaps", gapsProse));
            case ACTION_APPLY_LARGE_OVERRIDES ->
                    RulebookText.say("text.advice.gc.tail_large_overrides", RulebookText.values());
            case ACTION_KEEP -> contextLead.isEmpty()
                    ? RulebookText.say("text.advice.gc.tail_keep", RulebookText.values())
                    : RulebookText.say("text.advice.gc.tail_keep_ctx", RulebookText.values("context", contextLead));
            case ACTION_KEEP_ADVANCED ->
                    RulebookText.say("text.advice.gc.tail_keep_advanced", RulebookText.values());
            case ACTION_DEFAULTS_OK ->
                    RulebookText.say("text.advice.gc.tail_defaults_ok", RulebookText.values());
            case ACTION_OPTIONAL_ZGC ->
                    RulebookText.say("text.advice.gc.tail_optional_zgc", RulebookText.values());
            case ACTION_FIX_JAVA_FIRST -> "";
            default -> "";
        };

        if (VERDICT_HEALTHY.equals(verdict) && ACTION_DEFAULTS_OK.equals(reco.action)) {
            return RulebookText.say("text.advice.gc.default_lead", RulebookText.values()) + actionTail;
        }
        if (ACTION_KEEP.equals(reco.action) || ACTION_KEEP_ADVANCED.equals(reco.action)
                || ACTION_DEFAULTS_OK.equals(reco.action)
                || ACTION_OPTIONAL_ZGC.equals(reco.action)) {
            return core + actionTail;
        }
        if (ACTION_ADOPT_BASELINE.equals(reco.action) || ACTION_COMPLETE_BASELINE.equals(reco.action)
                || ACTION_APPLY_LARGE_OVERRIDES.equals(reco.action)) {
            if (VERDICT_HEAP_BOUND.equals(verdict)) {
                return core + (contextLead.isEmpty()
                        ? RulebookText.say("text.advice.gc.heap_after_free", RulebookText.values())
                        : RulebookText.say("text.advice.gc.heap_after_free_ctx", RulebookText.values("context", contextLead)));
            }
            // gcBoundAdvice already points at the recommended set — avoid repeating the action tail.
            if (VERDICT_GC_BOUND.equals(verdict)) {
                if (!gapsProse.isEmpty()) {
                    return core + RulebookText.say("text.advice.gc.worth_adding", RulebookText.values("gaps", gapsProse));
                }
                return core;
            }
            if (VERDICT_HEALTHY.equals(verdict) && ACTION_ADOPT_BASELINE.equals(reco.action)) {
                return RulebookText.say("text.advice.gc.default_lead", RulebookText.values())
                        + adoptTail(contextLead)
                        + (gapsProse.isEmpty() ? ""
                        : RulebookText.say("text.advice.gc.missing_from_args", RulebookText.values("gaps", gapsProse)));
            }
            if (VERDICT_HEALTHY.equals(verdict) && ACTION_COMPLETE_BASELINE.equals(reco.action)) {
                return (contextLead.isEmpty()
                        ? RulebookText.say("text.advice.gc.g1_incomplete", RulebookText.values())
                        : RulebookText.say("text.advice.gc.g1_incomplete_ctx", RulebookText.values("context", contextLead)))
                        + (gapsProse.isEmpty() ? ""
                        : RulebookText.say("text.advice.gc.worth_adding", RulebookText.values("gaps", gapsProse)))
                        + RulebookText.say("text.advice.gc.use_full_set", RulebookText.values());
            }
            if (VERDICT_HEALTHY.equals(verdict) && ACTION_APPLY_LARGE_OVERRIDES.equals(reco.action)) {
                return RulebookText.say("text.advice.gc.aikar_small_regions_large", RulebookText.values());
            }
            return core + actionTail;
        }
        return core + actionTail;
    }

    private static String adoptTail(String contextLead) {
        return contextLead.isEmpty()
                ? RulebookText.say("text.advice.gc.tail_adopt", RulebookText.values())
                : RulebookText.say("text.advice.gc.tail_adopt_ctx", RulebookText.values("context", contextLead));
    }

    private static String contextLead(int javaMajor, String mcVersion, String loader, double xmxGb) {
        List<String> parts = new ArrayList<>();
        if (loader != null && !loader.isBlank()) {
            parts.add(prettyLoader(loader));
        }
        if (mcVersion != null && !mcVersion.isBlank()) {
            parts.add(RulebookText.say("text.advice.gc.context_minecraft",
                    RulebookText.values("version", mcVersion.trim())));
        }
        if (javaMajor >= 0) {
            parts.add(RulebookText.say("text.advice.gc.context_java",
                    RulebookText.values("major", String.valueOf(javaMajor))));
        }
        if (!Double.isNaN(xmxGb) && xmxGb > 0) {
            parts.add(RulebookText.say("text.advice.gc.context_memory",
                    RulebookText.values("gb", String.valueOf(Math.round(xmxGb)))));
        }
        return String.join(", ", parts);
    }

    private static String prettyLoader(String loader) {
        String l = loader.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (l) {
            case "neoforge" -> "NeoForge";
            case "forge" -> "Forge";
            case "fabric" -> "Fabric";
            case "paper", "purpur", "pufferfish" -> "Paper-family";
            default -> loader.trim();
        };
    }

    private static String missingFlagsProse(JsonArray missing) {
        if (missing == null || missing.size() == 0) {
            return "";
        }
        List<String> shown = new ArrayList<>();
        for (int i = 0; i < missing.size() && shown.size() < 3; i++) {
            String m = missing.get(i).getAsString();
            if ("aikars.marker".equals(m)) {
                continue;
            }
            shown.add(m);
        }
        if (shown.isEmpty()) {
            return "";
        }
        if (shown.size() == 1) {
            return shown.get(0);
        }
        if (shown.size() == 2) {
            return RulebookText.say("text.advice.gc.gaps_two",
                    RulebookText.values("first", shown.get(0), "second", shown.get(1)));
        }
        return RulebookText.say("text.advice.gc.gaps_three",
                RulebookText.values("first", shown.get(0), "second", shown.get(1), "third", shown.get(2)));
    }

    private static String gcBoundAdvice(
            String profile, double xmxGb, boolean largeOk, double gcPausePct, int javaMajor, String mcVersion,
            String loader, int cpuCount, LimitResolver limits) {
        String base = RulebookText.say("text.advice.gc.gc_bound_base",
                RulebookText.values("pause", fmt(gcPausePct)));
        if (JvmFlagsClassifier.PROFILE_DEFAULT.equals(profile)
                || JvmFlagsClassifier.PROFILE_G1_BASIC.equals(profile)) {
            return base + (!largeOk && !Double.isNaN(xmxGb) && xmxGb >= limits.value("limit.gc.large_heap_gb")
                    ? RulebookText.say("text.advice.gc.gc_bound_use_set_large", RulebookText.values())
                    : RulebookText.say("text.advice.gc.gc_bound_use_set", RulebookText.values()));
        }
        if (JvmFlagsClassifier.PROFILE_AIKARS.equals(profile) && !largeOk) {
            return base + RulebookText.say("text.advice.gc.gc_bound_small_on_large", RulebookText.values());
        }
        if (isAdvancedNeutral(profile)) {
            return base + RulebookText.say("text.advice.gc.gc_bound_advanced", RulebookText.values());
        }
        if (zgcEligible(zgcDecision(VERDICT_GC_BOUND, profile, javaMajor, mcVersion, loader, xmxGb, cpuCount,
                limits))) {
            boolean few = cpuCount > 0 && cpuCount < limits.value("limit.gc.zgc_min_cores");
            boolean gen = takesZGenerational(javaMajor, limits);
            String z;
            if (few) {
                z = gen ? RulebookText.say("text.advice.gc.gc_bound_zgc_few_cores", RulebookText.values())
                        : RulebookText.say("text.advice.gc.gc_bound_zgc_few_cores_default", RulebookText.values());
            } else {
                z = gen ? RulebookText.say("text.advice.gc.gc_bound_zgc_many_cores", RulebookText.values())
                        : RulebookText.say("text.advice.gc.gc_bound_zgc_many_cores_default", RulebookText.values());
            }
            return base + z;
        }
        return base + RulebookText.say("text.advice.gc.gc_bound_other", RulebookText.values());
    }

    private static String healthyAdvice(
            String profile, double xmxGb, boolean xmsEq, boolean largeOk, int javaMajor, String mcVersion) {
        String javaTip = javaVersionAdvice(javaMajor, mcVersion);
        if (javaTip != null) {
            return javaTip;
        }
        if (!xmsEq) {
            return RulebookText.say("text.advice.gc.healthy_xms", RulebookText.values());
        }
        if (JvmFlagsClassifier.PROFILE_DEFAULT.equals(profile)) {
            return RulebookText.say("text.advice.gc.healthy_default", RulebookText.values());
        }
        if (JvmFlagsClassifier.PROFILE_G1_BASIC.equals(profile)) {
            return RulebookText.say("text.advice.gc.healthy_g1_basic", RulebookText.values());
        }
        if (JvmFlagsClassifier.PROFILE_AIKARS.equals(profile) && !largeOk) {
            return RulebookText.say("text.advice.gc.healthy_aikar_small_regions", RulebookText.values());
        }
        if (JvmFlagsClassifier.PROFILE_AIKARS.equals(profile)) {
            return RulebookText.say("text.advice.gc.healthy_aikar_ok", RulebookText.values());
        }
        if (JvmFlagsClassifier.PROFILE_G1_BRUCE.equals(profile)) {
            return RulebookText.say("text.advice.gc.healthy_bruce", RulebookText.values());
        }
        if (JvmFlagsClassifier.PROFILE_G1_MEOWICE.equals(profile)) {
            return RulebookText.say("text.advice.gc.healthy_meowice", RulebookText.values());
        }
        if (JvmFlagsClassifier.PROFILE_ZGC.equals(profile)
                || JvmFlagsClassifier.PROFILE_ZGC_MEOWICE.equals(profile)) {
            return RulebookText.say("text.advice.gc.healthy_zgc", RulebookText.values());
        }
        if (JvmFlagsClassifier.PROFILE_SHENANDOAH.equals(profile)) {
            return RulebookText.say("text.advice.gc.healthy_shenandoah", RulebookText.values());
        }
        if (JvmFlagsClassifier.PROFILE_GRAAL_G1.equals(profile)) {
            return RulebookText.say("text.advice.gc.healthy_graal", RulebookText.values());
        }
        if (JvmFlagsClassifier.PROFILE_OPENJ9.equals(profile)) {
            return RulebookText.say("text.advice.gc.healthy_openj9", RulebookText.values());
        }
        if (JvmFlagsClassifier.PROFILE_CUSTOM.equals(profile)) {
            return RulebookText.say("text.advice.gc.healthy_custom", RulebookText.values());
        }
        return RulebookText.say("text.advice.gc.healthy_other", RulebookText.values());
    }

    public static String aikarsSnippet(boolean largeHeap) {
        long n = largeHeap ? 12 : 8;
        return aikarsFlags(n, largeHeap);
    }

    /** Replace placeholder heap size in snippet for a concrete Xmx. */
    public static String aikarsSnippetForHeapGb(double xmxGb) {
        return aikarsSnippetForHeapGb(xmxGb, builtinLimits());
    }

    static String aikarsSnippetForHeapGb(double xmxGb, LimitResolver limits) {
        boolean large = !Double.isNaN(xmxGb) && xmxGb >= limits.value("limit.gc.large_heap_gb");
        long n = !Double.isNaN(xmxGb) && xmxGb > 0 ? Math.max(1, Math.round(xmxGb)) : (large ? 12 : 8);
        return aikarsFlags(n, large);
    }

    private static String aikarsFlags(long gb, boolean large) {
        return RulebookText.say("text.advice.gc.flags_heap", RulebookText.values("gb", String.valueOf(gb)))
                + RulebookText.say("text.advice.gc.flags_base", RulebookText.values())
                + (large
                ? RulebookText.say("text.advice.gc.flags_sized_large", RulebookText.values())
                : RulebookText.say("text.advice.gc.flags_sized_standard", RulebookText.values()))
                + RulebookText.say("text.advice.gc.flags_rest", RulebookText.values());
    }

    private static boolean isAdvancedNeutral(String profile) {
        return JvmFlagsClassifier.PROFILE_CUSTOM.equals(profile)
                || JvmFlagsClassifier.PROFILE_ZGC.equals(profile)
                || JvmFlagsClassifier.PROFILE_ZGC_MEOWICE.equals(profile)
                || JvmFlagsClassifier.PROFILE_G1_BRUCE.equals(profile)
                || JvmFlagsClassifier.PROFILE_G1_MEOWICE.equals(profile)
                || JvmFlagsClassifier.PROFILE_GRAAL_G1.equals(profile)
                || JvmFlagsClassifier.PROFILE_OPENJ9.equals(profile)
                || JvmFlagsClassifier.PROFILE_SHENANDOAH.equals(profile);
    }

    private static String javaVersionAdvice(int javaMajor, String mcVersion) {
        if (!javaUpgradeNeeded(javaMajor, mcVersion)) {
            return null;
        }
        boolean modernMc = mcVersion == null || mcVersion.isBlank() || mcAtLeast(mcVersion, 1, 20, 5);
        if (modernMc && javaMajor < 21) {
            return RulebookText.say("text.advice.gc.java21_needed", RulebookText.values());
        }
        if (mcVersion != null && !mcVersion.isBlank() && mcInRange171204(mcVersion) && javaMajor < 17) {
            return RulebookText.say("text.advice.gc.java17_needed", RulebookText.values());
        }
        return null;
    }

    private static boolean mcAtLeast(String mc, int maj, int min, int patch) {
        int[] p = parseMc(mc);
        if (p == null) {
            return true;
        }
        if (p[0] != maj) {
            return p[0] > maj;
        }
        if (p[1] != min) {
            return p[1] > min;
        }
        return p[2] >= patch;
    }

    private static boolean mcInRange171204(String mc) {
        int[] p = parseMc(mc);
        if (p == null) {
            return false;
        }
        // 1.17 – 1.20.4
        if (p[0] != 1) {
            return false;
        }
        if (p[1] < 17) {
            return false;
        }
        if (p[1] > 20) {
            return false;
        }
        return p[1] < 20 || p[2] <= 4;
    }

    private static int[] parseMc(String mc) {
        try {
            String s = mc.trim();
            if (s.startsWith("Minecraft ")) {
                s = s.substring(10).trim();
            }
            String[] parts = s.split("[^0-9]+");
            int a = parts.length > 0 ? Integer.parseInt(parts[0]) : 0;
            int b = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            int c = parts.length > 2 ? Integer.parseInt(parts[2]) : 0;
            return new int[]{a, b, c};
        } catch (Exception e) {
            return null;
        }
    }

    private static String fmt(double v) {
        if (Double.isNaN(v)) {
            return "?";
        }
        return String.format(java.util.Locale.US, "%.0f", v);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
