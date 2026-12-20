package dev.mcstatus.watchtower.core.collect.spark;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.FramePackages;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.spark.proto.SparkProtos;
import dev.mcstatus.watchtower.core.spark.proto.SparkSamplerProtos;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.time.Instant;

import static dev.mcstatus.watchtower.core.collect.spark.SparkModel.*;
import static dev.mcstatus.watchtower.core.collect.spark.SparkParser.*;

/**
 * R53 T5: the raw read and decode step of the Spark parser. It turns the Spark protobuf (threads, call trees,
 * class and method sources, mod metadata) into the model in {@link SparkModel}. Moved out of {@code SparkParser}
 * without a change of behaviour.
 */
final class SparkReader {

    private SparkReader() {
    }

    /**
     * Reads every thread of the profile: analyses each call tree, picks the server threads (or, when none is
     * named like one, the heaviest thread), and keeps the weight of the other threads for the
     * {@code threads_other} list.
     */
    static ThreadScan scanThreads(SparkSamplerProtos.SamplerData data) {
        Map<String, String> classSources = new HashMap<>();
        for (Map.Entry<String, String> e : data.getClassSourcesMap().entrySet()) {
            classSources.put(e.getKey(), e.getValue());
        }
        Map<String, String> methodSources = new HashMap<>(data.getMethodSourcesMap());
        Map<String, String> lineSources = new HashMap<>(data.getLineSourcesMap());

        int windowCount = timeWindowCount(data);
        List<MethodFrame> frames = new ArrayList<>();
        JsonArray threads = new JsonArray();
        List<ThreadRollup> otherThreads = new ArrayList<>();
        List<AnalyzedThread> analyzedThreads = new ArrayList<>();
        double allThreadWeight = 0;
        double selectedRootWeight = 0;
        for (SparkSamplerProtos.ThreadNode thread : data.getThreadsList()) {
            threads.add(thread.getName());
            AnalyzedThread analyzed = analyzeThread(thread, windowCount, classSources, methodSources, lineSources);
            analyzedThreads.add(analyzed);
            double threadTotal = analyzed.inclusiveTotal();
            allThreadWeight += threadTotal;
            if (isServerThread(thread.getName())) {
                frames.addAll(analyzed.frames());
                selectedRootWeight += threadTotal;
            } else if (threadTotal > 0) {
                otherThreads.add(new ThreadRollup(thread.getName(), threadTotal));
            }
        }

        if (selectedRootWeight <= 0 && !analyzedThreads.isEmpty()) {
            AnalyzedThread fallback = analyzedThreads.stream()
                    .max(Comparator.comparingDouble(AnalyzedThread::inclusiveTotal))
                    .orElse(analyzedThreads.get(0));
            frames.clear();
            frames.addAll(fallback.frames());
            selectedRootWeight = fallback.inclusiveTotal();
            fallback.selected = true;
        } else {
            analyzedThreads.forEach(t -> t.selected = isServerThread(t.name()));
        }
        double normalizationWeight = selectedRootWeight > 0 ? selectedRootWeight : 1;
        return new ThreadScan(threads, analyzedThreads, frames, otherThreads, allThreadWeight, normalizationWeight);
    }

    static boolean isServerThread(String name) {
        if (name == null) {
            return false;
        }
        if (name.equalsIgnoreCase("Server thread")) {
            return true;
        }
        return name.contains("MinecraftServer");
    }

    static AnalyzedThread analyzeThread(
            SparkSamplerProtos.ThreadNode thread,
            int windowCount,
            Map<String, String> classSources,
            Map<String, String> methodSources,
            Map<String, String> lineSources) {
        int width = Math.max(windowCount, thread.getTimesCount());
        for (SparkSamplerProtos.StackTraceNode node : thread.getChildrenList()) {
            width = Math.max(width, node.getTimesCount());
        }
        double[] rootInclusive = values(thread.getTimesList(), width);
        List<AnalyzedNode> roots = new ArrayList<>();
        List<MethodFrame> frames = new ArrayList<>();
        List<SparkSamplerProtos.StackTraceNode> nodes = thread.getChildrenList();
        for (int ref : thread.getChildrenRefsList()) {
            AnalyzedNode root = analyzeNode(nodes, ref, width, classSources, methodSources, lineSources,
                    frames, 0, new ArrayList<>(), null, null, isServerThread(thread.getName()), new HashSet<>());
            if (root != null) {
                roots.add(root);
            }
        }
        if (sum(rootInclusive) <= 0) {
            rootInclusive = sumChildren(roots, width);
        }
        double[] rootSelf = exclusive(rootInclusive, roots);
        return new AnalyzedThread(thread.getName(), rootInclusive, rootSelf, roots, frames);
    }

    static AnalyzedNode analyzeNode(
            List<SparkSamplerProtos.StackTraceNode> nodes,
            int index,
            int windowCount,
            Map<String, String> classSources,
            Map<String, String> methodSources,
            Map<String, String> lineSources,
            List<MethodFrame> out,
            int depth,
            List<String> parentChain,
            String parentModId,
            Set<Integer> activePath) {
        return analyzeNode(nodes, index, windowCount, classSources, methodSources, lineSources, out, depth,
                parentChain, parentModId, null, false, activePath);
    }

    /**
     * {@code creditSink} belongs to the closest ancestor that is a real mod. A park leaf with no children of its
     * own adds its time to that ancestor's wait time, not its own (only on the real Server thread): the thread is
     * waiting on that mod's helper threads, so the wait is shown as wait_pct under the mod frame that parked. The leaf
     * frame itself keeps zero own time, so involvement and method counts are not counted twice.
     */
    static AnalyzedNode analyzeNode(
            List<SparkSamplerProtos.StackTraceNode> nodes,
            int index,
            int windowCount,
            Map<String, String> classSources,
            Map<String, String> methodSources,
            Map<String, String> lineSources,
            List<MethodFrame> out,
            int depth,
            List<String> parentChain,
            String parentModId,
            double[] creditSink,
            boolean creditPark,
            Set<Integer> activePath) {
        if (index < 0 || index >= nodes.size() || !activePath.add(index)) {
            return null;
        }
        SparkSamplerProtos.StackTraceNode node = nodes.get(index);
        String className = node.getClassName();
        String methodName = node.getMethodName();
        String methodDesc = node.getMethodDesc();

        String simple = className.contains(".") ? className.substring(className.lastIndexOf('.') + 1) : className;
        List<String> childChain = new ArrayList<>(parentChain);
        childChain.add(simple + "." + methodName);
        String modId = resolveMod(className, classSources);
        double[] ownSink = creditPark && isRealMod(className, modId) ? new double[1] : null;
        double[] childSink = ownSink != null ? ownSink : creditSink;
        List<AnalyzedNode> children = new ArrayList<>();
        // A park call whose only children are native frames (libc futex and the like) is still a wait, so the
        // park keeps its whole weight and the native children are not read on their own.
        boolean nativeOnlyPark = creditPark && isParkLeaf(className, methodName)
                && onlyNativeChildren(nodes, node, classSources);
        for (int ref : nativeOnlyPark ? List.<Integer>of() : node.getChildrenRefsList()) {
            AnalyzedNode child = analyzeNode(nodes, ref, windowCount, classSources, methodSources, lineSources,
                    out, depth + 1, childChain, modId, childSink, creditPark, activePath);
            if (child != null) {
                children.add(child);
            }
        }
        activePath.remove(index);
        double[] inclusive = values(node.getTimesList(), windowCount);
        double[] self = exclusive(inclusive, children);
        double ownWeight = sum(self);
        double waitWeight = 0;
        boolean credited = creditPark && children.isEmpty() && creditSink != null && "jvm".equals(modId)
                && isParkLeaf(className, methodName);
        if (credited) {
            creditSink[0] += ownWeight;
            ownWeight = 0;
        } else if (ownSink != null) {
            waitWeight = ownSink[0];
        }
        String source = resolveSource(className, methodName, methodDesc, node.getLineNumber(),
                methodSources, lineSources);
        Integer line = nonnegativeOptional(node.getLineNumber());
        Integer parentLine = nonnegativeOptional(node.getParentLineNumber());
        AnalyzedNode analyzed = new AnalyzedNode(className, methodName, methodDesc, modId,
                source, line, parentLine, inclusive, self, children);

        boolean hasChildren = !children.isEmpty();
        // Involvement uses inclusive weight only at source entry points so nested frames from the
        // same mod are not double-counted. Own share still uses exclusive/self everywhere.
        boolean involvementRoot = parentModId == null || !parentModId.equals(modId);
        if (!shouldSkipFrame(className, methodName, depth, hasChildren)
                && (sum(self) > 0 || sum(inclusive) > 0)) {
            out.add(new MethodFrame(className, methodName, methodDesc, modId, ownWeight, waitWeight, sum(inclusive),
                    parentChain, source, line, parentLine, involvementRoot));
        }
        return analyzed;
    }

    private static volatile java.util.List<String> parkLeaves;
    private static volatile java.util.List<String> builtinSources;

    private static java.util.List<String> parkLeaves() {
        java.util.List<String> v = parkLeaves;
        if (v == null) {
            v = LimitResolver.bookOnly(RulebookService.builtinBook()).list("list.frames.park_leaves");
            parkLeaves = v;
        }
        return v;
    }

    private static java.util.List<String> builtinSources() {
        java.util.List<String> v = builtinSources;
        if (v == null) {
            v = LimitResolver.bookOnly(RulebookService.builtinBook()).list("list.frames.builtin_sources");
            builtinSources = v;
        }
        return v;
    }

    private static boolean isRealMod(String className, String modId) {
        return modId != null && !builtinSources().contains(modId) && !FramePackages.isFramework(className);
    }

    private static boolean onlyNativeChildren(List<SparkSamplerProtos.StackTraceNode> nodes,
                                              SparkSamplerProtos.StackTraceNode node, Map<String, String> classSources) {
        if (node.getChildrenRefsCount() == 0) {
            return false;
        }
        for (int ref : node.getChildrenRefsList()) {
            if (ref < 0 || ref >= nodes.size()
                    || !"native".equals(resolveMod(nodes.get(ref).getClassName(), classSources))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isParkLeaf(String className, String methodName) {
        return className != null && methodName != null && parkLeaves().contains(className + "." + methodName);
    }

    static int timeWindowCount(SparkSamplerProtos.SamplerData data) {
        int width = data.getTimeWindowsCount();
        if (width > 0) {
            return width;
        }
        for (SparkSamplerProtos.ThreadNode thread : data.getThreadsList()) {
            width = Math.max(width, thread.getTimesCount());
            for (SparkSamplerProtos.StackTraceNode node : thread.getChildrenList()) {
                width = Math.max(width, node.getTimesCount());
            }
        }
        return width;
    }

    static double[] values(List<Double> input, int width) {
        double[] out = new double[Math.max(0, width)];
        for (int i = 0; i < input.size() && i < out.length; i++) {
            double value = input.get(i);
            out[i] = Double.isFinite(value) && value > 0 ? value : 0;
        }
        return out;
    }

    static double[] sumChildren(List<AnalyzedNode> children, int width) {
        double[] sum = new double[width];
        for (AnalyzedNode child : children) {
            for (int i = 0; i < width; i++) {
                sum[i] += child.inclusive[i];
            }
        }
        return sum;
    }

    static double[] exclusive(double[] inclusive, List<AnalyzedNode> children) {
        double[] self = Arrays.copyOf(inclusive, inclusive.length);
        for (AnalyzedNode child : children) {
            for (int i = 0; i < self.length; i++) {
                self[i] -= child.inclusive[i];
            }
        }
        for (int i = 0; i < self.length; i++) {
            self[i] = Math.max(0, self[i]);
        }
        return self;
    }

    static double sum(double[] values) {
        double total = 0;
        for (double value : values) {
            total += value;
        }
        return total;
    }

    static Integer nonnegativeOptional(int value) {
        return value > 0 ? value : null;
    }

    static String resolveSource(
            String className,
            String methodName,
            String methodDesc,
            int lineNumber,
            Map<String, String> methodSources,
            Map<String, String> lineSources) {
        if (className == null || methodName == null) {
            return null;
        }
        if (methodDesc != null && !methodDesc.isBlank()) {
            String key = className + methodName + methodDesc;
            String hit = methodSources.get(key);
            if (hit != null && !hit.isBlank()) {
                return capSource(hit);
            }
        }
        String dotted = className + "." + methodName;
        String hit = methodSources.get(dotted);
        if (hit != null && !hit.isBlank()) {
            return capSource(hit);
        }
        if (lineNumber > 0) {
            String lineKey = className + ":" + lineNumber;
            hit = lineSources.get(lineKey);
            if (hit != null && !hit.isBlank()) {
                return capSource(hit);
            }
        }
        return null;
    }

    static String capSource(String source) {
        if (source == null) {
            return null;
        }
        String trimmed = source.trim();
        if (trimmed.length() <= MAX_SOURCE_LEN) {
            return trimmed;
        }
        return trimmed.substring(0, MAX_SOURCE_LEN - 1) + "…";
    }

    static JsonObject buildModCatalog(SparkSamplerProtos.SamplerMetadata meta) {
        JsonObject catalog = new JsonObject();
        for (Map.Entry<String, SparkProtos.PluginOrModMetadata> e : meta.getSourcesMap().entrySet()) {
            SparkProtos.PluginOrModMetadata src = e.getValue();
            JsonObject row = new JsonObject();
            if (!src.getName().isBlank()) {
                row.addProperty("name", src.getName());
            }
            if (!src.getVersion().isBlank()) {
                row.addProperty("version", src.getVersion());
            }
            if (!src.getAuthor().isBlank()) {
                row.addProperty("author", src.getAuthor());
            }
            if (!src.getDescription().isBlank()) {
                row.addProperty("description", src.getDescription());
            }
            row.addProperty("builtin", src.getBuiltin());
            catalog.add(e.getKey(), row);
        }
        return catalog;
    }

    static void addSyntheticSources(JsonObject catalog) {
        addSyntheticSource(catalog, "minecraft", "Minecraft", true,
                "Platform attribution used when Spark class_sources has no entry.");
        addSyntheticSource(catalog, "neoforge", "NeoForge", true,
                "Loader attribution used when Spark class_sources has no entry.");
        addSyntheticSource(catalog, "jvm", "JVM / Java runtime", true,
                "Java runtime, scheduler, sleep, wait, and library frames.");
        addSyntheticSource(catalog, "native", "Native runtime", true,
                "Native frame without a Spark mod/plugin source.");
        addSyntheticSource(catalog, "unknown", "Unknown source", false,
                "Spark did not include an authoritative class source for this frame.");
    }

    static void addSyntheticSource(
            JsonObject catalog, String id, String name, boolean builtin, String description) {
        if (catalog.has(id)) {
            return;
        }
        JsonObject row = new JsonObject();
        row.addProperty("name", name);
        row.addProperty("builtin", builtin);
        row.addProperty("description", description);
        row.addProperty("attribution", "watchtower_builtin_fallback");
        catalog.add(id, row);
    }

    /** The mod's name from the catalog, without its version, or null when the catalog does not name it. */
    static String modName(String modId, JsonObject modCatalog) {
        if (modId == null || modCatalog == null || !modCatalog.has(modId)) {
            return null;
        }
        JsonObject row = modCatalog.getAsJsonObject(modId);
        return row.has("name") ? row.get("name").getAsString() : null;
    }

    static String displayName(String modId, JsonObject modCatalog) {
        if (modId == null || modCatalog == null || !modCatalog.has(modId)) {
            return null;
        }
        JsonObject row = modCatalog.getAsJsonObject(modId);
        if (!row.has("name")) {
            return null;
        }
        String name = row.get("name").getAsString();
        if (row.has("version") && !row.get("version").getAsString().isBlank()) {
            return name + " " + row.get("version").getAsString();
        }
        return name;
    }

    static boolean shouldSkipFrame(String className, String methodName, int depth, boolean hasChildren) {
        if (className == null || className.isBlank()) {
            return true;
        }
        if (depth == 0 && hasChildren && className.contains("MinecraftServer") && "runServer".equals(methodName)) {
            return true;
        }
        return false;
    }

    static String resolveMod(String className, Map<String, String> classSources) {
        if (className == null || className.isBlank()) {
            return "unknown";
        }
        String mod = classSources.get(className);
        if (mod != null && !mod.isBlank()) {
            return mod;
        }
        String lower = className.toLowerCase(Locale.ROOT);
        if (lower.startsWith("native.") || lower.contains(".so.") || lower.endsWith(".so")
                || lower.endsWith(".dll") || lower.endsWith(".dylib")) {
            return "native";
        }
        if (className.startsWith("net.minecraft")) {
            return "minecraft";
        }
        if (className.startsWith("net.neoforged") || className.startsWith("net.minecraftforge")) {
            return "neoforge";
        }
        if (className.startsWith("java.") || className.startsWith("javax.")
                || className.startsWith("jdk.") || className.startsWith("sun.")) {
            return "jvm";
        }
        return "unknown";
    }

    static Map<String, ModRollup> rollupMods(List<MethodFrame> frames, double totalWeight) {
        Map<String, ModRollup> map = new LinkedHashMap<>();
        for (MethodFrame frame : frames) {
            String mod = frame.modId() != null ? frame.modId() : "unknown";
            ModRollup rollup = map.computeIfAbsent(mod, ModRollup::new);
            rollup.add(frame, totalWeight);
        }
        List<ModRollup> sorted = new ArrayList<>(map.values());
        sorted.sort(Comparator.comparingDouble(ModRollup::pct).reversed());
        Map<String, ModRollup> ordered = new LinkedHashMap<>();
        for (ModRollup r : sorted) {
            ordered.put(r.modId, r);
        }
        return ordered;
    }

    static JsonArray sourceRollups(Map<String, ModRollup> modRollups, JsonObject modCatalog) {
        JsonArray out = new JsonArray();
        for (ModRollup rollup : modRollups.values()) {
            JsonObject row = rollup.toRollupJson(modCatalog);
            row.addProperty("own_pct", round2(rollup.pct));
            row.addProperty("involvement_pct", round2(rollup.involvementPct));
            row.addProperty("own_weight", round2(rollup.weightSum));
            row.addProperty("involvement_weight", round2(rollup.involvementWeightSum));
            out.add(row);
        }
        return out;
    }
}
