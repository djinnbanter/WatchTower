package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonReportStoreTest {

    private Path reportDir;

    @AfterEach
    void tearDown() throws IOException {
        if (reportDir != null && Files.exists(reportDir)) {
            try (Stream<Path> walk = Files.walk(reportDir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                        // Best effort on Windows.
                    }
                });
            }
        }
    }

    @Test
    void bytesMatchTheStringsPassedIn() throws IOException {
        reportDir = Files.createTempDirectory("json-report-store");
        JsonReportStore store = new JsonReportStore(reportDir);
        String facts = "{\"x\":1}\n";
        String brief = "Brief line\n";
        store.save(ReportKind.REPORT, "2026-07-01_00-00-00", facts, brief);

        Path factsPath = reportDir.resolve(ReportNames.factsName("2026-07-01_00-00-00"));
        Path briefPath = reportDir.resolve(ReportNames.briefName("2026-07-01_00-00-00"));
        assertEquals(facts, Files.readString(factsPath, StandardCharsets.UTF_8));
        assertEquals(brief, Files.readString(briefPath, StandardCharsets.UTF_8));

        try (Stream<Path> listed = Files.list(reportDir)) {
            assertTrue(listed.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test
    void everyListMatchesDirectoryOrder() throws IOException {
        reportDir = Files.createTempDirectory("json-report-store-list");
        JsonReportStore store = new JsonReportStore(reportDir);

        store.save(ReportKind.REPORT, "2026-08-01_00-00-00", "{}", null);
        store.save(ReportKind.SUPPORT, "support-2026-08-01_00-00-00_000", "{}", null);
        store.save(ReportKind.REPORT, "2026-08-02_00-00-00", "{}", null);

        List<String> expected;
        try (Stream<Path> stream = Files.list(reportDir)) {
            expected = stream
                    .map(p -> p.getFileName().toString())
                    .filter(n -> n.startsWith(WatchtowerFiles.FACTS_PREFIX) && n.endsWith(".json"))
                    .map(ReportNames::idFromFactsName)
                    .toList();
        }

        List<String> fromStore = store.listEveryFactsFile().stream().map(ReportRef::id).toList();
        assertEquals(expected, fromStore);
    }
}
