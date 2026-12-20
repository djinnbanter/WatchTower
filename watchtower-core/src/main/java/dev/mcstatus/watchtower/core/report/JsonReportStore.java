package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.ReportArtifactFinder;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Persists report pairs as UTF-8 files under a report directory. */
public final class JsonReportStore implements ReportStore {

    private final Path reportDir;

    public JsonReportStore(Path reportDir) {
        this.reportDir = Objects.requireNonNull(reportDir, "reportDir");
    }

    @Override
    public void save(ReportKind kind, String id, String factsJson, String briefText) throws IOException {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(factsJson, "factsJson");
        Path factsPath = reportDir.resolve(ReportNames.factsName(id));
        SafeFiles.writeString(factsPath, factsJson, Durability.SYNC);
        if (briefText != null) {
            Path briefPath = reportDir.resolve(ReportNames.briefName(id));
            SafeFiles.writeString(briefPath, briefText, Durability.SYNC);
        }
    }

    @Override
    public String factsJson(String id) throws IOException {
        Path path = reportDir.resolve(ReportNames.factsName(id));
        if (!Files.isRegularFile(path)) {
            return null;
        }
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    @Override
    public String brief(String id) throws IOException {
        Path path = reportDir.resolve(ReportNames.briefName(id));
        if (!Files.isRegularFile(path)) {
            return null;
        }
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    @Override
    public List<ReportRef> listReports() throws IOException {
        return ReportArtifactFinder.listFactsFiles(reportDir).stream().map(this::refFromFactsPath).toList();
    }

    @Override
    public List<ReportRef> listEveryFactsFile() throws IOException {
        if (!Files.isDirectory(reportDir)) {
            return List.of();
        }
        try (var stream = Files.list(reportDir)) {
            return stream
                    .filter(p -> {
                        String name = p.getFileName().toString();
                        return name.startsWith(WatchtowerFiles.FACTS_PREFIX) && name.endsWith(".json");
                    })
                    .map(this::refFromFactsPath)
                    .toList();
        }
    }

    @Override
    public int prune(int retentionCount, int retentionDays) throws IOException {
        return ReportRetentionPolicy.prune(reportDir, retentionCount, retentionDays);
    }

    @Override
    public void flush() throws IOException {
    }

    @Override
    public void close() throws IOException {
    }

    private ReportRef refFromFactsPath(Path factsPath) {
        String factsName = factsPath.getFileName().toString();
        String id = ReportNames.idFromFactsName(factsName);
        long modifiedAtMs;
        try {
            modifiedAtMs = Files.getLastModifiedTime(factsPath).toMillis();
        } catch (IOException e) {
            modifiedAtMs = 0L;
        }
        return new ReportRef(id, factsName, ReportNames.briefName(id), modifiedAtMs);
    }
}
