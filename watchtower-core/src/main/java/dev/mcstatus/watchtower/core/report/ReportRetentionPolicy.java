package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.ReportArtifactFinder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Prunes on-disk facts/brief report pairs under {@code watchtower/}.
 * A file is kept only when it is among the newest N <em>and</em> younger than N days.
 */
public final class ReportRetentionPolicy {

    public static final int DEFAULT_RETENTION_COUNT = 30;
    public static final int DEFAULT_RETENTION_DAYS = 90;

    private ReportRetentionPolicy() {
    }

    /**
     * @return number of facts files deleted (matching brief files are removed too)
     */
    public static int prune(Path reportDir, int retentionCount, int retentionDays) throws IOException {
        if (!Files.isDirectory(reportDir)) {
            return 0;
        }
        List<Path> facts = ReportArtifactFinder.listFactsFiles(reportDir);
        if (facts.isEmpty()) {
            return 0;
        }
        int keepCount = Math.max(1, retentionCount);
        boolean enforceAge = retentionDays > 0;
        long cutoffMillis = enforceAge ? Instant.now().minus(retentionDays, ChronoUnit.DAYS).toEpochMilli() : Long.MIN_VALUE;

        int deleted = 0;
        for (int i = 0; i < facts.size(); i++) {
            Path factsPath = facts.get(i);
            if (shouldKeep(factsPath, i, keepCount, enforceAge, cutoffMillis)) {
                continue;
            }
            if (Files.deleteIfExists(factsPath)) {
                deleted++;
            }
            Path brief = matchingBrief(reportDir, factsPath);
            if (brief != null) {
                Files.deleteIfExists(brief);
            }
        }
        return deleted;
    }

    public record SavedReportStats(int count, long bytes) {
    }

    /** Measures saved exported facts/brief pairs under {@code reportDir}. */
    public static SavedReportStats measureSaved(Path reportDir) {
        if (reportDir == null || !Files.isDirectory(reportDir)) {
            return new SavedReportStats(0, 0L);
        }
        List<Path> facts;
        try {
            facts = ReportArtifactFinder.listFactsFiles(reportDir);
        } catch (IOException ignored) {
            return new SavedReportStats(0, 0L);
        }
        long bytes = 0L;
        for (Path p : facts) {
            bytes += sizeOf(p);
            Path brief = matchingBrief(reportDir, p);
            if (brief != null) {
                bytes += sizeOf(brief);
            }
        }
        return new SavedReportStats(facts.size(), bytes);
    }

    /** Prunes saved report pairs under {@code reportDir} according to {@code retentionCount} and {@code retentionDays}. */
    public static int pruneSaved(Path reportDir, int retentionCount, int retentionDays) throws IOException {
        return prune(reportDir, retentionCount, retentionDays);
    }

    private static long sizeOf(Path path) {
        try {
            return path != null && Files.isRegularFile(path) ? Files.size(path) : 0L;
        } catch (IOException e) {
            return 0L;
        }
    }

    /** Counts how many saved report pairs would be removed under {@code retentionCount} and {@code retentionDays} (0 = no age limit). */
    public static int countWouldRemove(Path reportDir, int retentionCount, int retentionDays) {
        if (reportDir == null || !Files.isDirectory(reportDir)) {
            return 0;
        }
        List<Path> facts;
        try {
            facts = ReportArtifactFinder.listFactsFiles(reportDir);
        } catch (IOException ignored) {
            return 0;
        }
        if (facts.isEmpty()) {
            return 0;
        }
        int keepCount = Math.max(1, retentionCount);
        boolean enforceAge = retentionDays > 0;
        long cutoffMillis = enforceAge ? Instant.now().minus(retentionDays, ChronoUnit.DAYS).toEpochMilli() : Long.MIN_VALUE;
        int removed = 0;
        for (int i = 0; i < facts.size(); i++) {
            if (!shouldKeep(facts.get(i), i, keepCount, enforceAge, cutoffMillis)) {
                removed++;
            }
        }
        return removed;
    }

    /** File names of the saved reports that {@link #countWouldRemove} counts, oldest first. */
    public static List<String> listWouldRemove(Path reportDir, int retentionCount, int retentionDays) {
        if (reportDir == null || !Files.isDirectory(reportDir)) {
            return List.of();
        }
        List<Path> facts;
        try {
            facts = ReportArtifactFinder.listFactsFiles(reportDir);
        } catch (IOException ignored) {
            return List.of();
        }
        int keepCount = Math.max(1, retentionCount);
        boolean enforceAge = retentionDays > 0;
        long cutoffMillis = enforceAge ? Instant.now().minus(retentionDays, ChronoUnit.DAYS).toEpochMilli() : Long.MIN_VALUE;
        List<String> names = new java.util.ArrayList<>();
        for (int i = 0; i < facts.size(); i++) {
            if (!shouldKeep(facts.get(i), i, keepCount, enforceAge, cutoffMillis)) {
                names.add(facts.get(i).getFileName().toString());
            }
        }
        java.util.Collections.reverse(names);
        return names;
    }

    private static boolean shouldKeep(Path factsPath, int index, int keepCount, boolean enforceAge, long cutoffMillis) {
        boolean inTopN = index < keepCount;
        boolean youngEnough = !enforceAge || mtimeMillis(factsPath) >= cutoffMillis;
        return inTopN && youngEnough;
    }

    static Path matchingBrief(Path reportDir, Path factsPath) {
        String name = factsPath.getFileName().toString();
        if (!name.startsWith(WatchtowerFiles.FACTS_PREFIX) || !name.endsWith(".json")) {
            return null;
        }
        String suffix = name.substring(WatchtowerFiles.FACTS_PREFIX.length(), name.length() - ".json".length());
        return reportDir.resolve(WatchtowerFiles.BRIEF_PREFIX + suffix + ".txt");
    }

    private static long mtimeMillis(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }
}
