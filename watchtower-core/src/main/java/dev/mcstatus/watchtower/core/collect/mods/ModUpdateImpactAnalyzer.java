package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ModMutateImpactFingerprint;
import dev.mcstatus.watchtower.core.collect.ModVersionRange;
import dev.mcstatus.watchtower.core.rulebook.VersionCompare;
import dev.mcstatus.watchtower.core.util.Json;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Cross-checks a Modrinth-compatible update against the installed pack:
 * required/incompatible Modrinth deps, local TOML version ranges, and dependents.
 */
public final class ModUpdateImpactAnalyzer {

    private static final Set<String> VIRTUAL_LOADER_IDS = Set.of(
            "minecraft", "neoforge", "java", "fmlcore", "lowcodefml", "javafml", "forge");

    private ModUpdateImpactAnalyzer() {
    }

    /**
     * Enrich each {@code optional.modrinth_updates[]} row with impact fields.
     *
     * @param mods    optional.mods[]
     * @param updates rows from {@link ModrinthLookupService#buildUpdatesSummary}
     * @param byModId Modrinth SideInfo keyed by local mod id (may be empty)
     */
    public static JsonArray enrich(
            JsonArray mods,
            JsonArray updates,
            Map<String, ModrinthLookupService.SideInfo> byModId) {
        return enrich(mods, updates, byModId, Map.of());
    }

    /**
     * Enrich each update row with impact fields, combining Modrinth dependency metadata,
     * cached jar TOML requirements, and local dependent ranges.
     */
    public static JsonArray enrich(
            JsonArray mods,
            JsonArray updates,
            Map<String, ModrinthLookupService.SideInfo> byModId,
            Map<String, ModVersionRequirementsCache.Entry> reqCache) {
        if (updates == null || updates.isEmpty()) {
            return updates == null ? new JsonArray() : updates;
        }
        Map<String, JsonObject> modsById = indexMods(mods);
        Map<String, String> projectToModId = projectIndex(modsById, byModId);
        Map<String, JsonObject> updatesByModId = indexUpdates(updates);
        ModDependencyGraph graph = ModDependencyGraph.fromMods(mods);

        JsonArray out = new JsonArray();
        for (JsonElement el : updates) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject().deepCopy();
            String modId = Json.str(row, "mod_id", null);
            if (modId == null) {
                out.add(row);
                continue;
            }
            JsonObject mod = modsById.get(modId);
            ModrinthLookupService.SideInfo info = byModId != null ? byModId.get(modId) : null;
            applyImpact(row, modId, mod, info, modsById, projectToModId, updatesByModId, reqCache, graph);
            out.add(row);
        }
        return out;
    }

    static void applyImpact(
            JsonObject row,
            String modId,
            JsonObject mod,
            ModrinthLookupService.SideInfo info,
            Map<String, JsonObject> modsById,
            Map<String, String> projectToModId,
            Map<String, JsonObject> updatesByModId,
            Map<String, ModVersionRequirementsCache.Entry> reqCache,
            ModDependencyGraph graph) {
        List<JsonObject> blockers = new ArrayList<>();
        List<JsonObject> coUpdates = new ArrayList<>();
        List<JsonObject> dependents = new ArrayList<>();
        boolean hadUnknown = false;
        List<JsonObject> inconclusive = new ArrayList<>();
        List<String> bundledDeps = new ArrayList<>();
        boolean hadModrinthDeps = info != null && info.compatibleDependencies() != null
                && !info.compatibleDependencies().isEmpty();
        Set<String> checkedTargets = new HashSet<>();
        String modDisplay = displayNameForMod(modId, modsById);
        String newModVer = Json.str(row, "latest_compatible", null);

        if (info != null) {
            for (ModrinthLookupService.VersionDependency dep : info.compatibleDependencies()) {
                String type = dep.dependencyType() != null ? dep.dependencyType() : "";
                if ("embedded".equals(type) || "optional".equals(type)) {
                    continue;
                }
                String localId = resolveLocalId(dep, projectToModId, modsById);
                if ("required".equals(type)) {
                    if (localId == null) {
                        String modKey = (dep.slug() != null && !dep.slug().isBlank())
                                ? dep.slug()
                                : (dep.projectId() != null ? dep.projectId() : "unknown");
                        JsonObject b = blocker(
                                modKey,
                                displayNameForDep(dep, null, modsById),
                                "need_install",
                                "Required dependency is not installed in this pack.");
                        if (dep.projectId() != null && !dep.projectId().isBlank()) {
                            b.addProperty("project_id", dep.projectId());
                            b.addProperty("modrinth_project_id", dep.projectId());
                        }
                        if (dep.versionId() != null && !dep.versionId().isBlank()) {
                            b.addProperty("version_id", dep.versionId());
                            b.addProperty("modrinth_version_id", dep.versionId());
                        }
                        blockers.add(b);
                        checkedTargets.add(modKey.toLowerCase(Locale.ROOT));
                        continue;
                    }
                    JsonObject local = modsById.get(localId);
                    String installedVer = local != null ? Json.str(local, "version", null) : null;
                    String installedMrVerId = local != null ? Json.str(local, "modrinth_version_id", null) : null;

                    if (dep.versionId() != null && !dep.versionId().isBlank()) {
                        Boolean exactOk = isModrinthVersionSatisfied(installedVer, installedMrVerId, dep);
                        if (Boolean.FALSE.equals(exactOk)) {
                            checkedTargets.add(localId.toLowerCase(Locale.ROOT));
                            handleNeededLibraryUpdate(
                                    modId, modDisplay, newModVer, localId, installedVer,
                                    dep.versionNumber() != null && !dep.versionNumber().isBlank()
                                            ? "[" + dep.versionNumber() + ",)"
                                            : null,
                                    dep.versionId(), dep.versionNumber(), dep.projectId(),
                                    modsById, updatesByModId, blockers, coUpdates);
                            continue;
                        }
                    }

                    if (installedVer == null || "?".equals(installedVer)) {
                        hadUnknown = true;
                        coUpdates.add(coUpdate(localId, displayNameForMod(localId, modsById), installedVer, null,
                                "Required dependency is present but version is unknown."));
                        inconclusive.add(ModUpdateImpactExplainer.inconclusive(localId,
                                displayNameForMod(localId, modsById), "why_version_unknown", null));
                    }
                } else if ("incompatible".equals(type)) {
                    if (localId != null) {
                        checkedTargets.add(localId.toLowerCase(Locale.ROOT));
                        blockers.add(blocker(localId, displayNameForMod(localId, modsById), "conflict",
                                "Candidate update marks this mod as incompatible."));
                    }
                }
            }
        }

        // Cached jar TOML requirements (when a prior mutate check already inspected this version jar)
        String candVerId = candidateVersionId(row);
        ModVersionRequirementsCache.Entry cachedReqs = (!candVerId.isBlank() && reqCache != null)
                ? reqCache.get(candVerId)
                : null;
        if (cachedReqs != null && cachedReqs.dependencies() != null) {
            for (ModJarMetadataReader.ModDependency dep : cachedReqs.dependencies()) {
                if (dep == null || dep.modId() == null || dep.modId().isBlank()) {
                    continue;
                }
                String depId = dep.modId().trim();
                String depLower = depId.toLowerCase(Locale.ROOT);
                if (depLower.equals(modId.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                String depType = dep.type() != null
                        ? dep.type().strip().toLowerCase(Locale.ROOT)
                        : (dep.mandatory() ? "required" : "optional");
                String localId = findModKeyIgnoreCase(modsById, depId);

                if ("incompatible".equals(depType)) {
                    if (localId != null && !checkedTargets.contains(localId.toLowerCase(Locale.ROOT))) {
                        String installedVer = Json.str(modsById.get(localId), "version", null);
                        String range = dep.versionRange();
                        boolean conflicts = range == null || range.isBlank() || "*".equals(range.strip())
                                || ModVersionRange.parse(range).contains(installedVer) == ModVersionRange.Match.SATISFIED;
                        if (conflicts) {
                            checkedTargets.add(localId.toLowerCase(Locale.ROOT));
                            blockers.add(blocker(localId, displayNameForMod(localId, modsById), "conflict",
                                    "Candidate update marks " + displayNameForMod(localId, modsById) + " as incompatible."));
                        }
                    }
                    continue;
                }

                if ("optional".equals(depType) || "discouraged".equals(depType) || "embedded".equals(depType)
                        || !dep.mandatory()) {
                    continue;
                }
                if (dep.side() != null && "client".equalsIgnoreCase(dep.side().strip())) {
                    continue;
                }
                if (VIRTUAL_LOADER_IDS.contains(depLower)) {
                    continue;
                }
                if (localId == null) {
                    String bundledVer = findBundledVersion(cachedReqs, depLower);
                    if (bundledSatisfies(bundledVer, dep.versionRange())) {
                        checkedTargets.add(depLower);
                        recordBundledDep(bundledDeps, depId, bundledVer);
                        continue;
                    }
                    if (!hasNestedMod(modsById, depLower) && !checkedTargets.contains(depLower)) {
                        checkedTargets.add(depLower);
                        JsonObject b = blocker(depId, depId, "need_install",
                                formatNeedInstallDetail(modDisplay, newModVer, depId, dep.versionRange()));
                        if (dep.versionRange() != null && !dep.versionRange().isBlank()) {
                            b.addProperty("required_range", dep.versionRange());
                        }
                        blockers.add(b);
                    }
                    continue;
                }
                String localLower = localId.toLowerCase(Locale.ROOT);
                if (checkedTargets.contains(localLower)) {
                    continue;
                }
                String installedVer = Json.str(modsById.get(localId), "version", null);
                String range = dep.versionRange();
                if (range == null || range.isBlank()) {
                    continue;
                }
                ModVersionRange.Match match = ModVersionRange.parse(range).contains(installedVer);
                if (match == ModVersionRange.Match.NOT_SATISFIED) {
                    checkedTargets.add(localLower);
                    String bundledVer = findBundledVersion(cachedReqs, depLower);
                    if (bundledSatisfies(bundledVer, range)) {
                        recordBundledDep(bundledDeps, depId, bundledVer);
                        continue;
                    }
                    handleNeededLibraryUpdate(
                            modId, modDisplay, newModVer, localId, installedVer, range,
                            null, null, null,
                            modsById, updatesByModId, blockers, coUpdates);
                } else if (match == ModVersionRange.Match.UNKNOWN) {
                    hadUnknown = true;
                    String whyKey = (installedVer == null || installedVer.isBlank() || "?".equals(installedVer))
                            ? "why_version_unknown"
                            : "why_range_unreadable";
                    inconclusive.add(ModUpdateImpactExplainer.inconclusive(
                            localId, displayNameForMod(localId, modsById), whyKey, range));
                }
            }
        }

        // Dependents of the mod being updated — check their TOML versionRange on this mod
        if (graph != null) {
            for (String dependentId : graph.dependentsOf(modId)) {
                JsonObject depRow = new JsonObject();
                depRow.addProperty("mod_id", dependentId);
                String dependentName = displayNameForMod(dependentId, modsById);
                if (dependentName != null) {
                    depRow.addProperty("display_name", dependentName);
                }
                depRow.addProperty("mandatory", true);
                dependents.add(depRow);

                String range = findVersionRange(dependentId, modId, modsById);
                String candidateVer = Json.str(row, "latest_compatible", null);
                if (range != null) {
                    depRow.addProperty("range", range);
                }
                if (range != null && candidateVer != null) {
                    ModVersionRange.Match match = ModVersionRange.parse(range).contains(candidateVer);
                    if (match == ModVersionRange.Match.NOT_SATISFIED) {
                        depRow.addProperty("in_range", "no");
                        blockers.add(blocker(dependentId, displayNameForMod(dependentId, modsById), "need_co_update",
                                "Depends on " + displayNameForMod(modId, modsById) + " " + range + "; candidate "
                                        + candidateVer + " is outside that range."));
                        coUpdates.add(coUpdate(dependentId, displayNameForMod(dependentId, modsById),
                                Json.str(modsById.get(dependentId), "version", null),
                                null, "Update or replace so it accepts " + candidateVer + "."));
                    } else if (match == ModVersionRange.Match.UNKNOWN) {
                        depRow.addProperty("in_range", "unknown");
                        hadUnknown = true;
                        inconclusive.add(ModUpdateImpactExplainer.inconclusive(dependentId, dependentName,
                                "why_range_unreadable", range));
                        coUpdates.add(coUpdate(dependentId, displayNameForMod(dependentId, modsById),
                                Json.str(modsById.get(dependentId), "version", null),
                                null, "Version range " + range + " could not be evaluated."));
                    } else {
                        depRow.addProperty("in_range", "yes");
                    }
                } else if (range != null) {
                    depRow.addProperty("in_range", "unknown");
                    hadUnknown = true;
                    inconclusive.add(ModUpdateImpactExplainer.inconclusive(dependentId, dependentName,
                            "why_no_candidate", range));
                } else {
                    // No range declared: any version is accepted. Informational retest.
                    depRow.addProperty("in_range", "yes");
                    coUpdates.add(coUpdate(dependentId, displayNameForMod(dependentId, modsById),
                            Json.str(modsById.get(dependentId), "version", null),
                            null, "Depends on " + displayNameForMod(modId, modsById) + " — retest after updating."));
                }
            }
        }

        // Create ↔ Flywheel pairing
        String related = Json.str(row, "related_pair", null);
        if (related != null && !related.isBlank()) {
            JsonObject partner = modsById.get(related);
            if (partner != null) {
                coUpdates.add(coUpdate(related, displayNameForMod(related, modsById), Json.str(partner, "version", null), null,
                        "Update " + displayNameForMod(related, modsById) + " together with "
                                + displayNameForMod(modId, modsById) + "."));
            } else {
                blockers.add(blocker(related, related, "need_install",
                        "Paired mod " + related + " is missing from the pack."));
            }
        }

        List<JsonObject> dedupedCoUpdates = dedupeByModId(coUpdates);
        Verdict v = verdictFor(blockers, dedupedCoUpdates, dependents.size(), hadModrinthDeps, hadUnknown, related != null);
        row.addProperty("impact_verdict", v.verdict());
        row.addProperty("confidence", v.confidence());
        String depState = ModUpdateImpactExplainer.depState(info);
        ModUpdateImpactExplainer.apply(row, v, depState, blockers, dedupedCoUpdates, dependents, inconclusive,
                hadUnknown, related, related != null ? modsById.get(related) : null, displayNameForMod(related, modsById));
        if (!bundledDeps.isEmpty()) {
            JsonArray bundledArr = new JsonArray();
            for (String b : bundledDeps) {
                bundledArr.add(b);
            }
            row.add("bundled_deps", bundledArr);
            JsonObject check = new JsonObject();
            check.addProperty("id", "bundled_deps");
            check.addProperty("label", "Included in this jar");
            check.addProperty("state", "ok");
            check.addProperty("detail", "Comes with " + String.join(", ", bundledDeps)
                    + " bundled inside the update jar (no separate install needed).");
            if (row.has("impact_checks") && row.get("impact_checks").isJsonArray()) {
                row.getAsJsonArray("impact_checks").add(check);
            }
        }
        row.add("blockers", toArray(blockers));
        row.add("co_updates", toArray(dedupedCoUpdates));
        row.add("dependents", toArray(dependents));
        // The Desk sends this back as it is; ModMutateHttp recomputes it from the same row before a swap.
        row.addProperty("impact_fingerprint", fingerprintFor(modId, row));
    }

    /**
     * The one place an update row's fingerprint is worked out: its mod, the version a swap would fetch, and the
     * impact words and blockers the row carries. The analyzer and the identity merge both call it.
     */
    static String fingerprintFor(String modId, JsonObject row) {
        return ModMutateImpactFingerprint.compute(
                modId,
                candidateVersionId(row),
                Json.str(row, "impact_verdict", ""),
                Json.str(row, "impact_summary", ""),
                ModMutateImpactFingerprint.blockersCanonical(row.get("blockers")));
    }

    /** The version a swap of this row would fetch: the compatible one first, as the update button does. */
    static String candidateVersionId(JsonObject row) {
        for (String key : List.of("compatible_version_id", "modrinth_compatible_version_id",
                "latest_compatible_version_id", "version_id")) {
            String id = Json.str(row, key, null);
            if (id != null && !id.isBlank()) {
                return id;
            }
        }
        return "";
    }

    /** One impact word for a dependency graph. Package-private so tests can run it on fixture graphs. */
    record Verdict(String verdict, String confidence, String summary) {}

    static Verdict verdictFor(List<JsonObject> blockers, List<JsonObject> coUpdates, int dependents,
                              boolean hadModrinthDeps, boolean hadUnknown, boolean hasRelated) {
        boolean hardBreak = blockers.stream().anyMatch(b -> {
            String kind = Json.str(b, "kind", null);
            return "need_install".equals(kind)
                    || "conflict".equals(kind)
                    || "need_co_update".equals(kind)
                    || "need_newer_library".equals(kind);
        });
        // need_co_update is break per plan ("failed mandatory range")
        boolean caution = !hardBreak && (!coUpdates.isEmpty() || hadUnknown || dependents > 0);

        String verdict;
        String confidence;
        String summary;
        if (!hadModrinthDeps && blockers.isEmpty() && !hasRelated) {
            // No Modrinth deps and no other signals → unknown (never pretend Safe)
            if (dependents == 0 && coUpdates.isEmpty()) {
                verdict = "unknown";
                confidence = "low";
                summary = "No dependency metadata for this candidate — verify manually before updating.";
            } else {
                verdict = "caution";
                confidence = "low";
                summary = "Other mods depend on this jar; Modrinth did not list dependencies for the candidate.";
            }
        } else if (hardBreak) {
            verdict = "break";
            confidence = hadUnknown ? "medium" : "high";
            summary = "This update likely breaks the pack without co-updates or installs.";
        } else if (caution || hadUnknown) {
            verdict = "caution";
            confidence = hadModrinthDeps ? "medium" : "low";
            summary = hadUnknown
                    ? "Update may be fine, but some version checks were inconclusive."
                    : "Update looks possible; review co-updates and dependents first.";
        } else {
            verdict = "safe";
            confidence = "high";
            summary = "No pack blockers found for this loader/MC-compatible update.";
        }

        // If we had Modrinth deps, all required present, no conflicts, no range failures → safe
        // even with informational dependents only — plan says dependents informational for safe.
        if ("caution".equals(verdict) && hadModrinthDeps && !hardBreak && !hadUnknown
                && coUpdates.stream().allMatch(c -> {
                    if ("needed_by_new_version".equals(Json.str(c, "reason", null))) {
                        return false;
                    }
                    String d = Json.str(c, "detail", null);
                    return d != null && d.contains("retest");
                })) {
            verdict = "safe";
            confidence = "high";
            summary = "No pack blockers found for this loader/MC-compatible update.";
        }
        return new Verdict(verdict, confidence, summary);
    }

    private static List<JsonObject> dedupeByModId(List<JsonObject> rows) {
        Map<String, JsonObject> byId = new LinkedHashMap<>();
        for (JsonObject row : rows) {
            String id = Json.str(row, "mod_id", null);
            if (id == null) {
                continue;
            }
            byId.putIfAbsent(id, row);
        }
        return new ArrayList<>(byId.values());
    }

    /**
     * Null when the installed library satisfies the Modrinth exact {@code version_id} dependency;
     * {@code Boolean.FALSE} when it is definitely older/mismatched; {@code null} when unknown.
     */
    private static Boolean isModrinthVersionSatisfied(
            String installedVer,
            String installedMrVerId,
            ModrinthLookupService.VersionDependency dep) {
        String reqVerId = dep.versionId() != null ? dep.versionId().trim() : "";
        if (installedMrVerId != null && !installedMrVerId.isBlank() && installedMrVerId.trim().equals(reqVerId)) {
            return Boolean.TRUE;
        }
        String reqVerNum = dep.versionNumber();
        if (reqVerNum != null && !reqVerNum.isBlank()
                && installedVer != null && !installedVer.isBlank() && !"?".equals(installedVer)) {
            VersionCompare.Result cmp = VersionCompare.compare(installedVer, reqVerNum);
            if (cmp == VersionCompare.Result.LESS) {
                return Boolean.FALSE;
            }
            if (cmp == VersionCompare.Result.EQUAL || cmp == VersionCompare.Result.GREATER) {
                return Boolean.TRUE;
            }
        }
        if (installedMrVerId != null && !installedMrVerId.isBlank() && !installedMrVerId.trim().equals(reqVerId)) {
            return Boolean.FALSE;
        }
        return null;
    }

    private static void handleNeededLibraryUpdate(
            String sourceModId,
            String sourceDisplay,
            String sourceNewVer,
            String libId,
            String installedVer,
            String requiredRange,
            String requiredVersionId,
            String requiredVersionNumber,
            String depProjectId,
            Map<String, JsonObject> modsById,
            Map<String, JsonObject> updatesByModId,
            List<JsonObject> blockers,
            List<JsonObject> coUpdates) {
        String libDisplay = displayNameForMod(libId, modsById);
        JsonObject libUpdate = updatesByModId != null ? updatesByModId.get(libId.toLowerCase(Locale.ROOT)) : null;
        if (libUpdate != null) {
            String targetVer = Json.str(libUpdate, "latest_compatible", null);
            String targetVerId = candidateVersionId(libUpdate);
            boolean fits = false;
            if (requiredVersionId != null && !requiredVersionId.isBlank() && requiredVersionId.equals(targetVerId)) {
                fits = true;
            } else if (requiredVersionNumber != null && !requiredVersionNumber.isBlank()
                    && targetVer != null && !targetVer.isBlank()) {
                VersionCompare.Result cmp = VersionCompare.compare(targetVer, requiredVersionNumber);
                fits = cmp == VersionCompare.Result.EQUAL || cmp == VersionCompare.Result.GREATER;
            } else if (requiredRange != null && !requiredRange.isBlank() && targetVer != null && !targetVer.isBlank()) {
                fits = ModVersionRange.parse(requiredRange).contains(targetVer) == ModVersionRange.Match.SATISFIED;
            }
            if (fits) {
                String rangeText = requiredRange != null && !requiredRange.isBlank()
                        ? ModVersionRange.describePlain(requiredRange)
                        : (requiredVersionNumber != null && !requiredVersionNumber.isBlank()
                                ? requiredVersionNumber + " or newer"
                                : "a newer version");
                String modLabel = (sourceNewVer != null && !sourceNewVer.isBlank())
                        ? sourceDisplay + " " + sourceNewVer
                        : sourceDisplay;
                String why = modLabel + " needs " + libDisplay + " " + rangeText;
                JsonObject co = coUpdate(libId, libDisplay, installedVer, targetVer, why);
                co.addProperty("reason", "needed_by_new_version");
                if (requiredRange != null && !requiredRange.isBlank()) {
                    co.addProperty("required_range", requiredRange);
                }
                if (installedVer != null && !installedVer.isBlank()) {
                    co.addProperty("current_version", installedVer);
                }
                if (targetVer != null && !targetVer.isBlank()) {
                    co.addProperty("target_version", targetVer);
                }
                if (targetVerId != null && !targetVerId.isBlank()) {
                    co.addProperty("target_version_id", targetVerId);
                }
                JsonObject libMod = modsById.get(libId);
                String libProj = libMod != null ? Json.str(libMod, "modrinth_project_id", null) : null;
                if ((libProj == null || libProj.isBlank()) && depProjectId != null && !depProjectId.isBlank()) {
                    libProj = depProjectId;
                }
                if (libProj != null && !libProj.isBlank()) {
                    co.addProperty("project_id", libProj);
                }
                co.addProperty("why", why);
                coUpdates.add(co);
                return;
            }
        }
        String rangeText = requiredRange != null && !requiredRange.isBlank()
                ? ModVersionRange.describePlain(requiredRange)
                : (requiredVersionNumber != null && !requiredVersionNumber.isBlank()
                        ? requiredVersionNumber + " or newer"
                        : "a newer version");
        String modLabel = (sourceNewVer != null && !sourceNewVer.isBlank())
                ? sourceDisplay + " " + sourceNewVer
                : sourceDisplay;
        String detail = modLabel + " needs " + libDisplay + " " + rangeText
                + (installedVer != null && !installedVer.isBlank() && !"?".equals(installedVer)
                        ? " (installed: " + installedVer + ")."
                        : ".");
        JsonObject b = blocker(libId, libDisplay, "need_newer_library", detail);
        if (requiredRange != null && !requiredRange.isBlank()) {
            b.addProperty("required_range", requiredRange);
        }
        if (installedVer != null && !installedVer.isBlank()) {
            b.addProperty("installed_version", installedVer);
        }
        blockers.add(b);
    }

    private static String formatNeedInstallDetail(
            String sourceDisplay,
            String sourceNewVer,
            String depId,
            String range) {
        String modLabel = (sourceNewVer != null && !sourceNewVer.isBlank())
                ? sourceDisplay + " " + sourceNewVer
                : sourceDisplay;
        String rangePart = (range != null && !range.isBlank() && !"*".equals(range.strip()))
                ? " " + ModVersionRange.describePlain(range)
                : "";
        return modLabel + " needs " + depId + rangePart + ", which is not installed in this pack.";
    }

    private static Map<String, JsonObject> indexUpdates(JsonArray updates) {
        Map<String, JsonObject> map = new HashMap<>();
        if (updates == null) {
            return map;
        }
        for (JsonElement el : updates) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String id = Json.str(row, "mod_id", null);
            if (id != null && !id.isBlank()) {
                map.putIfAbsent(id.trim().toLowerCase(Locale.ROOT), row);
            }
        }
        return map;
    }

    private static String findModKeyIgnoreCase(Map<String, JsonObject> modsById, String wanted) {
        if (modsById == null || wanted == null) {
            return null;
        }
        if (modsById.containsKey(wanted)) {
            return wanted;
        }
        for (String key : modsById.keySet()) {
            if (wanted.equalsIgnoreCase(key)) {
                return key;
            }
        }
        return null;
    }

    private static void recordBundledDep(List<String> out, String depId, String bundledVer) {
        String label = (bundledVer != null && !bundledVer.isBlank() && !"?".equals(bundledVer.strip()))
                ? depId + " " + bundledVer.strip()
                : depId;
        if (!out.contains(label)) {
            out.add(label);
        }
    }

    private static String findBundledVersion(ModVersionRequirementsCache.Entry cachedReqs, String depLower) {
        if (cachedReqs == null || cachedReqs.bundledMods() == null || depLower == null || depLower.isBlank()) {
            return null;
        }
        for (Map.Entry<String, String> e : cachedReqs.bundledMods().entrySet()) {
            if (e.getKey() != null && depLower.equals(e.getKey().trim().toLowerCase(Locale.ROOT))) {
                return e.getValue();
            }
        }
        return null;
    }

    private static boolean bundledSatisfies(String bundledVer, String range) {
        if (bundledVer == null || bundledVer.isBlank()) {
            return false;
        }
        if (range == null || range.isBlank() || "*".equals(range.strip())) {
            return true;
        }
        return ModVersionRange.parse(range).contains(bundledVer) != ModVersionRange.Match.NOT_SATISFIED;
    }

    private static boolean hasNestedMod(Map<String, JsonObject> modsById, String depLower) {
        for (JsonObject mod : modsById.values()) {
            if (mod == null || !mod.has("nested_mod_ids") || !mod.get("nested_mod_ids").isJsonArray()) {
                continue;
            }
            for (JsonElement el : mod.getAsJsonArray("nested_mod_ids")) {
                if (el != null && el.isJsonPrimitive() && depLower.equalsIgnoreCase(el.getAsString())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static JsonArray toArray(List<JsonObject> rows) {
        JsonArray arr = new JsonArray();
        for (JsonObject row : rows) {
            arr.add(row);
        }
        return arr;
    }

    private static JsonObject blocker(String modId, String displayName, String kind, String detail) {
        JsonObject o = new JsonObject();
        o.addProperty("mod_id", modId);
        if (displayName != null && !displayName.isBlank()) {
            o.addProperty("display_name", displayName);
        }
        o.addProperty("kind", kind);
        o.addProperty("detail", detail);
        return o;
    }

    private static JsonObject coUpdate(String modId, String displayName, String current, String suggested, String detail) {
        JsonObject o = new JsonObject();
        o.addProperty("mod_id", modId);
        if (displayName != null && !displayName.isBlank()) {
            o.addProperty("display_name", displayName);
        }
        if (current != null) {
            o.addProperty("current", current);
        }
        if (suggested != null) {
            o.addProperty("suggested", suggested);
        }
        if (detail != null) {
            o.addProperty("detail", detail);
        }
        return o;
    }

    private static String displayNameForDep(
            ModrinthLookupService.VersionDependency dep,
            String localId,
            Map<String, JsonObject> modsById) {
        if (localId != null) {
            return displayNameForMod(localId, modsById);
        }
        if (dep == null) {
            return null;
        }
        String fromDep = dep.displayName();
        if (fromDep != null && !fromDep.isBlank()) {
            return fromDep;
        }
        return dep.projectId();
    }

    private static String displayNameForMod(String modId, Map<String, JsonObject> modsById) {
        if (modId == null) {
            return null;
        }
        JsonObject mod = modsById != null ? modsById.get(modId) : null;
        if (mod != null) {
            String title = Json.str(mod, "modrinth_title", null);
            if (title != null && !title.isBlank()) {
                return title;
            }
            String display = Json.str(mod, "display_name", null);
            if (display != null && !display.isBlank()) {
                return display;
            }
        }
        return modId;
    }

    private static String resolveLocalId(
            ModrinthLookupService.VersionDependency dep,
            Map<String, String> projectToModId,
            Map<String, JsonObject> modsById) {
        if (dep.projectId() != null) {
            String byProject = projectToModId.get(dep.projectId());
            if (byProject != null) {
                return byProject;
            }
        }
        // Heuristic: project id sometimes equals slug/mod id
        if (dep.projectId() != null && modsById.containsKey(dep.projectId())) {
            return dep.projectId();
        }
        if (dep.slug() != null && modsById.containsKey(dep.slug())) {
            return dep.slug();
        }
        return null;
    }

    /** Version range that {@code fromMod} declares on {@code towardMod}. */
    private static String findVersionRange(String fromMod, String towardMod, Map<String, JsonObject> modsById) {
        JsonObject mod = modsById.get(fromMod);
        if (mod == null || !mod.has("dependencies") || !mod.get("dependencies").isJsonArray()) {
            return null;
        }
        for (JsonElement el : mod.getAsJsonArray("dependencies")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject d = el.getAsJsonObject();
            String type = Json.str(d, "type", null);
            if ("incompatible".equalsIgnoreCase(type) || "discouraged".equalsIgnoreCase(type)) {
                continue;
            }
            if (towardMod.equalsIgnoreCase(Json.str(d, "modId", null))) {
                return Json.str(d, "versionRange", null);
            }
        }
        return null;
    }

    private static Map<String, JsonObject> indexMods(JsonArray mods) {
        Map<String, JsonObject> map = new HashMap<>();
        if (mods == null) {
            return map;
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            String id = Json.str(mod, "id", null);
            if (id != null) {
                map.put(id, mod);
            }
        }
        return map;
    }

    private static Map<String, String> projectIndex(
            Map<String, JsonObject> modsById,
            Map<String, ModrinthLookupService.SideInfo> byModId) {
        Map<String, String> map = new HashMap<>();
        for (Map.Entry<String, JsonObject> e : modsById.entrySet()) {
            String projectId = Json.str(e.getValue(), "modrinth_project_id", null);
            if (projectId != null) {
                map.put(projectId, e.getKey());
            }
            String slug = Json.str(e.getValue(), "modrinth_slug", null);
            if (slug != null) {
                map.putIfAbsent(slug, e.getKey());
                map.putIfAbsent(slug.toLowerCase(Locale.ROOT), e.getKey());
            }
        }
        if (byModId != null) {
            for (Map.Entry<String, ModrinthLookupService.SideInfo> e : byModId.entrySet()) {
                if (e.getValue() != null && e.getValue().projectId() != null) {
                    map.putIfAbsent(e.getValue().projectId(), e.getKey());
                }
                if (e.getValue() != null && e.getValue().slug() != null) {
                    map.putIfAbsent(e.getValue().slug(), e.getKey());
                }
            }
        }
        return map;
    }

}
