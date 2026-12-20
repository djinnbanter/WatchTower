package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.mcstatus.watchtower.core.report.StateStores;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** D10 (C-8): the old template value TPS_WARN=19.5 moves to 18 once per server, with a copy of the file kept. */
class TpsWarnMoveTest {

    @TempDir
    Path dir;

    private Path write(String text) throws IOException {
        Path conf = dir.resolve("watchtower.conf");
        Files.write(conf, text.getBytes(StandardCharsets.UTF_8));
        return conf;
    }

    private static String read(Path p) throws IOException {
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    private Path copy() {
        return dir.resolve(TpsWarnMove.COPY_NAME);
    }

    private Path state() {
        return dir.resolve(".watchtower-state.json");
    }

    private boolean apply(Path conf) {
        return TpsWarnMove.apply(new WatchtowerConfStore(conf, Clock.systemUTC()), state());
    }

    private boolean checkedRecorded() throws IOException {
        return StateStores.at(state()).read().has(TpsWarnMove.STATE_KEY);
    }

    @Test
    void oldTemplateValueMovesToEighteenAndTheOldFileIsKept() throws IOException {
        String before = "PANEL=auto\r\nMSPT_WARN=50\r\nTPS_WARN=19.5\r\n# a comment\r\nCPU_THROTTLE_PCT=95\r\n";
        Path conf = write(before);
        assertTrue(apply(conf));
        assertEquals(before.replace("TPS_WARN=19.5", "TPS_WARN=18"), read(conf));
        assertEquals(before, read(copy()));
        assertTrue(checkedRecorded());
    }

    @Test
    void anyOtherValueIsLeftAloneButTheCheckIsRecorded() throws IOException {
        Path conf = write("TPS_WARN=19\nMSPT_WARN=50\n");
        assertFalse(apply(conf));
        assertEquals("TPS_WARN=19\nMSPT_WARN=50\n", read(conf));
        assertFalse(Files.exists(copy()));
        assertTrue(checkedRecorded());
    }

    @Test
    void movedOnceThenAnOwnerWhoSetsNineteenPointFiveKeepsIt() throws IOException {
        Path conf = write("TPS_WARN=19.5\nMSPT_WARN=50\n");
        assertTrue(apply(conf));
        Files.writeString(conf, "TPS_WARN=19.5\nMSPT_WARN=50\n");
        assertFalse(apply(conf));
        assertEquals("TPS_WARN=19.5\nMSPT_WARN=50\n", read(conf));
    }

    @Test
    void notNineteenPointFiveAtFirstBootThenSetLaterIsNeverMoved() throws IOException {
        Path conf = write("TPS_WARN=18\n");
        assertFalse(apply(conf));
        Files.writeString(conf, "TPS_WARN=19.5\n");
        assertFalse(apply(conf));
        assertEquals("TPS_WARN=19.5\n", read(conf));
        assertFalse(Files.exists(copy()));
    }

    @Test
    void aFileThatIsNotUtf8IsLeftUntouchedAndTheCheckCanRunLater() throws IOException {
        byte[] bytes = "NOTE=café\nTPS_WARN=19.5\n".getBytes(StandardCharsets.ISO_8859_1);
        Path conf = dir.resolve("watchtower.conf");
        Files.write(conf, bytes);
        assertFalse(apply(conf));
        assertEquals(java.util.Arrays.toString(bytes), java.util.Arrays.toString(Files.readAllBytes(conf)));
        assertFalse(Files.exists(copy()));
        assertFalse(checkedRecorded());
    }

    @Test
    void theKeptCopyIsOwnerOnlyWhereThePlatformHasModes() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path conf = write("TPS_WARN=19.5\n");
        Files.setPosixFilePermissions(conf, PosixFilePermissions.fromString("rw-r--r--"));
        assertTrue(apply(conf));
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(copy()));
    }

    @Test
    void aMissingFileIsNotAnError() {
        assertFalse(apply(dir.resolve("nope.conf")));
    }

    @Test
    void theStoreReadsEighteenAfterTheMove() throws IOException {
        Path conf = write("TPS_WARN=19.5\n");
        WatchtowerConfStore store = new WatchtowerConfStore(conf, Clock.systemUTC());
        assertTrue(TpsWarnMove.apply(store, state()));
        assertEquals("18", store.currentFresh().raw("TPS_WARN").orElse(""));
        assertTrue(Files.exists(copy()));
    }

    @Test
    void noMarkerFileIsWrittenBesideTheConf() throws IOException {
        Path conf = write("TPS_WARN=19.5\n");
        assertTrue(apply(conf));
        try (var s = Files.list(dir)) {
            assertFalse(s.anyMatch(p -> p.getFileName().toString().contains("tps-warn-move")));
        }
    }
}
