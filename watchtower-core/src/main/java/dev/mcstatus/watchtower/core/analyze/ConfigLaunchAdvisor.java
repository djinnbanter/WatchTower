package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.world.ServerPropertiesReader;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceFallback;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Set;

/**
 * Read-only launch &amp; config audit for dedicated servers (1.1.2).
 * Soft “consider” language only — never writes files.
 */
public final class ConfigLaunchAdvisor {

    public static final String VERDICT_FINE = "fine";
    public static final String VERDICT_CONSIDER_LOWERING = "consider_lowering";
    public static final String VERDICT_CONSIDER_RAISING = "consider_raising";
    public static final String VERDICT_MISSING = "missing";
    public static final String VERDICT_UNKNOWN = "unknown";

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private ConfigLaunchAdvisor() {
    }

    /** Tests only: no production code calls this. It reads the built-in book alone, so a local limit does nothing. Production passes the live limits. */
    public static JsonObject build(ServerPropertiesReader.Result props, JsonObject jvmHealth) {
        return build(props, jvmHealth, Instant.now());
    }

    /** Tests only, with an explicit clock; it reads the built-in book alone. Production passes the live limits. */
    public static JsonObject build(ServerPropertiesReader.Result props, JsonObject jvmHealth, Instant now) {
        return build(props, jvmHealth, now, LimitResolver.bookOnly(RulebookService.builtinBook()));
    }

    /**
     * The audit, with each row's verdict decided by the {@code advice.properties.*} rules and the bands read from
     * {@code limits}. A row whose rules give no usable answer is built by the frozen code instead.
     */
    public static JsonObject build(ServerPropertiesReader.Result props, JsonObject jvmHealth, Instant now,
                                   LimitResolver limits) {
        return assemble(props, jvmHealth, now, limits);
    }

    /**
     * Today's audit, frozen (with the F1 sentence for a simulation distance just above the band). It is the answer
     * of last resort for each row, and the reference a test compares the rules against. It goes with the Java audit (R15).
     */
    static JsonObject frozenBuild(ServerPropertiesReader.Result props, JsonObject jvmHealth, Instant now) {
        return assemble(props, jvmHealth, now, null);
    }

    private static JsonObject assemble(ServerPropertiesReader.Result props, JsonObject jvmHealth, Instant now,
                                       LimitResolver limits) {
        JsonObject out = new JsonObject();
        out.addProperty("updated_at", now.atOffset(ZoneOffset.UTC).format(ISO));
        out.addProperty("source", "server.properties");
        out.addProperty("path", "server.properties");
        out.addProperty("read_only", true);

        if (props == null || !props.available()) {
            out.addProperty("status", "unavailable");
            out.addProperty("detail", props != null && props.error() != null
                    ? props.error()
                    : RulebookText.say("text.advice.launch_audit.props_unreadable", RulebookText.values()));
            out.add("properties", new JsonArray());
            out.add("summary", summary(0, 0, 0));
            attachJvm(out, jvmHealth);
            return out;
        }

        out.addProperty("status", "ok");
        if (props.path() != null) {
            out.addProperty("path", props.path().getFileName().toString());
        }

        JsonArray rows = new JsonArray();
        if (limits == null || !addRuled(rows, props, VIEW, limits)) {
            addIntKey(rows, props, "view-distance", "View distance",
                    6, 10, 3, 10,
                    "6–10",
                    RulebookText.say("text.advice.launch_audit.view_lower_detail", RulebookText.values()),
                    RulebookText.say("text.advice.launch_audit.view_raise_detail", RulebookText.values()));
        }
        // simulation-distance: skip if absent (older MC)
        if (props.get("simulation-distance") != null
                && (limits == null || !addRuled(rows, props, SIM, limits))) {
            addIntKey(rows, props, "simulation-distance", "Simulation distance",
                    4, 8, 3, 10,
                    "4–8",
                    RulebookText.say("text.advice.launch_audit.sim_lower_detail", RulebookText.values()),
                    RulebookText.say("text.advice.launch_audit.sim_raise_detail", RulebookText.values()));
        }
        if (limits == null || !addRuled(rows, props, TICK, limits)) {
            addMaxTickTime(rows, props);
        }
        if (limits == null || !addRuled(rows, props, COMPRESSION, limits)) {
            addCompression(rows, props);
        }
        if (limits == null || !addRuled(rows, props, SYNC, limits)) {
            addSyncChunkWrites(rows, props);
        }
        if (props.get("entity-broadcast-range-percentage") != null
                && (limits == null || !addRuled(rows, props, ENTITY, limits))) {
            addEntityBroadcast(rows, props);
        }

        int fine = 0;
        int consider = 0;
        int missing = 0;
        for (int i = 0; i < rows.size(); i++) {
            String v = rows.get(i).getAsJsonObject().get("verdict").getAsString();
            if (VERDICT_FINE.equals(v)) {
                fine++;
            } else if (VERDICT_MISSING.equals(v)) {
                missing++;
            } else if (VERDICT_CONSIDER_LOWERING.equals(v) || VERDICT_CONSIDER_RAISING.equals(v)) {
                consider++;
            }
        }

        out.add("properties", rows);
        out.add("summary", summary(fine, consider, missing));
        attachJvm(out, jvmHealth);
        return out;
    }

    private static void addIntKey(
            JsonArray rows,
            ServerPropertiesReader.Result props,
            String key,
            String title,
            int fineLow,
            int fineHigh,
            int raiseBelowInclusive,
            int lowerAbove,
            String recommended,
            String lowerDetail,
            String raiseDetail
    ) {
        String raw = props.get(key);
        JsonObject row = baseRow(key, title, raw, recommended);
        if (raw == null || raw.isBlank()) {
            row.addProperty("verdict", VERDICT_MISSING);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.int_missing", RulebookText.values("title", title)));
            rows.add(row);
            return;
        }
        Integer n = props.getInt(key);
        if (n == null) {
            row.addProperty("verdict", VERDICT_UNKNOWN);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.int_unparsable", RulebookText.values("key", key)));
            rows.add(row);
            return;
        }
        row.addProperty("value_num", n);
        if (n >= fineLow && n <= fineHigh) {
            row.addProperty("verdict", VERDICT_FINE);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.int_fine", RulebookText.values("title", title, "n", String.valueOf(n))));
        } else if (n > lowerAbove) {
            row.addProperty("verdict", VERDICT_CONSIDER_LOWERING);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.int_high", RulebookText.values("n", String.valueOf(n), "low", String.valueOf(fineLow), "high", String.valueOf(fineHigh), "detail", lowerDetail)));
        } else if (n <= raiseBelowInclusive) {
            row.addProperty("verdict", VERDICT_CONSIDER_RAISING);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.int_low", RulebookText.values("n", String.valueOf(n), "detail", raiseDetail)));
        } else {
            // Between raiseBelow and fineLow (e.g. view-distance 4–5), or above fineHigh but not over lowerAbove
            // (e.g. simulation-distance 9 and 10): treat as fine-ish / soft note
            row.addProperty("verdict", VERDICT_FINE);
            row.addProperty("detail", n > fineHigh
                    ? RulebookText.say("text.advice.launch_audit.int_above_band", RulebookText.values("title", title, "n", String.valueOf(n), "low", String.valueOf(fineLow), "high", String.valueOf(fineHigh)))
                    : RulebookText.say("text.advice.launch_audit.int_below_band", RulebookText.values("title", title, "n", String.valueOf(n))));
        }
        rows.add(row);
    }

    private static void addMaxTickTime(JsonArray rows, ServerPropertiesReader.Result props) {
        String key = "max-tick-time";
        String raw = props.get(key);
        JsonObject row = baseRow(key, "Max tick time", raw, "60000 or -1");
        if (raw == null || raw.isBlank()) {
            row.addProperty("verdict", VERDICT_MISSING);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.tick_missing", RulebookText.values()));
            rows.add(row);
            return;
        }
        Integer n = props.getInt(key);
        if (n == null) {
            row.addProperty("verdict", VERDICT_UNKNOWN);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.tick_unparsable", RulebookText.values()));
            rows.add(row);
            return;
        }
        row.addProperty("value_num", n);
        if (n == -1 || n >= 60000) {
            row.addProperty("verdict", VERDICT_FINE);
            row.addProperty("detail", n == -1
                    ? RulebookText.say("text.advice.launch_audit.tick_off", RulebookText.values())
                    : RulebookText.say("text.advice.launch_audit.tick_ok", RulebookText.values("n", String.valueOf(n))));
        } else if (n > 0) {
            row.addProperty("verdict", VERDICT_CONSIDER_RAISING);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.tick_low", RulebookText.values("n", String.valueOf(n))));
        } else {
            row.addProperty("verdict", VERDICT_UNKNOWN);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.tick_odd", RulebookText.values()));
        }
        rows.add(row);
    }

    private static void addCompression(JsonArray rows, ServerPropertiesReader.Result props) {
        String key = "network-compression-threshold";
        String raw = props.get(key);
        JsonObject row = baseRow(key, "Network compression", raw, "256");
        if (raw == null || raw.isBlank()) {
            row.addProperty("verdict", VERDICT_MISSING);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.compression_missing", RulebookText.values()));
            rows.add(row);
            return;
        }
        Integer n = props.getInt(key);
        if (n == null) {
            row.addProperty("verdict", VERDICT_UNKNOWN);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.compression_unparsable", RulebookText.values()));
            rows.add(row);
            return;
        }
        row.addProperty("value_num", n);
        if (n == 0) {
            row.addProperty("verdict", VERDICT_CONSIDER_RAISING);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.compression_off", RulebookText.values()));
        } else if (n == -1) {
            row.addProperty("verdict", VERDICT_FINE);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.compression_disabled", RulebookText.values()));
        } else if (n > 1024) {
            row.addProperty("verdict", VERDICT_CONSIDER_LOWERING);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.compression_high", RulebookText.values("n", String.valueOf(n))));
        } else if (n >= 64 && n <= 512) {
            row.addProperty("verdict", VERDICT_FINE);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.compression_common", RulebookText.values("n", String.valueOf(n))));
        } else {
            row.addProperty("verdict", VERDICT_FINE);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.compression_acceptable", RulebookText.values("n", String.valueOf(n))));
        }
        rows.add(row);
    }

    private static void addSyncChunkWrites(JsonArray rows, ServerPropertiesReader.Result props) {
        String key = "sync-chunk-writes";
        String raw = props.get(key);
        JsonObject row = baseRow(key, "Sync chunk writes", raw, "true");
        if (raw == null || raw.isBlank()) {
            row.addProperty("verdict", VERDICT_MISSING);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.sync_missing", RulebookText.values()));
            rows.add(row);
            return;
        }
        Boolean b = props.getBoolean(key);
        if (b == null) {
            row.addProperty("verdict", VERDICT_UNKNOWN);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.sync_unparsable", RulebookText.values()));
            rows.add(row);
            return;
        }
        if (b) {
            row.addProperty("verdict", VERDICT_FINE);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.sync_on", RulebookText.values()));
        } else {
            row.addProperty("verdict", VERDICT_FINE);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.sync_off", RulebookText.values()));
        }
        rows.add(row);
    }

    private static void addEntityBroadcast(JsonArray rows, ServerPropertiesReader.Result props) {
        String key = "entity-broadcast-range-percentage";
        String raw = props.get(key);
        JsonObject row = baseRow(key, "Entity broadcast range", raw, "100");
        Integer n = props.getInt(key);
        if (n == null) {
            row.addProperty("verdict", VERDICT_UNKNOWN);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.entity_unparsable", RulebookText.values()));
            rows.add(row);
            return;
        }
        row.addProperty("value_num", n);
        if (n > 100) {
            row.addProperty("verdict", VERDICT_CONSIDER_LOWERING);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.entity_high", RulebookText.values("n", String.valueOf(n))));
        } else if (n >= 50) {
            row.addProperty("verdict", VERDICT_FINE);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.entity_common", RulebookText.values("n", String.valueOf(n))));
        } else {
            row.addProperty("verdict", VERDICT_FINE);
            row.addProperty("detail", RulebookText.say("text.advice.launch_audit.entity_low", RulebookText.values("n", String.valueOf(n))));
        }
        rows.add(row);
    }

    // ---- the startup-audit rows, decided by advice.properties.* rules -------------------------------

    /** The advice family of the startup-audit rows. The settings-advice rows use their own. */
    static final String FAMILY = "properties.audit";

    /** One audited key: what its row is called, and where its bands live in the limit file. */
    private record Spec(String key, String title, String recommended, boolean yesNo, String limits) {
    }

    private static final Spec VIEW = new Spec("view-distance", "View distance", "6–10", false, "view_distance");
    private static final Spec SIM = new Spec("simulation-distance", "Simulation distance", "4–8", false,
            "simulation_distance");
    private static final Spec TICK = new Spec("max-tick-time", "Max tick time", "60000 or -1", false, "max_tick_time");
    private static final Spec COMPRESSION = new Spec("network-compression-threshold", "Network compression", "256",
            false, "compression");
    private static final Spec SYNC = new Spec("sync-chunk-writes", "Sync chunk writes", "true", true, null);
    private static final Spec ENTITY = new Spec("entity-broadcast-range-percentage", "Entity broadcast range", "100",
            false, "entity_broadcast");

    private static final String BRANCH_UNPARSABLE = "unparsable";
    private static final String BRANCH_ODD = "odd";
    private static final String BRANCH_IN_BAND = "in_band";
    private static final String BRANCH_BELOW_BAND = "below_band";
    private static final String BRANCH_ABOVE_BAND = "above_band";
    private static final String BRANCH_DISABLED = "disabled";
    private static final String BRANCH_OTHER = "other";
    private static final String BRANCH_HIGH = "high";
    private static final String BRANCH_LOW = "low";

    /** The facts {@link #rowBag} puts in the advice bag. A test checks this list against the bags. */
    public static Set<String> factNames() {
        return Set.of("properties.row.key", "properties.row.blank", "properties.row.parse_ok",
                "properties.row.value_num", "properties.row.value_bool");
    }

    private static Spec specOf(String key) {
        for (Spec s : new Spec[]{VIEW, SIM, TICK, COMPRESSION, SYNC, ENTITY}) {
            if (s.key.equals(key)) {
                return s;
            }
        }
        throw new IllegalArgumentException("not an audited key: " + key);
    }

    /** The bag the rules read for one row: its key, whether it is blank, and the number or yes/no it holds. */
    static Facts rowBag(ServerPropertiesReader.Result props, String key) {
        return rowBag(props, specOf(key));
    }

    private static Facts rowBag(ServerPropertiesReader.Result props, Spec s) {
        String raw = props.get(s.key);
        boolean blank = raw == null || raw.isBlank();
        Integer n = !blank && !s.yesNo ? props.getInt(s.key) : null;
        Boolean b = !blank && s.yesNo ? props.getBoolean(s.key) : null;
        Facts.Builder bag = Facts.builder(FactCatalogue.builtin())
                .put("properties.row.key", s.key)
                .put("properties.row.blank", blank)
                .put("properties.row.parse_ok", n != null || b != null);
        if (n != null) {
            AdviceBags.putFinite(bag, "properties.row.value_num", n);
        }
        if (b != null) {
            bag.put("properties.row.value_bool", b);
        }
        return bag.build();
    }

    /** What the rules decide for one row. A fallback decision means the frozen code builds that row. */
    static AdviceDecision decision(ServerPropertiesReader.Result props, String key, LimitResolver limits) {
        return AdviceRules.decide(FAMILY, rowBag(props, key), AdviceFallback.nothing(), limits);
    }

    private static boolean addRuled(JsonArray rows, ServerPropertiesReader.Result props, Spec s,
                                    LimitResolver limits) {
        AdviceDecision d = AdviceRules.decide(FAMILY, rowBag(props, s), AdviceFallback.nothing(), limits);
        JsonObject row = ruledRow(props, s, d, limits);
        if (row == null) {
            return false;
        }
        rows.add(row);
        return true;
    }

    /**
     * The row for a rule answer, or null when the answer cannot be used: no rule answered, the verdict and branch
     * words are not a pair this key knows, or the answer needs a value the file does not hold.
     */
    private static JsonObject ruledRow(ServerPropertiesReader.Result props, Spec s, AdviceDecision d,
                                       LimitResolver limits) {
        if (d.fromFallback()) {
            return null;
        }
        String raw = props.get(s.key);
        boolean blank = raw == null || raw.isBlank();
        Integer n = !blank && !s.yesNo ? props.getInt(s.key) : null;
        Boolean b = !blank && s.yesNo ? props.getBoolean(s.key) : null;
        boolean parsed = n != null || b != null;
        String branch = d.data().get("branch") instanceof String w ? w : "";
        String detail = sentence(s, d.verdict(), branch, blank, parsed, n, limits);
        if (detail == null) {
            return null;
        }
        JsonObject row = baseRow(s.key, s.title, raw, s.recommended);
        if (n != null) {
            row.addProperty("value_num", n);
        }
        row.addProperty("verdict", d.verdict());
        row.addProperty("detail", detail);
        return row;
    }

    private static String sentence(Spec s, String verdict, String branch, boolean blank, boolean parsed, Integer n,
                                   LimitResolver limits) {
        String at = "text.advice.launch_audit.";
        String num = String.valueOf(n);
        if (VERDICT_MISSING.equals(verdict)) {
            if (!blank) {
                return null;
            }
            if (s == VIEW || s == SIM) {
                return RulebookText.say(at + "int_missing", RulebookText.values("title", s.title));
            }
            return s == ENTITY ? null : RulebookText.say(at + shortName(s) + "_missing", RulebookText.values());
        }
        if (VERDICT_UNKNOWN.equals(verdict)) {
            if (BRANCH_UNPARSABLE.equals(branch) && !parsed) {
                return s == VIEW || s == SIM
                        ? RulebookText.say(at + "int_unparsable", RulebookText.values("key", s.key))
                        : RulebookText.say(at + shortName(s) + "_unparsable", RulebookText.values());
            }
            return BRANCH_ODD.equals(branch) && s == TICK && parsed
                    ? RulebookText.say(at + "tick_odd", RulebookText.values()) : null;
        }
        if (!parsed) {
            return null;
        }
        boolean fine = VERDICT_FINE.equals(verdict);
        boolean lowering = VERDICT_CONSIDER_LOWERING.equals(verdict) && BRANCH_HIGH.equals(branch);
        boolean raising = VERDICT_CONSIDER_RAISING.equals(verdict) && BRANCH_LOW.equals(branch);
        if (!fine && !lowering && !raising) {
            return null;
        }
        if (s == VIEW || s == SIM) {
            String low = limitText(limits, s, "fine_min");
            String high = limitText(limits, s, "fine_max");
            String view = s == VIEW ? "view" : "sim";
            if (fine && BRANCH_IN_BAND.equals(branch)) {
                return RulebookText.say(at + "int_fine", RulebookText.values("title", s.title, "n", num));
            }
            if (fine && BRANCH_BELOW_BAND.equals(branch)) {
                return RulebookText.say(at + "int_below_band", RulebookText.values("title", s.title, "n", num));
            }
            if (fine && BRANCH_ABOVE_BAND.equals(branch)) {
                return RulebookText.say(at + "int_above_band",
                        RulebookText.values("title", s.title, "n", num, "low", low, "high", high));
            }
            if (lowering) {
                return RulebookText.say(at + "int_high", RulebookText.values("n", num, "low", low, "high", high,
                        "detail", RulebookText.say(at + view + "_lower_detail", RulebookText.values())));
            }
            return raising ? RulebookText.say(at + "int_low", RulebookText.values("n", num,
                    "detail", RulebookText.say(at + view + "_raise_detail", RulebookText.values()))) : null;
        }
        if (s == TICK) {
            if (fine && BRANCH_DISABLED.equals(branch)) {
                return RulebookText.say(at + "tick_off", RulebookText.values());
            }
            if (fine && BRANCH_IN_BAND.equals(branch)) {
                return RulebookText.say(at + "tick_ok", RulebookText.values("n", num));
            }
            return raising ? RulebookText.say(at + "tick_low", RulebookText.values("n", num)) : null;
        }
        if (s == COMPRESSION) {
            if (raising) {
                return RulebookText.say(at + "compression_off", RulebookText.values());
            }
            if (lowering) {
                return RulebookText.say(at + "compression_high", RulebookText.values("n", num));
            }
            if (fine && "-1".equals(num)) {
                return RulebookText.say(at + "compression_disabled", RulebookText.values());
            }
            if (fine && BRANCH_IN_BAND.equals(branch)) {
                return RulebookText.say(at + "compression_common", RulebookText.values("n", num));
            }
            return fine && BRANCH_OTHER.equals(branch)
                    ? RulebookText.say(at + "compression_acceptable", RulebookText.values("n", num)) : null;
        }
        if (s == SYNC) {
            if (!fine) {
                return null;
            }
            return BRANCH_IN_BAND.equals(branch) ? RulebookText.say(at + "sync_on", RulebookText.values())
                    : BRANCH_OTHER.equals(branch) ? RulebookText.say(at + "sync_off", RulebookText.values()) : null;
        }
        if (lowering) {
            return RulebookText.say(at + "entity_high", RulebookText.values("n", num));
        }
        if (fine && BRANCH_IN_BAND.equals(branch)) {
            return RulebookText.say(at + "entity_common", RulebookText.values("n", num));
        }
        return fine && BRANCH_OTHER.equals(branch)
                ? RulebookText.say(at + "entity_low", RulebookText.values("n", num)) : null;
    }

    private static String shortName(Spec s) {
        return s == TICK ? "tick" : s == COMPRESSION ? "compression" : s == SYNC ? "sync" : "entity";
    }

    /** A band edge from the limits, as the whole number it was before it became a limit. */
    private static String limitText(LimitResolver limits, Spec s, String edge) {
        double v = limits.value("limit.properties." + s.limits + "." + edge);
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private static JsonObject baseRow(String key, String title, String raw, String recommended) {
        JsonObject row = new JsonObject();
        row.addProperty("key", key);
        row.addProperty("title", title);
        if (raw != null) {
            row.addProperty("value", raw);
        }
        if (recommended != null && !recommended.isBlank()) {
            row.addProperty("recommended", recommended);
        }
        row.addProperty("tab_link", "startup");
        return row;
    }

    private static JsonObject summary(int fine, int consider, int missing) {
        JsonObject s = new JsonObject();
        s.addProperty("fine", fine);
        s.addProperty("consider", consider);
        s.addProperty("missing", missing);
        return s;
    }

    private static void attachJvm(JsonObject out, JsonObject jvmHealth) {
        JsonObject jvm = new JsonObject();
        jvm.addProperty("tab_link", "insights");
        JsonObject params = new JsonObject();
        params.addProperty("view", "configs");
        jvm.add("tab_params", params);
        if (jvmHealth != null) {
            if (jvmHealth.has("flags_profile") && !jvmHealth.get("flags_profile").isJsonNull()) {
                jvm.addProperty("flags_profile", jvmHealth.get("flags_profile").getAsString());
            }
            if (jvmHealth.has("advice") && !jvmHealth.get("advice").isJsonNull()) {
                jvm.addProperty("advice", jvmHealth.get("advice").getAsString());
            }
            if (jvmHealth.has("verdict") && !jvmHealth.get("verdict").isJsonNull()) {
                jvm.addProperty("verdict", jvmHealth.get("verdict").getAsString());
            }
            if (jvmHealth.has("java_major") && !jvmHealth.get("java_major").isJsonNull()) {
                jvm.addProperty("java_major", jvmHealth.get("java_major").getAsInt());
            }
        } else {
            jvm.addProperty("advice", RulebookText.say("text.advice.launch_audit.jvm_load_advice", RulebookText.values()));
        }
        out.add("jvm", jvm);
    }
}
