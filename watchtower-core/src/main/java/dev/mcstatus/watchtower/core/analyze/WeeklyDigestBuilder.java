package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.status.SeverityOrder;
import dev.mcstatus.watchtower.core.util.Times;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.util.TimeParse;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Rolls up one week of already-computed ops-cache / L1 data into a weekly digest entry.
 * Pure builder — no I/O; injectable clock for tests.
 */
public final class WeeklyDigestBuilder {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
    private static final DateTimeFormatter DATE_ID = Times.pattern("yyyy-MM-dd");
    private static final int MIN_SAMPLE_MINUTES = 60;

    private WeeklyDigestBuilder() {
    }

    public record Settings(boolean enabled, int windowDays, int historyMax) {
        public static Settings defaults() {
            return new Settings(true, 7, 8);
        }

        public Settings sanitized() {
            return new Settings(
                    enabled,
                    Math.max(1, windowDays),
                    Math.max(1, historyMax)
            );
        }
    }

    /**
     * What the day rows need beyond the rollups: the zone that defines a day (the server's own), the stored daily
     * facts, the world size now (closes today's growth) and the stored runtime changes. All may be empty.
     */
    public record DayInputs(ZoneId zone, List<JsonObject> dailyFacts, Double currentWorldGb, List<JsonObject> runtimeChanges) {
        public DayInputs {
            zone = zone != null ? zone : ZoneOffset.UTC;
            dailyFacts = dailyFacts != null ? dailyFacts : List.of();
            runtimeChanges = runtimeChanges != null ? runtimeChanges : List.of();
        }

        public static DayInputs none() {
            return new DayInputs(ZoneOffset.UTC, List.of(), null, List.of());
        }
    }

    /**
     * Build one digest entry, or null when disabled.
     *
     * @param opsCache      current ops-cache object
     * @param scorecard     full scorecard from {@link ScorecardBuilder#build}
     * @param rollupRows    last {@code windowDays * 2} of L1 minute rows
     * @param priorHistory  previous digest history (newest-first); may be null/empty
     * @param trigger       {@code "auto"} or {@code "manual"}
     * @param settings      cadence / history settings
     * @param now           injectable clock
     * @param limits        limit values (low TPS cut, steady MSPT band)
     */
    public static JsonObject build(
            JsonObject opsCache,
            JsonObject scorecard,
            List<JsonObject> rollupRows,
            JsonArray priorHistory,
            String trigger,
            Settings settings,
            Instant now,
            LimitResolver limits
    ) {
        return build(opsCache, scorecard, rollupRows, priorHistory, trigger, settings, now, limits, DayInputs.none());
    }

    /** As above, with the inputs for the {@code days[]} rows. No {@code made_by} stamp. */
    public static JsonObject build(
            JsonObject opsCache,
            JsonObject scorecard,
            List<JsonObject> rollupRows,
            JsonArray priorHistory,
            String trigger,
            Settings settings,
            Instant now,
            LimitResolver limits,
            DayInputs dayInputs
    ) {
        return build(opsCache, scorecard, rollupRows, priorHistory, trigger, settings, now, limits, dayInputs, null, null);
    }

    /**
     * True when the entry was not made by this jar and rulebook: {@code made_by} is missing or either value differs.
     * Such an entry is made again on the first scan after an update.
     */
    public static boolean madeByOlder(JsonObject entry, String jarVersion, String rulebookVersion) {
        if (entry == null || !entry.has("made_by") || !entry.get("made_by").isJsonObject()) {
            return true;
        }
        JsonObject made = entry.getAsJsonObject("made_by");
        return !same(made, "jar", jarVersion) || !same(made, "rulebook", rulebookVersion);
    }

    private static boolean same(JsonObject o, String key, String want) {
        String have = o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
        return have.equals(want == null ? "" : want);
    }

    /**
     * A made-again entry keeps the old entry's id and trigger. Its week, numbers and {@code generated_at} are the ones it
     * was just built from, so the dates always match the numbers.
     */
    public static JsonObject carryOver(JsonObject old, JsonObject fresh) {
        if (old == null || fresh == null) {
            return fresh;
        }
        for (String key : new String[] {"id", "trigger"}) {
            if (old.has(key) && !old.get(key).isJsonNull()) {
                fresh.add(key, old.get(key));
            }
        }
        return fresh;
    }

    /** As above, stamping {@code made_by} with the jar and rulebook versions when either is given. */
    public static JsonObject build(
            JsonObject opsCache,
            JsonObject scorecard,
            List<JsonObject> rollupRows,
            JsonArray priorHistory,
            String trigger,
            Settings settings,
            Instant now,
            LimitResolver limits,
            DayInputs dayInputs,
            String jarVersion,
            String rulebookVersion
    ) {
        Settings cfg = settings != null ? settings.sanitized() : Settings.defaults();
        if (!cfg.enabled()) {
            return null;
        }
        Instant clock = now != null ? now : Instant.now();
        long nowEpoch = clock.getEpochSecond();
        long windowSec = (long) cfg.windowDays() * 86400L;
        long currentStart = nowEpoch - windowSec;
        long priorStart = nowEpoch - 2L * windowSec;

        List<JsonObject> current = new ArrayList<>();
        List<JsonObject> prior = new ArrayList<>();
        if (rollupRows != null) {
            for (JsonObject row : rollupRows) {
                long epoch = rowEpoch(row);
                if (epoch <= 0) {
                    continue;
                }
                if (epoch >= currentStart) {
                    current.add(row);
                } else if (epoch >= priorStart) {
                    prior.add(row);
                }
            }
        }

        JsonObject entry = new JsonObject();
        String periodEndIso = ZonedDateTime.ofInstant(clock, ZoneOffset.UTC).format(ISO);
        String periodStartIso = ZonedDateTime.ofInstant(Instant.ofEpochSecond(currentStart), ZoneOffset.UTC).format(ISO);
        String dateId = ZonedDateTime.ofInstant(clock, ZoneOffset.UTC).format(DATE_ID);
        entry.addProperty("id", "digest-" + dateId);
        entry.addProperty("generated_at", periodEndIso);
        entry.addProperty("trigger", trigger != null && !trigger.isBlank() ? trigger : "auto");
        entry.addProperty("window_days", cfg.windowDays());
        entry.addProperty("period_start", periodStartIso);
        entry.addProperty("period_end", periodEndIso);
        if (jarVersion != null || rulebookVersion != null) {
            JsonObject madeBy = new JsonObject();
            madeBy.addProperty("jar", jarVersion != null ? jarVersion : "");
            madeBy.addProperty("rulebook", rulebookVersion != null ? rulebookVersion : "");
            entry.add("made_by", madeBy);
        }

        String grade = scorecard != null && scorecard.has("grade") ? scorecard.get("grade").getAsString() : "unknown";
        String gradeWord = scorecard != null && scorecard.has("grade_word")
                ? scorecard.get("grade_word").getAsString()
                : capitalize(grade);
        entry.addProperty("grade", grade);
        entry.addProperty("grade_word", gradeWord);

        String gradePrev = null;
        if (priorHistory != null && priorHistory.size() > 0 && priorHistory.get(0).isJsonObject()) {
            JsonObject prev = priorHistory.get(0).getAsJsonObject();
            if (prev.has("grade") && !prev.get("grade").isJsonNull()) {
                gradePrev = prev.get("grade").getAsString();
            }
        }
        if (gradePrev != null) {
            entry.addProperty("grade_prev", gradePrev);
        }
        entry.addProperty("grade_trend", gradeTrend(grade, gradePrev));

        JsonObject crashes = buildCrashes(opsCache, currentStart);
        entry.add("crashes", crashes);

        JsonObject disk = buildDisk(opsCache, cfg.windowDays());
        entry.add("disk", disk);

        JsonObject performance = buildPerformance(current, prior, limits);
        entry.add("performance", performance);

        JsonObject mods = buildMods(opsCache);
        entry.add("mods", mods);
        DayInputs days = dayInputs != null ? dayInputs : DayInputs.none();

        entry.add("days", buildDays(opsCache, rollupRows, clock, 7, limits.value("limit.band.tps.warn"), days));

        int unreviewed = unreviewedCrashes(opsCache);
        List<Long> unreviewedTimes = unreviewedCrashTimes(opsCache, unreviewed);
        JsonObject topAction = buildDoThis(opsCache, unreviewed, grade, days.zone(),
                (int) limits.value("limit.digest.action_max_chars"));
        if (topAction != null) {
            entry.add("top_action", topAction);
        } else {
            entry.add("top_action", com.google.gson.JsonNull.INSTANCE);
        }

        // One headline and one line per area. The action is not in either: it is said once, in top_action.
        String headline = buildHeadline(gradeWord, grade, crashes, unreviewed, unreviewedTimes, days.zone());
        entry.addProperty("headline", headline);
        entry.addProperty("summary", headline);
        entry.add("lines", buildLines(opsCache, crashes, unreviewed, disk, performance, mods));
        return entry;
    }

    private static final int MAX_NOTES_PER_DAY = 6;

    /** Seven local days ending today, oldest first. A day with no minutes has no average (null), never a zero. */
    private static JsonArray buildDays(JsonObject opsCache, List<JsonObject> rollupRows, Instant now, int count,
                                       double lowTpsCut, DayInputs in) {
        ZoneId zone = in.zone();
        LocalDate today = now.atZone(zone).toLocalDate();
        String todayId = today.toString();
        Map<String, double[]> perDay = new HashMap<>();
        if (rollupRows != null) {
            for (JsonObject row : rollupRows) {
                long epoch = rowEpoch(row);
                if (epoch <= 0) {
                    continue;
                }
                // sum, count, low minutes, peak players
                double[] acc = perDay.computeIfAbsent(
                        Instant.ofEpochSecond(epoch).atZone(zone).toLocalDate().toString(), k -> new double[4]);
                Double mspt = rowDouble(row, "mspt_avg");
                if (mspt == null) {
                    mspt = rowDouble(row, "mspt_p50");
                }
                if (mspt != null) {
                    acc[0] += mspt;
                    acc[1]++;
                }
                Double tps = rowDouble(row, "tps_avg");
                if ((tps != null && tps < lowTpsCut)
                        || (row.has("low_tps_flag") && !row.get("low_tps_flag").isJsonNull()
                                && row.get("low_tps_flag").getAsBoolean())) {
                    acc[2]++;
                }
                Double players = rowDouble(row, "players_max");
                if (players != null) {
                    acc[3] = Math.max(acc[3], players);
                }
            }
        }
        Map<String, Integer> crashesPerDay = new HashMap<>();
        if (opsCache != null && opsCache.has(OpsCacheSchema.CRASHES) && opsCache.get(OpsCacheSchema.CRASHES).isJsonObject()) {
            JsonObject block = opsCache.getAsJsonObject(OpsCacheSchema.CRASHES);
            if (block.has(OpsCacheSchema.CRASHES_ENTRIES) && block.get(OpsCacheSchema.CRASHES_ENTRIES).isJsonArray()) {
                for (JsonElement el : block.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES)) {
                    if (el.isJsonObject()) {
                        long epoch = crashEpoch(el.getAsJsonObject());
                        if (epoch > 0) {
                            crashesPerDay.merge(Instant.ofEpochSecond(epoch).atZone(zone).toLocalDate().toString(), 1, Integer::sum);
                        }
                    }
                }
            }
        }
        Map<String, List<String>> notes = dayNotes(opsCache, in, zone);
        JsonArray out = new JsonArray();
        for (int i = count - 1; i >= 0; i--) {
            String id = today.minusDays(i).toString();
            double[] acc = perDay.get(id);
            JsonObject day = new JsonObject();
            day.addProperty("date", id);
            if (acc != null && acc[1] > 0) {
                day.addProperty("mspt_avg", round1(acc[0] / acc[1]));
            } else {
                day.add("mspt_avg", com.google.gson.JsonNull.INSTANCE);
            }
            day.addProperty("low_tps_minutes", acc != null ? (int) acc[2] : 0);
            day.addProperty("crashes", crashesPerDay.getOrDefault(id, 0));
            day.addProperty("peak_players", acc != null ? (int) acc[3] : 0);
            Double growth = dev.mcstatus.watchtower.core.collect.DailyFactsStore.worldGrowth(
                    in.dailyFacts(), id, in.currentWorldGb(), todayId);
            if (growth != null) {
                day.addProperty("world_growth_gb", growth);
            } else {
                day.add("world_growth_gb", com.google.gson.JsonNull.INSTANCE);
            }
            JsonArray n = new JsonArray();
            List<String> lines = notes.getOrDefault(id, List.of());
            if (lines.size() > MAX_NOTES_PER_DAY) {
                for (int k = 0; k < MAX_NOTES_PER_DAY - 1; k++) {
                    n.add(lines.get(k));
                }
                n.add(RulebookText.say("text.digest.note.more",
                        RulebookText.values("count", lines.size() - (MAX_NOTES_PER_DAY - 1))));
            } else {
                lines.forEach(n::add);
            }
            day.add("notes", n);
            out.add(day);
        }
        return out;
    }

    /** What changed on each day: mod jars added, removed or updated (names only) and runtime changes. */
    private static Map<String, List<String>> dayNotes(JsonObject opsCache, DayInputs in, ZoneId zone) {
        List<Object[]> timed = new ArrayList<>();
        if (opsCache != null && opsCache.has(OpsCacheSchema.ACTIVITY) && opsCache.get(OpsCacheSchema.ACTIVITY).isJsonObject()) {
            JsonObject activity = opsCache.getAsJsonObject(OpsCacheSchema.ACTIVITY);
            if (activity.has(OpsCacheSchema.ACTIVITY_EVENTS) && activity.get(OpsCacheSchema.ACTIVITY_EVENTS).isJsonArray()) {
                for (JsonElement el : activity.getAsJsonArray(OpsCacheSchema.ACTIVITY_EVENTS)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject ev = el.getAsJsonObject();
                    String type = Json.str(ev, OpsCacheSchema.EVENT_TYPE, null);
                    Instant at = TimeParse.parseTime(Json.str(ev, OpsCacheSchema.EVENT_TIME, null));
                    String detail = Json.str(ev, OpsCacheSchema.EVENT_DETAIL, null);
                    if (at == null || detail == null || detail.isBlank()) {
                        continue;
                    }
                    String name = detail.strip().replaceFirst("^.*[/\\\\]", "").replaceFirst("(?i)\\.jar(\\.disabled)?$", "");
                    Map<String, Object> nv = RulebookText.values("name", name);
                    // Each id is written out in its say call, so the text report sees it used.
                    String line = switch (type == null ? "" : type) {
                        case "mod_jar_added" -> RulebookText.say("text.digest.note.mod_added", nv);
                        case "mod_jar_removed" -> RulebookText.say("text.digest.note.mod_removed", nv);
                        case "mod_jar_updated" -> RulebookText.say("text.digest.note.mod_updated", nv);
                        default -> null;
                    };
                    if (line == null) {
                        continue;
                    }
                    timed.add(new Object[] {at, line});
                }
            }
        }
        for (JsonObject ch : in.runtimeChanges()) {
            Instant at = TimeParse.parseTime(Json.str(ch, "at", null));
            String line = runtimeNote(Json.str(ch, "kind", null), Json.str(ch, "from", null), Json.str(ch, "to", null));
            if (at != null && line != null) {
                timed.add(new Object[] {at, line});
            }
        }
        timed.sort((a, b) -> ((Instant) a[0]).compareTo((Instant) b[0]));
        Map<String, List<String>> out = new HashMap<>();
        for (Object[] t : timed) {
            out.computeIfAbsent(((Instant) t[0]).atZone(zone).toLocalDate().toString(), k -> new ArrayList<>())
                    .add((String) t[1]);
        }
        return out;
    }

    private static String runtimeNote(String kind, String from, String to) {
        if (kind == null || from == null || to == null) {
            return null;
        }
        Map<String, Object> v = RulebookText.values("from", from, "to", to);
        return switch (kind) {
            case "xmx" -> {
                double a = parseNumber(from);
                double b = parseNumber(to);
                boolean lowered = !Double.isNaN(a) && !Double.isNaN(b) && b < a;
                yield lowered ? RulebookText.say("text.digest.note.heap_lowered", v)
                        : RulebookText.say("text.digest.note.heap_raised", v);
            }
            case "minecraft" -> RulebookText.say("text.digest.note.minecraft", v);
            case "loader" -> RulebookText.say("text.digest.note.loader", v);
            case "java" -> RulebookText.say("text.digest.note.java", v);
            case "watchtower" -> RulebookText.say("text.digest.note.watchtower", v);
            default -> null;
        };
    }

    private static double parseNumber(String s) {
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    private static JsonObject buildCrashes(JsonObject opsCache, long currentStart) {
        JsonObject out = new JsonObject();
        int count = 0;
        Map<String, Integer> modCounts = new HashMap<>();
        if (opsCache != null && opsCache.has(OpsCacheSchema.CRASHES)
                && opsCache.get(OpsCacheSchema.CRASHES).isJsonObject()) {
            JsonObject block = opsCache.getAsJsonObject(OpsCacheSchema.CRASHES);
            if (block.has(OpsCacheSchema.CRASHES_ENTRIES)
                    && block.get(OpsCacheSchema.CRASHES_ENTRIES).isJsonArray()) {
                for (JsonElement el : block.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject row = el.getAsJsonObject();
                    long epoch = crashEpoch(row);
                    if (epoch > 0 && epoch < currentStart) {
                        continue;
                    }
                    count++;
                    // An error of the machine is no mod's, whatever an older row still holds.
                    if (!"host_resource".equals(Json.str(row, "failure_kind", ""))
                            && row.has("primary_mod_id") && !row.get("primary_mod_id").isJsonNull()) {
                        String mod = row.get("primary_mod_id").getAsString();
                        if (mod != null && !mod.isBlank()) {
                            modCounts.merge(mod, 1, Integer::sum);
                        }
                    }
                }
            }
        }
        out.addProperty("count", count);
        String topMod = null;
        int topCount = 0;
        for (Map.Entry<String, Integer> e : modCounts.entrySet()) {
            if (e.getValue() > topCount
                    || (e.getValue() == topCount && (topMod == null || e.getKey().compareTo(topMod) < 0))) {
                topMod = e.getKey();
                topCount = e.getValue();
            }
        }
        if (topMod != null) {
            out.addProperty("top_mod_id", topMod);
            out.addProperty("top_mod_count", topCount);
        }
        return out;
    }

    private static JsonObject buildDisk(JsonObject opsCache, int windowDays) {
        JsonObject out = new JsonObject();
        if (opsCache == null || !opsCache.has(OpsCacheSchema.DISK_PROJECTION)
                || !opsCache.get(OpsCacheSchema.DISK_PROJECTION).isJsonObject()) {
            return out;
        }
        JsonObject proj = opsCache.getAsJsonObject(OpsCacheSchema.DISK_PROJECTION);
        if (proj.has("confidence") && !"ok".equalsIgnoreCase(proj.get("confidence").getAsString())) {
            return out;
        }
        if (proj.has("disk_use_pct") && !proj.get("disk_use_pct").isJsonNull()) {
            out.addProperty("use_pct", proj.get("disk_use_pct").getAsDouble());
        }
        if (proj.has("days_until_full") && !proj.get("days_until_full").isJsonNull()) {
            out.addProperty("days_until_full", proj.get("days_until_full").getAsDouble());
        }
        if (proj.has("fill_rate_gb_per_day") && !proj.get("fill_rate_gb_per_day").isJsonNull()) {
            double rate = proj.get("fill_rate_gb_per_day").getAsDouble();
            double growth = Math.round(rate * windowDays * 10.0) / 10.0;
            out.addProperty("growth_gb_7d_est", growth);
        }
        return out;
    }

    private static JsonObject buildPerformance(
            List<JsonObject> current, List<JsonObject> prior, LimitResolver limits) {
        JsonObject out = new JsonObject();
        final double lowTpsCut = limits.value("limit.band.tps.warn");
        final double msptSteadyPct = limits.value("limit.digest.mspt_steady_pct");
        PerfStats cur = summarize(current, lowTpsCut);
        PerfStats pri = summarize(prior, lowTpsCut);
        out.addProperty("mspt_avg", round1(cur.msptAvg));
        out.addProperty("mspt_avg_prior", round1(pri.msptAvg));
        out.addProperty("low_tps_minutes", cur.lowTpsMinutes);
        out.addProperty("low_tps_minutes_prior", pri.lowTpsMinutes);
        out.addProperty("sample_minutes", cur.sampleMinutes);
        out.addProperty("sample_minutes_prior", pri.sampleMinutes);

        String trend;
        double deltaPct = 0;
        if (cur.sampleMinutes < MIN_SAMPLE_MINUTES || pri.sampleMinutes < MIN_SAMPLE_MINUTES) {
            trend = "insufficient";
        } else if (pri.msptAvg <= 0) {
            trend = "steady";
        } else {
            deltaPct = (cur.msptAvg - pri.msptAvg) / pri.msptAvg * 100.0;
            if (Math.abs(deltaPct) < msptSteadyPct) {
                trend = "steady";
            } else if (deltaPct > 0) {
                trend = "worse";
            } else {
                trend = "better";
            }
        }
        out.addProperty("mspt_delta_pct", round1(deltaPct));
        out.addProperty("trend", trend);
        return out;
    }

    private static PerfStats summarize(List<JsonObject> rows, double lowTpsCut) {
        PerfStats s = new PerfStats();
        if (rows == null || rows.isEmpty()) {
            return s;
        }
        double msptSum = 0;
        int msptN = 0;
        for (JsonObject row : rows) {
            s.sampleMinutes++;
            Double mspt = rowDouble(row, "mspt_avg");
            if (mspt == null) {
                mspt = rowDouble(row, "mspt_p50");
            }
            if (mspt != null) {
                msptSum += mspt;
                msptN++;
            }
            Double tps = rowDouble(row, "tps_avg");
            if (tps != null && tps < lowTpsCut) {
                s.lowTpsMinutes++;
            } else if (row.has("low_tps_flag") && row.get("low_tps_flag").getAsBoolean()) {
                s.lowTpsMinutes++;
            }
        }
        s.msptAvg = msptN > 0 ? msptSum / msptN : 0;
        return s;
    }

    private static JsonObject buildMods(JsonObject opsCache) {
        JsonObject out = new JsonObject();
        int added = 0;
        int removed = 0;
        int changed = 0;
        int jarCount = 0;
        boolean baseline = false;
        if (opsCache != null && opsCache.has(OpsCacheSchema.MODS_INVENTORY)
                && opsCache.get(OpsCacheSchema.MODS_INVENTORY).isJsonObject()) {
            JsonObject inv = opsCache.getAsJsonObject(OpsCacheSchema.MODS_INVENTORY);
            jarCount = intOrZero(inv, "jar_count");
            if (inv.has("diff") && inv.get("diff").isJsonObject()) {
                JsonObject diff = inv.getAsJsonObject("diff");
                added = intOrZero(diff, "added_count");
                removed = intOrZero(diff, "removed_count");
                changed = intOrZero(diff, "changed_count");
                baseline = added > 0 && added >= jarCount && removed == 0 && changed == 0;
            }
        }
        // The first scan has nothing to compare with, so every jar reads as added. That is the baseline, not a change.
        if (baseline) {
            out.addProperty("added", 0);
            out.addProperty("removed", 0);
            out.addProperty("changed", 0);
            out.addProperty("tracked", jarCount);
            out.addProperty("baseline", true);
            return out;
        }
        out.addProperty("added", added);
        out.addProperty("removed", removed);
        out.addProperty("changed", changed);
        return out;
    }

    private static final java.util.regex.Pattern ISO_DAY = java.util.regex.Pattern.compile("\\b(\\d{4})-(\\d{2})-(\\d{2})\\b");
    private static final DateTimeFormatter SHORT_DAY = Times.pattern("d MMM", Locale.ENGLISH);
    private static final DateTimeFormatter LONG_DAY = Times.pattern("EEE d MMM", Locale.ENGLISH);

    /** Crash reports nobody has reviewed yet, as the ops cache holds them. They set the grade, whatever the week held. */
    private static int unreviewedCrashes(JsonObject opsCache) {
        if (opsCache != null && opsCache.has(OpsCacheSchema.CRASHES) && opsCache.get(OpsCacheSchema.CRASHES).isJsonObject()) {
            return intOrZero(opsCache.getAsJsonObject(OpsCacheSchema.CRASHES), OpsCacheSchema.CRASHES_UNREVIEWED);
        }
        return 0;
    }

    /** When the unreviewed reports were written, newest first. The newest {@code unreviewed} rows that are not acknowledged. */
    private static List<Long> unreviewedCrashTimes(JsonObject opsCache, int unreviewed) {
        List<Long> times = new ArrayList<>();
        if (unreviewed <= 0 || opsCache == null || !opsCache.has(OpsCacheSchema.CRASHES)
                || !opsCache.get(OpsCacheSchema.CRASHES).isJsonObject()) {
            return times;
        }
        JsonObject block = opsCache.getAsJsonObject(OpsCacheSchema.CRASHES);
        if (!block.has(OpsCacheSchema.CRASHES_ENTRIES) || !block.get(OpsCacheSchema.CRASHES_ENTRIES).isJsonArray()) {
            return times;
        }
        for (JsonElement el : block.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES)) {
            if (!el.isJsonObject() || Json.bool(el.getAsJsonObject(), "acknowledged", false)) {
                continue;
            }
            long epoch = crashEpoch(el.getAsJsonObject());
            if (epoch > 0) {
                times.add(epoch);
            }
        }
        times.sort(java.util.Comparator.reverseOrder());
        return times.size() > unreviewed ? new ArrayList<>(times.subList(0, unreviewed)) : times;
    }

    /** "25 Nov", or "25 Nov to 30 Nov" when the reports span days. Null when no time is known. */
    private static String whenText(List<Long> times, ZoneId zone) {
        if (times.isEmpty()) {
            return null;
        }
        long oldest = times.get(times.size() - 1);
        long newest = times.get(0);
        String from = SHORT_DAY.format(Instant.ofEpochSecond(oldest).atZone(zone));
        String to = SHORT_DAY.format(Instant.ofEpochSecond(newest).atZone(zone));
        if (from.equals(to)) {
            return from;
        }
        return RulebookText.say("text.digest.date.range", RulebookText.values("from", from, "to", to));
    }

    /**
     * The one sentence at the top. It names old unreviewed crashes first, because they are what sets the grade, and says
     * why a grade that is not Healthy is what it is. Dates are for people ("25 Nov").
     */
    private static String buildHeadline(String gradeWord, String grade, JsonObject crashes, int unreviewed,
                                        List<Long> unreviewedTimes, ZoneId zone) {
        int week = intOrZero(crashes, "count");
        boolean notHealthy = gradeRank(grade) > 0;
        StringBuilder sb = new StringBuilder();
        if (unreviewed > 0) {
            String when = whenText(unreviewedTimes, zone);
            if (unreviewed == 1) {
                sb.append(when != null
                        ? RulebookText.say("text.digest.headline.unreviewed_one", RulebookText.values("when", when))
                        : RulebookText.say("text.digest.headline.unreviewed_one_nodate", RulebookText.values()));
            } else {
                sb.append(when != null
                        ? RulebookText.say("text.digest.headline.unreviewed_many",
                                RulebookText.values("count", unreviewed, "when", when))
                        : RulebookText.say("text.digest.headline.unreviewed_many_nodate",
                                RulebookText.values("count", unreviewed)));
            }
            if (notHealthy) {
                sb.append(RulebookText.say("text.digest.headline.grade_because", RulebookText.values("grade", gradeWord)));
            }
            sb.append('.');
            sb.append(week == 0
                    ? RulebookText.say("text.digest.headline.no_new", RulebookText.values())
                    : RulebookText.say("text.digest.headline.new_some", RulebookText.values("count", week)));
        } else {
            sb.append(week == 0
                    ? RulebookText.say("text.digest.headline.quiet", RulebookText.values())
                    : RulebookText.say("text.digest.headline.crashes_some", RulebookText.values("count", week)));
            if (notHealthy) {
                sb.append(RulebookText.say("text.digest.headline.grade_after", RulebookText.values("grade", gradeWord)));
            }
        }
        return sb.toString();
    }

    /** One short line per area that has data. {@code number} is the figure the line leads with. */
    private static JsonArray buildLines(JsonObject opsCache, JsonObject crashes, int unreviewed, JsonObject disk,
                                        JsonObject performance, JsonObject mods) {
        JsonArray out = new JsonArray();

        int week = intOrZero(crashes, "count");
        StringBuilder crash = new StringBuilder();
        Number crashNumber;
        if (unreviewed > 0) {
            crash.append(RulebookText.say("text.digest.line.crashes_unreviewed",
                    RulebookText.values("unreviewed", unreviewed, "week", week)));
            crashNumber = unreviewed;
        } else if (week > 0) {
            crash.append(RulebookText.say("text.digest.line.crashes_week", RulebookText.values("count", week)));
            crashNumber = week;
        } else {
            crash.append(RulebookText.say("text.digest.line.crashes_none", RulebookText.values()));
            crashNumber = 0;
        }
        if (week > 0 && crashes.has("top_mod_id")) {
            String mod = modName(opsCache, crashes.get("top_mod_id").getAsString());
            crash.append(week == 1
                    ? RulebookText.say("text.digest.line.crashes_top_one", RulebookText.values("mod", mod))
                    : RulebookText.say("text.digest.line.crashes_top", RulebookText.values("mod", mod)));
        }
        addLine(out, "crashes", crash.toString(), crashNumber);

        JsonObject startup = block(opsCache, "startup_profile");
        if (startup != null && startup.has("warning_event_count") && startup.get("warning_event_count").isJsonPrimitive()) {
            int warnings = intOrZero(startup, "warning_event_count");
            int fromMods = intOrZero(startup, "warning_mod_count");
            if (fromMods == 0 && startup.has("warning_mods") && startup.get("warning_mods").isJsonArray()) {
                fromMods = startup.getAsJsonArray("warning_mods").size();
            }
            String text = warnings == 0
                    ? RulebookText.say("text.digest.line.startup_none", RulebookText.values())
                    : fromMods > 0
                            ? RulebookText.say("text.digest.line.startup_mods",
                                    RulebookText.values("count", warnings, "mods", fromMods))
                            : RulebookText.say("text.digest.line.startup", RulebookText.values("count", warnings));
            addLine(out, "startup", text, warnings);
        }

        JsonObject modLog = block(opsCache, "mod_log_errors");
        JsonObject summary = modLog != null && modLog.has("summary") && modLog.get("summary").isJsonObject()
                ? modLog.getAsJsonObject("summary") : null;
        if (summary != null && intOrZero(summary, "mods") > 0) {
            int logLines = intOrZero(summary, "lines");
            int look = intOrZero(summary, "needs_action") + intOrZero(summary, "worth_a_look");
            String text = RulebookText.say("text.digest.line.mod_errors",
                    RulebookText.values("lines", logLines, "mods", intOrZero(summary, "mods")))
                    + (look == 1 ? RulebookText.say("text.digest.line.mod_errors_look_one", RulebookText.values())
                            : look > 1 ? RulebookText.say("text.digest.line.mod_errors_look_many",
                                    RulebookText.values("count", look))
                                    : RulebookText.say("text.digest.line.mod_errors_safe", RulebookText.values()));
            addLine(out, "mod_errors", text, logLines);
        }

        if (intOrZero(performance, "sample_minutes") > 0) {
            double mspt = performance.has("mspt_avg") ? performance.get("mspt_avg").getAsDouble() : 0;
            StringBuilder perf = new StringBuilder(RulebookText.say("text.digest.line.perf",
                    RulebookText.values("mspt", plainNumber(mspt))));
            String trend = performance.has("trend") ? performance.get("trend").getAsString() : "insufficient";
            double pct = performance.has("mspt_delta_pct") ? Math.abs(performance.get("mspt_delta_pct").getAsDouble()) : 0;
            String pctText = String.format(Locale.US, "%.0f", pct);
            switch (trend) {
                case "steady" -> perf.append(RulebookText.say("text.digest.line.perf_steady", RulebookText.values()));
                case "worse" -> perf.append(RulebookText.say("text.digest.line.perf_up", RulebookText.values("pct", pctText)));
                case "better" -> perf.append(RulebookText.say("text.digest.line.perf_down", RulebookText.values("pct", pctText)));
                default -> perf.append(RulebookText.say("text.digest.line.perf_insufficient", RulebookText.values()));
            }
            int slow = intOrZero(performance, "low_tps_minutes");
            if (slow > 0) {
                perf.append(RulebookText.say("text.digest.line.perf_slow", RulebookText.values("count", slow)));
            }
            addLine(out, "performance", perf.toString(), mspt);
        }

        List<String> diskParts = new ArrayList<>();
        Number diskNumber = null;
        if (disk.has("use_pct")) {
            double use = disk.get("use_pct").getAsDouble();
            diskParts.add(RulebookText.say("text.digest.line.disk_pct",
                    RulebookText.values("pct", String.format(Locale.US, "%.0f", use))));
            diskNumber = use;
        }
        if (disk.has("growth_gb_7d_est")) {
            double g = disk.get("growth_gb_7d_est").getAsDouble();
            if (Math.abs(g) >= 0.05) {
                String gb = String.format(Locale.US, "%.1f", Math.abs(g));
                diskParts.add(g > 0
                        ? RulebookText.say("text.digest.line.disk_grew", RulebookText.values("gb", gb))
                        : RulebookText.say("text.digest.line.disk_shrank", RulebookText.values("gb", gb)));
                if (diskNumber == null) {
                    diskNumber = g;
                }
            }
        }
        if (disk.has("days_until_full")) {
            diskParts.add(RulebookText.say("text.digest.line.disk_days", RulebookText.values("days",
                    String.format(Locale.US, "%.0f", disk.get("days_until_full").getAsDouble()))));
        }
        if (!diskParts.isEmpty()) {
            String joined = String.join(", ", diskParts);
            addLine(out, "disk", Character.toUpperCase(joined.charAt(0)) + joined.substring(1), diskNumber);
        }

        if (opsCache != null && opsCache.has(OpsCacheSchema.MODS_INVENTORY)) {
            if (mods.has("baseline")) {
                int tracked = intOrZero(mods, "tracked");
                addLine(out, "mods", RulebookText.say("text.digest.line.mods_baseline",
                        RulebookText.values("count", tracked)), tracked);
            } else {
                int added = intOrZero(mods, "added");
                int removed = intOrZero(mods, "removed");
                int changed = intOrZero(mods, "changed");
                List<String> parts = new ArrayList<>();
                if (added > 0) {
                    parts.add(RulebookText.say("text.digest.line.mods_added", RulebookText.values("count", added)));
                }
                if (removed > 0) {
                    parts.add(RulebookText.say("text.digest.line.mods_removed", RulebookText.values("count", removed)));
                }
                if (changed > 0) {
                    parts.add(RulebookText.say("text.digest.line.mods_updated", RulebookText.values("count", changed)));
                }
                String text = parts.isEmpty()
                        ? RulebookText.say("text.digest.line.mods_none", RulebookText.values())
                        : String.join(", ", parts);
                addLine(out, "mods", text, added + removed + changed);
            }
        }
        return out;
    }

    private static void addLine(JsonArray out, String area, String text, Number number) {
        JsonObject line = new JsonObject();
        line.addProperty("area", area);
        line.addProperty("text", text);
        if (number != null) {
            line.addProperty("number", number);
        }
        out.add(line);
    }

    private static JsonObject block(JsonObject opsCache, String key) {
        return opsCache != null && opsCache.has(key) && opsCache.get(key).isJsonObject()
                ? opsCache.getAsJsonObject(key) : null;
    }

    /** The name the owner knows a mod by, from the explainer's rows; the id when no row names it. */
    private static String modName(JsonObject opsCache, String modId) {
        JsonObject modLog = block(opsCache, "mod_log_errors");
        if (modLog != null && modLog.has("entries") && modLog.get("entries").isJsonArray()) {
            for (JsonElement el : modLog.getAsJsonArray("entries")) {
                if (el.isJsonObject() && modId.equals(Json.str(el.getAsJsonObject(), "mod_id", null))) {
                    String name = Json.str(el.getAsJsonObject(), "display_name", "");
                    if (!name.isBlank()) {
                        return name;
                    }
                }
            }
        }
        return modId;
    }

    private static String plainNumber(double v) {
        return v == Math.rint(v) ? String.format(Locale.US, "%.0f", v) : String.format(Locale.US, "%.1f", v);
    }

    /**
     * The one "Do this". An unreviewed crash comes first, because it holds the grade down. Then the mod error the
     * explainer says to fix. Then the top open issue, cut to one short sentence. Mod log issues are left out here:
     * the mod errors line and the explainer already cover them.
     */
    private static JsonObject buildDoThis(JsonObject opsCache, int unreviewed, String grade, ZoneId zone,
            int maxChars) {
        if (unreviewed > 0) {
            JsonObject action = new JsonObject();
            action.addProperty("code", "crash.unreviewed");
            action.addProperty("severity", gradeRank(grade) >= 2 ? "critical" : "warning");
            action.addProperty("message", unreviewed == 1
                    ? RulebookText.say("text.digest.do.review_one", RulebookText.values())
                    : RulebookText.say("text.digest.do.review_many", RulebookText.values("count", unreviewed)));
            action.addProperty("tab_link", "crashes");
            return action;
        }
        JsonObject fix = explainerAction(opsCache, zone, maxChars);
        return fix != null ? fix : topIssueAction(opsCache, zone, maxChars);
    }

    private static JsonObject explainerAction(JsonObject opsCache, ZoneId zone, int maxChars) {
        JsonObject modLog = block(opsCache, "mod_log_errors");
        if (modLog == null || !modLog.has("entries") || !modLog.get("entries").isJsonArray()) {
            return null;
        }
        JsonObject best = null;
        int bestTotal = -1;
        for (JsonElement el : modLog.getAsJsonArray("entries")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            if (!"fix_this".equals(Json.str(row, "verdict", "")) || Json.str(row, "reason", "").isBlank()) {
                continue;
            }
            int total = intOrZero(row, "total");
            if (total > bestTotal) {
                best = row;
                bestTotal = total;
            }
        }
        if (best == null) {
            return null;
        }
        JsonObject action = new JsonObject();
        action.addProperty("code", "mod.log." + Json.str(best, "mod_id", "mod"));
        action.addProperty("severity", "warning");
        action.addProperty("message", shortAction(Json.str(best, "reason", ""), zone, maxChars));
        action.addProperty("tab_link", "mods");
        return action;
    }

    private static JsonObject topIssueAction(JsonObject opsCache, ZoneId zone, int maxChars) {
        if (opsCache == null || !opsCache.has(OpsCacheSchema.ISSUES_LIVE)
                || !opsCache.get(OpsCacheSchema.ISSUES_LIVE).isJsonArray()) {
            return null;
        }
        JsonObject best = null;
        int bestRank = Integer.MAX_VALUE;
        long bestSeen = Long.MIN_VALUE;
        for (JsonElement el : opsCache.getAsJsonArray(OpsCacheSchema.ISSUES_LIVE)) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String status = row.has(IssuesLiveSchema.STATUS) ? row.get(IssuesLiveSchema.STATUS).getAsString() : "";
            if (!dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle.isOpenStatus(status)) {
                continue;
            }
            String id = row.has(IssuesLiveSchema.ID) && row.get(IssuesLiveSchema.ID).isJsonPrimitive()
                    ? row.get(IssuesLiveSchema.ID).getAsString() : null;
            if (dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink.isRulebookNotice(id)) {
                continue;
            }
            if (id != null && (id.startsWith("issue.mod.log.") || id.equals("issue.mod.data-files"))) {
                continue;
            }
            String severity = row.has(IssuesLiveSchema.SEVERITY)
                    ? row.get(IssuesLiveSchema.SEVERITY).getAsString() : "info";
            int rank = severityRank(severity);
            long seen = 0;
            if (row.has(IssuesLiveSchema.LAST_SEEN) && !row.get(IssuesLiveSchema.LAST_SEEN).isJsonNull()) {
                Instant t = TimeParse.parseTime(row.get(IssuesLiveSchema.LAST_SEEN).getAsString());
                if (t != null) {
                    seen = t.getEpochSecond();
                }
            }
            if (rank < bestRank || (rank == bestRank && seen > bestSeen)) {
                best = row;
                bestRank = rank;
                bestSeen = seen;
            }
        }
        if (best == null) {
            return null;
        }
        JsonObject action = new JsonObject();
        String code = best.has(IssuesLiveSchema.ID) && best.get(IssuesLiveSchema.ID).isJsonPrimitive()
                ? best.get(IssuesLiveSchema.ID).getAsString()
                : (best.has(IssuesLiveSchema.KEY) && best.get(IssuesLiveSchema.KEY).isJsonPrimitive()
                        ? best.get(IssuesLiveSchema.KEY).getAsString() : "issue");
        action.addProperty("code", code);
        action.addProperty("severity",
                best.has(IssuesLiveSchema.SEVERITY) ? best.get(IssuesLiveSchema.SEVERITY).getAsString() : "info");
        action.addProperty("message", shortAction(
                best.has(IssuesLiveSchema.MESSAGE) ? best.get(IssuesLiveSchema.MESSAGE).getAsString() : code, zone, maxChars));
        action.addProperty("tab_link", "issues");
        return action;
    }

    /**
     * One short sentence from a long issue message: the first sentence, cut before "for example" (the raw ids), at most
     * {@code maxChars} characters (limit.digest.action_max_chars), with any ISO date written as "Thu 10 Dec".
     */
    static String shortAction(String message, ZoneId zone, int maxChars) {
        String s = message == null ? "" : message.strip();
        String[] sentences = s.split("(?<=[.!?])\\s+", 2);
        s = sentences.length > 0 ? sentences[0] : s;
        int example = s.indexOf(", for example");
        if (example < 0) {
            example = s.indexOf(" for example ");
        }
        if (example > 0) {
            s = s.substring(0, example);
        }
        java.util.regex.Matcher m = ISO_DAY.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String day = m.group();
            try {
                day = LONG_DAY.format(LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                        Integer.parseInt(m.group(3))));
            } catch (RuntimeException ignored) {
                // keep the text as it came
            }
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(day));
        }
        m.appendTail(sb);
        s = sb.toString().strip();
        if (s.length() > maxChars) {
            int cut = Math.max(s.lastIndexOf(", ", maxChars), s.lastIndexOf(' ', maxChars));
            s = s.substring(0, cut > 40 ? cut : maxChars).strip();
        }
        if (!s.isEmpty() && ".!?".indexOf(s.charAt(s.length() - 1)) < 0) {
            s += ".";
        }
        return s;
    }

    private static String gradeTrend(String grade, String gradePrev) {
        if (gradePrev == null || gradePrev.isBlank() || "unknown".equalsIgnoreCase(gradePrev)) {
            return "unknown";
        }
        int cur = gradeRank(grade);
        int prev = gradeRank(gradePrev);
        if (cur < 0 || prev < 0) {
            return "unknown";
        }
        if (cur < prev) {
            return "improved";
        }
        if (cur > prev) {
            return "worse";
        }
        return "steady";
    }

    private static int gradeRank(String grade) {
        if (grade == null) {
            return -1;
        }
        return switch (grade.toLowerCase(Locale.ROOT)) {
            case "healthy" -> 0;
            case "degraded" -> 1;
            case "critical" -> 2;
            default -> -1;
        };
    }

    /** Sort rank, critical lowest. Unknown or null still ranks like info. */
    static int severityRank(String severity) {
        return 3 - Math.max(SeverityOrder.rank(severity), 1);
    }

    private static long rowEpoch(JsonObject row) {
        if (row == null || !row.has("ts") || row.get("ts").isJsonNull()) {
            return 0;
        }
        Instant t = TimeParse.parseTime(row.get("ts").getAsString());
        return t != null ? t.getEpochSecond() : 0;
    }

    private static long crashEpoch(JsonObject row) {
        if (row.has(OpsCacheSchema.ENTRY_MTIME) && !row.get(OpsCacheSchema.ENTRY_MTIME).isJsonNull()) {
            try {
                return row.get(OpsCacheSchema.ENTRY_MTIME).getAsLong();
            } catch (Exception ignored) {
                // fall through
            }
        }
        if (row.has("time") && !row.get("time").isJsonNull()) {
            Instant t = TimeParse.parseTime(row.get("time").getAsString());
            if (t != null) {
                return t.getEpochSecond();
            }
        }
        return 0;
    }

    private static Double rowDouble(JsonObject row, String key) {
        if (row == null || !row.has(key) || row.get(key).isJsonNull()) {
            return null;
        }
        try {
            return row.get(key).getAsDouble();
        } catch (Exception e) {
            return null;
        }
    }

    private static int intOrZero(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return 0;
        }
        try {
            return o.get(key).getAsInt();
        } catch (Exception e) {
            return 0;
        }
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static String capitalize(String s) {
        if (s == null || s.isBlank()) {
            return RulebookText.say("text.digest.grade_unknown", RulebookText.values());
        }
        return Character.toUpperCase(s.charAt(0)) + s.substring(1).toLowerCase(Locale.ROOT);
    }

    private static final class PerfStats {
        double msptAvg;
        int lowTpsMinutes;
        int sampleMinutes;
    }
}
