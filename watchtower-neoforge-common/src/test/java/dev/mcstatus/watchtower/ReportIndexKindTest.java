package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** R51 T5c (D30): ReportIndex reads the engine kind, not the class of the store, to choose file or stored mode. */
class ReportIndexKindTest {

    @TempDir
    Path server;

    private StorageHandle handle;

    @BeforeEach
    void reset() {
        ReportIndex.resetForTests();
    }

    @AfterEach
    void closeHandle() {
        if (handle != null) {
            handle.close();
        }
    }

    // Two bytes per character in the file, one char per character in a stored body: the size tells the mode.
    private static final String FACTS = "{\"meta\":{\"generated\":\"2026-11-05T00:00:00Z\",\"note\":\"ééé\"}}";

    private Path writeFacts(String id) throws Exception {
        Path dir = WatchtowerFiles.reportDir(server);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(ReportNames.factsName(id)), FACTS, StandardCharsets.UTF_8);
        return dir;
    }

    @Test
    void aJsonWorldWithAHandleReadsTheFilesInFileMode() throws Exception {
        handle = StorageHandles.of(server);
        Path dir = writeFacts("one");

        List<ReportIndex.Entry> entries = ReportIndex.entries(dir);

        assertEquals(1, entries.size());
        assertEquals(Files.size(dir.resolve(ReportNames.factsName("one"))), entries.get(0).size(),
                "file mode: the size is the file's byte size");
    }

    @Test
    void aWorldOnTheDatabaseKindReadsTheStoreInStoredMode() throws Exception {
        handle = StorageHandles.of(server);
        handle.engine(StorageHandle.Engine.SQLITE);
        Path dir = writeFacts("one");
        // R65 T10: an empty slot in a SQLite world throws, so the test installs a store (JSON files stand in for the database)
        handle.install(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.REPORTS,
                new dev.mcstatus.watchtower.core.report.JsonReportStore(dir));

        List<ReportIndex.Entry> entries = ReportIndex.entries(dir);

        // The view reads the same JSON files here (no engine is open), but the mode follows the kind.
        assertEquals(1, entries.size());
        assertEquals(FACTS.length(), entries.get(0).size(), "stored mode: the size is the body's length");
    }

    @Test
    void theKindFlippingRebuildsTheIndex() throws Exception {
        handle = StorageHandles.of(server);
        Path dir = writeFacts("one");
        ReportIndex.entries(dir);
        assertEquals(1, ReportIndex.rebuildCount());

        handle.install(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.REPORTS, new dev.mcstatus.watchtower.core.report.JsonReportStore(dir)); // an empty slot refuses once the kind is not JSON (R65 T10 fix)
        handle.engine(StorageHandle.Engine.MEMORY);
        ReportIndex.entries(dir);

        assertEquals(2, ReportIndex.rebuildCount(), "a kind change is a change of mode, so the index is rebuilt");
    }
}
