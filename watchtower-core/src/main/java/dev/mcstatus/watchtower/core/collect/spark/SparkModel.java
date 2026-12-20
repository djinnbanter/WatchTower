package dev.mcstatus.watchtower.core.collect.spark;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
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

import static dev.mcstatus.watchtower.core.collect.spark.SparkParser.*;
import static dev.mcstatus.watchtower.core.collect.spark.SparkReader.*;

/**
 * R53 T5: the parsed model of a Spark profile: method frames, analysed threads and call-tree nodes, the weights
 * they carry, and the small number helpers the JSON writers share. Moved out of {@code SparkParser} without a
 * change of behaviour. ({@code SparkParser.ModRollup} stays in the wrapper: the verdict tests reach it by name.)
 */
final class SparkModel {

    private SparkModel() {
    }

    /** What the reader found in a profile: its threads, the server frames, and the weights the summary scales by. */
    record ThreadScan(JsonArray threadNames, List<AnalyzedThread> threads, List<MethodFrame> frames,
            List<ThreadRollup> otherThreads, double allThreadWeight, double normalizationWeight) {
    }

    /** Heaviest self weight first; ties by class then method name. Sorts {@code frames} in place and returns it. */
    static List<MethodFrame> sortFrames(List<MethodFrame> frames) {
        frames.sort(Comparator.comparingDouble(MethodFrame::selfWeight).reversed()
                .thenComparing(MethodFrame::className)
                .thenComparing(MethodFrame::methodName));
        return frames;
    }

    /** The first {@code cap} of the sorted frames as JSON rows. */
    static JsonArray methodsJson(List<MethodFrame> sortedFrames, double normalizationWeight, int cap) {
        JsonArray out = new JsonArray();
        int count = Math.min(cap, sortedFrames.size());
        for (int i = 0; i < count; i++) {
            out.add(sortedFrames.get(i).toJson(normalizationWeight));
        }
        return out;
    }

    /** Threads that are not server threads but carry at least the minimum share of all weight; empty when none. */
    static JsonArray otherThreadsJson(List<ThreadRollup> otherThreads, double allThreadWeight) {
        JsonArray threadsOther = new JsonArray();
        if (otherThreads.isEmpty() || allThreadWeight <= 0) {
            return threadsOther;
        }
        otherThreads.sort(Comparator.comparingDouble(ThreadRollup::weight).reversed());
        for (ThreadRollup other : otherThreads) {
            double pct = (other.weight() / allThreadWeight) * 100.0;
            if (pct < OTHER_THREAD_MIN_PCT) {
                continue;
            }
            JsonObject row = new JsonObject();
            row.addProperty("name", other.name());
            row.addProperty("weight", Math.round(other.weight()));
            row.addProperty("pct", round2(pct));
            threadsOther.add(row);
        }
        return threadsOther;
    }

    static void addNonnegative(JsonObject out, String key, double value) {
        if (Double.isFinite(value) && value >= 0) {
            out.addProperty(key, value);
        }
    }

    static void addNonnegative(JsonObject out, String key, int value) {
        if (value >= 0) {
            out.addProperty(key, value);
        }
    }

    static void addBytesMb(JsonObject out, String key, long bytes) {
        if (bytes >= 0) {
            out.addProperty(key, round2(bytes / (1024.0 * 1024.0)));
        }
    }

    static void addBytesGb(JsonObject out, String key, long bytes) {
        if (bytes >= 0) {
            out.addProperty(key, round2(bytes / (1024.0 * 1024.0 * 1024.0)));
        }
    }

    static void addNonblank(JsonObject out, String key, String value) {
        if (value != null && !value.isBlank()) {
            out.addProperty(key, value);
        }
    }

    static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    static double usagePercent(double ratio) {
        return ratio < 0 ? ratio : round2(ratio * 100.0);
    }

    static final class MethodFrame {
        final String className;
        final String methodName;
        final String methodDesc;
        final String modId;
        final double selfWeight;
        final double waitWeight;
        final double inclusiveWeight;
        final List<String> parentChain;
        final String source;
        final Integer line;
        final Integer parentLine;
        final boolean involvementRoot;

        MethodFrame(
                String className,
                String methodName,
                String methodDesc,
                String modId,
                double selfWeight,
                double waitWeight,
                double inclusiveWeight,
                List<String> parentChain,
                String source,
                Integer line,
                Integer parentLine,
                boolean involvementRoot) {
            this.className = className;
            this.methodName = methodName;
            this.methodDesc = methodDesc;
            this.modId = modId;
            this.selfWeight = selfWeight;
            this.waitWeight = waitWeight;
            this.inclusiveWeight = inclusiveWeight;
            this.parentChain = parentChain == null ? List.of() : List.copyOf(parentChain);
            this.source = source;
            this.line = line;
            this.parentLine = parentLine;
            this.involvementRoot = involvementRoot;
        }

        double selfWeight() {
            return selfWeight;
        }

        double waitWeight() {
            return waitWeight;
        }

        String className() {
            return className;
        }

        String methodName() {
            return methodName;
        }

        String modId() {
            return modId;
        }

        JsonObject toJson(double totalWeight) {
            JsonObject o = new JsonObject();
            double pct = totalWeight > 0 ? (selfWeight / totalWeight) * 100.0 : 0;
            o.addProperty("pct", round2(pct));
            o.addProperty("weight", Math.round(selfWeight));
            o.addProperty("own_pct", round2(pct));
            o.addProperty("involvement_pct", round2(inclusiveWeight * 100.0 / totalWeight));
            o.addProperty("self_weight", round2(selfWeight));
            o.addProperty("inclusive_weight", round2(inclusiveWeight));
            o.addProperty("class", className);
            o.addProperty("method", methodName);
            if (methodDesc != null && !methodDesc.isBlank()) {
                o.addProperty("method_desc", methodDesc);
            }
            o.addProperty("mod_id", modId);
            String simple = className.contains(".") ? className.substring(className.lastIndexOf('.') + 1) : className;
            o.addProperty("label", modId + " · " + simple + "." + methodName);
            if (source != null) {
                o.addProperty("source", source);
            }
            if (line != null) {
                o.addProperty("line", line);
            }
            if (parentLine != null) {
                o.addProperty("parent_line", parentLine);
            }
            if (!parentChain.isEmpty()) {
                JsonArray chain = new JsonArray();
                parentChain.forEach(chain::add);
                o.add("parent_chain", chain);
            }
            return o;
        }
    }

    record ThreadRollup(String name, double weight) {
    }

    static final class AnalyzedThread {
        final String name;
        final double[] inclusive;
        final double[] self;
        final List<AnalyzedNode> roots;
        final List<MethodFrame> frames;
        boolean selected;

        AnalyzedThread(
                String name,
                double[] inclusive,
                double[] self,
                List<AnalyzedNode> roots,
                List<MethodFrame> frames) {
            this.name = name;
            this.inclusive = inclusive;
            this.self = self;
            this.roots = roots;
            this.frames = frames;
        }

        String name() {
            return name;
        }

        double inclusiveTotal() {
            return sum(inclusive);
        }

        List<MethodFrame> frames() {
            return frames;
        }
    }

    static final class AnalyzedNode {
        final String className;
        final String methodName;
        final String methodDesc;
        final String modId;
        final String source;
        final Integer line;
        final Integer parentLine;
        final double[] inclusive;
        final double[] self;
        final List<AnalyzedNode> children;

        AnalyzedNode(
                String className,
                String methodName,
                String methodDesc,
                String modId,
                String source,
                Integer line,
                Integer parentLine,
                double[] inclusive,
                double[] self,
                List<AnalyzedNode> children) {
            this.className = className;
            this.methodName = methodName;
            this.methodDesc = methodDesc;
            this.modId = modId;
            this.source = source;
            this.line = line;
            this.parentLine = parentLine;
            this.inclusive = inclusive;
            this.self = self;
            this.children = children;
        }

        double inclusiveTotal() {
            return sum(inclusive);
        }
    }

    static final class TreeBudget {
        int remaining;
        boolean truncated;

        TreeBudget(int remaining) {
            this.remaining = remaining;
        }
    }
}
