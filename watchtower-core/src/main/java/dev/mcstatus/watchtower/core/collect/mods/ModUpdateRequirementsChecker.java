package dev.mcstatus.watchtower.core.collect.mods;

import dev.mcstatus.watchtower.core.collect.ModJarDisable;
import dev.mcstatus.watchtower.core.collect.ModVersionRange;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Evaluates all declared requirements and incompatibilities of a staged single/batch mod update
 * against the exact server state that will exist after the batch completes.
 */
public final class ModUpdateRequirementsChecker {

    public static final String KIND_MISSING_MOD = "missing_mod";
    public static final String KIND_VERSION_OUT_OF_RANGE = "version_out_of_range";
    public static final String KIND_NEOFORGE_MISMATCH = "neoforge_mismatch";
    public static final String KIND_MINECRAFT_MISMATCH = "minecraft_mismatch";
    public static final String KIND_INCOMPATIBLE = "incompatible";
    public static final String KIND_DEPENDENT_OUT_OF_RANGE = "dependent_out_of_range";

    private static final Set<String> VIRTUAL_LOADER_IDS = Set.of("fmlcore", "lowcodefml", "javafml", "forge");

    public record StagedUpdate(
            String modId,
            String displayName,
            String oldJarBasename,
            String targetVersion,
            Path stagedJarPath) {
    }

    /** In-memory or cached update candidate fed into the shared pre-update checker for W2 planning. */
    public record PlannedUpdate(
            String modId,
            String displayName,
            String oldJarBasename,
            String targetVersion,
            List<ModJarMetadataReader.ModEntry> parsedEntries) {

        public PlannedUpdate {
            parsedEntries = parsedEntries == null ? List.of() : List.copyOf(parsedEntries);
        }
    }

    public record RuntimeVersions(
            String minecraftVersion,
            String neoforgeVersion,
            String javaVersion) {

        public static RuntimeVersions of(String minecraftVersion, String neoforgeVersion) {
            return new RuntimeVersions(minecraftVersion, neoforgeVersion, System.getProperty("java.version"));
        }
    }

    public record Problem(
            String kind,
            String sourceModId,
            String sourceDisplay,
            String sourceVersion,
            String targetModId,
            String targetDisplay,
            String requiredRange,
            String installedVersion,
            String message) {
    }

    public record CheckResult(boolean ok, List<Problem> problems) {
        public static CheckResult passed() {
            return new CheckResult(true, List.of());
        }

        public static CheckResult failed(List<Problem> problems) {
            return new CheckResult(false, List.copyOf(problems));
        }
    }

    private record EffectiveMod(
            String id,
            String displayName,
            String version,
            List<ModJarMetadataReader.ModDependency> dependencies,
            boolean staged) {
    }

    private ModUpdateRequirementsChecker() {
    }

    /** Reconstruct synthetic {@link ModJarMetadataReader.ModEntry} rows from a cached TOML entry. */
    public static List<ModJarMetadataReader.ModEntry> entriesFromCacheEntry(
            String modId,
            String displayName,
            String targetVersion,
            ModVersionRequirementsCache.Entry cached) {
        if (cached == null) {
            if (modId == null || modId.isBlank()) {
                return List.of();
            }
            return List.of(new ModJarMetadataReader.ModEntry(
                    modId, firstUsableVersion(targetVersion, null), usableDisplayName(displayName, modId),
                    null, null, null, List.of(), null, false, null, List.of(), List.of()));
        }
        String resolvedId = (cached.modId() != null && !cached.modId().isBlank()) ? cached.modId() : modId;
        if (resolvedId == null || resolvedId.isBlank()) {
            return List.of();
        }
        String resolvedVer = firstUsableVersion(cached.version(), targetVersion);
        List<ModJarMetadataReader.ModDependency> deps = new ArrayList<>(cached.dependencies());
        boolean hasMc = deps.stream().anyMatch(d -> "minecraft".equalsIgnoreCase(d.modId()));
        boolean hasNeo = deps.stream().anyMatch(d -> "neoforge".equalsIgnoreCase(d.modId()));
        if (!hasMc && cached.minecraftRange() != null && !cached.minecraftRange().isBlank()) {
            deps.add(new ModJarMetadataReader.ModDependency("minecraft", "required", true, "BOTH", cached.minecraftRange()));
        }
        if (!hasNeo && cached.neoforgeRange() != null && !cached.neoforgeRange().isBlank()) {
            deps.add(new ModJarMetadataReader.ModDependency("neoforge", "required", true, "BOTH", cached.neoforgeRange()));
        }
        List<ModJarMetadataReader.JarInJarEntry> nested = new ArrayList<>();
        if (cached.bundledMods() != null) {
            for (var e : cached.bundledMods().entrySet()) {
                nested.add(new ModJarMetadataReader.JarInJarEntry(e.getKey(), e.getValue(), e.getKey(), null));
            }
        }
        return List.of(new ModJarMetadataReader.ModEntry(
                resolvedId, resolvedVer, usableDisplayName(displayName, resolvedId),
                null, null, null, deps, null, false, null, List.of(), nested));
    }

    public static CheckResult check(
            List<ModJarMetadataReader.ModEntry> installedMods,
            List<StagedUpdate> stagedUpdates,
            RuntimeVersions runtime,
            Map<String, String> runningVersionsFallback) {
        if (stagedUpdates == null || stagedUpdates.isEmpty()) {
            return CheckResult.passed();
        }
        List<PlannedUpdate> planned = new ArrayList<>(stagedUpdates.size());
        for (StagedUpdate s : stagedUpdates) {
            List<ModJarMetadataReader.ModEntry> entries = s.stagedJarPath() != null
                    ? ModJarMetadataReader.readJar(s.stagedJarPath())
                    : List.of();
            planned.add(new PlannedUpdate(s.modId(), s.displayName(), s.oldJarBasename(), s.targetVersion(), entries));
        }
        return checkPlanned(installedMods, planned, runtime, runningVersionsFallback);
    }

    public static CheckResult checkPlanned(
            List<ModJarMetadataReader.ModEntry> installedMods,
            List<PlannedUpdate> plannedUpdates,
            RuntimeVersions runtime,
            Map<String, String> runningVersionsFallback) {
        if (plannedUpdates == null || plannedUpdates.isEmpty()) {
            return CheckResult.passed();
        }
        Map<String, String> fallback = normalizeFallback(runningVersionsFallback);
        Set<String> replacedJars = new HashSet<>();
        Set<String> changedIds = new HashSet<>();
        for (PlannedUpdate s : plannedUpdates) {
            if (s.oldJarBasename() != null && !s.oldJarBasename().isBlank()) {
                replacedJars.add(s.oldJarBasename().trim().toLowerCase(Locale.ROOT));
            }
            if (s.modId() != null && !s.modId().isBlank()) {
                changedIds.add(s.modId().trim().toLowerCase(Locale.ROOT));
            }
        }

        List<EffectiveMod> stagedEntries = new ArrayList<>();
        Map<String, EffectiveMod> postBatch = new LinkedHashMap<>();
        Set<String> disabledIds = new HashSet<>();

        if (installedMods != null) {
            for (ModJarMetadataReader.ModEntry entry : installedMods) {
                if (entry == null || entry.id() == null || entry.id().isBlank()) {
                    continue;
                }
                if (ModJarDisable.isDisabledName(entry.jarFile())) {
                    disabledIds.add(entry.id().trim().toLowerCase(Locale.ROOT));
                    continue;
                }
                String jarKey = entry.jarFile() != null ? entry.jarFile().trim().toLowerCase(Locale.ROOT) : "";
                String idKey = entry.id().trim().toLowerCase(Locale.ROOT);
                if ((!jarKey.isEmpty() && replacedJars.contains(jarKey)) || changedIds.contains(idKey)) {
                    continue;
                }
                String ver = firstUsableVersion(entry.version(), fallback.get(idKey));
                String display = usableDisplayName(entry.displayName(), entry.id());
                EffectiveMod mod = new EffectiveMod(entry.id(), display, ver,
                        entry.dependencies() != null ? entry.dependencies() : List.of(), false);
                postBatch.put(idKey, mod);
                addNested(postBatch, entry.jarInJar(), false);
            }
        }

        // A mod the server is running counts as installed even when no jar in mods/ could be read for it
        // (loaded through Connector, an unreadable mods.toml, a loader-provided mod). A jar disabled since
        // the start, or one this batch replaces, does not count: it will not load at the next restart.
        for (var e : fallback.entrySet()) {
            String idKey = e.getKey();
            if (postBatch.containsKey(idKey) || disabledIds.contains(idKey) || changedIds.contains(idKey)) {
                continue;
            }
            postBatch.put(idKey, new EffectiveMod(idKey, idKey, firstUsableVersion(e.getValue(), null), List.of(), false));
        }

        for (PlannedUpdate s : plannedUpdates) {
            for (ModJarMetadataReader.ModEntry entry : s.parsedEntries()) {
                if (entry == null || entry.id() == null || entry.id().isBlank()) {
                    continue;
                }
                String idKey = entry.id().trim().toLowerCase(Locale.ROOT);
                changedIds.add(idKey);
                String ver = firstUsableVersion(entry.version(), s.targetVersion());
                String display = usableDisplayName(entry.displayName(),
                        usableDisplayName(s.displayName(), entry.id()));
                EffectiveMod mod = new EffectiveMod(entry.id(), display, ver,
                        entry.dependencies() != null ? entry.dependencies() : List.of(), true);
                stagedEntries.add(mod);
                postBatch.put(idKey, mod);
                addNested(postBatch, entry.jarInJar(), true);
            }
        }

        Map<String, Problem> problems = new LinkedHashMap<>();

        // Forward pass: every dependency and incompatibility declared by staged jars
        for (EffectiveMod source : stagedEntries) {
            checkModDependencies(source, postBatch, runtime, false, problems);
        }

        // Reverse pass: installed mods' dependencies on any mod changed by this batch
        for (EffectiveMod source : postBatch.values()) {
            if (source.staged()) {
                continue;
            }
            checkModDependencies(source, postBatch, runtime, true, problems);
        }

        if (problems.isEmpty()) {
            return CheckResult.passed();
        }
        return CheckResult.failed(new ArrayList<>(problems.values()));
    }

    private static void checkModDependencies(
            EffectiveMod source,
            Map<String, EffectiveMod> postBatch,
            RuntimeVersions runtime,
            boolean changedTargetsOnly,
            Map<String, Problem> problems) {
        String sourceKey = source.id().trim().toLowerCase(Locale.ROOT);
        for (ModJarMetadataReader.ModDependency dep : source.dependencies()) {
            if (dep == null || dep.modId() == null || dep.modId().isBlank()) {
                continue;
            }
            String targetKey = dep.modId().trim().toLowerCase(Locale.ROOT);
            if (targetKey.equals(sourceKey) || VIRTUAL_LOADER_IDS.contains(targetKey)) {
                continue;
            }
            if (dep.side() != null && "client".equalsIgnoreCase(dep.side().strip())) {
                continue;
            }
            String type = dep.type() != null ? dep.type().strip().toLowerCase(Locale.ROOT) : "required";

            if ("incompatible".equals(type)) {
                EffectiveMod target = postBatch.get(targetKey);
                if (changedTargetsOnly && (target == null || !target.staged())) {
                    continue;
                }
                if (target != null && matchesIncompatible(dep.versionRange(), target.version())) {
                    addProblem(problems, new Problem(
                            KIND_INCOMPATIBLE,
                            source.id(),
                            source.displayName(),
                            source.version(),
                            target.id(),
                            target.displayName(),
                            dep.versionRange(),
                            target.version(),
                            formatIncompatible(source, target)));
                }
                continue;
            }

            if ("optional".equals(type) || "discouraged".equals(type) || !dep.mandatory()) {
                continue;
            }

            if ("minecraft".equals(targetKey) || "neoforge".equals(targetKey) || "java".equals(targetKey)) {
                if (changedTargetsOnly) {
                    continue;
                }
                checkRuntimeDependency(source, targetKey, dep.versionRange(), runtime, problems);
                continue;
            }

            EffectiveMod target = postBatch.get(targetKey);
            if (changedTargetsOnly && (target == null || !target.staged())) {
                continue;
            }
            String range = dep.versionRange();
            if (target == null) {
                addProblem(problems, new Problem(
                        KIND_MISSING_MOD,
                        source.id(),
                        source.displayName(),
                        source.version(),
                        dep.modId().trim(),
                        dep.modId().trim(),
                        range,
                        null,
                        formatMissing(source, dep.modId().trim(), range)));
                continue;
            }

            if (range != null && !range.isBlank()) {
                String verdict = ModDependencyRange.verdict(range, target.version());
                if (ModDependencyRange.NO.equals(verdict)) {
                    String kind = changedTargetsOnly ? KIND_DEPENDENT_OUT_OF_RANGE : KIND_VERSION_OUT_OF_RANGE;
                    String msg = changedTargetsOnly
                            ? formatDependentOutOfRange(source, target, range)
                            : formatVersionOutOfRange(source, target, range);
                    addProblem(problems, new Problem(
                            kind,
                            source.id(),
                            source.displayName(),
                            source.version(),
                            target.id(),
                            target.displayName(),
                            range,
                            target.version(),
                            msg));
                }
            }
        }
    }

    private static void checkRuntimeDependency(
            EffectiveMod source,
            String targetKey,
            String range,
            RuntimeVersions runtime,
            Map<String, Problem> problems) {
        if (runtime == null || range == null || range.isBlank()) {
            return;
        }
        String installed = switch (targetKey) {
            case "minecraft" -> runtime.minecraftVersion();
            case "neoforge" -> runtime.neoforgeVersion();
            case "java" -> runtime.javaVersion();
            default -> null;
        };
        if (installed == null || installed.isBlank()) {
            return;
        }
        String verdict = ModDependencyRange.verdict(range, installed);
        if (!ModDependencyRange.NO.equals(verdict)) {
            return;
        }
        String kind = switch (targetKey) {
            case "minecraft" -> KIND_MINECRAFT_MISMATCH;
            case "neoforge" -> KIND_NEOFORGE_MISMATCH;
            default -> KIND_VERSION_OUT_OF_RANGE;
        };
        String label = switch (targetKey) {
            case "minecraft" -> "Minecraft";
            case "neoforge" -> "NeoForge";
            default -> "Java";
        };
        addProblem(problems, new Problem(
                kind,
                source.id(),
                source.displayName(),
                source.version(),
                targetKey,
                label,
                range,
                installed,
                formatRuntimeMismatch(source, label, range, installed)));
    }

    private static boolean matchesIncompatible(String range, String version) {
        if (range == null || range.isBlank() || "*".equals(range.strip())) {
            return true;
        }
        return ModDependencyRange.YES.equals(ModDependencyRange.verdict(range, version));
    }

    private static void addNested(
            Map<String, EffectiveMod> postBatch,
            List<ModJarMetadataReader.JarInJarEntry> nested,
            boolean staged) {
        if (nested == null) {
            return;
        }
        for (ModJarMetadataReader.JarInJarEntry n : nested) {
            if (n == null || n.id() == null || n.id().isBlank()) {
                continue;
            }
            String key = n.id().trim().toLowerCase(Locale.ROOT);
            postBatch.putIfAbsent(key, new EffectiveMod(
                    n.id(),
                    usableDisplayName(n.displayName(), n.id()),
                    firstUsableVersion(n.version(), null),
                    List.of(),
                    staged));
        }
    }

    private static void addProblem(Map<String, Problem> problems, Problem p) {
        String key = p.kind() + "|" + p.sourceModId().toLowerCase(Locale.ROOT)
                + "|" + p.targetModId().toLowerCase(Locale.ROOT);
        problems.putIfAbsent(key, p);
    }

    private static Map<String, String> normalizeFallback(Map<String, String> raw) {
        Map<String, String> out = new HashMap<>();
        if (raw != null) {
            for (var e : raw.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && !e.getValue().isBlank()) {
                    out.put(e.getKey().trim().toLowerCase(Locale.ROOT), e.getValue().trim());
                }
            }
        }
        return out;
    }

    private static String firstUsableVersion(String primary, String secondary) {
        if (primary != null && !primary.isBlank() && !"?".equals(primary.trim()) && !primary.trim().startsWith("${")) {
            return primary.trim();
        }
        if (secondary != null && !secondary.isBlank() && !"?".equals(secondary.trim())) {
            return secondary.trim();
        }
        return "?";
    }

    private static String usableDisplayName(String candidate, String fallbackId) {
        return (candidate != null && !candidate.isBlank()) ? candidate.strip() : fallbackId;
    }

    private static String modLabel(EffectiveMod mod) {
        if (mod.version() != null && !"?".equals(mod.version()) && !mod.version().isBlank()) {
            return mod.displayName() + " " + mod.version();
        }
        return mod.displayName();
    }

    private static String formatVersionOutOfRange(EffectiveMod source, EffectiveMod target, String range) {
        return modLabel(source) + " needs " + target.displayName() + " " + ModVersionRange.describePlain(range)
                + ". You have " + target.version() + ".";
    }

    private static String formatMissing(EffectiveMod source, String targetName, String range) {
        String phrase = (range == null || range.isBlank() || "*".equals(range.strip()))
                ? ""
                : " " + ModVersionRange.describePlain(range);
        return modLabel(source) + " needs " + targetName + phrase + ", which is not installed.";
    }

    private static String formatRuntimeMismatch(EffectiveMod source, String runtimeName, String range, String actual) {
        return modLabel(source) + " needs " + runtimeName + " " + ModVersionRange.describePlain(range)
                + ". This server runs " + actual + ".";
    }

    private static String formatIncompatible(EffectiveMod source, EffectiveMod target) {
        String targetVer = (target.version() != null && !"?".equals(target.version())) ? " " + target.version() : "";
        return modLabel(source) + " is marked incompatible with " + target.displayName() + targetVer + ".";
    }

    private static String formatDependentOutOfRange(EffectiveMod dependent, EffectiveMod updatedTarget, String range) {
        String targetVer = (updatedTarget.version() != null && !"?".equals(updatedTarget.version()))
                ? updatedTarget.version()
                : "the new version";
        return modLabel(dependent) + " needs " + updatedTarget.displayName() + " "
                + ModVersionRange.describePlain(range) + ". This update installs " + targetVer + ".";
    }
}
