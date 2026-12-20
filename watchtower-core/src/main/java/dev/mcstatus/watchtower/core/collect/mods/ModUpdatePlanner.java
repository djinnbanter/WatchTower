package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ModJarDisable;
import dev.mcstatus.watchtower.core.collect.ModVersionRange;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.TreeSet;

/**
 * Resolves a complete, conflict-checked update plan before the owner confirms any mod update.
 * Loops forward (missing/too-old dependencies) and reverse (installed mods that break unless also updated),
 * stopping on completion, state cycles, or after {@value #MAX_ROUNDS} rounds.
 */
public final class ModUpdatePlanner {

    public static final int MAX_ROUNDS = 10;

    public record CandidateVersion(
            String modId,
            String displayName,
            String projectId,
            String versionId,
            String versionNumber,
            String fileUrl,
            String filename,
            String currentVersion,
            String currentJar) {
    }

    public interface CandidateSource {
        /** Ordered candidate versions for {@code modId}, newest first. */
        List<CandidateVersion> versionsFor(String modId);

        /** Parsed requirements for {@code candidate} (from cache or W1 partial jar read). */
        Optional<ModVersionRequirementsCache.Entry> requirementsFor(CandidateVersion candidate);
    }

    public record PlannedStep(
            String modId,
            String displayName,
            String projectId,
            String fromVersion,
            String toVersion,
            String versionId,
            String jar,
            boolean addedAutomatically,
            List<String> neededBy,
            String why,
            String impactFingerprint) {

        public PlannedStep withFingerprint(String fp) {
            return new PlannedStep(modId, displayName, projectId, fromVersion, toVersion,
                    versionId, jar, addedAutomatically, neededBy, why, fp);
        }

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("mod_id", modId);
            if (displayName != null) {
                o.addProperty("display_name", displayName);
            }
            if (projectId != null && !projectId.isBlank()) {
                o.addProperty("project_id", projectId);
            }
            if (fromVersion != null && !fromVersion.isBlank()) {
                o.addProperty("from_version", fromVersion);
            }
            if (toVersion != null && !toVersion.isBlank()) {
                o.addProperty("to_version", toVersion);
            }
            if (versionId != null && !versionId.isBlank()) {
                o.addProperty("version_id", versionId);
            }
            if (jar != null && !jar.isBlank()) {
                o.addProperty("jar", jar);
            }
            o.addProperty("added_automatically", addedAutomatically);
            JsonArray nb = new JsonArray();
            if (neededBy != null) {
                for (String n : neededBy) {
                    nb.add(n);
                }
            }
            o.add("needed_by", nb);
            if (why != null && !why.isBlank()) {
                o.addProperty("why", why);
            }
            if (impactFingerprint != null && !impactFingerprint.isBlank()) {
                o.addProperty("impact_fingerprint", impactFingerprint);
            }
            return o;
        }
    }

    public record GroupPlan(
            String id,
            String status,
            String label,
            List<String> seedModIds,
            List<PlannedStep> steps,
            String reason,
            List<String> problems) {

        public boolean isReady() {
            return "ready".equals(status);
        }

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("status", status);
            if (label != null && !label.isBlank()) {
                o.addProperty("label", label);
            }
            JsonArray seeds = new JsonArray();
            for (String s : seedModIds) {
                seeds.add(s);
            }
            o.add("seed_mod_ids", seeds);
            JsonArray stepsArr = new JsonArray();
            for (PlannedStep st : steps) {
                stepsArr.add(st.toJson());
            }
            o.add("steps", stepsArr);
            if (reason != null && !reason.isBlank()) {
                o.addProperty("reason", reason);
            }
            JsonArray probs = new JsonArray();
            for (String p : problems) {
                probs.add(p);
            }
            o.add("problems", probs);
            return o;
        }
    }

    public record PackPlan(
            String computedAt,
            List<GroupPlan> groups,
            Map<String, String> modToGroupId) {

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("computed_at", computedAt);
            JsonArray arr = new JsonArray();
            for (GroupPlan g : groups) {
                arr.add(g.toJson());
            }
            o.add("groups", arr);
            JsonObject map = new JsonObject();
            for (var e : modToGroupId.entrySet()) {
                map.addProperty(e.getKey(), e.getValue());
            }
            o.add("mod_to_group", map);
            return o;
        }
    }

    public record SelectionPlan(
            boolean ok,
            String status,
            List<PlannedStep> steps,
            String reason,
            List<String> problems) {

        public SelectionPlan withFingerprints(Map<String, String> fpByModKey) {
            if (fpByModKey == null || fpByModKey.isEmpty()) {
                return this;
            }
            List<PlannedStep> next = new ArrayList<>(steps.size());
            for (PlannedStep st : steps) {
                String fp = st.modId() != null
                        ? fpByModKey.get(st.modId().trim().toLowerCase(Locale.ROOT))
                        : null;
                next.add(fp != null && !fp.isBlank() ? st.withFingerprint(fp) : st);
            }
            return new SelectionPlan(ok, status, List.copyOf(next), reason, problems);
        }

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("ok", ok);
            o.addProperty("status", status);
            if (reason != null && !reason.isBlank()) {
                o.addProperty("reason", reason);
            }
            JsonArray probs = new JsonArray();
            for (String p : problems) {
                probs.add(p);
            }
            o.add("problems", probs);
            JsonArray arr = new JsonArray();
            for (PlannedStep st : steps) {
                arr.add(st.toJson());
            }
            o.add("steps", arr);
            return o;
        }
    }

    private record InstalledInfo(
            String modId,
            String displayName,
            String version,
            String jarFile,
            List<ModJarMetadataReader.ModDependency> dependencies) {
    }

    private ModUpdatePlanner() {
    }

    /**
     * Resolve all needed co-updates and dependent upgrades for an arbitrary user selection.
     */
    public static SelectionPlan planSelection(
            List<ModJarMetadataReader.ModEntry> installedMods,
            Map<String, String> runningFallback,
            ModUpdateRequirementsChecker.RuntimeVersions runtime,
            List<CandidateVersion> initialSelection,
            CandidateSource source) {
        if (initialSelection == null || initialSelection.isEmpty()) {
            return new SelectionPlan(true, "ready", List.of(), null, List.of());
        }

        Map<String, InstalledInfo> installedByKey = indexInstalled(installedMods, runningFallback);
        Map<String, CandidateVersion> active = new LinkedHashMap<>();
        Set<String> seedKeys = new LinkedHashSet<>();
        Map<String, LinkedHashSet<String>> neededBy = new LinkedHashMap<>();
        Map<String, String> customWhy = new LinkedHashMap<>();

        for (CandidateVersion c : initialSelection) {
            if (c == null || c.modId() == null || c.modId().isBlank()) {
                continue;
            }
            String key = norm(c.modId());
            active.put(key, c);
            seedKeys.add(key);
        }

        Map<String, List<ModJarMetadataReader.ModEntry>> parsedCache = new HashMap<>();
        Set<String> seenStates = new HashSet<>();
        seenStates.add(stateKey(active));

        for (int round = 0; round < MAX_ROUNDS; round++) {
            Map<String, CandidateVersion> roundStart = new HashMap<>(active);
            List<ModUpdateRequirementsChecker.PlannedUpdate> planned = new ArrayList<>(active.size());
            for (var e : active.entrySet()) {
                CandidateVersion c = e.getValue();
                List<ModJarMetadataReader.ModEntry> entries = entriesFor(c, source, parsedCache);
                InstalledInfo inst = installedByKey.get(e.getKey());
                String jar = firstNonBlank(c.currentJar(), inst != null ? inst.jarFile() : null);
                planned.add(new ModUpdateRequirementsChecker.PlannedUpdate(
                        c.modId(),
                        firstNonBlank(c.displayName(), inst != null ? inst.displayName() : c.modId()),
                        jar,
                        c.versionNumber(),
                        entries));
            }

            ModUpdateRequirementsChecker.CheckResult res =
                    ModUpdateRequirementsChecker.checkPlanned(installedMods, planned, runtime, runningFallback);
            if (res.ok()) {
                List<PlannedStep> steps = buildSteps(active, seedKeys, neededBy, customWhy, installedByKey);
                return new SelectionPlan(true, "ready", steps, null, List.of());
            }

            List<String> problemMsgs = res.problems().stream()
                    .map(ModUpdateRequirementsChecker.Problem::message)
                    .toList();

            boolean changedAny = false;
            String unresolvableReason = null;

            for (ModUpdateRequirementsChecker.Problem p : res.problems()) {
                String kind = p.kind();
                if (ModUpdateRequirementsChecker.KIND_VERSION_OUT_OF_RANGE.equals(kind)
                        || ModUpdateRequirementsChecker.KIND_MISSING_MOD.equals(kind)) {
                    String targetKey = norm(p.targetModId());
                    if (targetKey.isEmpty()) {
                        continue;
                    }
                    ResolutionChoice choice = resolveTargetCandidate(
                            targetKey, active, installedByKey, source, parsedCache);
                    if (choice.candidate() != null) {
                        CandidateVersion current = active.get(targetKey);
                        CandidateVersion atRoundStart = roundStart.get(targetKey);
                        String pickedVerId = firstNonBlank(choice.candidate().versionId(), choice.candidate().versionNumber());
                        String currentVerId = current != null ? firstNonBlank(current.versionId(), current.versionNumber()) : null;
                        String startVerId = atRoundStart != null ? firstNonBlank(atRoundStart.versionId(), atRoundStart.versionNumber()) : null;
                        String srcDisplay = firstNonBlank(p.sourceDisplay(), p.sourceModId());
                        if (!pickedVerId.equals(currentVerId)) {
                            active.put(targetKey, choice.candidate());
                            neededBy.computeIfAbsent(targetKey, k -> new LinkedHashSet<>()).add(srcDisplay);
                            changedAny = true;
                        } else if (!pickedVerId.equals(startVerId)) {
                            // Another requirement in this same round already selected this exact upgrade.
                            neededBy.computeIfAbsent(targetKey, k -> new LinkedHashSet<>()).add(srcDisplay);
                        } else {
                            // Already on the best candidate that meets active ranges; must explain why conflict remains.
                            unresolvableReason = buildTargetConflictReason(
                                    p, targetKey, active, installedByKey, parsedCache, source);
                            break;
                        }
                    } else {
                        unresolvableReason = choice.reason() != null
                                ? choice.reason()
                                : buildTargetConflictReason(p, targetKey, active, installedByKey, parsedCache, source);
                        break;
                    }
                } else if (ModUpdateRequirementsChecker.KIND_DEPENDENT_OUT_OF_RANGE.equals(kind)) {
                    String depKey = norm(p.sourceModId());
                    String targetKey = norm(p.targetModId());
                    CandidateVersion upgradedTarget = active.get(targetKey);
                    if (depKey.isEmpty() || upgradedTarget == null) {
                        unresolvableReason = p.message();
                        break;
                    }
                    CandidateVersion depUpgrade = findDependentUpgrade(
                            depKey, targetKey, upgradedTarget.versionNumber(), active, source, parsedCache);
                    if (depUpgrade != null) {
                        CandidateVersion existing = active.get(depKey);
                        CandidateVersion atRoundStart = roundStart.get(depKey);
                        String pickedId = firstNonBlank(depUpgrade.versionId(), depUpgrade.versionNumber());
                        String existingId = existing != null ? firstNonBlank(existing.versionId(), existing.versionNumber()) : null;
                        String startId = atRoundStart != null ? firstNonBlank(atRoundStart.versionId(), atRoundStart.versionNumber()) : null;
                        String targetDisp = firstNonBlank(upgradedTarget.displayName(), p.targetDisplay());
                        if (!pickedId.equals(existingId)) {
                            active.put(depKey, depUpgrade);
                            neededBy.computeIfAbsent(depKey, k -> new LinkedHashSet<>()).add(targetDisp);
                            customWhy.putIfAbsent(depKey, "Needs to update with " + targetDisp);
                            changedAny = true;
                        } else if (!pickedId.equals(startId)) {
                            neededBy.computeIfAbsent(depKey, k -> new LinkedHashSet<>()).add(targetDisp);
                        } else {
                            unresolvableReason = buildDependentConflictReason(p, depKey, targetKey, active, installedByKey, source, parsedCache);
                            break;
                        }
                    } else {
                        unresolvableReason = buildDependentConflictReason(p, depKey, targetKey, active, installedByKey, source, parsedCache);
                        break;
                    }
                } else {
                    unresolvableReason = p.message();
                    break;
                }
            }

            if (unresolvableReason != null || !changedAny) {
                List<PlannedStep> steps = buildSteps(active, seedKeys, neededBy, customWhy, installedByKey);
                String reason = unresolvableReason != null
                        ? unresolvableReason
                        : (!problemMsgs.isEmpty() ? problemMsgs.get(0) : "Can't resolve a compatible update plan.");
                return new SelectionPlan(false, "blocked", steps, reason, problemMsgs);
            }

            String nextState = stateKey(active);
            if (!seenStates.add(nextState)) {
                List<PlannedStep> steps = buildSteps(active, seedKeys, neededBy, customWhy, installedByKey);
                return new SelectionPlan(false, "blocked", steps,
                        "These updates depend on each other in a loop and can't be resolved automatically.",
                        problemMsgs);
            }
        }

        // One final check if the 10th round just changed the state
        List<ModUpdateRequirementsChecker.PlannedUpdate> finalPlanned = new ArrayList<>(active.size());
        for (var e : active.entrySet()) {
            CandidateVersion c = e.getValue();
            InstalledInfo inst = installedByKey.get(e.getKey());
            finalPlanned.add(new ModUpdateRequirementsChecker.PlannedUpdate(
                    c.modId(),
                    firstNonBlank(c.displayName(), inst != null ? inst.displayName() : c.modId()),
                    firstNonBlank(c.currentJar(), inst != null ? inst.jarFile() : null),
                    c.versionNumber(),
                    entriesFor(c, source, parsedCache)));
        }
        ModUpdateRequirementsChecker.CheckResult finalRes =
                ModUpdateRequirementsChecker.checkPlanned(installedMods, finalPlanned, runtime, runningFallback);
        List<PlannedStep> steps = buildSteps(active, seedKeys, neededBy, customWhy, installedByKey);
        if (finalRes.ok()) {
            return new SelectionPlan(true, "ready", steps, null, List.of());
        }
        List<String> finalProbs = finalRes.problems().stream()
                .map(ModUpdateRequirementsChecker.Problem::message)
                .toList();
        return new SelectionPlan(false, "blocked", steps,
                "Could not find a stable update plan after " + MAX_ROUNDS + " rounds.",
                finalProbs);
    }

    /**
     * Plan over every available update so the Updates page opens with Safe standalone mods,
     * co-update groups, and isolated "Can't update yet" entries already computed.
     */
    public static PackPlan planPack(
            List<ModJarMetadataReader.ModEntry> installedMods,
            Map<String, String> runningFallback,
            ModUpdateRequirementsChecker.RuntimeVersions runtime,
            List<CandidateVersion> availableUpdates,
            CandidateSource source) {
        String now = Instant.now().toString();
        if (availableUpdates == null || availableUpdates.isEmpty()) {
            return new PackPlan(now, List.of(), Map.of());
        }

        Map<String, CandidateVersion> availableByKey = new LinkedHashMap<>();
        for (CandidateVersion c : availableUpdates) {
            if (c != null && c.modId() != null && !c.modId().isBlank()) {
                availableByKey.putIfAbsent(norm(c.modId()), c);
            }
        }

        Map<String, SelectionPlan> singlePlans = new LinkedHashMap<>();
        Set<String> readySeeds = new LinkedHashSet<>();
        Map<String, SelectionPlan> blockedSeeds = new LinkedHashMap<>();

        for (var e : availableByKey.entrySet()) {
            SelectionPlan plan = planSelection(
                    installedMods, runningFallback, runtime, List.of(e.getValue()), source);
            singlePlans.put(e.getKey(), plan);
            if (plan.ok()) {
                readySeeds.add(e.getKey());
            } else {
                blockedSeeds.put(e.getKey(), plan);
            }
        }

        // Build undirected adjacency among ready seeds whenever a seed pulls another available update (or shares a target).
        Map<String, Set<String>> adj = new LinkedHashMap<>();
        for (String s : readySeeds) {
            adj.computeIfAbsent(s, k -> new LinkedHashSet<>());
        }
        Map<String, String> nonSeedOwner = new HashMap<>();
        for (String seed : readySeeds) {
            SelectionPlan plan = singlePlans.get(seed);
            for (PlannedStep step : plan.steps()) {
                String k = norm(step.modId());
                if (k.equals(seed)) {
                    continue;
                }
                if (readySeeds.contains(k)) {
                    adj.computeIfAbsent(seed, x -> new LinkedHashSet<>()).add(k);
                    adj.computeIfAbsent(k, x -> new LinkedHashSet<>()).add(seed);
                } else {
                    String prevOwner = nonSeedOwner.putIfAbsent(k, seed);
                    if (prevOwner != null && !prevOwner.equals(seed)) {
                        adj.computeIfAbsent(seed, x -> new LinkedHashSet<>()).add(prevOwner);
                        adj.computeIfAbsent(prevOwner, x -> new LinkedHashSet<>()).add(seed);
                    }
                }
            }
        }

        List<GroupPlan> groups = new ArrayList<>();
        Map<String, String> modToGroup = new LinkedHashMap<>();
        Set<String> visited = new HashSet<>();

        for (String seed : readySeeds) {
            if (!visited.add(seed)) {
                continue;
            }
            List<String> component = new ArrayList<>();
            Queue<String> q = new ArrayDeque<>();
            q.add(seed);
            while (!q.isEmpty()) {
                String cur = q.poll();
                component.add(cur);
                for (String nxt : adj.getOrDefault(cur, Set.of())) {
                    if (visited.add(nxt)) {
                        q.add(nxt);
                    }
                }
            }

            if (component.size() == 1) {
                SelectionPlan sp = singlePlans.get(seed);
                if (sp.steps().size() == 1) {
                    // Single standalone update
                    String gid = "safe-" + seed;
                    CandidateVersion cv = availableByKey.get(seed);
                    groups.add(new GroupPlan(gid, "ready", firstNonBlank(cv.displayName(), seed),
                            List.of(seed), sp.steps(), null, List.of()));
                    modToGroup.put(seed, gid);
                    continue;
                }
                // Pulls a mod not in availableByKey (e.g., library update wasn't listed separately)
                String gid = groupIdFor(sp.steps());
                groups.add(new GroupPlan(gid, "ready", groupLabelFor(sp.steps()),
                        List.of(seed), sp.steps(), null, List.of()));
                for (PlannedStep st : sp.steps()) {
                    modToGroup.put(norm(st.modId()), gid);
                }
                continue;
            }

            List<CandidateVersion> compSeeds = component.stream()
                    .map(availableByKey::get)
                    .toList();
            SelectionPlan combined = planSelection(installedMods, runningFallback, runtime, compSeeds, source);
            if (combined.ok()) {
                String gid = groupIdFor(combined.steps());
                groups.add(new GroupPlan(gid, "ready", groupLabelFor(combined.steps()),
                        List.copyOf(component), combined.steps(), null, List.of()));
                for (PlannedStep st : combined.steps()) {
                    modToGroup.put(norm(st.modId()), gid);
                }
            } else {
                // Separate any incompatible peers so unaffected members of the component still get a valid plan
                resolveSplitComponent(component, availableByKey, installedMods, runningFallback, runtime,
                        source, groups, modToGroup, blockedSeeds);
            }
        }

        // Now add isolated "Can't update yet" groups for blocked seeds not pulled cleanly into a ready group
        for (var e : blockedSeeds.entrySet()) {
            String modKey = e.getKey();
            if (modToGroup.containsKey(modKey)) {
                continue;
            }
            SelectionPlan sp = e.getValue();
            CandidateVersion cv = availableByKey.get(modKey);
            String label = firstNonBlank(cv != null ? cv.displayName() : null, modKey);
            String gid = "blocked-" + modKey;
            groups.add(new GroupPlan(gid, "blocked", label, List.of(modKey), sp.steps(), sp.reason(), sp.problems()));
            modToGroup.put(modKey, gid);
        }

        return new PackPlan(now, List.copyOf(groups), Map.copyOf(modToGroup));
    }

    private static void resolveSplitComponent(
            List<String> component,
            Map<String, CandidateVersion> availableByKey,
            List<ModJarMetadataReader.ModEntry> installedMods,
            Map<String, String> runningFallback,
            ModUpdateRequirementsChecker.RuntimeVersions runtime,
            CandidateSource source,
            List<GroupPlan> groups,
            Map<String, String> modToGroup,
            Map<String, SelectionPlan> blockedSeeds) {
        // Greedy compatible subsets so non-conflicting updates stay ready while the conflicting one is isolated.
        List<String> remaining = new ArrayList<>(component);
        while (!remaining.isEmpty()) {
            List<String> accepted = new ArrayList<>();
            List<CandidateVersion> acceptedCands = new ArrayList<>();
            for (String m : remaining) {
                CandidateVersion cand = availableByKey.get(m);
                List<CandidateVersion> trial = new ArrayList<>(acceptedCands);
                trial.add(cand);
                SelectionPlan res = planSelection(installedMods, runningFallback, runtime, trial, source);
                if (res.ok()) {
                    accepted.add(m);
                    acceptedCands.add(cand);
                }
            }
            if (accepted.isEmpty()) {
                String head = remaining.remove(0);
                SelectionPlan sp = planSelection(
                        installedMods, runningFallback, runtime, List.of(availableByKey.get(head)), source);
                blockedSeeds.put(head, sp);
            } else {
                SelectionPlan res = planSelection(installedMods, runningFallback, runtime, acceptedCands, source);
                String gid = res.steps().size() > 1 ? groupIdFor(res.steps()) : "safe-" + accepted.get(0);
                String label = res.steps().size() > 1
                        ? groupLabelFor(res.steps())
                        : firstNonBlank(res.steps().get(0).displayName(), accepted.get(0));
                groups.add(new GroupPlan(gid, "ready", label, List.copyOf(accepted), res.steps(), null, List.of()));
                for (PlannedStep st : res.steps()) {
                    modToGroup.put(norm(st.modId()), gid);
                }
                remaining.removeAll(accepted);
                for (String left : remaining) {
                    List<CandidateVersion> probe = new ArrayList<>(acceptedCands);
                    probe.add(availableByKey.get(left));
                    SelectionPlan conflict = planSelection(installedMods, runningFallback, runtime, probe, source);
                    if (!conflict.ok()) {
                        blockedSeeds.put(left, conflict);
                    }
                }
                remaining.removeIf(blockedSeeds::containsKey);
            }
        }
    }

    private record ResolutionChoice(CandidateVersion candidate, String reason) {
    }

    private static ResolutionChoice resolveTargetCandidate(
            String targetKey,
            Map<String, CandidateVersion> active,
            Map<String, InstalledInfo> installedByKey,
            CandidateSource source,
            Map<String, List<ModJarMetadataReader.ModEntry>> parsedCache) {
        List<CandidateVersion> candidates = source != null ? source.versionsFor(targetKey) : List.of();
        if (candidates == null || candidates.isEmpty()) {
            return new ResolutionChoice(null, null);
        }

        List<String> activeRanges = collectRequiredRangesOn(targetKey, active, installedByKey, source, parsedCache, true);
        List<String> allRanges = collectRequiredRangesOn(targetKey, active, installedByKey, source, parsedCache, false);

        // First prefer the newest candidate that satisfies ALL constraints (active + remaining installed mods).
        for (CandidateVersion c : candidates) {
            if (satisfiesAll(c.versionNumber(), allRanges)) {
                return new ResolutionChoice(c, null);
            }
        }
        // Otherwise pick newest satisfying all active/staged mods, so next round can upgrade breaking installed mods.
        for (CandidateVersion c : candidates) {
            if (satisfiesAll(c.versionNumber(), activeRanges)) {
                return new ResolutionChoice(c, null);
            }
        }
        return new ResolutionChoice(null, null);
    }

    private static CandidateVersion findDependentUpgrade(
            String depKey,
            String targetKey,
            String newTargetVersion,
            Map<String, CandidateVersion> active,
            CandidateSource source,
            Map<String, List<ModJarMetadataReader.ModEntry>> parsedCache) {
        List<CandidateVersion> candidates = source != null ? source.versionsFor(depKey) : List.of();
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        for (CandidateVersion cand : candidates) {
            List<ModJarMetadataReader.ModEntry> entries = entriesFor(cand, source, parsedCache);
            boolean acceptsTarget = true;
            for (ModJarMetadataReader.ModEntry entry : entries) {
                for (ModJarMetadataReader.ModDependency dep : entry.dependencies()) {
                    if (dep == null || dep.modId() == null) {
                        continue;
                    }
                    if (!targetKey.equals(norm(dep.modId()))) {
                        continue;
                    }
                    if ("incompatible".equalsIgnoreCase(dep.type())) {
                        if (dep.versionRange() == null || dep.versionRange().isBlank()
                                || "*".equals(dep.versionRange().strip())
                                || ModDependencyRange.YES.equals(ModDependencyRange.verdict(dep.versionRange(), newTargetVersion))) {
                            acceptsTarget = false;
                        }
                        continue;
                    }
                    if (!dep.mandatory()) {
                        continue;
                    }
                    String range = dep.versionRange();
                    if (range != null && !range.isBlank()
                            && ModDependencyRange.NO.equals(ModDependencyRange.verdict(range, newTargetVersion))) {
                        acceptsTarget = false;
                        break;
                    }
                }
                if (!acceptsTarget) {
                    break;
                }
            }
            if (acceptsTarget) {
                // Also avoid downgrading if it would violate another active requirement if already active
                CandidateVersion current = active.get(depKey);
                if (current != null && ObjectsEqual(current.versionId(), cand.versionId())) {
                    continue;
                }
                return cand;
            }
        }
        return null;
    }

    private static List<String> collectRequiredRangesOn(
            String targetKey,
            Map<String, CandidateVersion> active,
            Map<String, InstalledInfo> installedByKey,
            CandidateSource source,
            Map<String, List<ModJarMetadataReader.ModEntry>> parsedCache,
            boolean activeOnly) {
        List<String> ranges = new ArrayList<>();
        for (var e : active.entrySet()) {
            List<ModJarMetadataReader.ModEntry> entries = entriesFor(e.getValue(), source, parsedCache);
            for (ModJarMetadataReader.ModEntry entry : entries) {
                for (ModJarMetadataReader.ModDependency d : entry.dependencies()) {
                    if (d != null && d.modId() != null && targetKey.equals(norm(d.modId()))
                            && d.mandatory() && !"optional".equalsIgnoreCase(d.type())
                            && !"incompatible".equalsIgnoreCase(d.type()) && !"discouraged".equalsIgnoreCase(d.type())
                            && d.versionRange() != null && !d.versionRange().isBlank()) {
                        ranges.add(d.versionRange());
                    }
                }
            }
        }
        if (!activeOnly) {
            for (var e : installedByKey.entrySet()) {
                if (active.containsKey(e.getKey())) {
                    continue;
                }
                for (ModJarMetadataReader.ModDependency d : e.getValue().dependencies()) {
                    if (d != null && d.modId() != null && targetKey.equals(norm(d.modId()))
                            && d.mandatory() && !"optional".equalsIgnoreCase(d.type())
                            && !"incompatible".equalsIgnoreCase(d.type()) && !"discouraged".equalsIgnoreCase(d.type())
                            && d.versionRange() != null && !d.versionRange().isBlank()) {
                        ranges.add(d.versionRange());
                    }
                }
            }
        }
        return ranges;
    }

    private static boolean satisfiesAll(String version, List<String> ranges) {
        if (version == null || version.isBlank()) {
            return false;
        }
        for (String r : ranges) {
            if (r == null || r.isBlank() || "*".equals(r.strip())) {
                continue;
            }
            if (!ModDependencyRange.YES.equals(ModDependencyRange.verdict(r, version))) {
                return false;
            }
        }
        return true;
    }

    private static String buildTargetConflictReason(
            ModUpdateRequirementsChecker.Problem p,
            String targetKey,
            Map<String, CandidateVersion> active,
            Map<String, InstalledInfo> installedByKey,
            Map<String, List<ModJarMetadataReader.ModEntry>> parsedCache,
            CandidateSource source) {
        String sourceLabel = joinVersion(firstNonBlank(p.sourceDisplay(), p.sourceModId()), p.sourceVersion());
        String targetLabel = firstNonBlank(p.targetDisplay(), p.targetModId());
        String reqText = (p.requiredRange() != null && !p.requiredRange().isBlank())
                ? ModVersionRange.describePlain(p.requiredRange())
                : "a newer version";

        // Look for an active peer or installed mod whose constraint on targetKey rejects all versions satisfying p.requiredRange().
        for (var e : active.entrySet()) {
            if (e.getKey().equals(norm(p.sourceModId()))) {
                continue;
            }
            List<ModJarMetadataReader.ModEntry> entries = entriesFor(e.getValue(), source, parsedCache);
            for (ModJarMetadataReader.ModEntry entry : entries) {
                for (ModJarMetadataReader.ModDependency d : entry.dependencies()) {
                    if (d != null && d.modId() != null && targetKey.equals(norm(d.modId()))
                            && d.mandatory() && d.versionRange() != null && !d.versionRange().isBlank()) {
                        String otherLabel = firstNonBlank(e.getValue().displayName(), e.getKey());
                        return sourceLabel + " needs " + targetLabel + " " + reqText
                                + ", but " + otherLabel + " only works with " + targetLabel + " "
                                + ModVersionRange.describePlain(d.versionRange()) + ".";
                    }
                }
            }
        }
        for (var e : installedByKey.entrySet()) {
            if (active.containsKey(e.getKey()) || e.getKey().equals(norm(p.sourceModId()))) {
                continue;
            }
            for (ModJarMetadataReader.ModDependency d : e.getValue().dependencies()) {
                if (d != null && d.modId() != null && targetKey.equals(norm(d.modId()))
                        && d.mandatory() && d.versionRange() != null && !d.versionRange().isBlank()) {
                    return sourceLabel + " needs " + targetLabel + " " + reqText
                            + ", but " + e.getValue().displayName() + " only works with " + targetLabel + " "
                            + ModVersionRange.describePlain(d.versionRange()) + ".";
                }
            }
        }
        return sourceLabel + " needs " + targetLabel + " " + reqText + ", and no matching version was found on Modrinth.";
    }

    private static String buildDependentConflictReason(
            ModUpdateRequirementsChecker.Problem p,
            String depKey,
            String targetKey,
            Map<String, CandidateVersion> active,
            Map<String, InstalledInfo> installedByKey,
            CandidateSource source,
            Map<String, List<ModJarMetadataReader.ModEntry>> parsedCache) {
        // See if a mod needing targetKey pushed targetKey past what depKey accepts.
        CandidateVersion target = active.get(targetKey);
        String targetLabel = firstNonBlank(target != null ? target.displayName() : null, p.targetDisplay());
        String depLabel = firstNonBlank(p.sourceDisplay(), p.sourceModId());
        String depRange = (p.requiredRange() != null && !p.requiredRange().isBlank())
                ? ModVersionRange.describePlain(p.requiredRange())
                : "an older version";

        for (var e : active.entrySet()) {
            if (e.getKey().equals(targetKey) || e.getKey().equals(depKey)) {
                continue;
            }
            List<ModJarMetadataReader.ModEntry> entries = entriesFor(e.getValue(), source, parsedCache);
            for (ModJarMetadataReader.ModEntry entry : entries) {
                for (ModJarMetadataReader.ModDependency d : entry.dependencies()) {
                    if (d != null && d.modId() != null && targetKey.equals(norm(d.modId()))
                            && d.mandatory() && d.versionRange() != null && !d.versionRange().isBlank()) {
                        String pusher = joinVersion(firstNonBlank(e.getValue().displayName(), e.getKey()), e.getValue().versionNumber());
                        return pusher + " needs " + targetLabel + " " + ModVersionRange.describePlain(d.versionRange())
                                + ", but " + depLabel + " only works with " + targetLabel + " " + depRange + ".";
                    }
                }
            }
        }
        return p.message();
    }

    private static List<ModJarMetadataReader.ModEntry> entriesFor(
            CandidateVersion c,
            CandidateSource source,
            Map<String, List<ModJarMetadataReader.ModEntry>> parsedCache) {
        String cacheKey = firstNonBlank(c.versionId(), c.modId() + "@" + c.versionNumber());
        List<ModJarMetadataReader.ModEntry> hit = parsedCache.get(cacheKey);
        if (hit != null) {
            return hit;
        }
        Optional<ModVersionRequirementsCache.Entry> req = source != null
                ? source.requirementsFor(c)
                : Optional.empty();
        List<ModJarMetadataReader.ModEntry> built = ModUpdateRequirementsChecker.entriesFromCacheEntry(
                c.modId(), c.displayName(), c.versionNumber(), req.orElse(null));
        parsedCache.put(cacheKey, built);
        return built;
    }

    private static List<PlannedStep> buildSteps(
            Map<String, CandidateVersion> active,
            Set<String> seedKeys,
            Map<String, LinkedHashSet<String>> neededBy,
            Map<String, String> customWhy,
            Map<String, InstalledInfo> installedByKey) {
        List<PlannedStep> out = new ArrayList<>(active.size());
        for (var e : active.entrySet()) {
            String key = e.getKey();
            CandidateVersion c = e.getValue();
            InstalledInfo inst = installedByKey.get(key);
            boolean autoAdded = !seedKeys.contains(key);
            List<String> by = neededBy.containsKey(key) ? List.copyOf(neededBy.get(key)) : List.of();
            String why;
            if (!autoAdded) {
                why = "You selected this update.";
            } else if (!by.isEmpty()) {
                why = customWhy.containsKey(key) ? customWhy.get(key) : joinNeededBy(by);
            } else {
                why = "Needed for this update.";
            }
            out.add(new PlannedStep(
                    c.modId(),
                    firstNonBlank(c.displayName(), inst != null ? inst.displayName() : c.modId()),
                    c.projectId(),
                    firstNonBlank(c.currentVersion(), inst != null ? inst.version() : null),
                    c.versionNumber(),
                    c.versionId(),
                    firstNonBlank(c.currentJar(), inst != null ? inst.jarFile() : null),
                    autoAdded,
                    by,
                    why,
                    null));
        }
        return List.copyOf(out);
    }

    static String joinNeededBy(List<String> names) {
        if (names == null || names.isEmpty()) {
            return "Needed by this update.";
        }
        if (names.size() == 1) {
            return names.get(0) + " needs it";
        }
        if (names.size() == 2) {
            return names.get(0) + " and " + names.get(1) + " need it";
        }
        return names.get(0) + ", " + names.get(1) + " and " + (names.size() - 2) + " more need it";
    }

    static String groupLabelFor(List<PlannedStep> steps) {
        List<String> names = new ArrayList<>();
        for (PlannedStep st : steps) {
            if (!st.addedAutomatically()) {
                names.add(firstNonBlank(st.displayName(), st.modId()));
            }
        }
        for (PlannedStep st : steps) {
            if (st.addedAutomatically()) {
                names.add(firstNonBlank(st.displayName(), st.modId()));
            }
        }
        return String.join(" + ", names) + ": update together";
    }

    private static String groupIdFor(List<PlannedStep> steps) {
        TreeSet<String> ids = new TreeSet<>();
        for (PlannedStep st : steps) {
            ids.add(norm(st.modId()));
        }
        return "group-" + String.join("-", ids);
    }

    private static Map<String, InstalledInfo> indexInstalled(
            List<ModJarMetadataReader.ModEntry> installedMods,
            Map<String, String> runningFallback) {
        Map<String, InstalledInfo> out = new LinkedHashMap<>();
        if (installedMods != null) {
            for (ModJarMetadataReader.ModEntry entry : installedMods) {
                if (entry == null || entry.id() == null || entry.id().isBlank()) {
                    continue;
                }
                if (ModJarDisable.isDisabledName(entry.jarFile())) {
                    continue;
                }
                String key = norm(entry.id());
                out.put(key, new InstalledInfo(
                        entry.id(),
                        firstNonBlank(entry.displayName(), entry.id()),
                        entry.version(),
                        entry.jarFile(),
                        entry.dependencies() != null ? entry.dependencies() : List.of()));
            }
        }
        if (runningFallback != null) {
            for (var e : runningFallback.entrySet()) {
                String key = norm(e.getKey());
                out.putIfAbsent(key, new InstalledInfo(e.getKey(), e.getKey(), e.getValue(), null, List.of()));
            }
        }
        return out;
    }

    private static String stateKey(Map<String, CandidateVersion> active) {
        List<String> keys = new ArrayList<>(active.keySet());
        keys.sort(Comparator.naturalOrder());
        StringBuilder sb = new StringBuilder();
        for (String k : keys) {
            CandidateVersion c = active.get(k);
            sb.append(k).append('=').append(firstNonBlank(c.versionId(), c.versionNumber())).append(';');
        }
        return sb.toString();
    }

    private static String joinVersion(String name, String ver) {
        if (ver != null && !ver.isBlank() && !"?".equals(ver)) {
            return name + " " + ver;
        }
        return name;
    }

    private static boolean ObjectsEqual(String a, String b) {
        return a != null && a.equals(b);
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a;
        }
        return b;
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }
}
