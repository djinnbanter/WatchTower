package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceFallback;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Adaptive server.properties advice for Spark captures (and reusable by launch audit).
 * Soft “consider” language only — never writes files.
 */
public final class ServerPropertiesAdvisor {

    public static final String VERDICT_FINE = "fine";
    public static final String VERDICT_CONSIDER_LOWERING = "consider_lowering";
    public static final String VERDICT_CONSIDER_RAISING = "consider_raising";
    public static final String VERDICT_UNKNOWN = "unknown";

    /** Listed order is the display order. Set.of would reshuffle rows on every JVM start. */
    private static final Set<String> ADVISED_KEYS = java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(java.util.List.of(
            "view-distance",
            "simulation-distance",
            "player-idle-timeout",
            "sync-chunk-writes",
            "region-file-compression",
            "entity-broadcast-range-percentage",
            "max-chained-neighbor-updates",
            "network-compression-threshold",
            "max-tick-time",
            "use-native-transport",
            "spawn-protection",
            "pause-when-empty-seconds",
            "rate-limit")));

    private ServerPropertiesAdvisor() {
    }

    public record HostSignals(
            double cpuPct,
            double heapPct,
            double ramPct,
            double swapPct,
            double ramTotalGb,
            int players,
            double msptP95,
            double tps
    ) {
        public static HostSignals empty() {
            return new HostSignals(0, 0, 0, 0, 0, 0, 0, 20);
        }
    }

    /** Build host signals from a Spark profile facts object. */
    public static HostSignals hostSignalsFromProfile(JsonObject profile) {
        if (profile == null) {
            return HostSignals.empty();
        }
        JsonObject system = object(profile, "system");
        JsonObject context = object(profile, "context");
        JsonObject cpu = object(system, "cpu");
        JsonObject memory = object(system, "memory");
        JsonObject heap = object(context, "jvm_heap");

        double cpuPct = number(cpu, "process_1m", 0);
        if (!"percent".equalsIgnoreCase(text(cpu, "usage_unit", "percent"))) {
            cpuPct = cpuPct * 100.0;
        }
        double usedMb = number(heap, "used_mb", 0);
        double maxMb = number(heap, "max_mb", 0);
        double heapPct = maxMb > 0 ? (usedMb / maxMb) * 100.0 : 0;
        double ramUsed = number(memory, "physical_used_gb", 0);
        double ramTotal = number(memory, "physical_total_gb", 0);
        double ramPct = ramTotal > 0 ? (ramUsed / ramTotal) * 100.0 : 0;
        double swapUsed = number(memory, "swap_used_gb", 0);
        double swapTotal = number(memory, "swap_total_gb", 0);
        double swapPct = swapTotal > 0 ? (swapUsed / swapTotal) * 100.0 : 0;
        int players = (int) Math.round(number(context, "players", 0));
        double mspt = number(context, "mspt_p95_1m", number(context, "mspt_mean_1m", 0));
        double tps = number(context, "tps_1m", number(context, "tps", 20));
        return new HostSignals(cpuPct, heapPct, ramPct, swapPct, ramTotal, players, mspt, tps);
    }

    /**
     * Advise on selected (or full) properties. Only emits rows for keys present in {@code props}
     * that are in the advised performance set. Each row's verdict is decided by the
     * {@code advice.properties.settings-*} rules; a row whose rules give no usable answer keeps the frozen verdict.
     * Tests only: this reads the built-in book alone. Production passes the live limits.
     */
    public static JsonArray advise(JsonObject props, HostSignals host) {
        return advise(props, host, LimitResolver.bookOnly(RulebookService.builtinBook()));
    }

    /** Same, with the bands read from {@code limits} (the caller's resolver) instead of the built-in book. */
    public static JsonArray advise(JsonObject props, HostSignals host, LimitResolver limits) {
        return assemble(props, host, limits);
    }

    /**
     * Today's advice, frozen. It is the answer of last resort for each row, and the reference a test compares the
     * rules against. It goes with the Java advisor (R15).
     */
    static JsonArray frozenAdvise(JsonObject props, HostSignals host) {
        return assemble(props, host, null);
    }

    private static JsonArray assemble(JsonObject props, HostSignals host, LimitResolver limits) {
        JsonArray out = new JsonArray();
        if (props == null || props.entrySet().isEmpty()) {
            return out;
        }
        HostSignals signals = host != null ? host : HostSignals.empty();
        DistancePlan distances = planDistances(props, signals, limits);
        int simLowerAbove = simLowerAbove(limits);
        int simRaiseMax = band(limits, "simulation_distance.raise_max", 3);
        int viewRaiseMax = band(limits, "view_distance.raise_max", 3);

        for (String key : orderedKeys(props)) {
            if (!ADVISED_KEYS.contains(key) || !props.has(key) || props.get(key).isJsonNull()) {
                continue;
            }
            String current = primitiveString(props.get(key));
            JsonObject row = switch (key) {
                case "view-distance" -> adviseViewDistance(current, distances, signals, viewRaiseMax);
                case "simulation-distance" -> adviseSimulationDistance(current, distances, simLowerAbove, simRaiseMax);
                case "sync-chunk-writes" -> adviseSyncChunkWrites(current);
                case "entity-broadcast-range-percentage" -> adviseEntityBroadcast(current, props, signals);
                case "player-idle-timeout" -> adviseIdleTimeout(current, signals);
                case "max-chained-neighbor-updates" -> adviseChainedNeighbor(current);
                case "network-compression-threshold" -> adviseCompression(current);
                case "max-tick-time" -> adviseMaxTickTime(current);
                case "use-native-transport" -> adviseNativeTransport(current);
                case "region-file-compression" -> adviseRegionCompression(current);
                case "spawn-protection" -> adviseSpawnProtection(current);
                case "pause-when-empty-seconds" -> advisePauseWhenEmpty(current);
                case "rate-limit" -> adviseRateLimit(current);
                default -> null;
            };
            if (row != null) {
                if (limits != null) {
                    row.addProperty("verdict", ruledVerdict(key, row.get("verdict").getAsString(),
                            rowBag(props, signals, distances, key, simLowerAbove), limits));
                }
                out.add(row);
            }
        }
        return out;
    }

    // ---- the settings-advice verdicts, decided by advice.properties.settings-* rules ----------------

    /** The advice family of the settings-advice rows. The startup-audit rows use their own. */
    static final String FAMILY = "properties.settings";

    private static final Set<String> CAN_LOWER = Set.of("view-distance", "simulation-distance",
            "entity-broadcast-range-percentage", "max-chained-neighbor-updates", "network-compression-threshold",
            "spawn-protection");
    private static final Set<String> CAN_RAISE = Set.of("view-distance", "simulation-distance", "player-idle-timeout",
            "network-compression-threshold", "max-tick-time", "use-native-transport", "pause-when-empty-seconds");

    /** The facts {@link #rowBag} puts in the advice bag. A test checks this list against the bags. */
    public static Set<String> factNames() {
        return Set.of("properties.row.key", "properties.row.source", "properties.row.value_num",
                "properties.row.value_bool", "properties.row.over_plan");
    }

    /** What the rules decide for one row. A fallback decision means the frozen verdict stands. */
    static AdviceDecision decision(JsonObject props, HostSignals host, String key, LimitResolver limits) {
        return AdviceRules.decide(FAMILY, rowBag(props, host, key), AdviceFallback.nothing(), limits);
    }

    static Facts rowBag(JsonObject props, HostSignals host, String key) {
        HostSignals signals = host != null ? host : HostSignals.empty();
        LimitResolver limits = LimitResolver.bookOnly(RulebookService.builtinBook());
        return rowBag(props, signals, planDistances(props, signals, limits), key, simLowerAbove(limits));
    }

    /**
     * The bag the rules read for one row: its key, the number or yes/no it holds (after the same per-key fallback
     * the frozen code uses for a value that cannot be read), and, for the distances and the entity range, whether
     * it is over the host-planned number. {@link #planDistances} stays Java: it is a sensor of the host.
     */
    private static Facts rowBag(JsonObject props, HostSignals host, DistancePlan plan, String key, int simLowerAbove) {
        String current = primitiveString(props.get(key));
        Facts.Builder bag = Facts.builder(FactCatalogue.builtin())
                .put("properties.row.key", key)
                .put("properties.row.source", "settings_advice");
        String num = "properties.row.value_num";
        switch (key) {
            case "view-distance" -> {
                int cur = parseInt(current, -1);
                AdviceBags.putFinite(bag, num, cur).put("properties.row.over_plan", cur > plan.view());
            }
            case "simulation-distance" -> {
                int cur = parseInt(current, -1);
                AdviceBags.putFinite(bag, num, cur).put("properties.row.over_plan", simOverPlan(cur, plan, simLowerAbove));
            }
            case "entity-broadcast-range-percentage" -> {
                int cur = parseInt(current, 100);
                AdviceBags.putFinite(bag, num, cur)
                        .put("properties.row.over_plan", cur > entityTarget(cur, props, host));
            }
            case "sync-chunk-writes", "use-native-transport" ->
                    bag.put("properties.row.value_bool", parseBool(current, true));
            case "player-idle-timeout", "pause-when-empty-seconds" ->
                    AdviceBags.putFinite(bag, num, parseInt(current, -1));
            case "max-chained-neighbor-updates" -> AdviceBags.putFinite(bag, num, parseLong(current, 1_000_000L));
            case "network-compression-threshold" -> AdviceBags.putFinite(bag, num, parseInt(current, 256));
            case "rate-limit" -> AdviceBags.putFinite(bag, num, parseInt(current, 0));
            case "max-tick-time" -> AdviceBags.putFinite(bag, num, parseInt(current, 60000));
            case "spawn-protection" -> AdviceBags.putFinite(bag, num, parseInt(current, 16));
            default -> {
            }
        }
        return bag.build();
    }

    /**
     * The verdict the rules give, or {@code frozen} when they give no usable one: no rule answered, or the answer
     * is a word this key cannot say.
     */
    private static String ruledVerdict(String key, String frozen, Facts bag, LimitResolver limits) {
        AdviceDecision d = AdviceRules.decide(FAMILY, bag, AdviceFallback.nothing(), limits);
        if (d.fromFallback()) {
            return frozen;
        }
        String v = d.verdict();
        boolean ok = VERDICT_FINE.equals(v)
                || VERDICT_CONSIDER_LOWERING.equals(v) && CAN_LOWER.contains(key)
                || VERDICT_CONSIDER_RAISING.equals(v) && CAN_RAISE.contains(key);
        return ok ? v : frozen;
    }

    /** The entity range the plan keeps or cuts to. The frozen row and the bag both read it from here. */
    private static int entityTarget(int cur, JsonObject props, HostSignals host) {
        int view = parseInt(primitiveString(props.get("view-distance")), 10);
        boolean pressure = host.cpuPct() >= 70 || host.msptP95() >= 40 || view >= 12;
        int target = pressure && cur >= 100 ? (view >= 16 ? 50 : 75) : Math.min(cur, 100);
        if (cur <= 100 && !pressure) {
            target = cur;
        }
        return target;
    }

    /** Tests only: read selected props + host from a Spark profile and attach advice, with the built-in limits. */
    public static void attachToProfile(JsonObject profile) {
        attachToProfile(profile, LimitResolver.bookOnly(RulebookService.builtinBook()));
    }

    /** Same, with the bands read from {@code limits} (the caller's resolver). */
    public static void attachToProfile(JsonObject profile, LimitResolver limits) {
        if (profile == null) {
            return;
        }
        JsonObject capture = object(profile, "capture");
        JsonObject selected = object(capture, "selected_server_properties");
        if (selected.entrySet().isEmpty()) {
            // Fall back to parsing full server.properties blob when selected is empty.
            selected = parseServerPropertiesBlob(object(capture, "server_configurations"));
        }
        JsonArray advice = advise(selected, hostSignalsFromProfile(profile), limits);
        if (!advice.isEmpty()) {
            profile.add("settings_advice", advice);
        }
    }

    private static JsonObject parseServerPropertiesBlob(JsonObject configs) {
        JsonObject out = new JsonObject();
        if (!configs.has("server.properties") || !configs.get("server.properties").isJsonPrimitive()) {
            return out;
        }
        try {
            JsonObject parsed = com.google.gson.JsonParser.parseString(
                    configs.get("server.properties").getAsString()).getAsJsonObject();
            for (String key : ADVISED_KEYS) {
                if (parsed.has(key) && parsed.get(key).isJsonPrimitive()) {
                    out.add(key, parsed.get(key));
                }
            }
        } catch (Exception ignored) {
            return out;
        }
        return out;
    }

    private record DistancePlan(int view, int sim, String bandView, String bandSim, List<String> drivers, String reason,
                                boolean pressure, int currentView) {
    }

    /** One band number: the live limit, or the built-in value when the frozen path runs without limits. */
    private static int band(LimitResolver limits, String name, int builtin) {
        return limits == null ? builtin : (int) Math.round(limits.value("limit.properties." + name));
    }

    private static int simLowerAbove(LimitResolver limits) {
        return band(limits, "simulation_distance.lower_above", 10);
    }

    /**
     * The simulation distance is over the plan when it is above the planned number and either the host is under
     * pressure or it is past the usual line the startup audit uses, or it is above the view distance. A calm host with 9 or 10 is fine, as the audit says.
     */
    private static boolean simOverPlan(int cur, DistancePlan plan, int lowerAbove) {
        return cur > plan.sim() && (plan.pressure() || cur > lowerAbove || cur > plan.currentView());
    }

    private static DistancePlan planDistances(JsonObject props, HostSignals host, LimitResolver limits) {
        int viewFineMin = band(limits, "view_distance.fine_min", 6);
        int viewFineMax = band(limits, "view_distance.fine_max", 10);
        int simFineMin = band(limits, "simulation_distance.fine_min", 4);
        int simFineMax = band(limits, "simulation_distance.fine_max", 8);
        int viewCalmMin = band(limits, "view_distance.raise_max", 3) + 1;
        int simCalmMin = band(limits, "simulation_distance.raise_max", 3) + 1;
        int viewLowerAbove = band(limits, "view_distance.lower_above", 10);
        int currentView = parseInt(primitiveString(props.get("view-distance")), 10);
        int currentSim = parseInt(primitiveString(props.get("simulation-distance")), Math.min(10, currentView));

        int view;
        int sim;
        // RAM + player tier baselines (GameTeam-style).
        if (host.players() >= 15 || host.ramPct() >= 75) {
            view = 6;
            sim = 4;
        } else if (host.players() <= 5 && host.ramTotalGb() >= 16 && host.ramPct() < 60) {
            view = 9;
            sim = 5;
        } else if (host.players() <= 5 && host.ramPct() < 70) {
            view = 8;
            sim = 5;
        } else {
            view = 7;
            sim = 4;
        }

        List<String> drivers = new ArrayList<>();
        StringBuilder reason = new StringBuilder();

        boolean cpuHot = host.cpuPct() >= 70;
        boolean tickHot = host.msptP95() >= 40 || host.tps() < 18;
        boolean cpuPressure = cpuHot || tickHot;
        boolean memPressure = host.heapPct() >= 80 || host.ramPct() >= 85;
        boolean swapPressure = host.swapPct() >= 10;

        if (cpuPressure) {
            sim = Math.max(3, sim - (host.cpuPct() >= 85 || host.msptP95() >= 50 ? 2 : 1));
            if (cpuHot) {
                drivers.add("cpu");
            }
            if (host.msptP95() >= 40) {
                drivers.add("mspt");
            }
            if (host.tps() < 18) {
                drivers.add("tps");
            }
            if (cpuHot) {
                reason.append(RulebookText.say("text.advice.reason_cpu", RulebookText.values("cpu", String.format(Locale.US, "%.0f", host.cpuPct()))));
            }
            if (host.msptP95() >= 40) {
                reason.append(RulebookText.say("text.advice.reason_mspt", RulebookText.values("mspt", String.format(Locale.US, "%.0f", host.msptP95()))));
            } else if (host.tps() < 18 && !cpuHot) {
                reason.append(RulebookText.say("text.advice.reason_tps", RulebookText.values("tps", String.format(Locale.US, "%.1f", host.tps()))));
            }
        }
        if (memPressure) {
            view = Math.max(4, view - (host.heapPct() >= 90 || host.ramPct() >= 90 ? 2 : 1));
            if (host.heapPct() >= 80) {
                drivers.add("heap");
            }
            if (host.ramPct() >= 85) {
                drivers.add("ram");
            }
            reason.append(RulebookText.say("text.advice.reason_memory", RulebookText.values("heap", String.format(Locale.US, "%.0f", host.heapPct()),
                    "ram", String.format(Locale.US, "%.0f", host.ramPct()))));
        }
        if (swapPressure) {
            view = Math.max(4, view - 2);
            sim = Math.max(3, sim - 1);
            drivers.add("swap");
            reason.append(RulebookText.say("text.advice.reason_swap", RulebookText.values("swap", String.format(Locale.US, "%.0f", host.swapPct()))));
        }
        if (host.players() > 0) {
            drivers.add("players");
        }

        // Never recommend raising distances when under pressure; when calm, don't push above current.
        if (cpuPressure || memPressure || swapPressure) {
            view = Math.min(view, currentView);
            sim = Math.min(sim, currentSim);
        } else {
            // Calm: recommend current if already in a healthy band, else gently suggest the tier target
            // but never above current (we don't push people to raise without evidence).
            if (currentView >= viewCalmMin && currentView <= viewLowerAbove) {
                view = currentView;
            } else if (currentView > viewLowerAbove) {
                view = Math.min(view, currentView);
            } else {
                view = Math.max(view, currentView);
            }
            if (currentSim >= simCalmMin && currentSim <= simFineMax) {
                sim = Math.min(currentSim, view);
            } else if (currentSim > simFineMax) {
                sim = Math.min(sim, currentSim);
            }
        }

        sim = Math.min(sim, view);
        view = Math.max(4, Math.min(32, view));
        sim = Math.max(3, Math.min(view, sim));

        if (reason.isEmpty()) {
            reason.append(RulebookText.say("text.advice.reason_default", RulebookText.values()));
        }

        LinkedHashSet<String> unique = new LinkedHashSet<>(drivers);
        return new DistancePlan(
                view,
                sim,
                viewFineMin + "–" + viewFineMax,
                simFineMin + "–" + simFineMax,
                List.copyOf(unique),
                reason.toString().trim(),
                cpuPressure || memPressure || swapPressure,
                currentView);
    }

    private static JsonObject adviseViewDistance(String current, DistancePlan plan, HostSignals host, int raiseMax) {
        int cur = parseInt(current, -1);
        String verdict = VERDICT_FINE;
        if (cur > plan.view()) {
            verdict = VERDICT_CONSIDER_LOWERING;
        } else if (cur >= 0 && cur <= raiseMax) {
            verdict = VERDICT_CONSIDER_RAISING;
        }
        // A fine row recommends what it already has. A raise row recommends a number above the current one.
        String recommended = recommendedFor(verdict, current, plan.view(), cur, raiseMax);
        String detail = detailFor(verdict, cur == plan.view(), "view", current, plan.reason(), recommended, plan.bandView());
        return row("view-distance", RulebookText.say("text.advice.title_view_distance", RulebookText.values()), current, recommended, plan.bandView(), verdict, detail, plan.drivers());
    }

    private static JsonObject adviseSimulationDistance(String current, DistancePlan plan, int lowerAbove, int raiseMax) {
        int cur = parseInt(current, -1);
        String verdict = VERDICT_FINE;
        if (simOverPlan(cur, plan, lowerAbove)) {
            verdict = VERDICT_CONSIDER_LOWERING;
        } else if (cur >= 0 && cur <= raiseMax) {
            verdict = VERDICT_CONSIDER_RAISING;
        }
        String recommended = recommendedFor(verdict, current, plan.sim(), cur, raiseMax);
        String detail = detailFor(verdict, cur == plan.sim(), "sim", current, plan.reason(), recommended, plan.bandSim());
        return row("simulation-distance", RulebookText.say("text.advice.title_simulation_distance", RulebookText.values()), current, recommended, plan.bandSim(),
                verdict, detail, plan.drivers());
    }

    /**
     * The number a distance row shows as recommended. Fine: the current value. Raise: the plan number when it is above
     * the current one, else one above the raise line (the startup audit names a band and no number). Lower: the plan.
     */
    private static String recommendedFor(String verdict, String current, int plan, int cur, int raiseMax) {
        if (VERDICT_FINE.equals(verdict)) {
            return current;
        }
        if (VERDICT_CONSIDER_RAISING.equals(verdict) && plan <= cur) {
            return String.valueOf(raiseMax + 1);
        }
        return String.valueOf(plan);
    }

    // text-ids: text.advice.view_matches, text.advice.view_fine, text.advice.view_suggest
    // text-ids: text.advice.sim_matches, text.advice.sim_fine, text.advice.sim_suggest
    private static String detailFor(String verdict, boolean atPlan, String kind, String current, String reason,
                                    String recommended, String band) {
        if (VERDICT_FINE.equals(verdict)) {
            return atPlan
                    ? RulebookText.say("text.advice." + kind + "_matches", RulebookText.values("current", current))
                    : RulebookText.say("text.advice." + kind + "_fine", RulebookText.values("current", current, "band", band));
        }
        return RulebookText.say("text.advice." + kind + "_suggest",
                RulebookText.values("reason", reason, "recommended", recommended, "band", band));
    }

    private static JsonObject adviseSyncChunkWrites(String current) {
        boolean on = parseBool(current, true);
        // D1 (R24): true is the safe default and is never advised against; false is allowed, with a caution sentence.
        String recommended = "true";
        String verdict = VERDICT_FINE;
        String detail = on
                ? RulebookText.say("text.advice.sync_on", RulebookText.values())
                : RulebookText.say("text.advice.sync_off", RulebookText.values());
        return row("sync-chunk-writes", RulebookText.say("text.advice.title_sync_chunk_writes", RulebookText.values()), current, recommended, "true",
                verdict, detail, List.of());
    }

    private static JsonObject adviseEntityBroadcast(String current, JsonObject props, HostSignals host) {
        int cur = parseInt(current, 100);
        int view = parseInt(primitiveString(props.get("view-distance")), 10);
        boolean pressure = host.cpuPct() >= 70 || host.msptP95() >= 40 || view >= 12;
        int target = entityTarget(cur, props, host);
        String recommended = String.valueOf(target);
        String verdict = cur > target ? VERDICT_CONSIDER_LOWERING : VERDICT_FINE;
        List<String> drivers = new ArrayList<>();
        if (pressure) {
            if (host.cpuPct() >= 70) {
                drivers.add("cpu");
            }
            if (view >= 12) {
                drivers.add("view-distance");
            }
        }
        String detail = cur > 100
                ? RulebookText.say("text.advice.entity_above_default", RulebookText.values())
                : (cur > target
                ? RulebookText.say("text.advice.entity_lower", RulebookText.values("recommended", recommended))
                : RulebookText.say("text.advice.entity_ok", RulebookText.values("current", current)));
        return row("entity-broadcast-range-percentage", RulebookText.say("text.advice.title_entity_broadcast", RulebookText.values()), current, recommended,
                "50–100", verdict, detail, drivers);
    }

    private static JsonObject adviseIdleTimeout(String current, HostSignals host) {
        int cur = parseInt(current, -1);
        String recommended = cur == 0 ? "30" : (cur > 0 ? current : "30");
        String verdict = cur == 0 ? VERDICT_CONSIDER_RAISING : VERDICT_FINE;
        List<String> drivers = host.players() > 0 ? List.of("players") : List.of();
        String detail = cur == 0
                ? RulebookText.say("text.advice.idle_never", RulebookText.values())
                : RulebookText.say("text.advice.idle_on", RulebookText.values("current", current));
        return row("player-idle-timeout", RulebookText.say("text.advice.title_idle_timeout", RulebookText.values()), current, recommended, "30–60",
                verdict, detail, drivers);
    }

    private static JsonObject adviseChainedNeighbor(String current) {
        long cur = parseLong(current, 1_000_000L);
        boolean high = cur > 1_000_000;
        boolean off = cur < 0;
        String recommended = high || off ? "1000000" : current;
        String verdict = high || off ? VERDICT_CONSIDER_LOWERING : VERDICT_FINE;
        String detail = high
                ? RulebookText.say("text.advice.chained_high", RulebookText.values("current", current))
                : off
                        ? RulebookText.say("text.advice.chained_off", RulebookText.values("current", current))
                        : RulebookText.say("text.advice.chained_ok", RulebookText.values());
        return row("max-chained-neighbor-updates", RulebookText.say("text.advice.title_chained_neighbor", RulebookText.values()), current, recommended,
                "1000000", verdict, detail, List.of());
    }

    private static JsonObject adviseCompression(String current) {
        int cur = parseInt(current, 256);
        String recommended = "256";
        String verdict = VERDICT_FINE;
        if (cur == 0 || cur > 1024) {
            verdict = cur == 0 ? VERDICT_CONSIDER_RAISING : VERDICT_CONSIDER_LOWERING;
        } else if (cur >= 64 && cur <= 512) {
            recommended = current;
        }
        String detail = cur == -1
                ? RulebookText.say("text.advice.compression_disabled", RulebookText.values())
                : cur == 0
                ? RulebookText.say("text.advice.compression_off", RulebookText.values())
                : (cur > 1024
                ? RulebookText.say("text.advice.compression_high", RulebookText.values("cur", cur))
                : RulebookText.say("text.advice.compression_ok", RulebookText.values("current", current)));
        return row("network-compression-threshold", RulebookText.say("text.advice.title_compression", RulebookText.values()), current, recommended, "256",
                verdict, detail, List.of());
    }

    private static JsonObject adviseMaxTickTime(String current) {
        int cur = parseInt(current, 60000);
        String recommended = (cur == -1 || cur >= 60000) ? current : "60000";
        if (cur > 0 && cur < 60000) {
            recommended = "60000";
        } else if (cur == -1) {
            recommended = "-1";
        } else if (cur >= 60000) {
            recommended = current;
        }
        String verdict = (cur == -1 || cur >= 60000) ? VERDICT_FINE : VERDICT_CONSIDER_RAISING;
        String detail = cur == -1
                ? RulebookText.say("text.advice.tick_off", RulebookText.values())
                : cur >= 60000
                ? RulebookText.say("text.advice.tick_ok", RulebookText.values())
                : RulebookText.say("text.advice.tick_low", RulebookText.values("cur", cur));
        return row("max-tick-time", RulebookText.say("text.advice.title_max_tick_time", RulebookText.values()), current, recommended, RulebookText.say("text.advice.band_max_tick_time", RulebookText.values()),
                verdict, detail, List.of());
    }

    private static JsonObject adviseNativeTransport(String current) {
        boolean on = parseBool(current, true);
        String recommended = "true";
        String verdict = on ? VERDICT_FINE : VERDICT_CONSIDER_RAISING;
        String detail = on
                ? RulebookText.say("text.advice.native_on", RulebookText.values())
                : RulebookText.say("text.advice.native_off", RulebookText.values());
        return row("use-native-transport", RulebookText.say("text.advice.title_native_transport", RulebookText.values()), current, recommended, "true",
                verdict, detail, List.of());
    }

    private static JsonObject adviseRegionCompression(String current) {
        String v = current == null ? "" : current.trim().toLowerCase(Locale.ROOT);
        String recommended = ("lz4".equals(v) || "deflate".equals(v)) ? current : "deflate";
        String verdict = VERDICT_FINE;
        String detail = RulebookText.say("text.advice.region_detail", RulebookText.values());
        return row("region-file-compression", RulebookText.say("text.advice.title_region_compression", RulebookText.values()), current, recommended, "deflate",
                verdict, detail, List.of());
    }

    private static JsonObject adviseSpawnProtection(String current) {
        int cur = parseInt(current, 16);
        String recommended = current;
        String verdict = VERDICT_FINE;
        String detail = RulebookText.say("text.advice.spawn_ok", RulebookText.values("current", current));
        if (cur > 32) {
            recommended = "16";
            verdict = VERDICT_CONSIDER_LOWERING;
            detail = RulebookText.say("text.advice.spawn_large", RulebookText.values());
        }
        return row("spawn-protection", RulebookText.say("text.advice.title_spawn_protection", RulebookText.values()), current, recommended, "0–16",
                verdict, detail, List.of());
    }

    private static JsonObject advisePauseWhenEmpty(String current) {
        int cur = parseInt(current, -1);
        String recommended = current;
        String verdict = VERDICT_FINE;
        String detail = RulebookText.say("text.advice.pause_ok", RulebookText.values());
        if (cur == 0) {
            recommended = "60";
            verdict = VERDICT_CONSIDER_RAISING;
            detail = RulebookText.say("text.advice.pause_zero", RulebookText.values());
        }
        return row("pause-when-empty-seconds", RulebookText.say("text.advice.title_pause_when_empty", RulebookText.values()), current, recommended, RulebookText.say("text.advice.band_pause_when_empty", RulebookText.values()),
                verdict, detail, List.of());
    }

    private static JsonObject adviseRateLimit(String current) {
        int cur = parseInt(current, 0);
        String recommended = current;
        String verdict = VERDICT_FINE;
        String detail = cur > 0
                ? RulebookText.say("text.advice.rate_limit_on", RulebookText.values("current", current))
                : RulebookText.say("text.advice.rate_detail", RulebookText.values("current", current));
        return row("rate-limit", RulebookText.say("text.advice.title_rate_limit", RulebookText.values()), current, recommended, "0", verdict, detail, List.of());
    }

    private static JsonObject row(
            String key,
            String title,
            String value,
            String recommended,
            String band,
            String verdict,
            String detail,
            List<String> drivers
    ) {
        JsonObject row = new JsonObject();
        row.addProperty("key", key);
        row.addProperty("title", title);
        if (value != null) {
            row.addProperty("value", value);
        }
        if (recommended != null) {
            row.addProperty("recommended", recommended);
        }
        if (band != null) {
            row.addProperty("band", band);
        }
        row.addProperty("verdict", verdict);
        row.addProperty("detail", detail);
        JsonArray driverArr = new JsonArray();
        if (drivers != null) {
            for (String d : drivers) {
                if (d != null && !d.isBlank()) {
                    driverArr.add(d);
                }
            }
        }
        row.add("drivers", driverArr);
        return row;
    }

    private static List<String> orderedKeys(JsonObject props) {
        List<String> keys = new ArrayList<>();
        for (String key : ADVISED_KEYS) {
            if (props.has(key)) {
                keys.add(key);
            }
        }
        for (Map.Entry<String, JsonElement> e : props.entrySet()) {
            if (!keys.contains(e.getKey()) && ADVISED_KEYS.contains(e.getKey())) {
                keys.add(e.getKey());
            }
        }
        return keys;
    }

    private static JsonObject object(JsonObject parent, String key) {
        if (parent == null || !parent.has(key) || !parent.get(key).isJsonObject()) {
            return new JsonObject();
        }
        return parent.getAsJsonObject(key);
    }

    private static double number(JsonObject obj, String key, double fallback) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) {
            return fallback;
        }
        try {
            return obj.get(key).getAsDouble();
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String text(JsonObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) {
            return fallback;
        }
        String v = obj.get(key).getAsString();
        return v == null || v.isBlank() ? fallback : v;
    }

    private static String primitiveString(JsonElement el) {
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return "";
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        return p.isString() ? p.getAsString() : p.toString();
    }

    private static long parseLong(String raw, long fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int parseInt(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static boolean parseBool(String raw, boolean fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String v = raw.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(v)) {
            return true;
        }
        if ("false".equals(v)) {
            return false;
        }
        return fallback;
    }
}
