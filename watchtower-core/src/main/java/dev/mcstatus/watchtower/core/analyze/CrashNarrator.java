package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import dev.mcstatus.watchtower.core.collect.log.LogFatalCrash;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import dev.mcstatus.watchtower.core.report.SupportRedactor;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Plain-English crash narratives from parsed crash report fields.
 */
public final class CrashNarrator {

    public record Narrative(
            String plainEnglish,
            String likelyCause,
            String confidence,
            JsonArray fixHints,
            boolean manualReview) {
    }

    private CrashNarrator() {
    }

    /** The sentence a kind rule says for itself, chosen by its id and never by a word in the text; null for the rest. */
    private static String ruleSentence(CrashClassifier.Classification classification) {
        if (classification.details() == null || !classification.details().has("narrator_rule")) {
            return null;
        }
        // text-ids: text.crash.narrator.registry_duplicate, text.crash.narrator.registry_unbound
        return switch (classification.details().get("narrator_rule").getAsString()) {
            case "crash.mod.duplicate-registry-key" ->
                    RulebookText.say("text.crash.narrator.registry_duplicate", RulebookText.values());
            case "crash.mod.intdyn-unbound" ->
                    RulebookText.say("text.crash.narrator.registry_unbound", RulebookText.values());
            default -> null;
        };
    }

    public static Narrative narrate(JsonObject crash, JsonArray mods) {
        return narrate(crash, mods, CrashClassifier.ClassifyContext.empty());
    }

    public static Narrative narrate(JsonObject crash, JsonArray mods, CrashClassifier.ClassifyContext ctx) {
        return narrate(crash, mods, ctx, null);
    }

    /**
     * Same words, from a kind the caller already worked out with the same context, so the rules do not run a
     * second time on the crash. {@code knownKind} null works the kind out here.
     */
    public static Narrative narrate(JsonObject crash, JsonArray mods, CrashClassifier.ClassifyContext ctx,
                                    CrashClassifier.Classification knownKind) {
        String exception = Json.str(crash, "exception", null);
        String root = Json.str(crash, "root_exception", null);
        String causedBy = Json.str(crash, "caused_by", null);
        String modFile = Json.str(crash, "mod_file", null);
        String summary = Json.str(crash, "summary", null);
        String failure = Json.str(crash, "failure_message", null);
        String description = Json.str(crash, "description", null);
        String file = Json.str(crash, "file", null);
        String time = Json.str(crash, "time", null);
        Integer watchdogMs = crash.has("watchdog_tick_ms") && !crash.get("watchdog_tick_ms").isJsonNull()
                ? crash.get("watchdog_tick_ms").getAsInt() : null;

        String combined = ((exception != null ? exception : "") + " "
                + (modFile != null ? modFile : "") + " "
                + (summary != null ? summary : "") + " "
                + (failure != null ? failure : "") + " "
                + (description != null ? description : "")).toLowerCase(Locale.ROOT);

        CrashClassifier.ClassifyContext classifyCtx = ctx;
        if (knownKind == null && (classifyCtx == null || classifyCtx.mixinIndex() == null)) {
            MixinConfigIndex index = MixinConfigIndex.fromMods(mods);
            classifyCtx = new CrashClassifier.ClassifyContext(
                    mods,
                    index,
                    classifyCtx != null && classifyCtx.bootFailed(),
                    classifyCtx != null ? classifyCtx.classIndex() : null);
        }
        CrashClassifier.Classification classification = knownKind != null ? knownKind
                : CrashClassifier.classify(crash, classifyCtx);
        String suspect = classification.suspectModId();
        if (suspect == null) {
            suspect = classification.primaryModId();
        }
        // With two or more failed mods, or an owner nothing proves, a mod file line is about one of them only.
        if (suspect == null && modFile != null && !modFile.isBlank() && !CrashClassifier.severalFailed(crash)
                && !CrashClassifier.ownerUnclear(crash)) {
            suspect = CrashClassifier.sanitizeModId(modFile, CrashClassifier.installedIdSet(mods));
        }
        String failureKind = classification.failureKind();
        String rowFailureKind = LegacyKindMap.mappedKind(crash);
        if (CrashClassifier.FK_WATCHDOG_FOLLOWUP.equals(rowFailureKind)) {
            failureKind = rowFailureKind;
        }
        String stallMod = classification.stallModId();

        if (classification.details() != null && classification.details().has("narrator_rule")
                && "crash.world.data-file-corrupt".equals(classification.details().get("narrator_rule").getAsString())) {
            // text-ids: text.crash.narrator.data_file_corrupt, text.crash.narrator.cause_data_file_corrupt
            return new Narrative(
                    RulebookText.say("text.crash.narrator.data_file_corrupt", RulebookText.values()),
                    RulebookText.say("text.crash.narrator.cause_data_file_corrupt", RulebookText.values()),
                    "medium",
                    classification.fixHints(),
                    false);
        }

        String host = classification.details() == null ? null
                : dev.mcstatus.watchtower.core.rules.CrashKindRules.HOST_FILE_RULES.get(Json.str(classification.details(), "narrator_rule", ""));
        if (host != null) {
            // text-ids: text.crash.narrator.disk_full, text.crash.narrator.open_files, text.crash.narrator.file_access
            // text-ids: text.crash.narrator.cause_disk_full, text.crash.narrator.cause_open_files, text.crash.narrator.cause_file_access
            return new Narrative(
                    RulebookText.say("text.crash.narrator." + host, RulebookText.values()),
                    RulebookText.say("text.crash.narrator." + "cause_" + host, RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }

        if (classification.details() != null && classification.details().has("narrator_rule")
                && "crash.mod.kotlin-missing-library".equals(classification.details().get("narrator_rule").getAsString())) {
            // text-ids: text.crash.narrator.kotlin_missing_library, text.crash.narrator.cause_kotlin_missing_library
            return new Narrative(
                    RulebookText.say("text.crash.narrator.kotlin_missing_library", RulebookText.values()),
                    RulebookText.say("text.crash.narrator.cause_kotlin_missing_library", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }

        if (classification.details() != null && classification.details().has("dynamic_summary")) {
            JsonObject details = classification.details();
            return new Narrative(
                    Json.str(details, "dynamic_summary", ""),
                    Json.str(details, "dynamic_title", RulebookText.say("text.crash.narrator.cause_unknown", RulebookText.values())),
                    Json.str(details, "dynamic_confidence", "high"),
                    classification.fixHints(),
                    false);
        }

        if (CrashClassifier.listedKind(crash, failureKind)) {
            return modLoadFailed("mod_load_generic", crash, null, failure, classification);
        }

        if (CrashClassifier.FK_MOD_LOAD_MIXIN.equals(failureKind)) {
            String config = classification.details() != null && classification.details().has("mixin_config")
                    ? classification.details().get("mixin_config").getAsString() : null;
            boolean injection = classification.details() != null && classification.details().has("mixin_failure");
            String plain;
            // With a config named, only the owner of that config is said. The mod of a frame is not.
            String configOwner = config != null ? classification.suspectModId() : suspect;
            String textOwner = injection ? Json.str(classification.details(), "mixin_owner", null) : configOwner;
            if (injection) {
                plain = textOwner != null
                        ? RulebookText.say("text.crash.narrator.mixin_inject_with_mod", RulebookText.values("mod", textOwner))
                        : RulebookText.say("text.crash.narrator.mixin_inject_generic", RulebookText.values());
            } else if (configOwner != null && config != null) {
                plain = RulebookText.say("text.crash.narrator.mixin_load_with_mod", RulebookText.values("config", config, "mod", configOwner));
            } else if (config != null) {
                plain = RulebookText.say("text.crash.narrator.mixin_load_config_only", RulebookText.values("config", config));
            } else {
                plain = RulebookText.say("text.crash.narrator.mixin_load_generic", RulebookText.values());
            }
            return new Narrative(
                    plain,
                    RulebookText.say("text.crash.narrator.cause_mixin_load", RulebookText.values()),
                    textOwner != null ? "high" : "medium",
                    classification.fixHints(),
                    false);
        }

        if (CrashClassifier.FK_MOD_LOAD_MIXIN_CONFLICT.equals(failureKind)) {
            String conflict = classification.details() != null
                    && classification.details().has("conflict_mod_id")
                    ? classification.details().get("conflict_mod_id").getAsString() : null;
            String plain = conflict != null && suspect != null
                    ? RulebookText.say("text.crash.narrator.mixin_conflict_pair", RulebookText.values("mod", suspect, "other", conflict))
                    : RulebookText.say("text.crash.narrator.mixin_conflict_generic", RulebookText.values());
            return new Narrative(plain, RulebookText.say("text.crash.narrator.cause_mixin_conflict", RulebookText.values()), "high",
                    classification.fixHints(), false);
        }

        if (CrashClassifier.FK_MOD_LOAD_CONFIG.equals(failureKind)) {
            return new Narrative(
                    RulebookText.say("text.crash.narrator.config_corrupt", RulebookText.values()),
                    RulebookText.say("text.crash.narrator.cause_config_corrupt", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }

        if (CrashClassifier.FK_MOD_LOAD_ASSET.equals(failureKind)) {
            String loc = classification.details() != null && classification.details().has("invalid_location")
                    ? classification.details().get("invalid_location").getAsString() : RulebookText.say("text.crash.narrator.asset_location_default", RulebookText.values());
            return new Narrative(
                    RulebookText.say("text.crash.narrator.asset_invalid", RulebookText.values("location", loc)),
                    RulebookText.say("text.crash.narrator.cause_asset_invalid", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }

        if (CrashClassifier.FK_MOD_LOAD_DUPLICATE.equals(failureKind)) {
            return new Narrative(
                    RulebookText.say("text.crash.narrator.duplicate_mods", RulebookText.values()),
                    RulebookText.say("text.crash.narrator.cause_duplicate_mods", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }

        if (CrashClassifier.FK_MOD_LOAD_WORLDGEN.equals(failureKind)) {
            return new Narrative(
                    RulebookText.say("text.crash.narrator.worldgen_cycle", RulebookText.values()),
                    RulebookText.say("text.crash.narrator.cause_worldgen_cycle", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }

        if (CrashClassifier.FK_MOD_LOAD_COMPAT.equals(failureKind)) {
            return new Narrative(
                    RulebookText.say("text.crash.narrator.ferritecore_compat", RulebookText.values()),
                    RulebookText.say("text.crash.narrator.cause_ferritecore_compat", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }

        if (CrashClassifier.FK_MOD_LOAD_ECOSYSTEM.equals(failureKind)) {
            String mod = suspect != null ? suspect : RulebookText.say("text.crash.narrator.ecosystem_default", RulebookText.values());
            return new Narrative(
                    RulebookText.say("text.crash.narrator.ecosystem_mismatch", RulebookText.values("mod", mod)),
                    RulebookText.say("text.crash.narrator.cause_ecosystem_mismatch", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }

        if (CrashClassifier.FK_MOD_LOAD_SCRIPT.equals(failureKind)) {
            return new Narrative(
                    RulebookText.say("text.crash.narrator.kubejs_script", RulebookText.values()),
                    RulebookText.say("text.crash.narrator.cause_kubejs_script", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }

        JsonObject pairDetails = classification.details();
        if (CrashClassifier.FK_MOD_LOAD_DEPENDENCY.equals(failureKind) && pairDetails != null
                && pairDetails.has("dependency_pairs")) {
            java.util.List<String> items = new java.util.ArrayList<>();
            pairDetails.getAsJsonArray("dependency_pairs").forEach(e -> {
                JsonObject row = e.getAsJsonObject();
                String requirer = row.get("mod").getAsString();
                String dep = CrashClassifier.dependencyName(row.get("dependency").getAsString());
                String version = row.get("version").getAsString();
                String range = Json.str(row, "range", lowerRange(version));
                String has = Json.str(row, "installed_version", null);
                if (has != null) {
                    items.add(RulebookText.say("text.crash.narrator.dependency_pair_has",
                            RulebookText.values("requirer", requirer, "dep", dep, "range", range, "has", has)));
                } else if (row.has("installed_version")) {
                    items.add(RulebookText.say("text.crash.narrator.dependency_pair_missing",
                            RulebookText.values("requirer", requirer, "dep", dep, "range", range)));
                } else {
                    items.add(RulebookText.say("text.crash.narrator.dependency_pair",
                            RulebookText.values("requirer", requirer, "dep", dep, "range", range)));
                }
            });
            String also = !pairDetails.has("requirement_lines") ? "" : " " + RulebookText.say("text.crash.narrator.dependency_also",
                    RulebookText.values("reason", quotedLines(pairDetails)));
            return new Narrative(
                    RulebookText.say("text.crash.narrator.dependency_pairs", RulebookText.values("list", String.join("; ", items))) + also,
                    RulebookText.say("text.crash.narrator.cause_dependency_unclear", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }

        if ("mod_client_on_server".equals(failureKind)) {
            if (crash.has("failed_mods") && crash.get("failed_mods").isJsonArray() && crash.getAsJsonArray("failed_mods").size() > 1) {
                return modLoadFailed("mod_load_generic", crash, suspect, failure, classification);
            }
            return new Narrative(
                    suspect != null
                            ? RulebookText.say("text.crash.narrator.client_on_server_mod", RulebookText.values("mod", suspect))
                            : RulebookText.say("text.crash.narrator.client_on_server", RulebookText.values()),
                    RulebookText.say("text.crash.client_on_server.title", RulebookText.values()),
                    suspect != null ? "high" : "medium",
                    classification.fixHints().size() > 0 ? classification.fixHints() : toArray(List.of(
                            RulebookText.say("text.crash.hint.backup_first", RulebookText.values()),
                            RulebookText.say("text.crash.client_on_server.find", RulebookText.values()))),
                    false);
        }

        String[] loadFailures = failure == null ? new String[0] : failure.split("\\R");
        if ((CrashClassifier.FK_MOD_LOAD_DEPENDENCY.equals(failureKind) || CrashClassifier.FK_MOD_LOAD_FAILED.equals(failureKind))
                && loadFailures.length > 1) {
            java.util.List<String> items = new java.util.ArrayList<>();
            for (String f : loadFailures) {
                items.add(shortFile(SupportRedactor.redactLine(f)));
            }
            return new Narrative(
                    RulebookText.say("text.crash.narrator.mod_load_many", RulebookText.values(
                            "count", String.valueOf(items.size()), "list", String.join("; ", items))),
                    RulebookText.say("text.crash.narrator.cause_mod_load", RulebookText.values()),
                    "high",
                    classification.fixHints().size() > 0 ? classification.fixHints() : hintsModLoad(suspect, failure),
                    false);
        }

        JsonObject depDetails = classification.details();
        if (CrashClassifier.FK_MOD_LOAD_DEPENDENCY.equals(failureKind)
                && depDetails != null && depDetails.has("requirement_lines")) {
            String reason = quotedLines(depDetails);
            return new Narrative(
                    suspect != null
                            ? RulebookText.say("text.crash.narrator.mod_load_reason", RulebookText.values("mod", suspect, "reason", reason))
                            : RulebookText.say("text.crash.narrator.mod_load_unnamed_reason", RulebookText.values("reason", reason)),
                    RulebookText.say("text.crash.narrator.cause_dependency_unclear", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }
        if (CrashClassifier.FK_MOD_LOAD_DEPENDENCY.equals(failureKind)
                && depDetails != null && depDetails.has("missing_mod_id")) {
            String dep = CrashClassifier.dependencyName(depDetails.get("missing_mod_id").getAsString());
            boolean bounded = depDetails.has("range");
            String range = Json.str(depDetails, "range", lowerRange(depDetails.get("min_version").getAsString()));
            boolean known = depDetails.has("installed_version");
            String has = known && !depDetails.get("installed_version").isJsonNull()
                    ? depDetails.get("installed_version").getAsString()
                    : null;
            String who = suspect != null ? suspect : RulebookText.say("text.crash.narrator.who_default", RulebookText.values());
            String plain = !known
                    ? RulebookText.say("text.crash.narrator.dependency_unknown_installed",
                            RulebookText.values("who", who, "dep", dep, "range", range))
                    : has != null
                            ? RulebookText.say("text.crash.narrator.dependency_too_old",
                                    RulebookText.values("who", who, "dep", dep, "range", range, "has", has))
                            : RulebookText.say("text.crash.narrator.dependency_not_installed",
                                    RulebookText.values("who", who, "dep", dep, "range", range));
            String cause = has != null && bounded ? RulebookText.say("text.crash.narrator.cause_dependency_range", RulebookText.values())
                    : has != null ? RulebookText.say("text.crash.narrator.cause_dependency_too_old", RulebookText.values())
                    : known ? RulebookText.say("text.crash.narrator.cause_dependency_missing", RulebookText.values())
                    : RulebookText.say("text.crash.narrator.cause_dependency_unclear", RulebookText.values());
            return new Narrative(plain, cause, "high", classification.fixHints(), false);
        }

        if (CrashClassifier.FK_MOD_LOAD_DEPENDENCY.equals(failureKind)) {
            String provider = depDetails != null ? Json.str(depDetails, "required_provider", null) : null;
            String providerMod = suspect != null ? suspect : depDetails != null ? Json.str(depDetails, "mod_file", null) : null;
            if (provider != null && providerMod != null) {
                return new Narrative(
                        RulebookText.say("text.crash.narrator.mod_load_provider",
                                RulebookText.values("mod", providerMod, "provider", provider)),
                        RulebookText.say("text.crash.narrator.cause_mod_load", RulebookText.values()),
                        suspect != null ? "high" : "medium", classification.fixHints(), false);
            }
            if (failure != null && failure.strip().matches("fml\\.modloading(?:issue)?\\.missingdependency")) {
                return new Narrative(
                        suspect != null
                                ? RulebookText.say("text.crash.narrator.dependency_unstated_mod", RulebookText.values("mod", suspect))
                                : RulebookText.say("text.crash.narrator.dependency_unstated", RulebookText.values()),
                        RulebookText.say("text.crash.narrator.cause_dependency_unclear", RulebookText.values()),
                        suspect != null ? "high" : "medium",
                        classification.fixHints().size() > 0 ? classification.fixHints() : hintsModLoad(suspect, failure),
                        false);
            }
            return modLoadFailed("mod_load_dependency", crash, suspect, failure, classification);
        }

        if (CrashClassifier.FK_PLATFORM_MISMATCH.equals(failureKind)) {
            JsonObject java = classification.details() != null && classification.details().has("java_mismatch")
                    ? classification.details().getAsJsonObject("java_mismatch") : null;
            if (classification.details() != null && classification.details().has("java_too_new")) {
                return new Narrative(
                        RulebookText.say("text.crash.narrator.java_too_new", RulebookText.values(
                                "needs", classification.details().get("compiled_java").getAsString())),
                        RulebookText.say("text.crash.narrator.cause_java_too_new", RulebookText.values()),
                        "high",
                        classification.fixHints(),
                        false);
            }
            return new Narrative(
                    java == null || !java.has("runtime_java") ? RulebookText.say("text.crash.narrator.java_version_mismatch", RulebookText.values())
                            : RulebookText.say("text.crash.narrator.java_version_mismatch_versions", RulebookText.values(
                                    "needs", java.get("compiled_java").getAsString(), "runs", java.get("runtime_java").getAsString())),
                    RulebookText.say("text.crash.narrator.cause_java_version_mismatch", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }

        if (CrashClassifier.FK_ENV_LOCK.equals(failureKind)) {
            return new Narrative(
                    RulebookText.say("text.crash.narrator.file_locked", RulebookText.values()),
                    RulebookText.say("text.crash.narrator.cause_file_locked", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }

        if (CrashClassifier.FK_WORLD_NBT_CORRUPT.equals(failureKind)) {
            return new Narrative(
                    RulebookText.say("text.crash.narrator.world_data_corrupt", RulebookText.values()),
                    RulebookText.say("text.crash.narrator.cause_world_data_corrupt", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }

        if (isWatchdog(combined, exception, root)
                || CrashClassifier.FK_WATCHDOG.equals(failureKind)
                || CrashClassifier.FK_WATCHDOG_PREGEN.equals(failureKind)
                || CrashClassifier.FK_WATCHDOG_FOLLOWUP.equals(failureKind)) {
            int ms = watchdogMs != null ? watchdogMs : 60000;
            int sec = Math.max(1, ms / 1000);
            if (CrashClassifier.FK_WATCHDOG_PREGEN.equals(failureKind)) {
                String stall = stallMod != null ? stallMod : RulebookText.say("text.crash.narrator.stall_default", RulebookText.values());
                return new Narrative(
                    RulebookText.say("text.crash.narrator.tick_hang_pregen", RulebookText.values("stall", stall, "seconds", String.valueOf(sec))),
                    RulebookText.say("text.crash.narrator.cause_tick_hang_pregen", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
            }
            return new Narrative(
                    RulebookText.say("text.crash.narrator.server_hung", RulebookText.values("seconds", String.valueOf(sec))),
                    RulebookText.say("text.crash.narrator.cause_server_hung", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }

        if (CrashClassifier.isOom(combined) || (CrashClassifier.FK_HOST_RESOURCE.equals(failureKind)
                && classification.details() != null && classification.details().has("oom_kind"))) {
            String oomKind = classification.details() != null && classification.details().has("oom_kind")
                    ? classification.details().get("oom_kind").getAsString() : "heap";
            if ("metaspace".equals(oomKind)) {
                return new Narrative(
                        RulebookText.say("text.crash.narrator.oom_metaspace", RulebookText.values()),
                        RulebookText.say("text.crash.narrator.cause_oom_metaspace", RulebookText.values()),
                        "high",
                        classification.fixHints(),
                        false);
            }
            if ("native".equals(oomKind)) {
                return new Narrative(
                        RulebookText.say("text.crash.narrator.oom_native", RulebookText.values()),
                        RulebookText.say("text.crash.narrator.cause_oom_native", RulebookText.values()),
                        "high",
                        classification.fixHints(),
                        false);
            }
            return new Narrative(
                    RulebookText.say("text.crash.narrator.oom_heap", RulebookText.values()),
                    RulebookText.say("text.crash.narrator.cause_oom_heap", RulebookText.values()),
                    "high",
                    classification.fixHints(),
                    false);
        }

        if ("mod".equals(classification.category()) && (suspect != null || classification.primaryModId() != null)
                && CrashClassifier.FK_MOD_RUNTIME.equals(failureKind)) {
            String mod = suspect != null ? suspect : classification.primaryModId();
            JsonObject details = classification.details();
            String createIssue = details != null && details.has("create_issue") && !details.get("create_issue").isJsonNull()
                    ? details.get("create_issue").getAsString() : null;
            String plain;
            if (details != null && details.has("api_called") && details.has("api_caller")) {
                plain = RulebookText.say("text.crash.narrator.mod_api_mismatch", RulebookText.values(
                        "mod", details.get("api_caller").getAsString(), "other", details.get("api_called").getAsString()));
            } else if (details != null && details.has("api_lacks") && details.has("api_expects")) {
                plain = RulebookText.say("text.crash.narrator.mod_api_lacks", RulebookText.values(
                        "mod", details.get("api_lacks").getAsString(), "other", details.get("api_expects").getAsString()));
            } else if (details != null && details.has("thrower_mod") && details.has("caller_mod")) {
                plain = RulebookText.say("text.crash.narrator.mod_called_early", RulebookText.values(
                        "mod", details.get("caller_mod").getAsString(), "other", details.get("thrower_mod").getAsString()));
            } else if ("create".equals(mod) && CrashClassifier.CREATE_ISSUE_CONTRAPTION.equals(createIssue)
                    && details.has("collider_null_axis")) {
                plain = RulebookText.say("text.crash.narrator.create_null_axis", RulebookText.values("mod", mod));
            } else if ("create".equals(mod) && CrashClassifier.CREATE_ISSUE_CONTRAPTION.equals(createIssue)) {
                plain = RulebookText.say("text.crash.narrator.create_contraption", RulebookText.values("mod", mod));
            } else if ("create".equals(mod)) {
                plain = RulebookText.say("text.crash.narrator.create_crash", RulebookText.values("mod", mod));
            } else {
                plain = RulebookText.say("text.crash.narrator.mod_crash", RulebookText.values("mod", mod));
            }
            return new Narrative(
                    plain,
                    RulebookText.say("text.crash.narrator.cause_mod_crash", RulebookText.values()),
                    "medium",
                    classification.fixHints(),
                    false);
        }

        if (CrashClassifier.isModLoad(combined, failure, exception) || ("mod".equals(classification.category())
                && failureKind != null && failureKind.startsWith("mod_load_"))) {
            return modLoadFailed("mod_load_generic", crash, suspect, failure, classification);
        }

        if ("host_resource".equals(classification.category())) {
            return new Narrative(
                    RulebookText.say("text.crash.narrator.host_resource", RulebookText.values()),
                    RulebookText.say("text.crash.narrator.cause_host_resource", RulebookText.values()),
                    "medium",
                    classification.fixHints(),
                    false);
        }

        if ("loader".equals(classification.category())) {
            // "Was starting" is said only when the boot is known to have failed.
            boolean booting = classifyCtx != null && classifyCtx.bootFailed();
            // text-ids: text.crash.narrator.loader_bootstrap, text.crash.narrator.loader_failed
            return new Narrative(
                    RulebookText.say(booting ? "text.crash.narrator.loader_bootstrap" : "text.crash.narrator.loader_failed",
                            RulebookText.values()),
                    RulebookText.say("text.crash.narrator.cause_loader_bootstrap", RulebookText.values()),
                    "medium",
                    classification.fixHints(),
                    false);
        }

        String known = firstNonBlank(description, failure, causedBy, exception, summary);
        String ruleSaid = ruleSentence(classification);
        if (ruleSaid != null) {
            // These rules prove one fact and name no culprit; say it, then what the report mentions.
            StringBuilder said = new StringBuilder(ruleSaid);
            if (known != null && !known.isBlank()) {
                said.append(RulebookText.say("text.crash.narrator.unknown_mentions", RulebookText.values("known", truncate(known, 160))));
            }
            return new Narrative(said.toString(), RulebookText.say("text.crash.narrator.cause_unknown", RulebookText.values()),
                    "low", hintsManualReview(), true);
        }
        StringBuilder plain = new StringBuilder(RulebookText.say("text.crash.narrator.unknown_lead", RulebookText.values()));
        if (file != null && !file.isBlank()) {
            plain.append(RulebookText.say("text.crash.narrator.unknown_file", RulebookText.values("file", file)));
        }
        if (time != null && !time.isBlank()) {
            plain.append(RulebookText.say("text.crash.narrator.unknown_time", RulebookText.values("time", time)));
        }
        plain.append(".");
        if (known != null && !known.isBlank()) {
            plain.append(RulebookText.say("text.crash.narrator.unknown_mentions", RulebookText.values("known", truncate(known, 160))));
        }
        String inside = classification.primaryModId() == null && classification.suspectModId() == null
                ? Json.str(crash, "inside_library", null) : null;
        if (inside != null) {
            plain.append(RulebookText.say("text.crash.narrator.unknown_inside", RulebookText.values("mod", inside)));
        }

        return new Narrative(
                plain.toString(),
                RulebookText.say("text.crash.narrator.cause_unknown", RulebookText.values()),
                "low",
                hintsManualReview(),
                true);
    }

    public static void enrichSummary(JsonObject row, Narrative narrative) {
        row.addProperty("plain_english", narrative.plainEnglish());
        row.addProperty("likely_cause", narrative.likelyCause());
        row.addProperty("confidence", narrative.confidence());
        row.addProperty("manual_review", narrative.manualReview());
        row.add("fix_hints", narrative.fixHints());
    }

    private static boolean isWatchdog(String combined, String exception, String root) {
        return combined.contains("serverhangwatchdog")
                || (exception != null && exception.contains("ServerHangWatchdog"))
                || (root != null && root.contains("ServerHangWatchdog"));
    }

    private static final int MAX_REASON = 300;
    /** What a report prints under a failure when there was no exception. It is no reason. */
    private static String quotedLines(JsonObject details) {
        java.util.List<String> lines = new java.util.ArrayList<>();
        details.getAsJsonArray("requirement_lines").forEach(e -> lines.add(SupportRedactor.redactLine(e.getAsString())));
        return truncate(String.join("; ", lines), MAX_REASON);
    }

    private static String lowerRange(String version) {
        return RulebookText.say("text.crash.range.lower", RulebookText.values("version", version));
    }

    private static final String NO_EXCEPTION = "MISSING EXCEPTION MESSAGE";
    private static final Pattern FROM_MOD = Pattern.compile("\\bfrom mod ([\\w-]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern LOG_HEAD = Pattern.compile("^\\[[^\\]]*\\]\\s*\\[[^\\]]*\\]\\s*(?:\\[[^\\]]*\\]\\s*)?:\\s*");
    private static final Pattern COLOUR_CODE = Pattern.compile("§.");

    /**
     * What the loader's own lines say about the mod: the bullet and the line under it, or null. A line about the mixin
     * of another mod is left out, since the row is not about that mod.
     */
    private static String bulletReason(JsonObject crash, String mod) {
        if (mod == null) {
            return null;
        }
        LogFatalCrash lists = LogFatalCrash.active();
        String from = "latest_log".equals(Json.str(crash, "source", null))
                ? lists.fatalText(Json.str(crash, "log_excerpt", null)) : Json.str(crash, "loader_said", null);
        List<String> said = lists.bulletText(from, mod).lines()
                .map(l -> COLOUR_CODE.matcher(LOG_HEAD.matcher(l).replaceFirst("")).replaceAll("").strip())
                .map(l -> l.startsWith("- ") ? l.substring(2) : l)
                .filter(l -> !l.isEmpty() && FROM_MOD.matcher(l).results().allMatch(m -> m.group(1).equalsIgnoreCase(mod)))
                .distinct().limit(2).map(CrashNarrator::shortFile).toList();
        return said.isEmpty() ? null : SupportRedactor.redactLine(String.join("; ", said));
    }

    /** One failure message line without the folder of its jar. */
    private static String shortFile(String message) {
        return message.strip().replaceAll("(?i)\\bFile\\s+\\S*[/\\\\]([^/\\\\\\s]+\\.jar)", "$1");
    }

    /**
     * A mod that failed to load, in the words of the log: the named failure blocks of a log with no crash report, else
     * the parsed failure message and the first line under it. Only with neither does WatchTower say it cannot tell.
     */
    private static Narrative modLoadFailed(String noReasonText, JsonObject crash, String suspect, String failure,
                                           CrashClassifier.Classification classification) {
        JsonArray hints = classification.fixHints().size() > 0 ? classification.fixHints() : hintsModLoad(suspect, failure);
        String cause = RulebookText.say("text.crash.narrator.cause_mod_load", RulebookText.values());
        if (crash.has("failed_mods") && crash.get("failed_mods").isJsonArray() && crash.getAsJsonArray("failed_mods").size() > 1) {
            List<String> failed = new ArrayList<>();
            crash.getAsJsonArray("failed_mods").forEach(m -> failed.add(m.getAsString()));
            // The steps of a client-only mod are about the mods the loader's own lines name, so they stay above the list step.
            JsonArray steps = "mod_client_on_server".equals(classification.failureKind())
                    ? classification.fixHints().deepCopy() : new JsonArray();
            steps.add(RulebookText.say("text.crash.narrator.hint_mod_listed_one_by_one", RulebookText.values()));
            return new Narrative(
                    RulebookText.say("text.crash.narrator.mod_load_many",
                            RulebookText.values("count", String.valueOf(failed.size()), "list", String.join(", ", failed))),
                    cause, "high",
                    steps,
                    false);
        }
        String mod = suspect;
        String reason = null;
        if (failure != null && !failure.isBlank()) {
            reason = shortFile(SupportRedactor.redactLine(String.join("; ", failure.split("\\R"))));
        }
        String detail = Json.str(crash, "failure_detail", null);
        // "MISSING EXCEPTION MESSAGE" is the loader saying nothing, so that one line is not quoted.
        String first = detail == null ? null : detail.lines().map(String::strip)
                .filter(l -> !l.isEmpty() && !l.contains(NO_EXCEPTION)).findFirst().orElse(null);
        if (first != null && (failure == null || failure.split("\\R").length == 1)) {
            String line = SupportRedactor.redactLine(first);
            if (suspect != null && line.startsWith(suspect + ": ")) {
                line = line.substring(suspect.length() + 2);
            }
            reason = reason == null ? line : reason + "; " + line;
        }
        if (reason == null) {
            List<CrashReportParser.LoadIssue> issues = CrashReportParser.loadIssues(Json.str(crash, "log_excerpt", null));
            if (issues.size() > 1) {
                List<String> items = new ArrayList<>();
                for (CrashReportParser.LoadIssue i : issues) {
                    items.add((i.mod() != null ? i.mod() + ": " : "") + shortFile(SupportRedactor.redactLine(i.message())));
                }
                return new Narrative(
                        RulebookText.say("text.crash.narrator.mod_load_list",
                                RulebookText.values("list", String.join("; ", items))),
                        cause, "high",
                        suspect != null ? hints : toArray(List.of(
                                RulebookText.say("text.crash.narrator.hint_mod_fix_listed", RulebookText.values()))),
                        false);
            }
            if (issues.size() == 1) {
                CrashReportParser.LoadIssue i = issues.get(0);
                reason = shortFile(SupportRedactor.redactLine(i.message()));
                if (mod == null && i.mod() != null) {
                    mod = i.mod();
                    hints = toArray(List.of(
                            RulebookText.say("text.crash.narrator.hint_mod_fix_listed", RulebookText.values())));
                } else if (i.mod() != null && !i.mod().equals(mod)) {
                    reason = i.mod() + ": " + reason;
                }
            }
            if (reason == null) {
                reason = bulletReason(crash, mod);
            }
        }
        String plain;
        if (reason != null) {
            String shown = truncate(reason, MAX_REASON);
            plain = mod != null
                    ? RulebookText.say("text.crash.narrator.mod_load_reason", RulebookText.values("mod", mod, "reason", shown))
                    : RulebookText.say("text.crash.narrator.mod_load_unnamed_reason", RulebookText.values("reason", shown));
        } else {
            // text-ids: text.crash.narrator.mod_load_dependency, text.crash.narrator.mod_load_generic
            plain = mod != null
                    ? RulebookText.say("text.crash.narrator." + noReasonText, RulebookText.values("mod", mod))
                    : RulebookText.say("text.crash.narrator.mod_load_unnamed", RulebookText.values());
        }
        return new Narrative(plain, cause, mod != null ? "high" : "medium", hints, false);
    }

    private static JsonArray hintsModLoad(String suspect, String failure) {
        List<String> hints = new ArrayList<>();
        if (suspect != null) {
            hints.add(RulebookText.say("text.crash.narrator.hint_mod_update", RulebookText.values("mod", suspect)));
            hints.add(RulebookText.say("text.crash.narrator.hint_mod_check_log", RulebookText.values("mod", suspect)));
        } else {
            hints.add(RulebookText.say("text.crash.narrator.hint_mod_find_failed", RulebookText.values()));
        }
        if (failure != null && failure.toLowerCase(Locale.ROOT).contains("dependency")) {
            hints.add(RulebookText.say("text.crash.narrator.hint_mod_install_dependency", RulebookText.values()));
        }
        hints.add(RulebookText.say("text.crash.narrator.hint_mod_remove_recent", RulebookText.values()));
        return toArray(hints);
    }

    private static JsonArray hintsManualReview() {
        return toArray(List.of(
                RulebookText.say("text.crash.narrator.hint_review_open_report", RulebookText.values()),
                RulebookText.say("text.crash.narrator.hint_review_search", RulebookText.values()),
                RulebookText.say("text.crash.narrator.hint_review_mark_reviewed", RulebookText.values())));
    }

    private static JsonArray toArray(List<String> hints) {
        JsonArray arr = new JsonArray();
        hints.forEach(arr::add);
        return arr;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    private static String truncate(String s, int max) {
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

}
