package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The crash words the Desk used to build in {@code fix-plan.ts}: the row title, the one-line fix headline,
 * the fix steps and the confidence label. A line-for-line port of {@code humanFailureLabel},
 * {@code formatConfidenceLabel} and {@code buildFixPlan(row, null)} (no mod catalogue rows). Every sentence
 * is read from {@code rulebook/text/crash.yaml}; this class holds the order of the choices, not the words.
 */
public final class CrashFixWords {

    static final Pattern REVIEW = Pattern.compile("mark reviewed|acknowledge", Pattern.CASE_INSENSITIVE);
    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");
    private static final Pattern NUMERIC = Pattern.compile("^\\d+(\\.\\d+)?%?$");
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?])[\t\n\u000B\f\r \u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000\ufeff]+");
    private static final Pattern ALIGN_WITH = Pattern.compile("\\balign .+ with\\b");
    private static final Pattern CREATE_VER = Pattern.compile("\\bcreate\\s+\\d+(\\.\\w+)?\\b");
    private static final Pattern FROM_TO = Pattern.compile("\\d+\\.\\d+.*→|\\bfrom\\s+\\d");
    private static final Pattern SOFT_FROM_TO = Pattern.compile("^update (.+?) from [\\w.]+ to [\\w.]+");
    private static final Pattern SOFT_TO = Pattern.compile("^update (.+?) to [\\w.]+");
    private static final Pattern SOFT_ARROW = Pattern.compile("^update (.+?) \\d[\\w.]* \\d[\\w.]*");
    private static final Pattern VAGUE_MATCHING = Pattern.compile("\\bmatching\\b");
    private static final Pattern VAGUE_BUILD_MATCHING = Pattern.compile("\\bbuild matching\\b");
    private static final Pattern VAGUE_UPDATE_BOTH = Pattern.compile("\\bupdate both\\b");
    private static final Pattern SOFT_ALSO = Pattern.compile("^(?:also consider updating|then update) (.+?) from ");

    private CrashFixWords() {}

    // ------------------------------------------------------------------ public API

    /** The row title, as {@code humanFailureLabel} words it. */
    public static String title(JsonObject row) {
        String ruleWords = ruleWords(row, "title");
        if (ruleWords != null) {
            return ruleWords;
        }
        String kind = truthyText(row, "failure_kind");
        if (kind == null) {
            kind = truthyText(row, "category");
        }
        JsonObject details = objectOf(row, "details");
        String ek = trimmed(details, "external_kill_subtype");
        if (ek == null) {
            ek = trimmed(row, "subtype");
        }
        if ("mod_client_on_server".equals(kind) && clientOnlyModsJoined(row) != null) {
            return RulebookText.say("text.crash.title.client_only_mods",
                    RulebookText.values("mods", clientOnlyModsJoined(row)));
        }
        if ("mod_load_dependency".equals(kind) && clientOnlyFlag(row) != null
                && trimmed(row, "primary_mod_id") != null) {
            String many = clientOnlyModsJoined(row);
            if (many != null) {
                return RulebookText.say("text.crash.title.client_only_mods", RulebookText.values("mods", many));
            }
            return RulebookText.say("text.crash.title.client_only_mod", mv(trimmed(row, "primary_mod_id")));
        }
        return label(kind == null ? "" : kind, trimmed(row, "stall_mod_id"), trimmed(row, "primary_mod_id"),
                trimmed(row, "create_issue"), ek);
    }

    /** The one-line fix headline, as {@code buildFixPlan(row, null).headline} words it. */
    public static String fixHeadline(JsonObject row) {
        return headline(row).text();
    }

    /** The fix steps, as {@code buildFixPlan(row, null).steps} lists them. */
    public static List<String> fixSteps(JsonObject row) {
        Ctx c = new Ctx(row);
        List<String> steps = new ArrayList<>();
        if (c.modFix != null && !c.clientOnly) {
            pushUnique(steps, truthyText(c.modFix.get("action_detail")), true);
            pushUnique(steps, truthyText(c.modFix.get("fix")), true);
            pushUnique(steps, truthyText(c.modFix.get("install_hint")), false);
        }
        JsonElement hints = row.get("fix_hints");
        if (hints != null && hints.isJsonArray()) {
            for (JsonElement h : hints.getAsJsonArray()) {
                pushUnique(steps, truthyText(h), true);
            }
        }
        if (steps.isEmpty()) {
            pushUnique(steps, truthyText(row.get("likely_cause")), false);
        }
        backupFirst(steps);
        int cap = stepCap(c, steps);
        List<String> capped = new ArrayList<>(steps.subList(0, Math.min(cap, steps.size())));
        boolean hasReview = capped.stream().anyMatch(x -> REVIEW.matcher(x).find());
        String markReviewed = RulebookText.say("text.crash.step.mark_reviewed", RulebookText.values());
        if (!hasReview && capped.size() < cap) {
            capped.add(markReviewed);
        } else if (!hasReview && capped.size() == cap) {
            capped.set(cap - 1, markReviewed);
        }
        return applyConcreteVersionSteps(capped, c, markReviewed, cap);
    }

    /** How many steps a crash shows. A list of missing dependencies shows them all: each one is needed to boot. */
    static int stepCap(Ctx c, List<String> steps) {
        String backup = normalizeStep(RulebookText.say("text.crash.hint.backup_first", RulebookText.values()));
        return c.failureKind.equals("mod_load_dependency") && !steps.isEmpty() && steps.get(0).equals(backup)
                ? Math.max(5, steps.size() + 2) : 5;
    }

    /** Moves the backup step to the front, so it comes before every step that changes a file. */
    static void backupFirst(List<String> steps) {
        String backup = normalizeStep(RulebookText.say("text.crash.hint.backup_first", RulebookText.values()));
        if (steps.remove(backup)) {
            steps.add(0, backup);
        }
    }

    /** High, Medium, Low, or null. Never a percentage. */
    public static String confidenceLabel(JsonElement confidence) {
        if (confidence == null || confidence.isJsonNull() || !confidence.isJsonPrimitive()) {
            return null;
        }
        if (confidence.getAsJsonPrimitive().isString()) {
            String raw = confidence.getAsString();
            if (raw.isEmpty()) {
                return null;
            }
            String s = jsTrim(raw).toLowerCase(Locale.ROOT);
            switch (s) {
                case "high": return RulebookText.say("text.crash.confidence.high", RulebookText.values());
                case "medium": return RulebookText.say("text.crash.confidence.medium", RulebookText.values());
                case "low": return RulebookText.say("text.crash.confidence.low", RulebookText.values());
                default: break;
            }
            if (NUMERIC.matcher(s).find()) {
                return null;
            }
            if (s.equals("hi")) {
                return RulebookText.say("text.crash.confidence.high", RulebookText.values());
            }
            if (s.equals("med")) {
                return RulebookText.say("text.crash.confidence.medium", RulebookText.values());
            }
            return null;
        }
        if (confidence.getAsJsonPrimitive().isNumber()) {
            double n = confidence.getAsDouble();
            if (Double.isNaN(n) || Double.isInfinite(n)) {
                return null;
            }
            double v = n <= 1 ? n : n / 100;
            if (v >= 0.75) {
                return RulebookText.say("text.crash.confidence.high", RulebookText.values());
            }
            if (v >= 0.4) {
                return RulebookText.say("text.crash.confidence.medium", RulebookText.values());
            }
            if (v > 0) {
                return RulebookText.say("text.crash.confidence.low", RulebookText.values());
            }
        }
        return null;
    }

    /**
     * Ops-cache rows keep the plain sentence but not {@code create_issue}, which the facts rows carry. Set it
     * from the same sentence the fix headline already reads, so the title and headline name the same problem.
     */
    public static void carryCreateIssue(JsonObject row) {
        if (row.has("create_issue") && !row.get("create_issue").isJsonNull()) {
            return;
        }
        JsonElement primary = row.get("primary_mod_id");
        JsonElement plain = row.get("plain_english");
        if (primary != null && primary.isJsonPrimitive() && "create".equals(primary.getAsString().trim())
                && plain != null && plain.isJsonPrimitive()
                && plain.getAsString().toLowerCase(java.util.Locale.ROOT).contains("contraption")) {
            row.addProperty("create_issue", "contraption_collision");
        }
    }

    /**
     * Adds {@code title}, {@code fix_headline}, {@code fix_headline_first}, {@code fix_steps} and, when there is
     * one, {@code confidence_label}. Changes no other field.
     */
    public static void fill(JsonObject row) {
        Headline h = headline(row);
        row.addProperty("title", title(row));
        // A client-only mod on the server: the label names that mod, not the loader's generic "loading failures" line.
        if ("mod_load_dependency".equals(truthyText(row, "failure_kind")) && clientOnlyFlag(row) != null
                && trimmed(row, "primary_mod_id") != null) {
            row.addProperty("display_label", row.get("title").getAsString());
        }
        row.addProperty("fix_headline", h.text());
        row.addProperty("fix_headline_first", h.first());
        JsonArray steps = new JsonArray();
        for (String s : fixSteps(row)) {
            steps.add(s);
        }
        row.add("fix_steps", steps);
        String conf = confidenceLabel(row.get("confidence"));
        if (conf != null) {
            row.addProperty("confidence_label", conf);
        } else {
            row.remove("confidence_label");
        }
    }

    // ------------------------------------------------------------------ title

    private static String label(String rawKind, String stallIn, String primaryIn, String createIssueIn, String ekIn) {
        String kind = rawKind.toLowerCase(Locale.ROOT);
        String stall = blankToNull(stallIn);
        String primary = blankToNull(primaryIn);
        String createIssue = blankToNull(createIssueIn);
        String ek = ekIn == null ? "" : jsTrim(ekIn.toLowerCase(Locale.ROOT));

        if (kind.equals("watchdog_pregen")) {
            return stall != null
                    ? RulebookText.say("text.crash.title.watchdog_pregen_mod", mv(stall))
                    : RulebookText.say("text.crash.title.watchdog_pregen", RulebookText.values());
        }
        if (kind.equals("watchdog") || kind.equals("watchdog_followup")) {
            return RulebookText.say("text.crash.title.watchdog", RulebookText.values());
        }
        if (kind.equals("external_kill")) {
            return ek.equals("oom") ? RulebookText.say("text.crash.title.external_kill_oom", RulebookText.values()) : RulebookText.say("text.crash.title.external_kill", RulebookText.values());
        }
        if (kind.equals("mod_runtime")) {
            if ("create".equals(primary) && "contraption_collision".equals(createIssue)) {
                return RulebookText.say("text.crash.title.create_contraption", RulebookText.values());
            }
            if ("create".equals(primary)) {
                return RulebookText.say("text.crash.title.create_runtime", RulebookText.values());
            }
            return primary != null ? RulebookText.say("text.crash.title.mod_runtime_mod", mv(primary)) : RulebookText.say("text.crash.narrator.cause_mod_crash", RulebookText.values());
        }
        switch (kind) {
            case "mod_load_mixin":
                return primary != null ? RulebookText.say("text.crash.title.mixin_load_mod", mv(primary)) : RulebookText.say("text.crash.title.mixin_load", RulebookText.values());
            case "mod_load_mixin_conflict":
                return primary != null ? RulebookText.say("text.crash.title.mixin_conflict_mod", mv(primary)) : RulebookText.say("text.crash.title.mixin_conflict", RulebookText.values());
            case "mod_load_duplicate":
                return RulebookText.say("text.crash.title.duplicate_mods", RulebookText.values());
            case "mod_load_config":
                return primary != null ? RulebookText.say("text.crash.title.config_mod", mv(primary)) : RulebookText.say("text.crash.title.config", RulebookText.values());
            case "mod_load_asset":
                return primary != null ? RulebookText.say("text.crash.title.asset_mod", mv(primary)) : RulebookText.say("text.crash.title.asset", RulebookText.values());
            case "mod_client_on_server":
                return primary != null ? RulebookText.say("text.crash.client_on_server.title_mod", mv(primary)) : RulebookText.say("text.crash.client_on_server.title", RulebookText.values());
            case "mod_load_dependency":
                return primary != null ? RulebookText.say("text.crash.title.dependency_mod", mv(primary)) : RulebookText.say("text.crash.title.dependency", RulebookText.values());
            case "mod_load_worldgen":
                return RulebookText.say("text.crash.title.worldgen", RulebookText.values());
            case "mod_load_compat":
                return primary != null ? RulebookText.say("text.crash.title.compat_mod", mv(primary)) : RulebookText.say("text.crash.title.compat", RulebookText.values());
            case "mod_load_ecosystem":
                return primary != null ? RulebookText.say("text.crash.title.ecosystem_mod", mv(primary)) : RulebookText.say("text.crash.title.ecosystem", RulebookText.values());
            case "mod_load_script":
                return primary != null ? RulebookText.say("text.crash.title.script_mod", mv(primary)) : RulebookText.say("text.crash.title.script", RulebookText.values());
            case "platform_mismatch":
                return RulebookText.say("text.crash.title.platform_mismatch", RulebookText.values());
            case "env_lock":
                return RulebookText.say("text.crash.title.env_lock", RulebookText.values());
            case "mod_load":
            case "mod_load_failed":
            case "loader":
                return primary != null ? RulebookText.say("text.crash.title.mod_load_mod", mv(primary)) : RulebookText.say("text.crash.narrator.cause_mod_load", RulebookText.values());
            case "world_nbt_corrupt":
                return RulebookText.say("text.crash.narrator.cause_world_data_corrupt", RulebookText.values());
            default:
                break;
        }
        if (kind.equals("host_resource") || kind.startsWith("host")) {
            return RulebookText.say("text.crash.title.host", RulebookText.values());
        }
        // An unclassified crash reads as the plain "Crash", not the placeholder word "unknown" (RC A6).
        if (!kind.isEmpty() && !kind.equals("unknown")) {
            return kind.replace('_', ' ');
        }
        return RulebookText.say("text.crash.title.crash", RulebookText.values());
    }

    // ------------------------------------------------------------------ headline

    record Headline(String text, boolean first) {}

    /**
     * The winning rule's own words for this row, from {@code text.crash.rule.<rule id>.title} or {@code .headline}.
     * A hyphen in the rule id is an underscore in the text id, since text ids hold no hyphens.
     * Null when the row has no rule id or that rule has no words of its own, so the kind words stand.
     */
    // text-ids: text.crash.rule.crash.world.nbt_too_big.title, text.crash.rule.crash.world.nbt_too_big.headline
    // text-ids: text.crash.rule.crash.host.disk_full.title, text.crash.rule.crash.host.disk_full.headline
    // text-ids: text.crash.rule.crash.host.open_files.title, text.crash.rule.crash.host.open_files.headline
    // text-ids: text.crash.rule.crash.host.file_access.title, text.crash.rule.crash.host.file_access.headline
    // text-ids: text.crash.rule.crash.host.native_library_sable.title, text.crash.rule.crash.host.native_library_sable.headline
    // text-ids: text.crash.rule.crash.mod.quark_double_namespace.title, text.crash.rule.crash.mod.quark_double_namespace.headline
    // text-ids: text.crash.rule.crash.mod.mekanism_cap_cache.title, text.crash.rule.crash.mod.mekanism_cap_cache.headline
    // text-ids: text.crash.rule.crash.mod.intdyn_unbound.title, text.crash.rule.crash.mod.intdyn_unbound.headline
    // text-ids: text.crash.rule.crash.mod.duplicate_registry_key.title, text.crash.rule.crash.mod.duplicate_registry_key.headline
    // text-ids: text.crash.rule.crash.mod.kotlin_missing_library.title, text.crash.rule.crash.mod.kotlin_missing_library.headline
    // text-ids: text.crash.rule.crash.client.manual_debug.title, text.crash.rule.crash.client.manual_debug.headline
    private static String ruleWords(JsonObject row, String part) {
        String ruleId = truthyText(row, "rule_id");
        if (ruleId == null) {
            return null;
        }
        String id = "text.crash.rule." + ruleId.replace('-', '_') + "." + part;
        return RulebookText.template(id) == null ? null : RulebookText.say(id, RulebookText.values());
    }

    private static Headline headline(JsonObject row) {
        String ruleHeadline = ruleWords(row, "headline");
        if (ruleHeadline != null) {
            return new Headline(capHeadline(ruleHeadline), false);
        }
        Ctx c = new Ctx(row);
        String kind = c.failureKind;
        String plain = truthyText(row, "plain_english");
        String headline = plain;
        boolean first = false;

        // A mixin conflict with a known target version: the version headline wins.
        if (c.isMixinConflict && c.modId != null && c.compatVer != null) {
            headline = RulebookText.say("text.crash.headline.update_to_version", mv(mod(c.modId), c.compatVer));
        }

        // A client-only mod on the server: remove it. This wins over the plain sentence and any Modrinth update advice.
        if (c.clientOnly && clientOnlyModsJoined(row) != null) {
            return new Headline(RulebookText.say("text.crash.headline.client_only_mods",
                    RulebookText.values("mods", clientOnlyModsJoined(row))), true);
        }
        if (c.clientOnly && c.modId != null) {
            return new Headline(RulebookText.say("text.crash.headline.client_only_mod", mv(mod(c.modId))), true);
        }

        if (headline == null || headline.length() > 140) {
            String createIssue = truthyText(row, "create_issue");
            String action = c.modFix == null ? null : stringOf(c.modFix.get("action"));
            if (kind.equals("watchdog_pregen") || (kind.equals("watchdog") && c.stall != null)) {
                headline = c.stall != null
                        ? RulebookText.say("text.crash.headline.pause_pregen_mod", mv(c.stall))
                        : RulebookText.say("text.crash.headline.pause_pregen_map_render", RulebookText.values());
                first = true;
            } else if (kind.equals("watchdog") || kind.equals("watchdog_followup")) {
                headline = RulebookText.say("text.crash.headline.watchdog_read_dump", RulebookText.values());
                first = true;
            } else if ("contraption_collision".equals(stringOf(row.get("create_issue")))
                    || ("create".equals(c.modId) && plain != null && plain.toLowerCase(Locale.ROOT).contains("contraption"))) {
                headline = RulebookText.say("text.crash.headline.create_contraption", RulebookText.values());
                first = true;
            } else if (kind.equals("mod_runtime") && "create".equals(c.modId)) {
                headline = RulebookText.say("text.crash.headline.create_runtime", RulebookText.values());
                first = true;
            } else if ("update".equals(action) || "pair_update".equals(action)) {
                headline = c.compatVer != null
                        ? RulebookText.say("text.crash.headline.update_to_version", mv(mod(c.modId), c.compatVer))
                        : RulebookText.say("text.crash.headline.update_generic", mv(mod(c.modId)));
            } else if ("install".equals(action)) {
                headline = RulebookText.say("text.crash.headline.install_missing_dependency", mv(mod(c.modId)));
            } else if ("remove".equals(action)) {
                headline = RulebookText.say("text.crash.headline.remove_or_replace", mv(mod(c.modId)));
            } else if (kind.equals("world_nbt_corrupt")) {
                headline = RulebookText.say("text.crash.headline.world_nbt", RulebookText.values());
            } else if (kind.equals("mod_load_mixin") || kind.equals("mod_load_mixin_conflict")) {
                headline = c.modId != null
                        ? RulebookText.say("text.crash.headline.mixin_update_or_remove", mv(mod(c.modId)))
                        : RulebookText.say("text.crash.headline.mixin_resolve", RulebookText.values());
            } else if (kind.equals("mod_load_duplicate")) {
                headline = RulebookText.say("text.crash.headline.duplicate_mods", RulebookText.values());
            } else if (kind.equals("mod_load_config")) {
                headline = c.modId != null
                        ? RulebookText.say("text.crash.headline.config_mod", mv(mod(c.modId)))
                        : RulebookText.say("text.crash.headline.config", RulebookText.values());
            } else if (kind.equals("mod_load_asset")) {
                headline = RulebookText.say("text.crash.headline.asset", RulebookText.values());
            } else if (kind.equals("mod_load_dependency")) {
                headline = c.modId != null
                        ? RulebookText.say("text.crash.headline.dependency_mod", mv(mod(c.modId)))
                        : RulebookText.say("text.crash.headline.dependency", RulebookText.values());
            } else if (kind.equals("mod_client_on_server")) {
                headline = clientOnlyModsJoined(row) != null
                        ? RulebookText.say("text.crash.headline.client_only_mods",
                                RulebookText.values("mods", clientOnlyModsJoined(row)))
                        : c.modId != null
                        ? RulebookText.say("text.crash.client_on_server.headline_mod", mv(mod(c.modId)))
                        : RulebookText.say("text.crash.client_on_server.headline", RulebookText.values());
            } else if (kind.equals("mod_load_worldgen")) {
                headline = RulebookText.say("text.crash.headline.worldgen", RulebookText.values());
            } else if (kind.equals("mod_load_compat")) {
                headline = c.modId != null
                        ? RulebookText.say("text.crash.headline.compat_mod", mv(mod(c.modId)))
                        : RulebookText.say("text.crash.headline.compat", RulebookText.values());
            } else if (kind.equals("mod_load_script")) {
                headline = RulebookText.say("text.crash.headline.script", RulebookText.values());
            } else if (kind.equals("mod_load_ecosystem")) {
                headline = RulebookText.say("text.crash.headline.ecosystem", RulebookText.values());
            } else if (kind.equals("platform_mismatch")) {
                headline = RulebookText.say("text.crash.headline.platform_mismatch", RulebookText.values());
            } else if (kind.equals("env_lock")) {
                headline = RulebookText.say("text.crash.headline.env_lock", RulebookText.values());
            } else if (kind.equals("external_kill")) {
                JsonObject details = objectOf(row, "details");
                String sub = truthyText(details, "external_kill_subtype");
                if (sub == null) {
                    sub = truthyText(row, "subtype");
                }
                String ek = sub == null ? "" : sub.toLowerCase(Locale.ROOT);
                headline = ek.equals("oom")
                        ? RulebookText.say("text.crash.headline.external_kill_oom", RulebookText.values())
                        : RulebookText.say("text.crash.headline.external_kill", RulebookText.values());
            } else if (kind.equals("host_resource")) {
                headline = RulebookText.say("text.crash.headline.host_resource", RulebookText.values());
            } else if (kind.equals("mod_runtime") && c.modId != null) {
                headline = RulebookText.say("text.crash.headline.mod_runtime_mod", mv(mod(c.modId)));
            } else {
                headline = label(kind, c.stall, c.primary, truthyText(row, "create_issue"), null);
            }
        }
        return new Headline(capHeadline(headline), first);
    }

    /** First sentence only, trimmed, at most 160 characters. */
    static String capHeadline(String text) {
        String[] parts = SENTENCE_END.split(text, 2);
        String out = jsTrim(parts[0]);
        if (out.length() > 160) {
            out = out.substring(0, 157) + "…";
        }
        return out;
    }

    // ------------------------------------------------------------------ steps

    private static List<String> applyConcreteVersionSteps(List<String> steps, Ctx c, String markReviewed, int cap) {
        boolean isMixin = c.failureKind.equals("mod_load_mixin") || c.failureKind.equals("mod_load_mixin_conflict");
        if (!isMixin && c.compatVer == null) {
            return steps;
        }
        List<String> next = new ArrayList<>();
        for (String s : steps) {
            if (!isVagueVersionHint(s)) {
                next.add(s);
            }
        }
        next = collapseDuplicateUpdateSteps(next);
        // No catalogue rows here, so no installed version: only the "to <target>" step can apply.
        if (c.modId != null && c.compatVer != null) {
            String softKey = "update:" + stepKey(displayText(c.modId));
            next.removeIf(s -> softKey.equals(updateStepSoftKey(s)));
            pushUnique(next, RulebookText.say("text.crash.step.update_to_version", mv(mod(c.modId), c.compatVer)), true);
        }
        next = collapseDuplicateUpdateSteps(next);

        List<String> review = new ArrayList<>();
        List<String> body = new ArrayList<>();
        for (String s : next) {
            if (REVIEW.matcher(s).find()) {
                review.add(s);
            } else {
                body.add(s);
            }
        }
        List<String> out = new ArrayList<>(body.subList(0, Math.min(cap - 1, body.size())));
        out.add(review.isEmpty() ? markReviewed : review.get(review.size() - 1));
        return new ArrayList<>(out.subList(0, Math.min(cap, out.size())));
    }

    static String normalizeStep(String text) {
        if (text == null) {
            return null;
        }
        String s = jsTrim(text);
        if (s.isEmpty()) {
            return null;
        }
        if (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    static String stepKey(String s) {
        return NON_ALNUM.matcher(s == null ? "" : s.toLowerCase(Locale.ROOT)).replaceAll(" ");
    }

    static boolean isVague(String s) {
        String k = stepKey(s);
        return k.startsWith("check for heavy")
                || k.contains("usually lag")
                || k.equals("check latest log")
                || k.contains("look for chunk loaders");
    }

    static void pushUnique(List<String> steps, String text, boolean preferImperative) {
        String n = normalizeStep(text);
        if (n == null) {
            return;
        }
        String key = stepKey(n);
        int idx = -1;
        for (int i = 0; i < steps.size(); i++) {
            String sk = stepKey(steps.get(i));
            if (sk.equals(key) || sk.contains(key) || key.contains(sk)) {
                idx = i;
                break;
            }
        }
        if (idx >= 0) {
            if (preferImperative && isVague(steps.get(idx)) && !isVague(n)) {
                steps.set(idx, n);
            }
            return;
        }
        steps.add(n);
    }

    static boolean isVagueVersionHint(String text) {
        String k = stepKey(text);
        if (VAGUE_MATCHING.matcher(k).find()
                || VAGUE_BUILD_MATCHING.matcher(k).find()
                || ALIGN_WITH.matcher(k).find()
                || VAGUE_UPDATE_BOTH.matcher(k).find()) {
            return true;
        }
        return CREATE_VER.matcher(k).find() && !FROM_TO.matcher(k).find();
    }

    static String updateStepSoftKey(String text) {
        String k = stepKey(text);
        Matcher m = SOFT_FROM_TO.matcher(k);
        if (m.find()) {
            return "update:" + m.group(1);
        }
        m = SOFT_TO.matcher(k);
        if (m.find()) {
            return "update:" + m.group(1);
        }
        m = SOFT_ARROW.matcher(k);
        if (m.find()) {
            return "update:" + m.group(1);
        }
        m = SOFT_ALSO.matcher(k);
        if (m.find()) {
            return "update:" + m.group(1);
        }
        return null;
    }

    static List<String> collapseDuplicateUpdateSteps(List<String> steps) {
        List<String> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String s : steps) {
            String soft = updateStepSoftKey(s);
            if (soft != null && !seen.add(soft)) {
                continue;
            }
            out.add(s);
        }
        return out;
    }

    // ------------------------------------------------------------------ shared row facts

    /** What {@code buildFixPlan} reads from the row first. */
    static final class Ctx {
        final String failureKind;
        final String stall;
        final String primary;
        final JsonObject modFix;
        final String modId;
        final boolean isMixinConflict;
        final String compatVer;
        /** The crash named a client-only mod (details.client_only), so the fix is to remove it. */
        final boolean clientOnly;

        Ctx(JsonObject row) {
            String fk = truthyText(row, "failure_kind");
            if (fk == null) {
                fk = truthyText(row, "category");
            }
            failureKind = fk == null ? "" : fk;
            stall = truthyText(row, "stall_mod_id");
            String p = truthyText(row, "primary_mod_id");
            primary = p != null ? p : truthyText(row, "suspect_mod_id");
            JsonElement mf = row.get("mod_fix");
            modFix = mf != null && mf.isJsonObject() ? mf.getAsJsonObject() : null;
            String fixId = modFix == null ? null : truthyText(modFix.get("mod_id"));
            if (fixId != null) {
                modId = fixId;
            } else if (failureKind.equals("watchdog_pregen")) {
                modId = stall != null ? stall : primary;
            } else {
                modId = primary != null ? primary : stall;
            }
            isMixinConflict = failureKind.equals("mod_load_mixin_conflict") || failureKind.equals("mod_load_mixin");
            compatVer = modFix == null ? null : trimmedText(modFix.get("modrinth_compatible_version_number"));
            clientOnly = (failureKind.equals("mod_load_dependency") || failureKind.equals("mod_client_on_server"))
                    && clientOnlyFlag(row) != null;
        }
    }

    // ------------------------------------------------------------------ mod names

    /** {@code displayModName}: the five known names, the id itself for any other mod, "mod" for none. */
    static String displayText(String modId) {
        if (modId == null) {
            return RulebookText.say("text.crash.mod_name.default", RulebookText.values());
        }
        switch (modId) {
            case "create": return RulebookText.say("text.crash.mod_name.create", RulebookText.values());
            case "createaddition": return RulebookText.say("text.crash.mod_name.createaddition", RulebookText.values());
            case "flywheel": return RulebookText.say("text.crash.mod_name.flywheel", RulebookText.values());
            case "chunky": return RulebookText.say("text.crash.mod_name.chunky", RulebookText.values());
            case "squaremap": return RulebookText.say("text.crash.mod_name.squaremap", RulebookText.values());
            default: return modId;
        }
    }

    static String mod(String modId) {
        return displayText(modId);
    }

    // ------------------------------------------------------------------ say / json helpers

    static java.util.Map<String, Object> mv(String mod) {
        return RulebookText.values("mod", mod);
    }

    static java.util.Map<String, Object> mv(String mod, String version) {
        return RulebookText.values("mod", mod, "version", version);
    }

    /** JavaScript {@code trim}: also removes NBSP, BOM and the Unicode spaces. */
    static String jsTrim(String s) {
        int a = 0;
        int b = s.length();
        while (a < b && isJsSpace(s.charAt(a))) {
            a++;
        }
        while (b > a && isJsSpace(s.charAt(b - 1))) {
            b--;
        }
        return s.substring(a, b);
    }

    private static boolean isJsSpace(char c) {
        return c == ' ' || (c >= '\t' && c <= '\r') || c == '\u00a0' || c == '\u1680'
                || (c >= '\u2000' && c <= '\u200a') || c == '\u2028' || c == '\u2029' || c == '\u202f'
                || c == '\u205f' || c == '\u3000' || c == '\ufeff';
    }

    static String blankToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = jsTrim(s);
        return t.isEmpty() ? null : t;
    }

    static JsonObject objectOf(JsonObject o, String key) {
        JsonElement e = o == null ? null : o.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    /** Classification details are flattened into the row; an older shape nests them under details. */
    private static String clientOnlyFlag(JsonObject row) {
        String flat = trimmed(row, "client_only");
        return flat != null ? flat : trimmed(objectOf(row, "details"), "client_only");
    }

    /** The client-only mod ids joined with ", " when the crash row names two or more, else null. */
    private static String clientOnlyModsJoined(JsonObject row) {
        JsonElement e = row.get("client_only_mods");
        if (e == null) {
            JsonObject d = objectOf(row, "details");
            e = d == null ? null : d.get("client_only_mods");
        }
        if (e == null || !e.isJsonArray() || e.getAsJsonArray().size() < 2) {
            return null;
        }
        List<String> ids = new ArrayList<>();
        for (JsonElement id : e.getAsJsonArray()) {
            String s = trimmedText(id);
            if (s != null) {
                ids.add(s);
            }
        }
        return ids.size() < 2 ? null : String.join(", ", ids);
    }

    static String trimmed(JsonObject o, String key) {
        return o == null ? null : blankToNull(truthyText(o.get(key)));
    }

    static String trimmedText(JsonElement e) {
        return blankToNull(truthyText(e));
    }

    static String stringOf(JsonElement e) {
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }

    static String truthyText(JsonObject o, String key) {
        return o == null ? null : truthyText(o.get(key));
    }

    /** The text of a primitive when JavaScript would call it truthy, else null. */
    static String truthyText(JsonElement e) {
        if (e == null || !e.isJsonPrimitive()) {
            return null;
        }
        var p = e.getAsJsonPrimitive();
        if (p.isString()) {
            String s = p.getAsString();
            return s.isEmpty() ? null : s;
        }
        if (p.isBoolean()) {
            return p.getAsBoolean() ? "true" : null;
        }
        return p.getAsDouble() == 0 ? null : p.getAsString();
    }
}
