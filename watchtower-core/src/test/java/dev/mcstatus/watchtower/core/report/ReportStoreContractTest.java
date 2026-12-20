package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.ReportArtifactFinder;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rules every {@link ReportStore} adapter must keep. Each test runs once per adapter. */
class ReportStoreContractTest {

    record Adapter(String name, ReportStore store, Path reportDir) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static final List<Path> TEMP_DIRS = new ArrayList<>();

    private static final List<SqliteStoreFixture> FIXTURES = new ArrayList<>();

    private static final List<ReportStore> SQLITE_STORES = new ArrayList<>();

    @AfterAll
    static void deleteTempDirs() throws Exception {
        synchronized (FIXTURES) {
            for (ReportStore store : SQLITE_STORES) {
                store.close();
            }
            SQLITE_STORES.clear();
            for (SqliteStoreFixture fixture : FIXTURES) {
                fixture.close();
            }
            FIXTURES.clear();
        }
        synchronized (TEMP_DIRS) {
            for (Path dir : TEMP_DIRS) {
                if (!Files.exists(dir)) {
                    continue;
                }
                try (Stream<Path> walk = Files.walk(dir)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // Best effort on Windows.
                        }
                    });
                } catch (IOException ignored) {
                    // Best effort.
                }
            }
            TEMP_DIRS.clear();
        }
    }

    static Stream<Adapter> adapters() throws Exception {
        Path dir = Files.createTempDirectory("report-store-contract");
        synchronized (TEMP_DIRS) {
            TEMP_DIRS.add(dir);
        }
        Files.createDirectories(dir);
        Adapter json = new Adapter("json", new JsonReportStore(dir), dir);
        Adapter memory = new Adapter("in-memory", new InMemoryReportStore(), dir);
        SqliteStoreFixture fixture = SqliteStoreFixture.open(dir);
        ReportStore sqliteStore = SqliteReportStore.open(fixture.writer());
        synchronized (FIXTURES) {
            FIXTURES.add(fixture);
            SQLITE_STORES.add(sqliteStore);
        }
        Adapter sqlite = new Adapter("sqlite", sqliteStore, dir);
        return Stream.of(json, memory, sqlite);
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void textsRoundTripUnchanged(Adapter a) throws IOException {
        String facts = "{\"a\":1}" + System.lineSeparator();
        String brief = "Hello\n";
        a.store().save(ReportKind.REPORT, "2026-06-01_00-00-00", facts, brief);
        assertEquals(facts, a.store().factsJson("2026-06-01_00-00-00"));
        assertEquals(brief, a.store().brief("2026-06-01_00-00-00"));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void secondSaveWithNullBriefKeepsTheBrief(Adapter a) throws IOException {
        String id = "2026-06-02_00-00-00";
        a.store().save(ReportKind.REPORT, id, "{\"v\":1}", "Keep me\n");
        a.store().save(ReportKind.REPORT, id, "{\"v\":2}", null);
        assertEquals("{\"v\":2}", a.store().factsJson(id));
        assertEquals("Keep me\n", a.store().brief(id));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void missingBriefIsNull(Adapter a) throws IOException {
        a.store().save(ReportKind.REPORT, "2026-06-03_00-00-00", "{}", null);
        assertNull(a.store().brief("2026-06-03_00-00-00"));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void supportStaysInEveryListAndOutOfTheHealthList(Adapter a) throws IOException {
        String supportId = "support-2026-01-01_00-00-00_000";
        String healthId = "2026-06-01_00-00-00";
        a.store().save(ReportKind.SUPPORT, supportId, "{}", null);
        a.store().save(ReportKind.REPORT, healthId, "{}", null);

        List<String> healthIds = a.store().listReports().stream().map(ReportRef::id).toList();
        assertEquals(List.of(healthId), healthIds);

        List<String> everyIds = a.store().listEveryFactsFile().stream().map(ReportRef::id).toList();
        assertEquals(Set.of(supportId, healthId), Set.copyOf(everyIds));
        if ("in-memory".equals(a.name()) || "sqlite".equals(a.name())) {
            assertEquals(List.of(supportId, healthId), everyIds);
        } else {
            List<String> dirOrder;
            try (Stream<Path> stream = Files.list(a.reportDir())) {
                dirOrder = stream
                        .map(p -> p.getFileName().toString())
                        .filter(n -> n.startsWith(WatchtowerFiles.FACTS_PREFIX) && n.endsWith(".json"))
                        .map(ReportNames::idFromFactsName)
                        .toList();
            }
            assertEquals(dirOrder, everyIds);
        }
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void pruneMatchesThePolicy(Adapter a) throws IOException {
        String[] ids = {
                "2026-01-01_00-00-00",
                "2026-02-01_00-00-00",
                "2026-03-01_00-00-00",
                "2026-04-01_00-00-00",
                "2026-05-01_00-00-00",
        };
        long base = Instant.now().minus(1, ChronoUnit.DAYS).toEpochMilli();
        for (int i = 0; i < ids.length; i++) {
            if ("in-memory".equals(a.name()) && i > 0) {
                try {
                    Thread.sleep(15);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
            }
            a.store().save(ReportKind.REPORT, ids[i], "{\"i\":" + i + "}", null);
            if ("json".equals(a.name())) {
                Path facts = a.reportDir().resolve(ReportNames.factsName(ids[i]));
                Files.setLastModifiedTime(facts, FileTime.fromMillis(base + i));
            }
        }

        Path twin = a.reportDir().resolveSibling(a.reportDir().getFileName() + "-twin");
        if ("json".equals(a.name())) {
            copyDirectory(a.reportDir(), twin);
        }

        int deleted = a.store().prune(2, 90);
        assertEquals(3, deleted);
        Set<String> remaining = a.store().listReports().stream().map(ReportRef::id).collect(Collectors.toSet());
        assertEquals(2, remaining.size());
        assertTrue(remaining.contains("2026-04-01_00-00-00"));
        assertTrue(remaining.contains("2026-05-01_00-00-00"));

        if ("json".equals(a.name())) {
            int policyDeleted = ReportRetentionPolicy.prune(twin, 2, 90);
            assertEquals(deleted, policyDeleted);
            Set<String> twinRemaining;
            try (Stream<Path> stream = Files.list(twin)) {
                twinRemaining = stream
                        .map(p -> p.getFileName().toString())
                        .filter(n -> n.startsWith(WatchtowerFiles.FACTS_PREFIX) && n.endsWith(".json"))
                        .filter(n -> !ReportArtifactFinder.isSupportArtifact(n))
                        .map(ReportNames::idFromFactsName)
                        .collect(Collectors.toSet());
            }
            assertEquals(remaining, twinRemaining);
        }
    }

    private static void copyDirectory(Path from, Path to) throws IOException {
        Files.createDirectories(to);
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path src : walk.toList()) {
                Path rel = from.relativize(src);
                Path dest = to.resolve(rel);
                if (Files.isDirectory(src)) {
                    Files.createDirectories(dest);
                } else {
                    Files.copy(src, dest);
                    Files.setLastModifiedTime(dest, Files.getLastModifiedTime(src));
                }
            }
        }
    }
}
