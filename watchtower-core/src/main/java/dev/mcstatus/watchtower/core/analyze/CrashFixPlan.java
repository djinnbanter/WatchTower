package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static dev.mcstatus.watchtower.core.analyze.CrashFixWords.blankToNull;
import static dev.mcstatus.watchtower.core.analyze.CrashFixWords.displayText;
import static dev.mcstatus.watchtower.core.analyze.CrashFixWords.mv;
import static dev.mcstatus.watchtower.core.analyze.CrashFixWords.truthyText;

/**
 * The crash fix plan the Desk used to build in {@code fix-plan.ts} and {@code helpers.ts}: the headline and
 * steps that need the installed mod versions, and the chip and kind filters. It starts from the words
 * {@link CrashFixWords} already put on the row. Each sentence is read from {@code rulebook/text/crash.yaml}.
 * The kind's family comes from the rules ({@code meta.family}) and is passed in, never read from a static.
 */
public final class CrashFixPlan {

    private CrashFixPlan() {}

    /** Crash kind ({@code result.type}) to family, read from the crash rules of a rulebook. */
    public static Map<String, String> familyByKind(Rulebook book) {
        Map<String, String> out = new LinkedHashMap<>();
        if (book == null) {
            return out;
        }
        for (Rule r : book.rules()) {
            if (!"crashes".equals(r.showsOn()) || r.disabled() || r.legacy()) {
                continue;
            }
            Object type = r.resultSpec().get("type");
            String family = r.meta().get("family");
            if (type != null && family != null) {
                out.putIfAbsent(String.valueOf(type), family);
            }
        }
        return out;
    }

    /** Adds {@code fix_plan} to the row. Changes no other field. */
    public static void fill(JsonObject row, JsonArray mods, Map<String, String> familyByKind) {
        fill(row, mods, familyByKind, null);
    }

    /** Same, with the memory steps worded for the owner's setup (see {@link #build(JsonObject, JsonArray, Map, List)}). */
    public static void fill(JsonObject row, JsonArray mods, Map<String, String> familyByKind, List<String> hostMemorySteps) {
        row.add("fix_plan", build(row, mods, familyByKind, hostMemorySteps));
    }

    /**
     * {@code {headline, steps, family, chip_label, chip_tone, filters}} for one crash row. {@code mods} is the
     * facts mod list (installed versions and the Modrinth target), or null.
     */
    public static JsonObject build(JsonObject row, JsonArray mods, Map<String, String> familyByKind) {
        return build(row, mods, familyByKind, null);
    }

    /**
     * Same, and {@code hostMemorySteps} (the memory steps for the owner's setup, from {@code HostMemorySteps}) are added
     * after the other steps of a crash whose category is about memory. Null or empty changes nothing. A step the plan
     * already holds is not added twice.
     */
    public static JsonObject build(JsonObject row, JsonArray mods, Map<String, String> familyByKind,
                                   List<String> hostMemorySteps) {
        Map<String, String> families = familyByKind == null ? Map.of() : familyByKind;
        CrashFixWords.Ctx c = new CrashFixWords.Ctx(row);
        String modId = c.modId;
        JsonObject modFix = c.modFix;

        List<String> relatedIds = relatedIds(modFix);
        if (c.isMixinConflict && modId != null && !modId.equals("create")
                && modId.toLowerCase(Locale.ROOT).contains("create") && !relatedIds.contains("create")) {
            relatedIds.add("create");
        }
        if (c.isMixinConflict && modId != null) {
            for (Dep d : deps(findMod(mods, modId))) {
                if (!d.mandatory) {
                    continue;
                }
                if (d.modId.matches("(?i)minecraft|neoforge|forge|fabricloader|fabric-api")) {
                    continue;
                }
                if (d.modId.equals(modId) || relatedIds.contains(d.modId)) {
                    continue;
                }
                relatedIds.add(d.modId);
            }
        }

        String modName = displayText(modId);
        JsonObject modRow = findMod(mods, modId);
        String installed = installedOf(modRow);
        String compatVer = targetOf(modFix, modRow);
        boolean primaryHasTarget = compatVer != null && (installed == null || !compatVer.equals(installed));
        String action = modFix == null ? null : CrashFixWords.stringOf(modFix.get("action"));

        Set<String> partnerUpdate = new LinkedHashSet<>();
        if (c.isMixinConflict) {
            for (String rid : relatedIds) {
                if ("pair_update".equals(action)) {
                    partnerUpdate.add(rid);
                } else if (Boolean.FALSE.equals(inRange(deps(modRow), rid)) && !primaryHasTarget) {
                    partnerUpdate.add(rid);
                }
            }
        } else if ("pair_update".equals(action)) {
            partnerUpdate.addAll(relatedIds);
        }

        // The other mods of the plan, in order, with what is installed and what they would move to.
        List<Partner> partners = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        seen.add(modId == null ? "" : modId);
        for (String id : relatedIds) {
            if (!seen.add(id)) {
                continue;
            }
            JsonObject r = findMod(mods, id);
            String inst = installedOf(r);
            String tgt = partnerUpdate.contains(id) ? targetOf(null, r) : null;
            boolean outdated = partnerUpdate.contains(id) && r != null && truthy(r.get("modrinth_outdated"));
            if (inst == null && tgt == null && !outdated) {
                continue;
            }
            partners.add(new Partner(id, displayText(id), inst, tgt));
        }

        // Steps: the server's, else what an old row carries; then the concrete version steps.
        List<String> steps = new ArrayList<>();
        JsonElement rawSteps = row.get("fix_steps");
        if (rawSteps != null && rawSteps.isJsonArray()) {
            for (JsonElement e : rawSteps.getAsJsonArray()) {
                String t = e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString().trim() : "";
                if (!t.isEmpty()) {
                    steps.add(t);
                }
            }
        }
        if (steps.isEmpty()) {
            if (modFix != null) {
                CrashFixWords.pushUnique(steps, truthyText(modFix.get("action_detail")), true);
                CrashFixWords.pushUnique(steps, truthyText(modFix.get("fix")), true);
                CrashFixWords.pushUnique(steps, truthyText(modFix.get("install_hint")), false);
            }
            JsonElement hints = row.get("fix_hints");
            if (hints != null && hints.isJsonArray()) {
                for (JsonElement h : hints.getAsJsonArray()) {
                    CrashFixWords.pushUnique(steps, truthyText(h), true);
                }
            }
            if (steps.isEmpty()) {
                CrashFixWords.pushUnique(steps, truthyText(row.get("likely_cause")), false);
            }
        }
        CrashFixWords.backupFirst(steps);
        int cap = CrashFixWords.stepCap(c, steps);
        List<String> capped = new ArrayList<>(steps.subList(0, Math.min(cap, steps.size())));
        capped = concreteSteps(capped, c, modId, modName, installed, compatVer, partners, cap);
        if (hostMemorySteps != null && !hostMemorySteps.isEmpty() && memoryCategory(row)) {
            // After the card's own steps and outside their cap; repeats and anything past three lines are left out.
            capped = dev.mcstatus.watchtower.core.panel.HostMemorySteps.appendTo(capped, hostMemorySteps);
        }

        // Headline: mixin version headline, the server's when it is marked first, the catalogue update
        // headline, the server's, the row's own plain English, then the title.
        String serverHeadline = blankToNull(CrashFixWords.stringOf(row.get("fix_headline")));
        boolean serverFirst = row.get("fix_headline_first") != null
                && row.get("fix_headline_first").isJsonPrimitive()
                && row.get("fix_headline_first").getAsJsonPrimitive().isBoolean()
                && row.get("fix_headline_first").getAsBoolean();
        String plain = truthyText(row, "plain_english");
        String plainUsable = plain != null && plain.length() <= 140 ? plain : null;

        Partner headPartner = null;
        for (Partner p : partners) {
            if (p.installed != null) {
                headPartner = p;
                break;
            }
        }
        String mixinHeadline = null;
        if (c.isMixinConflict && modId != null && (installed != null || compatVer != null)) {
            if (compatVer != null && installed != null) {
                mixinHeadline = headPartner != null
                        ? RulebookText.say("text.crash.headline.mixin_update_with_partner", RulebookText.values(
                                "mod", modName, "installed", installed, "version", compatVer,
                                "partner", headPartner.label, "partner_version", headPartner.installed))
                        : RulebookText.say("text.crash.headline.update_from_to", RulebookText.values(
                                "mod", modName, "installed", installed, "version", compatVer));
            } else if (compatVer != null) {
                mixinHeadline = RulebookText.say("text.crash.headline.update_to_version", mv(modName, compatVer));
            } else if (headPartner != null) {
                mixinHeadline = RulebookText.say("text.crash.headline.mixin_conflicts_with", RulebookText.values(
                        "mod", modName, "installed", installed,
                        "partner", headPartner.label, "partner_version", headPartner.installed));
            }
        }
        String modFixUpdateHeadline = null;
        if (plainUsable == null && ("update".equals(action) || "pair_update".equals(action))
                && compatVer != null && installed != null) {
            modFixUpdateHeadline = RulebookText.say("text.crash.headline.update_arrow", RulebookText.values(
                    "mod", modName, "installed", installed, "version", compatVer));
        }
        String headline = mixinHeadline;
        if (headline == null && serverFirst) {
            headline = serverHeadline;
        }
        if (headline == null) {
            headline = modFixUpdateHeadline;
        }
        if (headline == null) {
            headline = serverHeadline;
        }
        if (headline == null) {
            headline = plainUsable;
        }
        if (headline == null) {
            headline = titleFallback(row, c.failureKind);
        }
        headline = CrashFixWords.capHeadline(headline);

        JsonObject out = new JsonObject();
        out.addProperty("headline", headline);
        JsonArray stepArr = new JsonArray();
        capped.forEach(stepArr::add);
        out.add("steps", stepArr);
        chip(row, families, out);
        return out;
    }

    // ------------------------------------------------------------------ chip and filters

    /** The chip words for a family key; every id is a literal so the text report sees it. */
    private static String chipLabel(String key) {
        return switch (key) {
            case "killed" -> RulebookText.say("text.crash.chip.killed", RulebookText.values());
            case "hang" -> RulebookText.say("text.crash.chip.hang", RulebookText.values());
            case "host" -> RulebookText.say("text.crash.chip.host", RulebookText.values());
            case "mod" -> RulebookText.say("text.crash.chip.mod", RulebookText.values());
            default -> RulebookText.say("text.crash.chip.other", RulebookText.values());
        };
    }

    /**
     * True when the crash row is about running out of heap or native memory (its category names oom or memory), the
     * rows that get the host lines. A Metaspace crash is not: its fix is not a memory limit.
     */
    public static boolean memoryCategory(JsonObject row) {
        JsonElement catEl = row.get("category");
        String category = catEl == null || catEl.isJsonNull() ? "" : jsString(catEl).toLowerCase(Locale.ROOT);
        JsonElement kindEl = row.get("oom_kind");
        String oomKind = kindEl == null || kindEl.isJsonNull() ? "" : jsString(kindEl).toLowerCase(Locale.ROOT);
        if (category.contains("metaspace") || "metaspace".equals(oomKind)) {
            return false;
        }
        return category.contains("oom") || category.contains("memory");
    }

    private static void chip(JsonObject row, Map<String, String> families, JsonObject out) {
        JsonElement fk = row.get("failure_kind");
        String kind = fk == null || fk.isJsonNull() ? "" : jsString(fk).toLowerCase(Locale.ROOT);
        String ruleFamily = families.get(kind);
        JsonElement catEl = row.get("category");
        String category = catEl == null || catEl.isJsonNull() ? "" : jsString(catEl).toLowerCase(Locale.ROOT);

        boolean hang = "hang".equals(ruleFamily) || kind.startsWith("watchdog");
        boolean killed = kind.equals("external_kill") || "killed".equals(ruleFamily);
        boolean host = !hang && (killed || "host".equals(ruleFamily)
                || kind.equals("host_resource") || kind.startsWith("host") || kind.startsWith("world_nbt")
                || kind.equals("platform_mismatch") || kind.equals("env_lock")
                || category.contains("oom") || category.contains("memory") || category.contains("host"));
        boolean modRelated = "mod".equals(ruleFamily) || kind.startsWith("mod_") || kind.equals("loader")
                || truthy(row.get("primary_mod_id")) || truthy(row.get("suspect_mod_id")) || truthy(row.get("mod_fix"));

        String key;
        String tone;
        if (kind.equals("external_kill")) {
            key = "killed";
            tone = "danger";
        } else if (hang) {
            key = "hang";
            tone = "danger";
        } else if (host) {
            key = "host";
            tone = "danger";
        } else if (modRelated) {
            key = "mod";
            tone = "warn";
        } else {
            key = "other";
            tone = "neutral";
        }
        out.addProperty("family", key);
        out.addProperty("chip_label", chipLabel(key));
        out.addProperty("chip_tone", tone);
        JsonArray filters = new JsonArray();
        if (modRelated) {
            filters.add("mod");
        }
        if (hang) {
            filters.add("hang");
        }
        if (host) {
            filters.add("host");
        }
        out.add("filters", filters);
    }

    // ------------------------------------------------------------------ concrete version steps

    private static List<String> concreteSteps(List<String> steps, CrashFixWords.Ctx c, String modId, String modName,
                                              String installed, String target, List<Partner> partners, int cap) {
        if (!c.isMixinConflict && target == null) {
            return steps;
        }
        List<String> next = new ArrayList<>();
        for (String s : steps) {
            if (!CrashFixWords.isVagueVersionHint(s)) {
                next.add(s);
            }
        }
        next = CrashFixWords.collapseDuplicateUpdateSteps(next);
        String softKey = "update:" + CrashFixWords.stepKey(modName);
        if (modId != null && target != null && installed != null) {
            next.removeIf(s -> softKey.equals(CrashFixWords.updateStepSoftKey(s)));
            CrashFixWords.pushUnique(next, RulebookText.say("text.crash.step.update_from_to", RulebookText.values(
                    "mod", modName, "installed", installed, "version", target)), true);
        } else if (modId != null && target != null) {
            next.removeIf(s -> softKey.equals(CrashFixWords.updateStepSoftKey(s)));
            CrashFixWords.pushUnique(next, RulebookText.say("text.crash.step.update_to_version", mv(modName, target)), true);
        } else if (modId != null && installed != null && c.isMixinConflict) {
            CrashFixWords.pushUnique(next, RulebookText.say("text.crash.step.check_newer_build",
                    RulebookText.values("mod", modName, "installed", installed)), true);
        }
        if (c.isMixinConflict) {
            for (Partner p : partners) {
                if (p.installed != null && p.target != null && !p.installed.equals(p.target)) {
                    CrashFixWords.pushUnique(next, RulebookText.say("text.crash.step.then_update_partner",
                            RulebookText.values("mod", p.label, "installed", p.installed, "version", p.target)), true);
                }
            }
        }
        next = CrashFixWords.collapseDuplicateUpdateSteps(next);

        List<String> review = new ArrayList<>();
        List<String> body = new ArrayList<>();
        for (String s : next) {
            if (CrashFixWords.REVIEW.matcher(s).find()) {
                review.add(s);
            } else {
                body.add(s);
            }
        }
        if (review.isEmpty()) {
            return new ArrayList<>(body.subList(0, Math.min(cap, body.size())));
        }
        List<String> out = new ArrayList<>(body.subList(0, Math.min(cap - 1, body.size())));
        out.add(review.get(review.size() - 1));
        return out;
    }

    private record Partner(String id, String label, String installed, String target) {}

    // ------------------------------------------------------------------ the mod catalogue

    private record Dep(String modId, boolean mandatory, String inRange) {}

    private static List<String> relatedIds(JsonObject modFix) {
        List<String> out = new ArrayList<>();
        JsonElement raw = modFix == null ? null : modFix.get("related_mods");
        if (raw == null || !raw.isJsonArray()) {
            return out;
        }
        for (JsonElement r : raw.getAsJsonArray()) {
            String id = null;
            if (r.isJsonPrimitive() && r.getAsJsonPrimitive().isString()) {
                id = r.getAsString();
            } else if (r.isJsonObject()) {
                id = truthyText(r.getAsJsonObject(), "id");
                if (id == null) {
                    id = truthyText(r.getAsJsonObject(), "mod_id");
                }
            }
            if (id != null && !id.isEmpty()) {
                out.add(id);
            }
        }
        return out;
    }

    private static JsonObject findMod(JsonArray mods, String id) {
        if (id == null || mods == null) {
            return null;
        }
        for (JsonElement e : mods) {
            if (!e.isJsonObject()) {
                continue;
            }
            JsonObject m = e.getAsJsonObject();
            JsonElement key = m.get("id");
            if (key == null || key.isJsonNull()) {
                key = m.get("mod_id");
            }
            if (key != null && key.isJsonPrimitive() && key.getAsJsonPrimitive().isString()
                    && key.getAsString().equals(id)) {
                return m;
            }
        }
        return null;
    }

    private static String firstNonNull(JsonObject o, String... keys) {
        if (o == null) {
            return null;
        }
        for (String k : keys) {
            JsonElement e = o.get(k);
            if (e != null && !e.isJsonNull()) {
                return jsString(e);
            }
        }
        return null;
    }

    private static String installedOf(JsonObject modRow) {
        return blankToNull(firstNonNull(modRow, "version", "mod_version", "display_version"));
    }

    private static String targetOf(JsonObject modFix, JsonObject modRow) {
        String v = firstNonNull(modFix, "modrinth_compatible_version_number");
        if (v == null) {
            v = firstNonNull(modRow, "modrinth_compatible_version_number");
        }
        return blankToNull(v);
    }

    private static List<Dep> deps(JsonObject modRow) {
        List<Dep> out = new ArrayList<>();
        JsonElement raw = modRow == null ? null : modRow.get("dependencies");
        if (raw == null || !raw.isJsonArray()) {
            return out;
        }
        for (JsonElement e : raw.getAsJsonArray()) {
            if (!e.isJsonObject()) {
                continue;
            }
            JsonObject d = e.getAsJsonObject();
            String id = firstNonNull(d, "modId", "mod_id");
            id = id == null ? "" : id.trim();
            if (id.isEmpty()) {
                continue;
            }
            JsonElement mand = d.get("mandatory");
            boolean notFalse = !(mand != null && mand.isJsonPrimitive() && mand.getAsJsonPrimitive().isBoolean()
                    && !mand.getAsBoolean());
            String type = truthyText(d, "type");
            String normType = type == null ? "" : type.toLowerCase(Locale.ROOT);
            boolean nonMandatoryType = "optional".equals(normType)
                    || "incompatible".equals(normType)
                    || "discouraged".equals(normType);
            boolean mandatory = notFalse && !nonMandatoryType;
            JsonElement ir = d.get("in_range");
            String inRange = ir != null && ir.isJsonPrimitive() && ir.getAsJsonPrimitive().isString()
                    ? ir.getAsString().trim().toLowerCase(Locale.ROOT) : null;
            out.add(new Dep(id, mandatory, inRange));
        }
        return out;
    }

    /** The server's yes / no for "is the installed version inside the range this jar declares"; null for unknown. */
    private static Boolean inRange(List<Dep> deps, String partnerId) {
        for (Dep d : deps) {
            if (d.modId.equals(partnerId)) {
                if ("yes".equals(d.inRange)) {
                    return Boolean.TRUE;
                }
                if ("no".equals(d.inRange)) {
                    return Boolean.FALSE;
                }
                return null;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ small helpers

    private static String titleFallback(JsonObject row, String failureKind) {
        JsonElement t = row.get("title");
        if (t != null && t.isJsonPrimitive() && t.getAsJsonPrimitive().isString() && !t.getAsString().trim().isEmpty()) {
            return t.getAsString();
        }
        String kind = failureKind == null ? "" : failureKind.trim();
        if (!kind.isEmpty()) {
            return kind.replace('_', ' ');
        }
        return RulebookText.say("text.crash.title.crash", RulebookText.values());
    }

    /** {@code String(x)} for a JSON primitive; whole numbers print without a decimal point. */
    private static String jsString(JsonElement e) {
        if (e.isJsonPrimitive()) {
            JsonPrimitive p = e.getAsJsonPrimitive();
            if (p.isNumber()) {
                double d = p.getAsDouble();
                if (d == Math.rint(d) && !Double.isInfinite(d)) {
                    return String.valueOf((long) d);
                }
            }
            return p.getAsString();
        }
        return e.toString();
    }

    /** JavaScript truthiness of a JSON value. */
    private static boolean truthy(JsonElement e) {
        if (e == null || e.isJsonNull()) {
            return false;
        }
        if (e.isJsonPrimitive()) {
            JsonPrimitive p = e.getAsJsonPrimitive();
            if (p.isString()) {
                return !p.getAsString().isEmpty();
            }
            if (p.isBoolean()) {
                return p.getAsBoolean();
            }
            double d = p.getAsDouble();
            return d != 0 && !Double.isNaN(d);
        }
        return true;
    }
}
