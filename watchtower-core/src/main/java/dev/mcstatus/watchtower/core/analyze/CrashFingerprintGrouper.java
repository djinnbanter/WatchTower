package dev.mcstatus.watchtower.core.analyze;

import java.util.Locale;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.status.CrashReviewProjection;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.util.TimeParse;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fingerprint: {@code {rule_id_or_failure_kind}|{stall_or_primary_or_-}|{by}|{top_transformer_mods_csv}}.
 * The third part, {@code by}, is the first of the listed mods (the top suspect) when there are any, and the
 * exception class only when the row names no mod.
 * The first part is the row's {@code rule_id} when it has one, else its {@code failure_kind} (rows saved before R10).
 *
 * <p>Groups crash summaries for the Crashes inbox (G-12). Cap: merge to ≤12 groups when possible;
 * if still &gt;15 after same-kind merges, fold across kinds into {@code other|other|-|-}.
 */
public final class CrashFingerprintGrouper {

    private static final int TARGET_MAX_GROUPS = 12;
    private static final int HARD_MAX_GROUPS = 15;
    private static final Pattern EXCEPTION_OR_ERROR =
            Pattern.compile("\\b([\\w.$]*(?:Exception|Error))\\b");

    private CrashFingerprintGrouper() {
    }

    /**
     * Group crash summaries by fingerprint.
     *
     * @param summaries           crash_summaries (or ops-cache entries with the same fields)
     * @param acknowledgedCrashes {@code acknowledged_crashes} map from state (may be null/empty)
     * @return {@code { groups, count, unreviewed, unreviewed_groups }}
     */
    public static JsonObject group(JsonArray summaries, JsonObject acknowledgedCrashes) {
        JsonObject acks = acknowledgedCrashes != null ? acknowledgedCrashes : new JsonObject();
        Map<String, MutableGroup> byFp = new LinkedHashMap<>();

        if (summaries != null) {
            for (JsonElement el : summaries) {
                if (!el.isJsonObject()) {
                    continue;
                }
                // Map an old failure kind to its new name for grouping only; the stored row is left as it was.
                JsonObject row = LegacyKindMap.mapRow(el.getAsJsonObject());
                String fingerprint = fingerprintOf(row);
                MutableGroup g = byFp.computeIfAbsent(fingerprint, fp -> new MutableGroup(fp, row));
                g.addMember(row, acks);
            }
        }

        List<MutableGroup> groups = new ArrayList<>(byFp.values());
        enforceCap(groups);

        groups.sort(Comparator
                .comparingLong((MutableGroup g) -> epoch(g.lastAt)).reversed()
                .thenComparing(g -> g.fingerprint));

        JsonArray outGroups = new JsonArray();
        int totalCount = 0;
        int totalUnreviewed = 0;
        int unreviewedGroups = 0;
        for (MutableGroup g : groups) {
            g.members.sort(Comparator
                    .comparingLong((Member m) -> epoch(m.time)).reversed()
                    .thenComparing(m -> m.file != null ? m.file : ""));
            JsonObject obj = g.toJson();
            outGroups.add(obj);
            totalCount += g.count;
            totalUnreviewed += g.unreviewed;
            if (g.unreviewed > 0) {
                unreviewedGroups++;
            }
        }

        JsonObject result = new JsonObject();
        result.add("groups", outGroups);
        result.addProperty("count", totalCount);
        result.addProperty("unreviewed", totalUnreviewed);
        result.addProperty("unreviewed_groups", unreviewedGroups);
        return result;
    }

    static String fingerprintOf(JsonObject row) {
        String ruleId = ruleIdOf(row);
        String kind = ruleId != null ? ruleId : strOr(row, "failure_kind", "unknown");
        String stallOrPrimary = stallOrPrimary(row);
        String transformers = topTransformerMods(row);
        String by = "-".equals(transformers) ? exceptionClass(Json.str(row, "exception", null))
                : transformers.substring(0, transformers.indexOf(',') < 0 ? transformers.length() : transformers.indexOf(','));
        String base = kind + "|" + stallOrPrimary + "|" + by + "|" + transformers;
        String subtype = externalKillSubtype(row);
        if (subtype != null && !subtype.isBlank()) {
            return base + "|" + subtype;
        }
        return base;
    }

    /**
     * The id of the rule that decided this crash: {@code rule_id}, or {@code matched_rule_id} on a row saved
     * before R10. Null when neither is set. The old key is only read here; no writer produces it.
     */
    static String ruleIdOf(JsonObject row) {
        if (row == null) {
            return null;
        }
        String id = Json.str(row, "rule_id", null);
        if (id == null || id.isBlank()) {
            id = Json.str(row, "matched_rule_id", null);
        }
        return id == null || id.isBlank() ? null : id.trim();
    }

    /** Optional external_kill subtype segment — only appended when present so existing FPs stay identical. */
    static String externalKillSubtype(JsonObject row) {
        if (row == null) {
            return null;
        }
        if (row.has("details") && row.get("details").isJsonObject()) {
            JsonObject details = row.getAsJsonObject("details");
            String sub = Json.str(details, "external_kill_subtype", null);
            if (sub != null && !sub.isBlank()) {
                return sub;
            }
        }
        return Json.str(row, "subtype", null);
    }

    static String stallOrPrimary(JsonObject row) {
        String stall = Json.str(row, "stall_mod_id", null);
        if (stall != null && !stall.isBlank()) {
            return stall;
        }
        String primary = Json.str(row, "primary_mod_id", null);
        if (primary != null && !primary.isBlank()) {
            return primary;
        }
        return "-";
    }

    static String exceptionClass(String exception) {
        if (exception == null || exception.isBlank()) {
            return "-";
        }
        String s = exception.strip();
        int colon = s.indexOf(':');
        if (colon > 0) {
            String before = s.substring(0, colon).trim();
            String token = before.contains(" ") ? before.substring(before.lastIndexOf(' ') + 1) : before;
            if (!token.isBlank()) {
                return token;
            }
        }
        Matcher m = EXCEPTION_OR_ERROR.matcher(s);
        if (m.find()) {
            return m.group(1);
        }
        return "-";
    }

    /** The top three suspect mods in rank order (stack frame order), not alphabetical. */
    static String topTransformerMods(JsonObject row) {
        if (row == null || !row.has("stack_frames") || !row.get("stack_frames").isJsonArray()) {
            return "-";
        }
        Set<String> unique = new LinkedHashSet<>();
        for (JsonElement el : row.getAsJsonArray("stack_frames")) {
            if (!el.isJsonObject()) {
                continue;
            }
            String modId = Json.str(el.getAsJsonObject(), "mod_id", null);
            if (modId != null && !modId.isBlank()) {
                unique.add(modId);
            }
        }
        if (unique.isEmpty()) {
            return "-";
        }
        List<String> list = new ArrayList<>(unique);
        if (list.size() > 3) {
            list = list.subList(0, 3);
        }
        return String.join(",", list);
    }

    /** Rulebook text id for each failure kind's group name. Literal ids, so the text report can see them. */
    private static String crashText(String name) { return "text.crash." + name; }

    static final Map<String, String> GROUP_TEXT_IDS = Map.ofEntries(
            Map.entry(CrashClassifier.FK_MOD_RUNTIME, crashText("group.mod_runtime")),
            Map.entry(CrashClassifier.FK_MOD_LOAD_DEPENDENCY, crashText("group.mod_load_dependency")),
            Map.entry(CrashClassifier.FK_MOD_LOAD_FAILED, crashText("group.mod_load_failed")),
            Map.entry("mod_client_on_server", crashText("group.mod_client_on_server")),
            Map.entry(CrashClassifier.FK_MOD_LOAD_SCRIPT, crashText("group.mod_load_script")),
            Map.entry(CrashClassifier.FK_MOD_LOAD_MIXIN, crashText("group.mod_load_mixin")),
            Map.entry(CrashClassifier.FK_MOD_LOAD_MIXIN_CONFLICT, crashText("group.mod_load_mixin_conflict")),
            Map.entry(CrashClassifier.FK_MOD_LOAD_DUPLICATE, crashText("group.mod_load_duplicate")),
            Map.entry(CrashClassifier.FK_MOD_LOAD_CONFIG, crashText("group.mod_load_config")),
            Map.entry(CrashClassifier.FK_MOD_LOAD_ASSET, crashText("group.mod_load_asset")),
            Map.entry(CrashClassifier.FK_MOD_LOAD_WORLDGEN, crashText("group.mod_load_worldgen")),
            Map.entry(CrashClassifier.FK_MOD_LOAD_COMPAT, crashText("group.mod_load_compat")),
            Map.entry(CrashClassifier.FK_MOD_LOAD_ECOSYSTEM, crashText("group.mod_load_ecosystem")),
            Map.entry(CrashClassifier.FK_PLATFORM_MISMATCH, crashText("group.platform_mismatch")),
            Map.entry(CrashClassifier.FK_ENV_LOCK, crashText("group.env_lock")),
            Map.entry(CrashClassifier.FK_WORLD_NBT_CORRUPT, crashText("group.world_nbt_corrupt")),
            Map.entry(CrashClassifier.FK_WATCHDOG, crashText("group.watchdog")),
            Map.entry(CrashClassifier.FK_WATCHDOG_FOLLOWUP, crashText("group.watchdog_followup")),
            Map.entry(CrashClassifier.FK_WATCHDOG_PREGEN, crashText("group.watchdog_pregen")),
            Map.entry(CrashClassifier.FK_HOST_RESOURCE, crashText("group.host_resource")),
            Map.entry(CrashClassifier.FK_EXTERNAL_KILL, crashText("group.external_kill")),
            Map.entry(CrashClassifier.FK_LOADER, crashText("group.loader")),
            Map.entry(CrashClassifier.FK_UNKNOWN, crashText("group.unknown")));

    static String labelFor(String failureKind, String stallOrPrimary, String fingerprint) {
        return labelFor(failureKind, stallOrPrimary, fingerprint, null);
    }

    static String labelFor(String failureKind, String stallOrPrimary, String fingerprint, JsonObject seed) {
        if (fingerprint != null && ("other|other|-|-".equals(fingerprint) || fingerprint.endsWith("|other|-|-"))) {
            if ("other|other|-|-".equals(fingerprint)) {
                return otherLabel();
            }
            String kind = failureKind != null ? failureKind : fingerprint.split("\\|", 2)[0];
            return otherKindLabel(kind);
        }
        // The row's own title is the words for this crash. Then the rulebook words for its kind.
        String title = seed == null ? null : Json.str(seed, "title", null);
        if (title != null && !title.isBlank()) {
            return title.length() > 100 ? title.substring(0, 99) + "…" : title;
        }
        if (failureKind != null && !failureKind.isBlank()) {
            String key = GROUP_TEXT_IDS.get(failureKind);
            if (key != null && RulebookText.template(key) != null) {
                return RulebookText.say(key, RulebookText.values());
            }
        }
        if (failureKind == null || failureKind.isBlank()
                || CrashClassifier.FK_UNKNOWN.equalsIgnoreCase(failureKind)) {
            String fallback = seedDisplayFallback(seed);
            if (fallback != null) {
                return fallback;
            }
        }
        return humanize(failureKind != null ? failureKind : "unknown");
    }

    /** Cross-kind catch-all bucket. An old book without the key falls back to the humanized kind. */
    private static String otherLabel() {
        return RulebookText.template("text.crash.group.other") != null
                ? RulebookText.say("text.crash.group.other", RulebookText.values())
                : humanize("other");
    }

    private static String otherKindLabel(String kind) {
        if (kind == null || kind.isBlank() || CrashClassifier.FK_UNKNOWN.equalsIgnoreCase(kind)) {
            return otherLabel();
        }
        if (RulebookText.template("text.crash.group.other_kind") == null) {
            return humanize(kind);
        }
        return RulebookText.say("text.crash.group.other_kind",
                RulebookText.values("kind", humanize(kind).toLowerCase(Locale.ROOT)));
    }

    private static String seedDisplayFallback(JsonObject seed) {
        if (seed == null) {
            return null;
        }
        String display = Json.str(seed, "display_label", null);
        if (display != null && !display.isBlank() && !"unknown".equalsIgnoreCase(display)) {
            return display.length() > 100 ? display.substring(0, 99) + "…" : display;
        }
        String exception = Json.str(seed, "exception", null);
        if (exception != null && !exception.isBlank()) {
            String shortEx = exceptionClass(exception);
            if (shortEx != null && !"-".equals(shortEx)) {
                int dot = shortEx.lastIndexOf('.');
                return dot >= 0 ? shortEx.substring(dot + 1) : shortEx;
            }
        }
        String plain = Json.str(seed, "plain_english", null);
        if (plain != null && !plain.isBlank() && !plain.toLowerCase(Locale.ROOT).startsWith("we could not determine")) {
            return plain.length() > 100 ? plain.substring(0, 99) + "…" : plain;
        }
        return null;
    }

    private static String humanize(String failureKind) {
        if (failureKind == null || failureKind.isBlank()) {
            return "Unknown";
        }
        String spaced = failureKind.replace('_', ' ').trim();
        if (spaced.isEmpty()) {
            return "Unknown";
        }
        return Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
    }

    private static void enforceCap(List<MutableGroup> groups) {
        while (groups.size() > TARGET_MAX_GROUPS) {
            if (!mergeSmallestSameKind(groups)) {
                break;
            }
        }
        while (groups.size() > HARD_MAX_GROUPS) {
            if (!mergeSmallestCrossKind(groups)) {
                break;
            }
        }
    }

    private static boolean mergeSmallestSameKind(List<MutableGroup> groups) {
        Map<String, List<MutableGroup>> byKind = new LinkedHashMap<>();
        for (MutableGroup g : groups) {
            byKind.computeIfAbsent(g.failureKind, k -> new ArrayList<>()).add(g);
        }
        MutableGroup victim = null;
        String kind = null;
        for (Map.Entry<String, List<MutableGroup>> e : byKind.entrySet()) {
            if (e.getValue().size() < 2) {
                continue;
            }
            String otherFp = e.getKey() + "|other|-|-";
            for (MutableGroup g : e.getValue()) {
                if (otherFp.equals(g.fingerprint)) {
                    continue;
                }
                if (victim == null
                        || g.count < victim.count
                        || (g.count == victim.count && g.fingerprint.compareTo(victim.fingerprint) < 0)) {
                    victim = g;
                    kind = e.getKey();
                }
            }
        }
        if (victim == null || kind == null) {
            return false;
        }
        String otherFp = kind + "|other|-|-";
        MutableGroup bucket = findByFingerprint(groups, otherFp);
        if (bucket == null) {
            bucket = MutableGroup.otherBucket(kind);
            groups.add(bucket);
        }
        absorbInto(bucket, victim);
        groups.remove(victim);
        return true;
    }

    private static boolean mergeSmallestCrossKind(List<MutableGroup> groups) {
        String otherFp = "other|other|-|-";
        MutableGroup victim = null;
        for (MutableGroup g : groups) {
            if (otherFp.equals(g.fingerprint)) {
                continue;
            }
            if (victim == null
                    || g.count < victim.count
                    || (g.count == victim.count && g.fingerprint.compareTo(victim.fingerprint) < 0)) {
                victim = g;
            }
        }
        if (victim == null) {
            return false;
        }
        MutableGroup bucket = findByFingerprint(groups, otherFp);
        if (bucket == null) {
            bucket = MutableGroup.crossOtherBucket();
            groups.add(bucket);
        }
        absorbInto(bucket, victim);
        groups.remove(victim);
        return true;
    }

    private static MutableGroup findByFingerprint(List<MutableGroup> groups, String fp) {
        for (MutableGroup g : groups) {
            if (fp.equals(g.fingerprint)) {
                return g;
            }
        }
        return null;
    }

    private static void absorbInto(MutableGroup target, MutableGroup source) {
        if (target == source) {
            return;
        }
        for (Member m : source.members) {
            target.members.add(m);
            target.count++;
            if (!m.acknowledged) {
                target.unreviewed++;
            }
            if (m.incidentId != null && !m.incidentId.isBlank()) {
                target.incidentIds.add(m.incidentId);
            }
            target.widenTimes(m.time);
        }
    }

    private static int compareTime(String a, String b) {
        return Long.compare(epoch(a), epoch(b));
    }

    private static long epoch(String time) {
        Instant inst = TimeParse.parseTime(time);
        return inst != null ? inst.getEpochSecond() : 0L;
    }

    private static String strOr(JsonObject o, String key, String def) {
        String s = Json.str(o, key, null);
        return s != null && !s.isBlank() ? s : def;
    }

    private static final class MutableGroup {
        String fingerprint;
        String label;
        String failureKind;
        String stallModId;
        int count;
        String firstAt;
        String lastAt;
        int unreviewed;
        final Set<String> incidentIds = new LinkedHashSet<>();
        final List<Member> members = new ArrayList<>();

        MutableGroup(String fingerprint, JsonObject seed) {
            this.fingerprint = fingerprint;
            this.failureKind = strOr(seed, "failure_kind", "unknown");
            this.stallModId = Json.str(seed, "stall_mod_id", null);
            this.label = labelFor(failureKind, stallOrPrimary(seed), fingerprint, seed);
        }

        static MutableGroup otherBucket(String failureKind) {
            MutableGroup g = new MutableGroup();
            g.failureKind = failureKind;
            g.fingerprint = failureKind + "|other|-|-";
            g.label = otherKindLabel(failureKind);
            return g;
        }

        static MutableGroup crossOtherBucket() {
            MutableGroup g = new MutableGroup();
            g.failureKind = "other";
            g.fingerprint = "other|other|-|-";
            g.label = otherLabel();
            return g;
        }

        private MutableGroup() {
        }

        /** A member with no (or a blank) time never clears or moves first_at / last_at; only non-null times count. */
        void widenTimes(String time) {
            if (time == null || time.isBlank()) {
                return;
            }
            if (firstAt == null || compareTime(time, firstAt) < 0) {
                firstAt = time;
            }
            if (lastAt == null || compareTime(time, lastAt) > 0) {
                lastAt = time;
            }
        }

        void addMember(JsonObject row, JsonObject acks) {
            String file = strOr(row, "file", "");
            boolean acked = CrashReviewProjection.reviewed(acks, file);
            String time = Json.str(row, "time", null);
            String incidentId = Json.str(row, "incident_id", null);
            Member m = Member.from(row, file, time, incidentId, acked);
            members.add(m);
            count++;
            if (!acked) {
                unreviewed++;
            }
            if (incidentId != null && !incidentId.isBlank()) {
                incidentIds.add(incidentId);
            }
            widenTimes(time);
            if (stallModId == null) {
                stallModId = Json.str(row, "stall_mod_id", null);
            }
        }

        JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("fingerprint", fingerprint);
            o.addProperty("label", label);
            o.addProperty("failure_kind", failureKind);
            if (stallModId != null) {
                o.addProperty("stall_mod_id", stallModId);
            } else {
                o.add("stall_mod_id", JsonNull.INSTANCE);
            }
            o.addProperty("count", count);
            if (firstAt != null) {
                o.addProperty("first_at", firstAt);
            }
            if (lastAt != null) {
                o.addProperty("last_at", lastAt);
            }
            o.addProperty("unreviewed", unreviewed);
            JsonArray ids = new JsonArray();
            for (String id : incidentIds) {
                ids.add(id);
            }
            o.add("incident_ids", ids);
            JsonArray mem = new JsonArray();
            for (Member m : members) {
                mem.add(m.toJson());
            }
            o.add("members", mem);
            return o;
        }
    }

    private static final class Member {
        final String file;
        final String time;
        final String incidentId;
        final boolean acknowledged;
        final String displayLabel;
        final JsonObject extras;

        Member(String file, String time, String incidentId, boolean acknowledged,
               String displayLabel, JsonObject extras) {
            this.file = file;
            this.time = time;
            this.incidentId = incidentId;
            this.acknowledged = acknowledged;
            this.displayLabel = displayLabel;
            this.extras = extras;
        }

        static Member from(JsonObject row, String file, String time, String incidentId, boolean acked) {
            JsonObject extras = new JsonObject();
            copyOpt(row, extras, "exception");
            copyOpt(row, extras, "primary_mod_id");
            copyOpt(row, extras, "plain_english");
            copyOpt(row, extras, "fix_hints");
            copyOpt(row, extras, "mod_fix");
            copyOpt(row, extras, "category");
            copyOpt(row, extras, "failure_kind");
            copyOpt(row, extras, "watchdog_tick_ms");
            copyOpt(row, extras, "suspect_mod_id");
            copyOpt(row, extras, "stall_mod_id");
            String ruleId = ruleIdOf(row);
            if (ruleId != null) {
                extras.addProperty("rule_id", ruleId);
            }
            copyOpt(row, extras, "matched_pack_id");
            copyOpt(row, extras, "rule_source");
            copyOpt(row, extras, "paired_primary_file");
            copyOpt(row, extras, "title");
            copyOpt(row, extras, "fix_headline");
            copyOpt(row, extras, "fix_headline_first");
            copyOpt(row, extras, "fix_steps");
            copyOpt(row, extras, "fix_plan");
            copyOpt(row, extras, "confidence_label");
            copyOpt(row, extras, "rule_summary");
            copyOpt(row, extras, "ticking");
            return new Member(file, time, incidentId, acked, Json.str(row, "display_label", null), extras);
        }

        JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("file", file);
            if (time != null) {
                o.addProperty("time", time);
            }
            if (incidentId != null) {
                o.addProperty("incident_id", incidentId);
            }
            o.addProperty("acknowledged", acknowledged);
            if (displayLabel != null) {
                o.addProperty("display_label", displayLabel);
            }
            for (String key : extras.keySet()) {
                o.add(key, extras.get(key));
            }
            return o;
        }

        private static void copyOpt(JsonObject from, JsonObject to, String key) {
            if (from.has(key) && !from.get(key).isJsonNull()) {
                to.add(key, from.get(key));
            }
        }
    }
}
