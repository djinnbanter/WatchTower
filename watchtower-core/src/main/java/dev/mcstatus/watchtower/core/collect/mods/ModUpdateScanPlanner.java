package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.ModrinthScanProgress;
import dev.mcstatus.watchtower.core.net.Internet;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.util.Json;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Coordinates W1 partial remote jar reads and W2 whole-pack / per-selection planning
 * both during a Modrinth scan and for interactive Desk re-planning from cached data.
 */
public final class ModUpdateScanPlanner {

    private ModUpdateScanPlanner() {
    }

    /**
     * Runs W1 remote TOML reads on uncached candidate versions and W2 full-pack planning
     * before returning the {@link ModUpdatePlanner.PackPlan}.
     */
    public static ModUpdatePlanner.PackPlan planDuringScan(
            String serverDir,
            ReportConfig config,
            OpsStore ops,
            JsonArray mods,
            Map<String, ModrinthLookupService.SideInfo> byId,
            ModrinthLookupService.CompatScanContext compatCtx,
            Map<String, ModVersionRequirementsCache.Entry> reqCache,
            String loader,
            String minecraftVersion,
            int rateLimit,
            ModrinthScanProgress observer) {
        Path watchtowerDir = (serverDir != null && !serverDir.isBlank())
                ? WatchtowerFiles.root(Path.of(serverDir))
                : null;
        Map<String, ModVersionRequirementsCache.Entry> mutableReqCache = new LinkedHashMap<>(reqCache != null ? reqCache : Map.of());
        Map<String, ModVersionRequirementsCache.Entry> newlyRead = new LinkedHashMap<>();

        Map<String, JsonObject> modsByKey = indexModsByKey(mods);
        Map<String, String> projectByModKey = new LinkedHashMap<>();
        for (var e : byId.entrySet()) {
            ModrinthLookupService.SideInfo info = e.getValue();
            if (info != null && info.projectId() != null && !info.projectId().isBlank()) {
                projectByModKey.putIfAbsent(norm(e.getKey()), info.projectId());
            }
        }
        for (var e : modsByKey.entrySet()) {
            String pid = Json.str(e.getValue(), "modrinth_project_id", null);
            if (pid != null && !pid.isBlank()) {
                projectByModKey.putIfAbsent(e.getKey(), pid);
            }
        }

        // 1. W1: read every uncached candidate version's neoforge.mods.toml via Range requests.
        List<Map.Entry<String, ModrinthLookupService.SideInfo>> toRead = new ArrayList<>();
        for (var e : byId.entrySet()) {
            ModrinthLookupService.SideInfo info = e.getValue();
            if (info == null || !info.outdated() || info.compatibleVersionId() == null || info.compatibleVersionId().isBlank()) {
                continue;
            }
            String verId = info.compatibleVersionId();
            if (mutableReqCache.containsKey(verId)) {
                continue;
            }
            ModrinthLookupService.CompatFileMeta meta = compatCtx != null
                    ? compatCtx.compatFilesByVersionId.get(verId)
                    : null;
            if (meta != null && meta.fileUrl() != null && !meta.fileUrl().isBlank()) {
                toRead.add(e);
            }
        }

        if (!toRead.isEmpty()) {
            observer.stage("requirements", "Reading what " + toRead.size() + " new versions need");
            int done = 0;
            int total = toRead.size();
            for (var e : toRead) {
                ModrinthLookupService.SideInfo info = e.getValue();
                String verId = info.compatibleVersionId();
                ModrinthLookupService.CompatFileMeta meta = compatCtx.compatFilesByVersionId.get(verId);
                readAndCacheVersion(
                        verId, e.getKey(), info.compatibleVersionNumber(),
                        meta.fileUrl(), meta.filename(), mutableReqCache, newlyRead);
                done++;
                observer.progress(done, total);
            }
        }

        // 2. Build available candidate list for outdated mods
        List<ModUpdatePlanner.CandidateVersion> available = new ArrayList<>();
        for (var e : byId.entrySet()) {
            ModrinthLookupService.SideInfo info = e.getValue();
            if (info == null || !info.outdated() || info.compatibleVersionId() == null || info.compatibleVersionId().isBlank()) {
                continue;
            }
            String key = norm(e.getKey());
            JsonObject modObj = modsByKey.get(key);
            ModrinthLookupService.CompatFileMeta meta = compatCtx != null
                    ? compatCtx.compatFilesByVersionId.get(info.compatibleVersionId())
                    : null;
            available.add(new ModUpdatePlanner.CandidateVersion(
                    e.getKey(),
                    firstNonBlank(Json.str(modObj, "display_name", null), firstNonBlank(info.title(), e.getKey())),
                    info.projectId(),
                    info.compatibleVersionId(),
                    firstNonBlank(info.compatibleVersionNumber(), info.versionNumber()),
                    meta != null ? meta.fileUrl() : null,
                    meta != null ? meta.filename() : null,
                    modObj != null ? Json.str(modObj, "version", info.versionNumber()) : info.versionNumber(),
                    modObj != null ? Json.str(modObj, "jar_file", null) : null));
        }

        // 3. Installed mods + runtime + CandidateSource
        List<ModJarMetadataReader.ModEntry> installed = (serverDir != null && !serverDir.isBlank())
                ? ModJarMetadataReader.readFromModsDir(serverDir)
                : List.of();
        Map<String, String> runningFallback = runningFallbackFrom(ops, mods);
        ModUpdateRequirementsChecker.RuntimeVersions runtime =
                ModUpdateRequirementsChecker.RuntimeVersions.of(
                        minecraftVersion,
                        resolveNeoforgeVersion(config, runningFallback, installed));

        Map<String, List<JsonObject>> versionsByProject = compatCtx != null
                ? new HashMap<>(compatCtx.projectVersionsByProjectId)
                : new HashMap<>();

        ModUpdatePlanner.CandidateSource source = new ModUpdatePlanner.CandidateSource() {
            @Override
            public List<ModUpdatePlanner.CandidateVersion> versionsFor(String modId) {
                String key = norm(modId);
                String projectId = projectByModKey.get(key);
                if ((projectId == null || projectId.isBlank()) && compatCtx != null) {
                    // Best-effort lookup by mod id slug via installed deps isn't needed when Modrinth mapped id;
                    // fallback matches slug equality across byId.
                    for (var e : byId.entrySet()) {
                        ModrinthLookupService.SideInfo si = e.getValue();
                        if (si != null && si.slug() != null && si.slug().equalsIgnoreCase(key) && si.projectId() != null) {
                            projectId = si.projectId();
                            break;
                        }
                    }
                }
                if (projectId == null || projectId.isBlank()) {
                    return List.of();
                }
                List<JsonObject> rawList = versionsByProject.get(projectId);
                if (rawList == null) {
                    rawList = ModrinthLookupService.fetchProjectVersionsForPlanner(
                            projectId, loader, minecraftVersion, rateLimit);
                    versionsByProject.put(projectId, rawList);
                }
                JsonObject modObj = modsByKey.get(key);
                ModrinthLookupService.SideInfo si = findSideInfo(byId, key);
                String display = firstNonBlank(
                        modObj != null ? Json.str(modObj, "display_name", null) : null,
                        si != null ? firstNonBlank(si.title(), modId) : modId);
                String curVer = modObj != null ? Json.str(modObj, "version", null) : (si != null ? si.versionNumber() : null);
                String curJar = modObj != null ? Json.str(modObj, "jar_file", null) : null;
                List<ModUpdatePlanner.CandidateVersion> out = new ArrayList<>();
                for (JsonObject v : rawList) {
                    ModrinthLookupService.CompatFileMeta fm = ModrinthLookupService.primaryFileMeta(projectId, v);
                    String vid = Json.str(v, "id", null);
                    String vnum = Json.str(v, "version_number", null);
                    if (vid == null || vnum == null) {
                        continue;
                    }
                    out.add(new ModUpdatePlanner.CandidateVersion(
                            modId, display, projectId, vid, vnum,
                            fm != null ? fm.fileUrl() : null,
                            fm != null ? fm.filename() : null,
                            curVer, curJar));
                }
                return out;
            }

            @Override
            public Optional<ModVersionRequirementsCache.Entry> requirementsFor(ModUpdatePlanner.CandidateVersion c) {
                if (c == null || c.versionId() == null || c.versionId().isBlank()) {
                    return Optional.empty();
                }
                ModVersionRequirementsCache.Entry hit = mutableReqCache.get(c.versionId());
                if (hit != null) {
                    return Optional.of(hit);
                }
                if (c.fileUrl() == null || c.fileUrl().isBlank()) {
                    return Optional.empty();
                }
                ModVersionRequirementsCache.Entry fetched = readAndCacheVersion(
                        c.versionId(), c.modId(), c.versionNumber(),
                        c.fileUrl(), c.filename(), mutableReqCache, newlyRead);
                return Optional.ofNullable(fetched);
            }
        };

        ModUpdatePlanner.PackPlan plan = ModUpdatePlanner.planPack(installed, runningFallback, runtime, available, source);
        if (watchtowerDir != null && !newlyRead.isEmpty()) {
            ModVersionRequirementsCache.recordAll(watchtowerDir, newlyRead);
        }
        if (reqCache != null) {
            reqCache.putAll(mutableReqCache);
        }
        return plan;
    }

    /**
     * Stamps planner group id, ready/blocked status, blocked reason, and planned co-updates
     * onto {@code modrinth_updates} rows so briefing/impact/Updates UI stay 100% consistent.
     */
    public static void annotateUpdates(
            JsonArray updates,
            ModUpdatePlanner.PackPlan packPlan,
            JsonArray mods) {
        annotateUpdates(updates, packPlan, mods, Map.of());
    }

    /**
     * Stamps planner group id, ready/blocked status, blocked reason, planned co-updates,
     * and peer-bundled jar resolution onto {@code modrinth_updates} rows.
     */
    public static void annotateUpdates(
            JsonArray updates,
            ModUpdatePlanner.PackPlan packPlan,
            JsonArray mods,
            Map<String, ModVersionRequirementsCache.Entry> reqCache) {
        if (updates == null || packPlan == null) {
            return;
        }
        Map<String, ModUpdatePlanner.GroupPlan> groupsById = new HashMap<>();
        for (ModUpdatePlanner.GroupPlan g : packPlan.groups()) {
            groupsById.put(g.id(), g);
        }
        Map<String, JsonObject> updateRowByMod = new HashMap<>();
        for (JsonElement el : updates) {
            if (el.isJsonObject()) {
                JsonObject row = el.getAsJsonObject();
                String id = Json.str(row, "mod_id", null);
                if (id != null && !id.isBlank()) {
                    updateRowByMod.put(norm(id), row);
                }
            }
        }
        Map<String, JsonObject> modsByKey = indexModsByKey(mods);

        for (JsonElement el : updates) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String modId = Json.str(row, "mod_id", null);
            if (modId == null || modId.isBlank()) {
                continue;
            }
            String key = norm(modId);
            String gid = packPlan.modToGroupId().get(key);
            if (gid == null) {
                continue;
            }
            ModUpdatePlanner.GroupPlan group = groupsById.get(gid);
            if (group == null) {
                continue;
            }
            row.addProperty("plan_group_id", group.id());
            row.addProperty("plan_status", group.status());
            if (!group.isReady()) {
                if (group.reason() != null && !group.reason().isBlank()) {
                    row.addProperty("plan_reason", group.reason());
                    row.addProperty("impact_summary", group.reason());
                }
                row.addProperty("impact_verdict", "caution");
                row.addProperty("impact_reason", "needs_mod");
                row.addProperty("impact_fingerprint", ModUpdateImpactAnalyzer.fingerprintFor(modId, row));
                continue;
            }

            if (group.steps().size() > 1) {
                JsonArray coUpdates = row.has("co_updates") && row.get("co_updates").isJsonArray()
                        ? row.getAsJsonArray("co_updates")
                        : new JsonArray();
                Map<String, JsonObject> existingCo = new HashMap<>();
                for (JsonElement ce : coUpdates) {
                    if (ce.isJsonObject()) {
                        String cid = Json.str(ce.getAsJsonObject(), "mod_id", "");
                        existingCo.put(norm(cid), ce.getAsJsonObject());
                    }
                }
                for (ModUpdatePlanner.PlannedStep st : group.steps()) {
                    String skey = norm(st.modId());
                    if (skey.equals(key)) {
                        continue;
                    }
                    if (!existingCo.containsKey(skey)) {
                        JsonObject co = new JsonObject();
                        co.addProperty("mod_id", st.modId());
                        co.addProperty("display_name", firstNonBlank(st.displayName(), st.modId()));
                        co.addProperty("reason", st.addedAutomatically() ? "needed_by_new_version" : "updated_with_plan");
                        if (st.fromVersion() != null) {
                            co.addProperty("current", st.fromVersion());
                        }
                        if (st.toVersion() != null) {
                            co.addProperty("suggested", st.toVersion());
                        }
                        if (st.versionId() != null) {
                            co.addProperty("modrinth_version_id", st.versionId());
                        }
                        if (st.projectId() != null) {
                            co.addProperty("project_id", st.projectId());
                        } else {
                            JsonObject m = modsByKey.get(skey);
                            String pid = m != null ? Json.str(m, "modrinth_project_id", null) : null;
                            if (pid != null) {
                                co.addProperty("project_id", pid);
                            }
                        }
                        co.addProperty("detail", firstNonBlank(st.why(), group.label()));
                        coUpdates.add(co);
                    }
                }
                row.add("co_updates", coUpdates);
                Set<String> groupModKeys = new HashSet<>();
                Map<String, String> groupBundledLabel = new LinkedHashMap<>();
                for (ModUpdatePlanner.PlannedStep st : group.steps()) {
                    if (st.modId() != null && !st.modId().isBlank()) {
                        groupModKeys.add(norm(st.modId()));
                    }
                    if (reqCache != null && st.versionId() != null && !st.versionId().isBlank()) {
                        ModVersionRequirementsCache.Entry ent = reqCache.get(st.versionId());
                        if (ent != null && ent.bundledMods() != null) {
                            String owner = firstNonBlank(st.displayName(), st.modId());
                            for (var be : ent.bundledMods().entrySet()) {
                                String bKey = norm(be.getKey());
                                if (bKey.isEmpty()) {
                                    continue;
                                }
                                String bVer = be.getValue();
                                String label = (bVer != null && !bVer.isBlank() && !"?".equals(bVer.strip()))
                                        ? be.getKey() + " " + bVer.strip()
                                        : be.getKey();
                                groupBundledLabel.putIfAbsent(bKey, label + " (in " + owner + ")");
                            }
                        }
                    }
                }
                JsonArray filteredBlockers = new JsonArray();
                List<String> peerBundled = new ArrayList<>();
                boolean removedGroupBlocker = false;
                if (row.has("blockers") && row.get("blockers").isJsonArray()) {
                    for (JsonElement be : row.getAsJsonArray("blockers")) {
                        if (!be.isJsonObject()) {
                            continue;
                        }
                        JsonObject b = be.getAsJsonObject();
                        String bKind = Json.str(b, "kind", "");
                        String bMod = norm(Json.str(b, "mod_id", ""));
                        boolean resolvedByGroup = ("need_co_update".equals(bKind)
                                || "need_upgrade".equals(bKind)
                                || "need_newer_library".equals(bKind))
                                && groupModKeys.contains(bMod);
                        boolean resolvedByPeerBundle = "need_install".equals(bKind)
                                && groupBundledLabel.containsKey(bMod);
                        if (resolvedByGroup) {
                            removedGroupBlocker = true;
                        } else if (resolvedByPeerBundle) {
                            removedGroupBlocker = true;
                            String label = groupBundledLabel.get(bMod);
                            if (label != null && !peerBundled.contains(label)) {
                                peerBundled.add(label);
                            }
                        } else {
                            filteredBlockers.add(b);
                        }
                    }
                }
                if (removedGroupBlocker) {
                    row.add("blockers", filteredBlockers);
                }
                if (!peerBundled.isEmpty()) {
                    JsonArray bundledArr = row.has("bundled_deps") && row.get("bundled_deps").isJsonArray()
                            ? row.getAsJsonArray("bundled_deps")
                            : new JsonArray();
                    Set<String> seenBundled = new HashSet<>();
                    for (JsonElement elB : bundledArr) {
                        if (elB.isJsonPrimitive()) {
                            seenBundled.add(elB.getAsString());
                        }
                    }
                    for (String label : peerBundled) {
                        if (seenBundled.add(label)) {
                            bundledArr.add(label);
                        }
                    }
                    row.add("bundled_deps", bundledArr);
                    if (row.has("impact_checks") && row.get("impact_checks").isJsonArray()) {
                        JsonArray checks = row.getAsJsonArray("impact_checks");
                        boolean updatedCheck = false;
                        for (JsonElement ce : checks) {
                            if (ce.isJsonObject() && "bundled_deps".equals(Json.str(ce.getAsJsonObject(), "id", ""))) {
                                updatedCheck = true;
                                break;
                            }
                        }
                        if (!updatedCheck) {
                            JsonObject chk = new JsonObject();
                            chk.addProperty("id", "bundled_deps");
                            chk.addProperty("label", "Included in this group");
                            chk.addProperty("state", "ok");
                            chk.addProperty("detail", "Provided via nested jar in " + String.join(", ", peerBundled) + ".");
                            checks.add(chk);
                        }
                    }
                }
                if (filteredBlockers.isEmpty() && row.has("impact_checks") && row.get("impact_checks").isJsonArray()) {
                    for (JsonElement ce : row.getAsJsonArray("impact_checks")) {
                        if (!ce.isJsonObject()) {
                            continue;
                        }
                        JsonObject chk = ce.getAsJsonObject();
                        String cid = Json.str(chk, "id", "");
                        String cstate = Json.str(chk, "state", "");
                        if (("fail".equals(cstate) || "warn".equals(cstate))
                                && ("versions_in_range".equals(cid) || "deps_installed".equals(cid))) {
                            chk.addProperty("state", "ok");
                            chk.addProperty("detail", "Covered by updating together in this group.");
                        }
                    }
                }
                if (row.has("dependents") && row.get("dependents").isJsonArray()) {
                    for (JsonElement de : row.getAsJsonArray("dependents")) {
                        if (!de.isJsonObject()) {
                            continue;
                        }
                        JsonObject d = de.getAsJsonObject();
                        String dMod = norm(Json.str(d, "mod_id", ""));
                        if (groupModKeys.contains(dMod) && "no".equals(Json.str(d, "in_range", ""))) {
                            d.addProperty("in_range", "yes");
                        }
                    }
                }
                String curVerdict = Json.str(row, "impact_verdict", "");
                if (!"break".equalsIgnoreCase(curVerdict) || filteredBlockers.isEmpty()) {
                    row.addProperty("impact_verdict", "caution");
                    row.addProperty("impact_reason", "update_together");
                    row.addProperty("impact_label", "Update together");
                    row.addProperty("impact_summary", group.label());
                    row.addProperty("impact_fingerprint", ModUpdateImpactAnalyzer.fingerprintFor(modId, row));
                } else if (removedGroupBlocker) {
                    row.addProperty("impact_fingerprint", ModUpdateImpactAnalyzer.fingerprintFor(modId, row));
                }
            }
        }
    }

    /**
     * Re-plans an interactive Updates page selection strictly from cached data on disk
     * ({@code ops.modrinth_scan} + {@code watchtower/mod-requirements-cache.json}) — fast and offline.
     */
    public static ModUpdatePlanner.SelectionPlan replanFromCache(
            Path serverDir,
            List<String> selectedModIds,
            JsonObject opsCache,
            ModUpdateRequirementsChecker.RuntimeVersions runtime) {
        if (serverDir == null || selectedModIds == null || selectedModIds.isEmpty()) {
            return new ModUpdatePlanner.SelectionPlan(true, "ready", List.of(), null, List.of());
        }
        List<ModJarMetadataReader.ModEntry> installed = ModJarMetadataReader.readFromModsDir(serverDir.toString());
        Map<String, String> runningFallback = runningFallbackFromJson(opsCache);
        Path watchtowerDir = WatchtowerFiles.root(serverDir);
        Map<String, ModVersionRequirementsCache.Entry> reqCache = ModVersionRequirementsCache.load(watchtowerDir);

        Map<String, List<ModUpdatePlanner.CandidateVersion>> candsByMod = new LinkedHashMap<>();
        if (opsCache != null && opsCache.has(OpsCacheSchema.MODRINTH_SCAN)
                && opsCache.get(OpsCacheSchema.MODRINTH_SCAN).isJsonObject()) {
            JsonObject scan = opsCache.getAsJsonObject(OpsCacheSchema.MODRINTH_SCAN);
            if (scan.has("update_plan") && scan.get("update_plan").isJsonObject()) {
                JsonObject plan = scan.getAsJsonObject("update_plan");
                if (plan.has("groups") && plan.get("groups").isJsonArray()) {
                    for (JsonElement ge : plan.getAsJsonArray("groups")) {
                        if (!ge.isJsonObject()) continue;
                        JsonObject g = ge.getAsJsonObject();
                        if (!g.has("steps") || !g.get("steps").isJsonArray()) continue;
                        for (JsonElement se : g.getAsJsonArray("steps")) {
                            if (!se.isJsonObject()) continue;
                            JsonObject st = se.getAsJsonObject();
                            String mid = Json.str(st, "mod_id", null);
                            String vid = Json.str(st, "version_id", null);
                            String toVer = Json.str(st, "to_version", null);
                            if (mid == null || mid.isBlank() || toVer == null) continue;
                            addUniqueCandidate(candsByMod, new ModUpdatePlanner.CandidateVersion(
                                    mid,
                                    Json.str(st, "display_name", mid),
                                    Json.str(st, "project_id", null),
                                    vid,
                                    toVer,
                                    null, null,
                                    Json.str(st, "from_version", null),
                                    Json.str(st, "jar", null)));
                        }
                    }
                }
            }
            if (scan.has("updates") && scan.get("updates").isJsonArray()) {
                for (JsonElement ue : scan.getAsJsonArray("updates")) {
                    if (!ue.isJsonObject()) continue;
                    JsonObject u = ue.getAsJsonObject();
                    String mid = Json.str(u, "mod_id", Json.str(u, "id", null));
                    String vid = Json.str(u, "compatible_version_id", Json.str(u, "version_id", null));
                    String toVer = Json.str(u, "latest_compatible", null);
                    if (mid == null || mid.isBlank() || toVer == null) continue;
                    addUniqueCandidate(candsByMod, new ModUpdatePlanner.CandidateVersion(
                            mid,
                            Json.str(u, "display_name", mid),
                            Json.str(u, "modrinth_project_id", null),
                            vid,
                            toVer,
                            null, null,
                            Json.str(u, "current_version", null),
                            Json.str(u, "jar_file", null)));
                }
            }
        }

        List<ModUpdatePlanner.CandidateVersion> initial = new ArrayList<>();
        for (String id : selectedModIds) {
            if (id == null || id.isBlank()) continue;
            List<ModUpdatePlanner.CandidateVersion> list = candsByMod.get(norm(id));
            if (list != null && !list.isEmpty()) {
                initial.add(list.get(0));
            }
        }

        ModUpdatePlanner.CandidateSource cacheOnlySource = new ModUpdatePlanner.CandidateSource() {
            @Override
            public List<ModUpdatePlanner.CandidateVersion> versionsFor(String modId) {
                return candsByMod.getOrDefault(norm(modId), List.of());
            }

            @Override
            public Optional<ModVersionRequirementsCache.Entry> requirementsFor(ModUpdatePlanner.CandidateVersion c) {
                if (c == null || c.versionId() == null) {
                    return Optional.empty();
                }
                return Optional.ofNullable(reqCache.get(c.versionId()));
            }
        };

        return ModUpdatePlanner.planSelection(installed, runningFallback, runtime, initial, cacheOnlySource);
    }

    private static ModVersionRequirementsCache.Entry readAndCacheVersion(
            String versionId,
            String modId,
            String versionNumber,
            String fileUrl,
            String filename,
            Map<String, ModVersionRequirementsCache.Entry> mutableReqCache,
            Map<String, ModVersionRequirementsCache.Entry> newlyRead) {
        try {
            Optional<RemoteJarToml.JarTomlBundle> bundle =
                    RemoteJarToml.readBundle(URI.create(fileUrl), Internet.outbound());
            if (bundle.isEmpty()) {
                return null;
            }
            ModVersionRequirementsCache.Entry entry = ModVersionRequirementsCache.fromTomlBundle(
                    bundle.get(),
                    firstNonBlank(filename, modId + "-" + versionNumber + ".jar"),
                    modId,
                    versionNumber);
            if (entry != null) {
                mutableReqCache.put(versionId, entry);
                newlyRead.put(versionId, entry);
            }
            return entry;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void addUniqueCandidate(
            Map<String, List<ModUpdatePlanner.CandidateVersion>> byMod,
            ModUpdatePlanner.CandidateVersion c) {
        List<ModUpdatePlanner.CandidateVersion> list = byMod.computeIfAbsent(norm(c.modId()), k -> new ArrayList<>());
        for (ModUpdatePlanner.CandidateVersion existing : list) {
            if (existing.versionId() != null && existing.versionId().equals(c.versionId())) {
                return;
            }
        }
        list.add(c);
    }

    private static Map<String, JsonObject> indexModsByKey(JsonArray mods) {
        Map<String, JsonObject> out = new LinkedHashMap<>();
        if (mods == null) {
            return out;
        }
        for (JsonElement el : mods) {
            if (el.isJsonObject()) {
                JsonObject m = el.getAsJsonObject();
                String id = Json.str(m, "id", null);
                if (id != null && !id.isBlank()) {
                    out.putIfAbsent(norm(id), m);
                }
            }
        }
        return out;
    }

    private static ModrinthLookupService.SideInfo findSideInfo(
            Map<String, ModrinthLookupService.SideInfo> byId, String key) {
        for (var e : byId.entrySet()) {
            if (norm(e.getKey()).equals(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static Map<String, String> runningFallbackFrom(OpsStore ops, JsonArray mods) {
        Map<String, String> out = new LinkedHashMap<>();
        if (ops != null) {
            try {
                out.putAll(runningFallbackFromJson(ops.readDocument()));
            } catch (Exception ignored) {
            }
        }
        extractModsInto(mods, out);
        return out;
    }

    private static Map<String, String> runningFallbackFromJson(JsonObject cache) {
        Map<String, String> out = new LinkedHashMap<>();
        if (cache == null) {
            return out;
        }
        if (cache.has(OpsCacheSchema.RUNNING_MODS) && cache.get(OpsCacheSchema.RUNNING_MODS).isJsonObject()) {
            JsonObject rm = cache.getAsJsonObject(OpsCacheSchema.RUNNING_MODS);
            if (rm.has(OpsCacheSchema.RUNNING_MODS_MODS) && rm.get(OpsCacheSchema.RUNNING_MODS_MODS).isJsonArray()) {
                extractModsInto(rm.getAsJsonArray(OpsCacheSchema.RUNNING_MODS_MODS), out);
            }
        }
        if (cache.has(OpsCacheSchema.MODRINTH_SCAN) && cache.get(OpsCacheSchema.MODRINTH_SCAN).isJsonObject()) {
            JsonObject scan = cache.getAsJsonObject(OpsCacheSchema.MODRINTH_SCAN);
            if (scan.has("mods") && scan.get("mods").isJsonArray()) {
                extractModsInto(scan.getAsJsonArray("mods"), out);
            }
        }
        return out;
    }

    private static void extractModsInto(JsonArray mods, Map<String, String> out) {
        if (mods == null) {
            return;
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) continue;
            JsonObject m = el.getAsJsonObject();
            String id = Json.str(m, "id", Json.str(m, "mod_id", null));
            String ver = Json.str(m, "version", null);
            if (id != null && !id.isBlank()) {
                String v = (ver != null && !ver.isBlank() && !"?".equals(ver.trim())) ? ver.trim() : "?";
                out.putIfAbsent(norm(id), v);
            }
        }
    }

    private static String resolveNeoforgeVersion(
            ReportConfig config,
            Map<String, String> fallback,
            List<ModJarMetadataReader.ModEntry> installed) {
        if (config != null && config.loaderVersion() != null && !config.loaderVersion().isBlank()) {
            return config.loaderVersion();
        }
        String fromRm = fallback.get("neoforge");
        if (fromRm != null && !fromRm.isBlank() && !"?".equals(fromRm)) {
            return fromRm;
        }
        for (ModJarMetadataReader.ModEntry e : installed) {
            if (e != null && "neoforge".equalsIgnoreCase(e.id()) && e.version() != null && !e.version().isBlank()) {
                return e.version();
            }
        }
        return null;
    }

    private static String firstNonBlank(String a, String b) {
        return (a != null && !a.isBlank()) ? a : b;
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }
}
