package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.storage.StorageSources.Source;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StorageImportPartialStopTest {

    private static Map<String, String> hashes(Path server) throws Exception {
        Map<String, String> out = new TreeMap<>();
        Path wt = server.resolve("watchtower");
        try (Stream<Path> walk = Files.walk(wt)) {
            for (Path f : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                String name = wt.relativize(f).toString().replace('\\', '/');
                if (name.startsWith("watchtower.db")) {
                    continue;
                }
                out.put(name, HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f))));
            }
        }
        return out;
    }

    @ParameterizedTest
    @EnumSource(Source.class)
    void failureAfterEachSourceLeavesJsonUntouched(Source stopAfter, @TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        Map<String, String> before = hashes(server);
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            assertThrows(StorageMoveException.class, () -> StorageImport.run(c, server, Instant.now(), s -> {
                if (s == stopAfter) {
                    throw new RuntimeException("stop");
                }
            }));
            assertNull(SqliteLiveDao.getMeta(c, StorageImport.META_DONE));
        }
        assertEquals(before, hashes(server));
    }

    @ParameterizedTest
    @EnumSource(Source.class)
    void restartAfterStopGivesExactTotals(Source stopAfter, @TempDir Path server) throws Exception {
        JsonSourcesFixture.Expected expected = JsonSourcesFixture.write(server);
        Path db = server.resolve("watchtower/watchtower.db");
        try (Connection c = JsonSourcesFixture.openDatabase(db)) {
            assertThrows(StorageMoveException.class, () -> StorageImport.run(c, server, Instant.now(), s -> {
                if (s == stopAfter) {
                    throw new RuntimeException("stop");
                }
            }));
            assertEquals(StorageImport.Plan.RESTART, StorageImport.plan(true, StorageImport.readMarks(c)));
        }
        StorageImport.deleteDatabaseFiles(server.resolve("watchtower"));
        assertFalse(Files.exists(db));
        try (Connection c = JsonSourcesFixture.openDatabase(db)) {
            StorageImport.run(c, server, Instant.now(), s -> {
            });
            for (var e : expected.counts().entrySet()) {
                assertEquals(e.getValue(), StorageImport.dbTotals(c, e.getKey()).count(), e.getKey().name());
            }
            assertEquals(StorageImport.Plan.FINISH_MOVES, StorageImport.plan(true, StorageImport.readMarks(c)));
        }
    }
}
